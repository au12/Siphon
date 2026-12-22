import Foundation
import Observation
import SiphonCore

/// The library as screens see it: every movie and show of the chosen server from the copy on this device, brought up
/// to date from the server behind the scenes, with whatever is downloaded always in it.
@MainActor
@Observable
final class LibraryModel {
    /// Everything in each library, by library key, for the current server and profile.
    private(set) var lists: [String: [PlexMetadata]] = [:]
    /// Libraries being read from the server now.
    private(set) var syncing: Set<String> = []
    /// Why a library couldn't be read, when there's no saved copy to show instead.
    private(set) var problems: [String: String] = [:]
    /// Goes up when anything in it changes, so screens that build on it can work it out again.
    private(set) var version = 0
    /// Home's rows, kept here so coming back to Home never starts from nothing.
    private(set) var hubs: [PlexHub] = []
    private(set) var playlists: [PlexMetadata] = []
    private(set) var homeLoaded = false
    private(set) var homeProblem: String?

    let index = LibraryIndex(root: AppFolders.make("library"))
    private let session: Session
    private let downloads: DownloadManager
    private let prefs: Preferences
    private let conditions: ConditionsMonitor
    private var scope = ""
    private var syncedAt: [String: Date] = [:]
    private var artwork: Task<Void, Never>?
    private var savingShows = false

    init(session: Session, downloads: DownloadManager, prefs: Preferences, conditions: ConditionsMonitor) {
        self.session = session; self.downloads = downloads; self.prefs = prefs; self.conditions = conditions
    }

    private var videoSections: [PlexDirectory] { session.sections.filter { $0.type == "movie" || $0.type == "show" } }

    /// Forgets the lists of another server or profile (they stay saved) and reads this one's from the device.
    private func enter() {
        guard scope != session.scope else { return }
        scope = session.scope
        lists = [:]; syncedAt = [:]; problems = [:]; syncing = []
        hubs = []; playlists = []; homeLoaded = false; homeProblem = nil
        artwork?.cancel()
        version += 1
    }

    // MARK: Whole libraries

    /// Every library's saved copy, then the server's where the copy is older than `maxAge` seconds.
    func open(maxAge: TimeInterval = 120) async {
        enter()
        let sections = videoSections
        for s in sections { await loadSaved(s) }
        for s in sections { await sync(s, maxAge: maxAge) }
    }

    private func loadSaved(_ section: PlexDirectory) async {
        let mine = scope
        guard lists[section.key] == nil, let saved = await index.library(scope: mine, section: section.key), scope == mine else { return }
        lists[section.key] = saved.items
        syncedAt[section.key] = saved.syncedAt
        version += 1
    }

    /// One library, as a screen opens on it.
    func open(_ section: PlexDirectory, maxAge: TimeInterval = 60) async {
        enter()
        await loadSaved(section)
        await sync(section, maxAge: maxAge)
    }

    func sync(_ section: PlexDirectory, maxAge: TimeInterval) async {
        enter()
        guard let client = session.client, !syncing.contains(section.key) else { return }
        if let at = syncedAt[section.key], Date().timeIntervalSince(at) < maxAge { return }
        let mine = scope, key = section.key
        syncing.insert(key)
        do {
            let fresh = try await index.sync(client, scope: mine, section: key) { soFar in
                // The first time a large library is read, show it as it arrives.
                Task { @MainActor [weak self] in
                    guard let self, self.scope == mine, self.syncedAt[key] == nil, soFar.count > (self.lists[key]?.count ?? 0) else { return }
                    self.lists[key] = soFar
                    self.version += 1
                }
            }
            guard scope == mine else { return }
            syncedAt[key] = fresh.syncedAt
            problems[key] = nil
            if lists[key] != fresh.items { lists[key] = fresh.items; version += 1 }
        } catch {
            guard scope == mine else { return }
            session.readFailed(error)
            if lists[key] == nil { problems[key] = error.localizedDescription }
        }
        syncing.remove(key)
    }

    /// Titles matching some text across every library, straight from the device.
    func search(_ text: String) -> [(section: PlexDirectory, items: [PlexMetadata])] {
        let query = LibraryQuery(text: text)
        return videoSections.compactMap { s in
            let base = DeviceLibrary.merge(lists[s.key] ?? [], type: s.type ?? "movie", records: records(for: s))
            let found = query.apply(base)
            return found.isEmpty ? nil : (s, Array(found.prefix(60)))
        }
    }

