import Foundation
import Observation
import SiphonCore
#if os(iOS)
import UIKit
#endif

/// Runs every download: asks Plex to convert when needed, moves the bytes in chunks through the background
/// session, checks the result, and keeps the offline library and watch state.
@MainActor
@Observable
final class DownloadManager {
    private(set) var records: [DownloadRecord] = [] {
        didSet {
            let next = DeviceMarks(records)
            if next != marks { marks = next }
        }
    }
    /// What's on this device, by title. Changes only when a download's state does, so a grid of posters isn't redrawn
    /// for every chunk that arrives.
    private(set) var marks = DeviceMarks()
    /// Bytes of chunks still on their way, per download, so progress moves smoothly between chunks.
    private(set) var live: [String: Int64] = [:]
    private(set) var unreadable: [String] = []
    private(set) var loaded = false
    /// Set while the app is in the foreground. Decoders are restricted in the background on iOS.
    var appActive = true
    /// Why a download is waiting instead of moving bytes (Wi-Fi only, charging only, offline).
    private(set) var holds: [String: TransferGate.Reason] = [:]
    /// Things the rest of the app reacts to: notifications, keep-downloaded rules, the Live Activity.
    var events: ((DownloadEvent) -> Void)?

    let store = LibraryStore(root: TransferService.downloadsRoot)
    private let transfer = TransferService.shared
    private let session: Session
    private let prefs: Preferences
    let conditions: ConditionsMonitor

    private var inFlight = Set<String>()
    private var taskBytes: [String: Int64] = [:]
    private var failures: [String: Int] = [:]
    private var verifying = Set<String>()
    private var verifyAttempts: [String: Int] = [:]
    private var requeues: [String: Int] = [:]
    private var dirty = Set<String>()
    private var flushTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var scheduling = false
    private var scheduleAgain = false

    init(session: Session, prefs: Preferences, conditions: ConditionsMonitor) {
        self.session = session
        self.prefs = prefs
        self.conditions = conditions
    }

    var root: URL { store.root }

    func start() async {
        let (recs, bad) = await store.load()
        records = recs
        unreadable = bad
        for tag in await transfer.tags() { inFlight.insert(tag.key) }
        transfer.activate { [weak self] event in
            MainActor.assumeIsolated { self?.handle(event) }
        }
        loaded = true
        WidgetPublisher.schedule(self)
        Log.info("Library: \(recs.count) downloads, \(inFlight.count) transfers in flight\(bad.isEmpty ? "" : ", unreadable: \(bad)")")
        startPolling()
        pump()
    }

    // MARK: Queries

    func record(_ id: String) -> DownloadRecord? { records.first { $0.id == id } }
    func record(serverId: String, ratingKey: String) -> DownloadRecord? { record(DownloadRecord.makeId(serverId: serverId, ratingKey: ratingKey)) }
    func fileURL(_ r: DownloadRecord, part: Int = 0) -> URL { store.fileURL(r, part: part) }
    func directory(_ r: DownloadRecord) -> URL { store.directory(r.id) }
    func bytesDone(_ r: DownloadRecord) -> Int64 { min(r.bytesTotal, r.bytesDone + (live[r.id] ?? 0)) }
    func fraction(_ r: DownloadRecord) -> Double {
        let t = r.bytesTotal
        return t > 0 ? min(1, Double(bytesDone(r)) / Double(t)) : 0
    }
    var ready: [DownloadRecord] { records.filter { $0.state == .ready } }
    var active: [DownloadRecord] { records.filter { $0.state.isActive || $0.state == .paused } }
    var failed: [DownloadRecord] { records.filter { $0.state == .failed } }
    var usedBytes: Int64 { records.reduce(0) { $0 + $1.bytesDone } }

    // MARK: Storage

    /// Free space, what downloads take, and what queued downloads still have to bring.
    func diskState() -> DiskState {
        let pending = records.filter { $0.state != .ready && $0.state != .failed }.reduce(Int64(0)) { $0 + max(0, $1.bytesTotal - $1.bytesDone) }
        return DiskState(freeBytes: DiskSpace.available(at: root) ?? 0, usedBytes: usedBytes, pendingBytes: pending)
    }

    /// Watched downloads that a keep-downloaded rule added: the only ones removed automatically to make room.
    func evictable(except playing: String?) -> [Evictable] {
        records.filter { $0.state == .ready && $0.watched && $0.ruleId != nil && $0.id != playing }
            .map { Evictable(id: $0.id, bytes: $0.bytesTotal, watchedAt: $0.watchedAt.map { Int64($0.timeIntervalSince1970) }) }
    }

    /// Which of `adds` fit under the storage settings, and what to remove to make room for them.
    func storagePlan(_ adds: [StorageAdd], playing: String?) -> StoragePlan {
        StoragePlanner.plan(prefs.storage, disk: diskState(), adds: adds, evictable: evictable(except: playing))
    }

    // MARK: Conditions

    /// Why this download may not move bytes right now, or nil.
    func gate(_ r: DownloadRecord) -> TransferGate.Reason? {
        TransferGate.check(prefs.conditions, conditions.current, override: r.downloadNow ?? false)
    }

    /// The line under a download: why it waits, or where it stands.
    func status(_ r: DownloadRecord) -> String {
        if let reason = holds[r.id], r.state == .downloading || r.state == .queued {
            let pct = r.bytesDone > 0 ? " · \(Int(fraction(r) * 100)) %" : ""
            return TransferGate.message(reason) + pct
        }
        return r.statusLine(fraction: fraction(r), bytesDone: bytesDone(r))
    }

