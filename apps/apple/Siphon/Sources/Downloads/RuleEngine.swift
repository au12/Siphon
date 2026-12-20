import Foundation
import Observation
import SiphonCore

/// Keep-downloaded rules: keeps the next unwatched episodes of chosen shows on the device and removes watched ones.
/// The decisions come from SiphonCore's RulePlanner and StoragePlanner (spec/reference.py), shared with Android.
@MainActor
@Observable
final class RuleEngine {
    private(set) var rules: [KeepRule] = []
    /// Rules being checked right now, for a spinner.
    private(set) var checking: Set<String> = []

    private let store: RuleStore
    private let session: Session
    private let downloads: DownloadManager
    private let prefs: Preferences
    /// The download playing now, which is never removed.
    var playingId: () -> String? = { nil }

    private var busy = false
    private var again = false
    private var lastRun: Date?

    init(session: Session, downloads: DownloadManager, prefs: Preferences) {
        self.session = session
        self.downloads = downloads
        self.prefs = prefs
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Siphon")
        store = RuleStore(file: dir.appendingPathComponent("rules.json"))
    }

    func start() async {
        rules = await store.load()
        if !rules.isEmpty { Log.info("Keep downloaded: \(rules.count) show\(rules.count == 1 ? "" : "s")") }
    }

    func rule(serverId: String, showKey: String) -> KeepRule? {
        rules.first { $0.serverId == serverId && $0.ratingKey == showKey }
    }

    func rule(_ id: String?) -> KeepRule? { id.flatMap { id in rules.first { $0.id == id } } }

    /// Downloads a rule made, for its summary line.
    func downloads(of rule: KeepRule) -> [DownloadRecord] { downloads.records.filter { $0.ruleId == rule.id } }

    /// Adds or changes a rule and checks it straight away.
    func save(_ rule: KeepRule) async {
        if let i = rules.firstIndex(where: { $0.id == rule.id }) { rules[i] = rule } else { rules.append(rule) }
        await persist()
        Log.info("Keep downloaded: \(rule.title), next \(rule.limit == 0 ? "all" : String(rule.limit)) unwatched at \(rule.presetId)")
        await refresh(force: true, reason: "rule saved")
    }

    /// Stops keeping a show. Its downloads stay (as ordinary downloads) unless `removeDownloads`.
    func stop(_ rule: KeepRule, removeDownloads: Bool) async {
        rules.removeAll { $0.id == rule.id }
        await persist()
        for r in downloads.records where r.ruleId == rule.id {
            if removeDownloads && r.id != playingId() { await downloads.remove(r.id) } else { downloads.adopt(r.id) }
        }
        Log.info("Keep downloaded: stopped for \(rule.title)\(removeDownloads ? ", downloads removed" : "")")
    }

    /// Checks every rule against the server. Throttled to once every two minutes unless forced; one run at a time.
    func refresh(force: Bool = false, reason: String) async {
        guard !rules.isEmpty else { return }
        if busy { again = again || force; return }
        if !force, let lastRun, Date().timeIntervalSince(lastRun) < 120 { return }
        busy = true
        lastRun = Date()
        for rule in rules where rule.enabled {
            await check(rule.id, reason: reason)
        }
        busy = false
        if again {
            again = false
            await refresh(force: true, reason: "changed while checking")
        }
    }

    /// Without a connection, watched downloads can still be removed as their rules say; nothing is added.
    func tidyOffline() async {
        let now = Int64(Date().timeIntervalSince1970)
        for rule in rules where rule.enabled {
            let mine = downloads.records.filter { $0.ruleId == rule.id }
            let plan = RulePlanner.plan(rule.spec, episodes: [], records: mine.map { $0.ruleRecord(playing: $0.id == playingId()) }, now: now)
            for id in plan.remove {
                guard let r = downloads.record(id), r.watched else { continue }
                Log.info("Keep downloaded: removing watched \(r.displayTitle)")
                await downloads.remove(id)
            }
        }
    }