    /// Downloads belonging in a library. One from a library this device can't place goes in the first of its kind.
    func records(for section: PlexDirectory) -> [DownloadRecord] {
        guard let id = session.server?.id else { return [] }
        let kind = section.type == "show" ? "episode" : "movie"
        let mine = downloads.records.filter { $0.serverId == id && $0.type == kind && $0.state == .ready }
        guard !mine.isEmpty else { return [] }
        let same = videoSections.filter { $0.type == section.type }
        guard same.count > 1, same.first?.key != section.key else {
            // The first of its kind takes what no other library lists.
            let elsewhere = Set(same.dropFirst().flatMap { lists[$0.key] ?? [] }.map(\.ratingKey))
            return mine.filter { !elsewhere.contains($0.showRatingKey ?? $0.ratingKey) || kind == "movie" && !elsewhere.contains($0.ratingKey) }
        }
        let known = Set((lists[section.key] ?? []).map(\.ratingKey))
        return mine.filter { known.contains(kind == "episode" ? ($0.showRatingKey ?? "") : $0.ratingKey) }
    }

    // MARK: Home

    func loadHome() async {
        enter()
        let mine = scope
        guard let library = session.library else { return }
        let failed = await CacheFirst.load({ try await library.hubs() }) { fresh in
            guard scope == mine else { return }
            if hubs != fresh { hubs = fresh }
            homeLoaded = true
        }
        guard scope == mine else { return }
        if let failed { session.readFailed(failed) }
        homeProblem = failed != nil && !homeLoaded && session.isOnline ? failed?.localizedDescription : nil
        await CacheFirst.load({ try await library.playlists() }) { fresh in
            guard scope == mine else { return }
            let shown = fresh.filter { Features.music || $0.playlistType != "audio" }
            if playlists != shown { playlists = shown }
        }
    }