    /// "Download now": this one ignores Wi-Fi only and charging only from here on.
    func downloadNow(_ id: String) {
        update(id) { r in
            r.downloadNow = true
            if r.state == .paused { r.state = .queued; r.error = nil }
        }
        holds[id] = nil
        pump()
    }

    private func hold(_ id: String, _ reason: TransferGate.Reason) {
        guard holds[id] != reason else { return }
        holds[id] = reason
        // Stop what is moving: it starts again from the missing chunks when the condition clears.
        stopTransfers(id)
        Log.info("\(record(id)?.displayTitle ?? id): \(TransferGate.message(reason))")
    }

    /// Stops everything moving for a download, or one part of it. What it has so far stays.
    @discardableResult
    private func stopTransfers(_ id: String, part: Int? = nil) -> Task<Void, Never> {
        let prefix = part.map { "\(id)|\($0)|" } ?? id + "|", now = Date()
        inFlight = inFlight.filter { !$0.hasPrefix(prefix) }
        taskBytes = taskBytes.filter { !$0.key.hasPrefix(prefix) }
        live[id] = nil
        return Task { await transfer.cancel(record: id, part: part, before: now) }
    }

    private func release(_ id: String) {
        if holds[id] != nil { holds[id] = nil }
    }

    /// The next episode after this one that is downloaded and ready.
    func nextEpisode(after r: DownloadRecord) -> DownloadRecord? {
        guard r.isEpisode, let show = r.showRatingKey, let s = r.seasonIndex, let e = r.episodeIndex else { return nil }
        return ready.filter { $0.showRatingKey == show && $0.serverId == r.serverId }
            .filter { ($0.seasonIndex ?? 0, $0.episodeIndex ?? 0) > (s, e) }
            .min { ($0.seasonIndex ?? 0, $0.episodeIndex ?? 0) < ($1.seasonIndex ?? 0, $1.episodeIndex ?? 0) }
    }

    // MARK: Adding and managing

    @discardableResult
    func add(item: PlexMetadata, presetId: String, plan: DownloadPlan, source: SourceMedia, mediaIndex: Int, server: PlexServer,
             ruleId: String? = nil) async -> DownloadRecord? {
        if let existing = record(serverId: server.id, ratingKey: item.ratingKey) {
            guard existing.state == .failed || existing.state == .paused else { return existing }
            await remove(existing.id)
        }
        let order = (records.map(\.order).max() ?? 0) + 1
        var r = DownloadRecord(serverId: server.id, serverName: server.name, item: item, presetId: presetId, plan: plan,
                               source: source, mediaIndex: mediaIndex, order: order)
        r.ruleId = ruleId
        r.accountId = session.account?.id
        do {
            try await store.save(r)
        } catch {
            Log.error("Couldn't save the new download: \(error.localizedDescription)")
            return nil
        }
        records.append(r)
        Log.info("Queued \(r.displayTitle) [\(presetId), \(plan.kind.rawValue), engine \(r.engine), \(Format.size(plan))\(ruleId == nil ? "" : ", kept by a rule")]")
        Task { await fetchExtras(r, item: item) }
        pump()
        return r
    }

    func remove(_ id: String) async {
        guard let r = record(id) else { return }
        records.removeAll { $0.id == id }
        holds[id] = nil
        dirty.remove(id)
        await stopTransfers(id).value
        await store.remove(id)
        await cleanupServer(r)
        WidgetPublisher.schedule(self)
        pump()
    }

    /// A rule stopped keeping this download: it becomes an ordinary one the person manages.
    func adopt(_ id: String) {
        update(id) { $0.ruleId = nil }
    }

    func pause(_ id: String) {
        stopTransfers(id)
        update(id) { $0.state = .paused }
        pump()
    }

    func resume(_ id: String) {
        update(id) { $0.state = .queued; $0.error = nil }
        pump()
    }

    func retry(_ id: String) {
        failures = failures.filter { !$0.key.hasPrefix(id + "|") }
        verifyAttempts[id] = nil
        requeues = requeues.filter { !$0.key.hasPrefix(id) }
        if let r = record(id), r.plan.needsServer, !r.parts.allSatisfy(\.isComplete) {
            // A conversion that failed on the server is asked for again from scratch.
            Task { await cleanupServer(r) }
            update(id) { rec in
                for i in rec.parts.indices where !rec.parts[i].isComplete && rec.parts[i].total == nil { rec.parts[i].queueItem = nil }
            }
        }
        update(id) { r in
            r.error = nil
            r.state = r.parts.allSatisfy(\.isComplete) ? .verifying : .queued
        }
        pump()
    }

    /// Drag-to-reorder of the queue. `from`/`to` index into `queue`.
    func move(_ queue: [DownloadRecord], from: IndexSet, to: Int) {
        for (id, order) in QueueOrder.move(queue, order: \.order, id: \.id, from: from, to: to) {
            update(id) { $0.order = order }
        }
        records.sort { $0.order < $1.order }
        pump()
    }

    // MARK: Watch state

    func saveProgress(_ id: String, ms: Int64, durationMs: Int64) {
        let was = record(id)?.watched
        let changed = update(id) { r in
            r.lastPlayedAt = Date()
            if durationMs > 0 && Double(ms) >= Double(durationMs) * 0.9 {
                r.markWatched(true)
                r.viewOffsetMs = 0
            } else {
                r.viewOffsetMs = max(0, ms)
            }
            r.watchDirty = true
            r.watchChangedAt = Date()
        }
        if let changed, was == false, changed.watched {
            events?(.watched(changed))
            TrackerSync.shared.watched(serverId: changed.serverId, ratingKey: changed.ratingKey)
        }
    }