    private func check(_ id: String, reason: String) async {
        guard let rule = rule(id) else { return }
        checking.insert(id)
        defer { checking.remove(id) }
        guard let client = await session.client(for: rule.serverId) else {
            await tidyOffline()
            setNote(id, "Waiting for \(rule.serverName) to be reachable")
            return
        }
        let leaves: [PlexMetadata]
        do {
            leaves = try await client.allLeaves(rule.ratingKey)
        } catch PlexError.notFound {
            setNote(id, "This show is no longer on \(rule.serverName).")
            return
        } catch {
            setNote(id, "Couldn't check \(rule.serverName): \(error.localizedDescription)")
            return
        }
        let episodes = leaves.filter { $0.type == "episode" }.map {
            RuleEpisode(ratingKey: $0.ratingKey, season: $0.parentIndex ?? 1, episode: $0.index ?? 0, watched: $0.isWatched)
        }
        let playing = playingId()
        let mine = downloads.records.filter { $0.serverId == rule.serverId && $0.showRatingKey == rule.ratingKey }
        let plan = RulePlanner.plan(rule.spec, episodes: episodes, records: mine.map { $0.ruleRecord(playing: $0.id == playing) },
                                    now: Int64(Date().timeIntervalSince1970))
        for rid in plan.remove {
            if let r = downloads.record(rid) { Log.info("Keep downloaded: removing \(r.displayTitle) (\(r.watched ? "watched" : "no longer wanted"))") }
            await downloads.remove(rid)
        }
        var note: String?
        if !plan.add.isEmpty {
            note = await add(plan.add, rule: rule, client: client)
        }
        guard let i = rules.firstIndex(where: { $0.id == id }) else { return }
        rules[i].lastChecked = Date()
        rules[i].note = note
        await persist()
        Log.info("Keep downloaded: checked \(rule.title) (\(reason)): \(plan.add.count) to add, \(plan.remove.count) removed\(note.map { "; \($0)" } ?? "")")
    }

    /// Plans each new episode at the rule's quality, makes room if allowed, and adds what fits, in order.
    private func add(_ keys: [String], rule: KeepRule, client: PlexServerClient) async -> String? {
        guard let server = session.servers.first(where: { $0.id == rule.serverId }) else { return "\(rule.serverName) isn't on your account any more." }
        let items: [PlexMetadata]
        do { items = try await client.metadata(keys) } catch { return "Couldn't read the new episodes: \(error.localizedDescription)" }
        let byKey = Dictionary(items.map { ($0.ratingKey, $0) }, uniquingKeysWith: { a, _ in a })
        let caps = DeviceProfile.current()
        let serverCaps = rule.serverId == session.server?.id ? session.serverCaps
            : ServerCaps(canConvert: session.account?.hasPlexPass ?? false, hevcEncoding: nil)
        var planned: [(PlexMetadata, Int, SourceMedia, DownloadPlan)] = []
        for key in keys {
            guard let m = byKey[key], m.isPlayable, let source = m.sourceMedia(mediaIndex: m.bestMediaIndex),
                  let plan = Planner.plan(source, presetId: rule.presetId, caps: caps, server: serverCaps, policy: prefs.policy) else { continue }
            if plan.kind == .unavailable { return "Converting needs Plex Pass. Choose Original for this show." }
            planned.append((m, m.bestMediaIndex, source, plan))
        }
        let storage = downloads.storagePlan(planned.map { StorageAdd(id: $0.0.ratingKey, bytes: $0.3.bytes) }, playing: playingId())
        for rid in storage.evict {
            if let r = downloads.record(rid) { Log.info("Keep downloaded: making room by removing watched \(r.displayTitle)") }
            await downloads.remove(rid)
        }
        let accepted = Set(storage.accept)
        for (m, index, source, plan) in planned where accepted.contains(m.ratingKey) {
            await downloads.add(item: m, presetId: rule.presetId, plan: plan, source: source, mediaIndex: index, server: server, ruleId: rule.id)
        }
        guard let blocked = storage.blocked else { return nil }
        return blocked.reason == "limit"
            ? "Paused: your storage limit needs \(Format.bytes(blocked.shortBytes)) more room."
            : "Paused: this device needs \(Format.bytes(blocked.shortBytes)) more free space."
    }

    private func setNote(_ id: String, _ note: String?) {
        guard let i = rules.firstIndex(where: { $0.id == id }) else { return }
        rules[i].note = note
        rules[i].lastChecked = Date()
        Task { await persist() }
    }

    private func persist() async {
        do { try await store.save(rules) } catch { Log.error("Couldn't save keep-downloaded rules: \(error.localizedDescription)") }
    }
}