    /// What's being watched, from the server's own list and from downloads watched here, newest first. Without a
    /// connection, what can play comes first.
    func continueWatching() -> [PlexMetadata] {
        guard let id = session.server?.id else { return [] }
        let mine = Dictionary(downloads.records.filter { $0.serverId == id && !$0.isTrack }.map { ($0.ratingKey, $0) }, uniquingKeysWith: { a, _ in a })
        var seen = Set<String>()
        var out: [PlexMetadata] = []
        for m in hubs.filter(Self.isContinue).flatMap(\.metadata) where m.isPlayable && seen.insert(m.ratingKey).inserted {
            let now = DeviceLibrary.withWatchState(m, mine[m.ratingKey])
            // Finished here, and the server hasn't heard yet.
            if let r = mine[m.ratingKey], r.watchDirty, r.watched { continue }
            out.append(now)
        }
        let started = mine.values.filter { $0.state == .ready && $0.viewOffsetMs > 20_000 && !$0.watched && !seen.contains($0.ratingKey) }
            .sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }
            .map { r in item(r.ratingKey) ?? DeviceLibrary.item(for: r) }
        out.insert(contentsOf: started, at: 0)
        if !session.isOnline {
            let here = out.filter { mine[$0.ratingKey]?.state == .ready }
            out = here + out.filter { mine[$0.ratingKey]?.state != .ready }
        }
        return Array(out.prefix(30))
    }

    private func item(_ ratingKey: String) -> PlexMetadata? {
        guard let r = session.server.flatMap({ downloads.record(serverId: $0.id, ratingKey: ratingKey) }), r.type == "movie" else { return nil }
        return lists.values.lazy.flatMap { $0 }.first { $0.ratingKey == ratingKey }.map { DeviceLibrary.withWatchState($0, r) }
    }

    /// Movies and shows with something ready on this device, as the library shows them, newest download first.
    func onDevice() -> [PlexMetadata] {
        guard let id = session.server?.id else { return [] }
        let mine = downloads.records.filter { $0.serverId == id && $0.state == .ready && !$0.isTrack }
        guard !mine.isEmpty else { return [] }
        var newest: [String: Date] = [:]
        for r in mine {
            let key = r.type == "episode" ? (r.showRatingKey ?? r.ratingKey) : r.ratingKey
            newest[key] = max(newest[key] ?? .distantPast, r.completedAt ?? r.addedAt)
        }
        let known = lists.values.flatMap { $0 }.filter { newest[$0.ratingKey] != nil }
        let all = DeviceLibrary.merge(DeviceLibrary.merge(known, type: "movie", records: mine), type: "show", records: mine)
        return all.sorted { (newest[$0.ratingKey] ?? .distantPast) > (newest[$1.ratingKey] ?? .distantPast) }
    }

    // MARK: Shows

    /// A show with every season and episode, from this device: the saved copy plus anything downloaded.
    func show(_ key: String) async -> ShowPack? {
        enter()
        let saved = await index.show(scope: scope, key: key)
        let id = session.server?.id
        return DeviceLibrary.pack(saved, showKey: key, records: downloads.records.filter { $0.serverId == id && $0.state == .ready })
    }

    func syncShow(_ key: String) async throws {
        enter()
        guard let client = session.client else { return }
        do { try await index.syncShow(client, scope: scope, key: key) } catch { session.readFailed(error); throw error }
    }

    /// Shows with something downloaded are kept whole on the device, artwork included, so they look the same offline.
    func keepShows() async {
        enter()
        guard let client = session.client, let server = session.server else { return }
        let mine = scope
        for key in Set(downloads.records.filter { $0.serverId == server.id }.compactMap { $0.type == "episode" ? $0.showRatingKey : nil }) {
            guard scope == mine, session.client != nil else { return }
            if let saved = await index.show(scope: mine, key: key), Date().timeIntervalSince(saved.savedAt) < 600 { continue }
            guard let pack = try? await index.syncShow(client, scope: mine, key: key) else { continue }
            for request in [session.poster(pack.show.thumb), session.backdrop(pack.show.art)].compactMap({ $0 }) { await ImageCache.shared.prefetch(request) }
            for ep in pack.episodes { if let r = session.still(ep.thumb) { await ImageCache.shared.prefetch(r) } }
        }
        version += 1
    }

    /// Every other show too, on Wi-Fi: the whole library opens with no connection, not only what was looked at.
    func saveShows() async {
        enter()
        guard !savingShows, let client = session.client else { return }
        savingShows = true
        defer { savingShows = false }
        let mine = scope
        for section in videoSections where section.type == "show" {
            let n = await index.saveShows(client, scope: mine, section: section.key, shows: lists[section.key] ?? []) { [weak self] in await self?.maySave(mine) ?? false }
            if n > 0 { Log.info("Library: saved the episodes of \(n) shows") }
        }
    }

    private func maySave(_ mine: String) -> Bool {
        scope == mine && session.isOnline && !conditions.current.metered && !conditions.current.constrained
    }

    /// Posters for the whole library, a couple at a time and only on Wi-Fi, so browsing never waits for one and offline
    /// has them all.
    func saveArtwork() {
        guard prefs.saveArtwork, artwork == nil || artwork?.isCancelled == true, session.isOnline, !conditions.current.metered, !conditions.current.constrained else { return }
        let requests = videoSections.flatMap { lists[$0.key] ?? [] }.prefix(4000).compactMap { session.poster($0.thumb) }
        artwork = Task(priority: .background) { [weak self] in
            for start in stride(from: 0, to: requests.count, by: 2) {
                guard !Task.isCancelled, let self, self.session.isOnline, !self.conditions.current.metered else { break }
                await withTaskGroup(of: Void.self) { group in
                    for r in requests[start..<min(start + 2, requests.count)] { group.addTask { await ImageCache.shared.prefetch(r) } }
                }
            }
            self?.artwork = nil
        }
    }

    // MARK: Changes made here

    /// Shows a change (watched, rated) everywhere at once; the server's copy confirms it at the next sync.
    func change(_ ratingKey: String, _ edit: @escaping @Sendable (inout PlexMetadata) -> Void) async {
        for (key, var items) in lists {
            guard let i = items.firstIndex(where: { $0.ratingKey == ratingKey }) else { continue }
            edit(&items[i])
            lists[key] = items
        }
        for h in hubs.indices { for i in hubs[h].metadata.indices where hubs[h].metadata[i].ratingKey == ratingKey { edit(&hubs[h].metadata[i]) } }
        await index.update(scope: scope, ratingKey: ratingKey, edit)
        version += 1
    }

    func signedOut() async {
        artwork?.cancel()
        await index.removeAll()
        scope = ""
        lists = [:]; syncedAt = [:]; hubs = []; playlists = []; homeLoaded = false
    }
}