    func setWatched(_ id: String, _ watched: Bool) {
        let changed = update(id) { r in
            r.markWatched(watched)
            r.viewOffsetMs = 0
            r.watchDirty = true
            r.watchChangedAt = Date()
        }
        if let changed {
            events?(.watched(changed))
            if watched { TrackerSync.shared.watched(serverId: changed.serverId, ratingKey: changed.ratingKey) }
        }
        Task { await syncWatchState() }
    }

    /// Sends what was watched offline, then takes the server's state for anything not changed here.
    /// Downloads made by the profile in use (or before profiles were tracked): the ones whose watch state syncs now.
    private var mine: [DownloadRecord] {
        let me = session.account?.id
        return records.filter { $0.accountId == nil || $0.accountId == me }
    }

    func syncWatchState() async {
        for r in mine where r.watchDirty {
            guard let client = await session.client(for: r.serverId) else { continue }
            do {
                if r.watched {
                    try await client.scrobble(ratingKey: r.ratingKey)
                } else {
                    try await client.unscrobble(ratingKey: r.ratingKey)
                    if r.viewOffsetMs > 0 { try await client.setProgress(ratingKey: r.ratingKey, timeMs: r.viewOffsetMs) }
                }
                update(r.id) { if $0.watchChangedAt == r.watchChangedAt { $0.watchDirty = false } }
                Log.info("Synced watch state of \(r.displayTitle)")
            } catch {
                Log.info("Watch state sync waits: \(error.localizedDescription)")
            }
        }
        let byServer = Dictionary(grouping: mine.filter { $0.state == .ready && !$0.watchDirty }, by: \.serverId)
        for (serverId, recs) in byServer {
            guard let client = await session.client(for: serverId),
                  let items = try? await client.metadata(recs.map(\.ratingKey)) else { continue }
            for item in items {
                let id = DownloadRecord.makeId(serverId: serverId, ratingKey: item.ratingKey)
                guard let r = record(id), !r.watchDirty else { continue }
                let offset = item.viewOffset ?? 0
                if r.watched != item.isWatched || r.viewOffsetMs != offset {
                    let seen = item.lastViewedAt.map { Date(timeIntervalSince1970: TimeInterval($0)) } ?? Date()
                    let changed = update(id) { $0.markWatched(item.isWatched, at: seen); $0.viewOffsetMs = offset }
                    if let changed, changed.watched != r.watched { events?(.watched(changed)) }
                }
            }
        }
    }

    // MARK: App lifecycle

    func appDidBecomeActive() {
        appActive = true
        for r in records where r.state == .verifying { verify(r.id) }
        startPolling()
        pump()
        Task { await syncWatchState() }
    }

    func appDidEnterBackground() {
        appActive = false
        #if os(iOS)
        // Ask for a little time to move the transfers over to the background session.
        let app = UIApplication.shared
        let box = BackgroundTaskBox()
        box.id = app.beginBackgroundTask(withName: "Move downloads to the background") { app.endBackgroundTask(box.id) }
        Task {
            let moved = await transfer.cancelForeground()
            for key in moved { inFlight.remove(key) }
            taskBytes = taskBytes.filter { !moved.contains($0.key) }
            for r in records where r.state == .waitingForServer || r.state == .converting {
                for p in r.parts where p.total == nil { scheduleProbe(r, part: p.index, after: 60) }
            }
            await schedule()
            await flush()
            app.endBackgroundTask(box.id)
        }
        #else
        flushNow()
        #endif
    }

    // MARK: Scheduling

    func pump() {
        guard loaded else { return }
        Task { await schedule() }
    }

    private func schedule() async {
        if scheduling { scheduleAgain = true; return }
        scheduling = true
        defer {
            scheduling = false
            if scheduleAgain { scheduleAgain = false; pump() }
        }
        let slots = prefs.simultaneousDownloads
        // Downloads held back by Wi-Fi only or charging only don't take a slot from one the person said to download now.
        var transferring = records.filter { $0.state == .downloading && gate($0) == nil }.count
        var atServer = records.filter { $0.state == .waitingForServer || $0.state == .converting }.count
        for r in records.sorted(by: { $0.order < $1.order }) {
            guard let current = record(r.id) else { continue }
            switch current.state {
            case .downloading:
                if let reason = gate(current) {
                    hold(current.id, reason)
                } else {
                    release(current.id)
                    await ensureChunks(current)
                }
            case .verifying:
                verify(current.id)
            case .queued:
                if current.plan.needsServer {
                    if current.parts.allSatisfy({ $0.queueItem != nil }) {
                        update(current.id) { $0.state = .waitingForServer }
                    } else if atServer < slots + 1 {
                        atServer += 1
                        await beginConversion(current)
                    }
                } else if current.plan.kind == .original && transferring < slots {
                    if let reason = gate(current) {
                        hold(current.id, reason)
                    } else {
                        release(current.id)
                        transferring += 1
                        update(current.id) { $0.state = .downloading; $0.error = nil }
                        if let updated = record(current.id) { await ensureChunks(updated) }
                    }
                } else if current.plan.kind == .unavailable {
                    update(current.id) { $0.state = .failed; $0.error = "Converting downloads needs Plex Pass." }
                }
            default:
                break
            }
        }
    }

    private func ensureChunks(_ r: DownloadRecord) async {
        guard let client = await session.client(for: r.serverId) else {
            update(r.id) { $0.error = "Waiting for \(r.serverName) to be reachable." }
            return
        }
        if record(r.id)?.error != nil { update(r.id) { $0.error = nil } }
        // Room on the device for everything still to come, plus a reserve.
        let remaining = records.filter { $0.state == .downloading }.reduce(Int64(0)) { $0 + max(0, $1.bytesTotal - $1.bytesDone) }
        if let free = DiskSpace.available(at: root), free - remaining < DiskSpace.reserve {
            fail(r.id, "Not enough free space: \(Format.bytes(max(0, remaining))) still to download and \(Format.bytes(free)) free. Free some space, then tap Retry.")
            return
        }
        for part in r.parts {
            guard let total = part.total, let chunk = part.chunkSize else {
                if r.plan.needsServer { scheduleProbe(r, part: part.index, after: 0) }
                continue
            }
            if part.isComplete { continue }
            let url: URL
            if let path = part.remotePath {
                url = client.partURL(path)
            } else if let item = part.queueItem, let queue = queueId(r.serverId) {
                url = client.queueMediaURL(queue: queue, item: item)
            } else {
                update(r.id) { $0.state = .queued }
                continue
            }
            let ranges = Chunking.ranges(total: total, chunk: chunk)
            for i in part.missing {
                let tag = TransferTag(kind: .chunk, record: r.id, part: part.index, chunk: i, start: ranges[i].start, end: ranges[i].end,
                                      total: total, file: "\(r.id)/\(part.fileName)", nonce: nonce(r))
                guard !inFlight.contains(tag.key) else { continue }
                transfer.start(request(client, url, range: ranges[i], for: r), tag: tag, background: !appActive,
                               priority: i < 4 ? URLSessionTask.highPriority : URLSessionTask.defaultPriority)
                inFlight.insert(tag.key)
            }
        }
    }

    /// A ranged request. Chunks follow Wi-Fi only (the system holds them on cellular, even in the background);
    /// one-byte probes may use any network.
    private func request(_ client: PlexServerClient, _ url: URL, range: ByteRange, for r: DownloadRecord?) -> URLRequest {
        var req = client.authorized(url, timeout: 90)
        req.setValue(range.header, forHTTPHeaderField: "Range")
        let any = r == nil || !prefs.conditions.wifiOnly || r?.downloadNow == true
        req.allowsCellularAccess = any
        req.allowsExpensiveNetworkAccess = any
        req.allowsConstrainedNetworkAccess = any
        return req
    }

    // MARK: Conversions (Plex's Downloads queue)

    private func queueId(_ serverId: String) -> Int? {
        let v = UserDefaults.standard.integer(forKey: "queue-\(serverId)")
        return v > 0 ? v : nil
    }

    private func ensureQueue(_ serverId: String, _ client: PlexServerClient) async throws -> Int {
        if let q = queueId(serverId) { return q }
        let q = try await client.createDownloadQueue()
        UserDefaults.standard.set(q, forKey: "queue-\(serverId)")
        return q
    }

    private func forgetQueue(_ serverId: String) {
        UserDefaults.standard.removeObject(forKey: "queue-\(serverId)")
        for r in records where r.serverId == serverId && r.plan.needsServer && r.state != .ready {
            update(r.id) { rec in
                for i in rec.parts.indices where !rec.parts[i].isComplete { rec.parts[i].queueItem = nil }
                if rec.state == .waitingForServer || rec.state == .converting { rec.state = .queued }
            }
        }
    }

    private func location(_ client: PlexServerClient) -> String {
        guard let host = client.base.host else { return "wan" }
        if NetworkPolicy.isPrivate(host: host) { return "lan" }
        // plex.direct names carry the address: 10-0-0-2.<hash>.plex.direct
        if host.hasSuffix(".plex.direct"), let first = host.split(separator: ".").first {
            let ip = first.replacingOccurrences(of: "-", with: ".")
            if NetworkPolicy.isPrivate(host: ip) { return "lan" }
        }
        return "wan"
    }

    private func beginConversion(_ r: DownloadRecord) async {
        guard session.canConvert else {
            fail(r.id, "Converting downloads needs Plex Pass on your Plex account. Choose Original to download the file as it is.")
            return
        }
        guard let client = await session.client(for: r.serverId) else {
            update(r.id) { $0.error = "Waiting for \(r.serverName) to be reachable." }
            return
        }
        do {
            let queue = try await ensureQueue(r.serverId, client)
            for part in r.parts where part.queueItem == nil {
                let item = try await client.addToQueue(queue: queue, plan: r.plan, ratingKey: r.ratingKey, mediaIndex: r.mediaIndex,
                                                       partIndex: r.parts.count > 1 ? part.index : nil, location: location(client),
                                                       session: Device.clientIdentifier)
                update(r.id) { $0.parts[part.index].queueItem = item }
            }
            update(r.id) { $0.state = .waitingForServer; $0.error = nil }
            Log.info("Asked \(r.serverName) to convert \(r.displayTitle)")
        } catch PlexError.notFound where (requeues["queue-\(r.serverId)"] ?? 0) < 2 {
            requeues["queue-\(r.serverId)", default: 0] += 1
            forgetQueue(r.serverId)
            pump()
        } catch PlexError.unauthorized, PlexError.forbidden {
            fail(r.id, "\(r.serverName) didn't allow this conversion. Converting needs Plex Pass, and the server's owner must allow downloads for your account.")
        } catch {
            update(r.id) { $0.error = "Couldn't ask \(r.serverName) to convert: \(error.localizedDescription) Trying again shortly." }
            Log.error("Conversion request failed for \(r.displayTitle): \(error.localizedDescription)")
        }
    }

    private func startPolling() {
        guard pollTask == nil else { return }
        pollTask = Task { [weak self] in
            var turn = 0
            while !Task.isCancelled {
                guard let self else { return }
                if self.appActive {
                    await self.poll()
                    turn += 1
                    // A download whose server didn't answer tries again by itself.
                    if turn % 7 == 0, self.records.contains(where: { $0.state == .queued || $0.state == .downloading }) { self.pump() }
                }
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func poll() async {
        let waiting = records.filter { $0.state == .waitingForServer || $0.state == .converting }
        guard !waiting.isEmpty else { return }
        for (serverId, recs) in Dictionary(grouping: waiting, by: \.serverId) {
            guard let client = await session.client(for: serverId), let queue = queueId(serverId) else { continue }
            let items: [PlexQueueItem]
            do {
                items = try await client.queueItems(queue: queue)
            } catch PlexError.notFound {
                forgetQueue(serverId); pump(); continue
            } catch {
                continue
            }
            for r in recs {
                guard let current = record(r.id), current.state == .waitingForServer || current.state == .converting else { continue }
                for part in current.parts {
                    guard let id = part.queueItem, !part.isComplete else { continue }
                    guard let item = items.first(where: { $0.id == id }) else {
                        update(r.id) { $0.parts[part.index].queueItem = nil; $0.state = .queued }
                        continue
                    }
                    switch item.status {
                    case .deciding, .waiting:
                        update(r.id) { $0.state = .waitingForServer }
                    case .processing:
                        update(r.id) { rec in
                            rec.state = .converting
                            rec.serverProgress = item.progress
                            if let hw = item.hardware { rec.hardwareConversion = hw }
                        }
                    case .available:
                        if part.total == nil { scheduleProbe(current, part: part.index, after: 0) }
                    case .error:
                        fail(r.id, "Plex couldn't convert this\(item.error.map { ": \($0)" } ?? "."). Try another quality, or Original.")
                    case .expired:
                        try? await client.restartQueueItem(queue: queue, item: id)
                    case .unknown:
                        break
                    }
                }
            }
        }
        pump()
    }

    /// A one-byte request to the converted file: 503 while Plex is still converting, its size once it's done.
    private func scheduleProbe(_ r: DownloadRecord, part: Int, after: TimeInterval) {
        guard r.parts.indices.contains(part), let item = r.parts[part].queueItem, let queue = queueId(r.serverId) else { return }
        let tag = TransferTag(kind: .probe, record: r.id, part: part, chunk: -1, start: 0, end: 0, total: nil,
                              file: "\(r.id)/\(r.parts[part].fileName)", nonce: nonce(r))
        guard !inFlight.contains(tag.key) else { return }
        inFlight.insert(tag.key)
        Task {
            guard let client = await session.client(for: r.serverId) else { inFlight.remove(tag.key); return }
            if appActive && after > 0 {
                // In the foreground, wait here: an ordinary session has no delayed start.
                try? await Task.sleep(nanoseconds: UInt64(after * 1_000_000_000))
                guard record(r.id)?.nonce == tag.nonce else { inFlight.remove(tag.key); return }
            }
            transfer.start(request(client, client.queueMediaURL(queue: queue, item: item), range: ByteRange(start: 0, end: 0), for: nil), tag: tag,
                           background: !appActive, begin: !appActive && after > 0 ? Date().addingTimeInterval(after) : nil)
        }
    }

    // MARK: Transfer events

    private func nonce(_ r: DownloadRecord) -> String { r.nonce }

    private func handle(_ event: TransferEvent) {
        let tag: TransferTag
        switch event {
        case .progress(let t, _), .chunkDone(let t, _), .wholeFile(let t, _), .probe(let t, _, _), .chunkFailed(let t, _): tag = t
        }
        // Events for a download that has since been removed (or removed and added again) are dropped.
        guard let owner = record(tag.record), owner.nonce == tag.nonce else {
            if case .progress = event { return }
            settle(tag)
            return
        }
        switch event {
        case .progress(let tag, let bytes):
            guard inFlight.contains(tag.key) else { return }
            taskBytes[tag.key] = bytes
            live[tag.record] = taskBytes.filter { $0.key.hasPrefix(tag.record + "|") }.values.reduce(0, +)
        case .chunkDone(let tag, let validator):
            settle(tag)
            failures[tag.key] = nil
            update(tag.record) { r in
                guard r.parts.indices.contains(tag.part) else { return }
                if r.parts[tag.part].validator == nil { r.parts[tag.part].validator = validator }
                r.parts[tag.part].markDone(tag.chunk)
            }
            checkComplete(tag.record)
        case .wholeFile(let tag, _):
            settle(tag)
            update(tag.record) { r in
                guard r.parts.indices.contains(tag.part) else { return }
                for i in Chunking.ranges(total: r.parts[tag.part].total ?? 0, chunk: r.parts[tag.part].chunkSize ?? 1).indices {
                    r.parts[tag.part].markDone(i)
                }
            }
            checkComplete(tag.record)
        case .probe(let tag, let total, _):
            settle(tag)
            guard let r = record(tag.record), r.parts.indices.contains(tag.part) else { return }
            guard let total, total > 0 else { scheduleProbe(r, part: tag.part, after: appActive ? 10 : 90); return }
            update(tag.record) { rec in
                if rec.parts[tag.part].total != total { rec.parts[tag.part].reset(total: total) }
                if rec.parts.allSatisfy({ $0.total != nil }) { rec.state = .downloading; rec.serverProgress = 100 }
            }
            Log.info("\(r.displayTitle) is converted (\(Format.bytes(total))); downloading")
            pump()
        case .chunkFailed(let tag, let failure):
            settle(tag)
            failed(tag, failure)
        }
    }

    private func settle(_ tag: TransferTag) {
        inFlight.remove(tag.key)
        taskBytes[tag.key] = nil
        live[tag.record] = taskBytes.filter { $0.key.hasPrefix(tag.record + "|") }.values.reduce(0, +)
    }

    private func checkComplete(_ id: String) {
        guard let r = record(id), r.parts.allSatisfy(\.isComplete) else { return }
        if r.state != .verifying && r.state != .ready {
            update(id) { $0.state = .verifying }
            Log.info("\(r.displayTitle): all \(Format.bytes(r.bytesTotal)) downloaded; checking it plays")
        }
        verify(id)
    }

    private func failed(_ tag: TransferTag, _ failure: TransferFailure) {
        guard let r = record(tag.record), r.state != .paused, r.state != .failed else { return }
        switch failure {
        case .notReady(let after):
            if r.state == .downloading { update(r.id) { $0.state = .converting } }
            scheduleProbe(r, part: tag.part, after: appActive ? max(after, 5) : max(after, 60))
        case .totalChanged(let total):
            // Each chunk on its way finds out by itself; the first one has already started the part over.
            guard r.parts.indices.contains(tag.part), r.parts[tag.part].total != total else { return }
            Log.info("\(r.displayTitle): the file on the server changed size; starting that part over")
            stopTransfers(r.id, part: tag.part)
            try? FileManager.default.removeItem(at: fileURL(r, part: tag.part))
            update(r.id) { $0.parts[tag.part].reset(total: total) }
            pump()
        case .unauthorized:
            fail(r.id, "Plex refused the download. The server's owner may have turned off downloads for your account, or your sign-in expired.")
        case .gone:
            let key = "\(r.id)|\(tag.part)"
            if r.plan.needsServer, (requeues[key] ?? 0) < 2 {
                requeues[key, default: 0] += 1
                update(r.id) { $0.parts[tag.part].queueItem = nil; $0.parts[tag.part].reset(total: nil); $0.state = .queued }
                pump()
            } else {
                fail(r.id, "The file is no longer on the server.")
            }
        case .disk(let message):
            fail(r.id, "Couldn't save the download: \(message)")
        case .network(let why):
            // Wi-Fi went away (or the charger) and the person asked to wait for it: not a failure, just a pause.
            if let reason = gate(r) { hold(r.id, reason); return }
            // The connection may have changed (left home): pick a fresh one for the retry.
            session.forget(serverId: r.serverId)
            retryChunk(tag, r, why)
        case .mismatch(let why):
            retryChunk(tag, r, why)
        case .http(let code):
            retryChunk(tag, r, "the server answered \(code)")
        }
    }

    private func retryChunk(_ tag: TransferTag, _ r: DownloadRecord, _ why: String) {
        let n = (failures[tag.key] ?? 0) + 1
        failures[tag.key] = n
        Log.info("\(r.displayTitle) chunk \(tag.chunk) failed (\(why)), attempt \(n)")
        guard n <= 8 else {
            fail(r.id, "The download keeps failing (\(why)). Tap Retry to try again.")
            return
        }
        guard tag.kind == .chunk else { scheduleProbe(r, part: tag.part, after: 30); return }
        inFlight.insert(tag.key)
        let delay = min(300, 4 * pow(2, Double(n - 1)))
        Task {
            // Back off in the app too: a request that fails at once must not be retried at once.
            if appActive { try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
            guard let client = await session.client(for: r.serverId) else { inFlight.remove(tag.key); return }
            guard let current = record(r.id), current.nonce == tag.nonce, current.state != .paused, current.state != .failed,
                  current.parts.indices.contains(tag.part) else { inFlight.remove(tag.key); return }
            let part = current.parts[tag.part]
            let url: URL
            if let path = part.remotePath { url = client.partURL(path) }
            else if let item = part.queueItem, let q = queueId(r.serverId) { url = client.queueMediaURL(queue: q, item: item) }
            else { inFlight.remove(tag.key); return }
            transfer.start(request(client, url, range: ByteRange(start: tag.start, end: tag.end), for: current), tag: tag, background: !appActive,
                           begin: appActive ? nil : Date().addingTimeInterval(delay))
        }
    }

    private func fail(_ id: String, _ message: String) {
        stopTransfers(id)
        let failed = update(id) { $0.state = .failed; $0.error = message }
        Log.error("\(record(id)?.displayTitle ?? id): \(message)")
        if let failed { events?(.failed(failed)) }
    }

    // MARK: Verification

    func verify(_ id: String) {
        guard !verifying.contains(id), let r = record(id), r.parts.allSatisfy(\.isComplete) else { return }
        verifying.insert(id)
        Task {
            let result = await Verifier.verify(r, root: root)
            verifying.remove(id)
            guard record(id) != nil else { return }
            if result.ok {
                update(id) { rec in
                    rec.state = .ready; rec.verify = result; rec.completedAt = rec.completedAt ?? Date(); rec.error = nil; rec.serverProgress = nil
                    rec.engine = result.engine  // the check may have found that only mpv plays it
                }
                Log.info("\(r.displayTitle) is ready: \(result.detail)")
                if let done = record(id) { events?(.ready(done)) }
                await cleanupServer(r)
            } else if !appActive {
                update(id) { $0.state = .verifying }
            } else {
                verifyFailed(r, result)
            }
            pump()
        }
    }

    /// Re-checks everything marked Ready (size and signature only, fast) before a trip.
    func preflight() async -> [(DownloadRecord, String)] {
        var problems: [(DownloadRecord, String)] = []
        for r in ready {
            for part in r.parts {
                let url = fileURL(r, part: part.index)
                let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value
                if size == nil { problems.append((r, "The file is missing.")); break }
                if let total = part.total, size != total { problems.append((r, "The file is the wrong size.")); break }
            }
        }
        for (r, why) in problems {
            update(r.id) { $0.state = .failed; $0.error = why + " Tap Retry to download it again." }
        }
        return problems
    }

    private func verifyFailed(_ r: DownloadRecord, _ result: VerifyResult) {
        let attempts = (verifyAttempts[r.id] ?? 0) + 1
        verifyAttempts[r.id] = attempts
        Log.error("\(r.displayTitle) failed its check: \(result.detail)")
        if attempts <= 1 {
            // A bad byte range is the common cause: fetch the whole thing again once.
            for p in r.parts { try? FileManager.default.removeItem(at: fileURL(r, part: p.index)) }
            update(r.id) { rec in
                for i in rec.parts.indices { rec.parts[i].reset(total: rec.parts[i].total) }
                rec.state = rec.plan.needsServer ? .downloading : .queued
                rec.verify = result
                rec.error = "Downloading again: \(result.detail)"
            }
            return
        }
        let failed = update(r.id) { rec in
            rec.state = .failed
            rec.verify = result
            rec.error = "Downloaded, but it won't play: \(result.detail)" + (rec.plan.kind == .original ? " Try a converted quality." : "")
        }
        if let failed { events?(.failed(failed)) }
    }

    private func cleanupServer(_ r: DownloadRecord) async {
        guard r.plan.needsServer, let queue = queueId(r.serverId), let client = await session.client(for: r.serverId) else { return }
        for p in r.parts { if let item = p.queueItem { try? await client.removeQueueItem(queue: queue, item: item) } }
    }

    // MARK: Artwork and subtitles

    /// Artwork and subtitle files for a download. Each piece is saved to the record as soon as it arrives, a subtitle
    /// file is tried three times, and `repairExtras` fetches whatever is still missing later (the app closed mid-way,
    /// the connection dropped), so a ready download doesn't quietly lack its subtitles.
    private func fetchExtras(_ r: DownloadRecord, item: PlexMetadata) async {
        guard let client = await session.client(for: r.serverId) else { return }
        let dir = store.directory(r.id)
        func exists(_ file: String) -> Bool { FileManager.default.fileExists(atPath: dir.appendingPathComponent(file).path) }
        let poster = item.type == "episode" ? (item.grandparentThumb ?? item.parentThumb ?? item.thumb) : item.thumb
        if let poster, !exists("poster.jpg") {
            await ImageCache.shared.save(client.authorized(client.imageURL(poster, width: 400, height: 600)), to: dir.appendingPathComponent("poster.jpg"))
        }
        if exists("poster.jpg") { update(r.id) { $0.posterFile = "poster.jpg" } }
        if let art = item.type == "episode" ? (item.thumb ?? item.grandparentArt) : item.art, !exists("backdrop.jpg") {
            await ImageCache.shared.save(client.authorized(client.imageURL(art, width: 1280, height: 720)), to: dir.appendingPathComponent("backdrop.jpg"))
        }
        if exists("backdrop.jpg") { update(r.id) { $0.backdropFile = "backdrop.jpg" } }
        for s in r.source.subtitles where s.external && s.isText {
            // Removed meanwhile (a keep-downloaded rule removing a watched episode, say): nothing left to save into.
            guard record(r.id) != nil else { return }
            guard let key = s.key else { continue }
            let ext = s.codec == "webvtt" ? "vtt" : s.codec
            let file = "sub-\(s.id).\(ext)"
            if !exists(file) {
                for attempt in 0..<3 {
                    if attempt > 0 { try? await Task.sleep(nanoseconds: UInt64(attempt) * 2_000_000_000) }
                    do {
                        let (data, _) = try await client.http.send("GET", client.absolute(key), token: client.token, timeout: 30)
                        if !data.isEmpty { try? data.write(to: dir.appendingPathComponent(file), options: .atomic); break }
                    } catch PlexError.notFound {
                        break
                    } catch {
                        continue
                    }
                }
            }
            guard record(r.id) != nil else { return }
            guard exists(file) else {
                Log.error("\(r.displayTitle): couldn't save the subtitle file \"\(s.title ?? s.language ?? "subtitles")\"; trying again later")
                continue
            }
            let sub = LocalSubtitle(streamId: s.id, fileName: file, codec: s.codec, language: s.language, title: s.title, forced: s.forced)
            update(r.id) { rec in if !rec.subtitles.contains(where: { $0.streamId == s.id }) { rec.subtitles.append(sub) } }
        }
        await savePreviews(r, item: item, client: client)
    }

    static let previewsFile = "previews.bif"
    private var savingPreviews = Set<String>()

    /// The pictures shown while dragging the timeline, when the server has made them: a few MB, so only when this
    /// download may move bytes now. Nice to have, so a miss is no fault; playing the title tries again.
    private func savePreviews(_ r: DownloadRecord, item: PlexMetadata, client: PlexServerClient) async {
        let file = store.directory(r.id).appendingPathComponent(Self.previewsFile)
        guard record(r.id) != nil, gate(r) == nil, !savingPreviews.contains(r.id), !FileManager.default.fileExists(atPath: file.path),
              item.media.indices.contains(r.mediaIndex), item.media[r.mediaIndex].parts.count == 1,
              let part = item.media[r.mediaIndex].parts.first, part.hasPreviews else { return }
        savingPreviews.insert(r.id)
        defer { savingPreviews.remove(r.id) }
        guard let (data, _) = try? await client.http.send("GET", client.previewsURL(partId: part.id), token: client.token, timeout: 120),
              Bif(data) != nil, record(r.id) != nil else { return }
        try? data.write(to: file, options: .atomic)
        Log.info("\(r.displayTitle): saved preview pictures (\(Format.bytes(Int64(data.count))))")
    }

    /// Fetches the preview pictures of a download made before they were saved, as it starts to play.
    func savePreviews(_ r: DownloadRecord) async {
        guard gate(r) == nil, !FileManager.default.fileExists(atPath: directory(r).appendingPathComponent(Self.previewsFile).path),
              let client = await session.client(for: r.serverId), let item = try? await client.metadata(r.ratingKey) else { return }
        await savePreviews(r, item: item, client: client)
    }

    /// A subtitle file found by subtitle search while watching a download: saved with it, so it works offline too.
    @discardableResult
    func addSubtitle(_ id: String, sub: LocalSubtitle, data: Data) -> URL? {
        guard records.contains(where: { $0.id == id }) else { return nil }
        let url = store.directory(id).appendingPathComponent(sub.fileName)
        do { try data.write(to: url, options: .atomic) } catch { return nil }
        update(id) { rec in
            rec.subtitles.removeAll { $0.streamId == sub.streamId }
            rec.subtitles.append(sub)
        }
        return url
    }

    private var extrasTried = Set<String>()

    /// A download still without its poster, or without a subtitle file the server has.
    private func missingExtras(_ r: DownloadRecord) -> Bool {
        let dir = store.directory(r.id)
        func has(_ file: String?) -> Bool { file.map { FileManager.default.fileExists(atPath: dir.appendingPathComponent($0).path) } ?? false }
        if !has(r.posterFile) { return true }
        let wanted = Set(r.source.subtitles.filter { $0.external && $0.isText && $0.key != nil }.map(\.id))
        let saved = Set(r.subtitles.filter { has($0.fileName) }.map(\.streamId))
        return !wanted.isSubset(of: saved)
    }

    /// Fetches artwork and subtitle files that an earlier attempt missed. Once per download per launch, at most 30.
    func repairExtras() async {
        let todo = records.filter { !extrasTried.contains($0.id) && missingExtras($0) }.prefix(30)
        for r in todo {
            extrasTried.insert(r.id)
            guard let client = await session.client(for: r.serverId), let item = try? await client.metadata(r.ratingKey) else { continue }
            Log.info("\(r.displayTitle): fetching artwork or subtitles that were missing")
            await fetchExtras(r, item: item)
        }
    }

    // MARK: Saving

    @discardableResult
    private func update(_ id: String, _ change: (inout DownloadRecord) -> Void) -> DownloadRecord? {
        guard let i = records.firstIndex(where: { $0.id == id }) else { return nil }
        var r = records[i]
        change(&r)
        guard r != records[i] else { return r }
        records[i] = r
        dirty.insert(id)
        if flushTask == nil {
            flushTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 300_000_000)
                await self?.flush()
            }
        }
        return r
    }

    private func flush() async {
        flushTask = nil
        let ids = dirty
        dirty = []
        for id in ids {
            guard let r = record(id) else { continue }
            do { try await store.save(r) } catch { Log.error("Couldn't save \(r.displayTitle): \(error.localizedDescription)") }
        }
        WidgetPublisher.schedule(self)
    }

    func flushNow() {
        flushTask?.cancel()
        flushTask = nil
        Task { await flush() }
    }
}

#if os(iOS)
/// Holds a background-time token so the expiration handler and the task can both end it.
final class BackgroundTaskBox: @unchecked Sendable {
    var id = UIBackgroundTaskIdentifier.invalid
}
#endif

/// What the download manager tells the rest of the app.
enum DownloadEvent {
    case ready(DownloadRecord)
    case failed(DownloadRecord)
    /// The watched state changed (here, on another device, or on the server).
    case watched(DownloadRecord)
}

/// Which titles are on this device or on their way, for posters and lists.
struct DeviceMarks: Equatable {
    enum Mark: Equatable { case ready, working, paused, failed }
    private(set) var items: [String: Mark] = [:]
    /// Downloads under way or waiting their turn.
    private(set) var workingCount = 0
    private(set) var failedCount = 0
    private var shows: [String: Int] = [:]

    init() {}

    init(_ records: [DownloadRecord]) {
        for r in records {
            switch r.state {
            case .ready: items[r.id] = .ready
            case .failed: items[r.id] = .failed; failedCount += 1
            case .paused: items[r.id] = .paused
            default: items[r.id] = .working; workingCount += 1
            }
            if r.state == .ready, r.type == "episode", let show = r.showRatingKey { shows[r.serverId + "/" + show, default: 0] += 1 }
        }
    }

    /// Episodes of a show ready on this device.
    func ready(server: String, show: String) -> Int { shows[server + "/" + show] ?? 0 }

    /// Rating keys of the movies and shows with something ready here, for the Downloaded filter.
    func available(server: String) -> Set<String> {
        let titles = DownloadRecord.makeId(serverId: server, ratingKey: ""), whole = server + "/"
        return Set(items.filter { $0.value == .ready && $0.key.hasPrefix(titles) }.keys.map { String($0.dropFirst(titles.count)) }
            + shows.keys.filter { $0.hasPrefix(whole) }.map { String($0.dropFirst(whole.count)) })
    }
}
