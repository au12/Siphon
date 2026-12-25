import Foundation
import Observation
import SiphonCore

/// The playback queue: movies and episodes to play one after another, from downloads when they're there and from the
/// server otherwise. Kept in Application Support/play-queue.json so it survives a restart.
@MainActor
@Observable
final class PlayQueue {
    static let shared = PlayQueue()

    private(set) var items: [QueueItem] = []
    private let url: URL

    init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        url = dir.appendingPathComponent("play-queue.json")
        if let data = try? Data(contentsOf: url), let saved = try? JSONDecoder().decode([QueueItem].self, from: data) { items = saved }
    }

    var isEmpty: Bool { items.isEmpty }

    func add(_ adding: [QueueItem], next: Bool = false) {
        guard !adding.isEmpty else { return }
        items = PlaybackQueue.add(adding, to: items, next: next)
        save()
        Log.info("Queue: \(next ? "playing next" : "added") \(adding.count), \(items.count) waiting")
    }

    func shuffle() {
        items = PlaybackQueue.shuffled(items, seed: UInt64.random(in: 0...UInt64.max))
        save()
    }

    func move(from: IndexSet, to: Int) { items = PlaybackQueue.move(items, from: from, to: to); save() }
    func remove(at offsets: IndexSet) { items = items.enumerated().filter { !offsets.contains($0.offset) }.map(\.element); save() }
    func remove(_ item: QueueItem) { items.removeAll { $0.id == item.id }; save() }
    func clear() { items = []; save() }

    /// The first item that can play now. Without a connection that's the first downloaded one; the others keep their
    /// places for when the server is back.
    func next(for app: AppModel) -> QueueItem? { items.first { app.canPlay($0) } }

    /// Takes that item out of the queue.
    func take(for app: AppModel) -> QueueItem? {
        guard let item = next(for: app) else { return nil }
        remove(item)
        return item
    }

    func contains(serverId: String, ratingKey: String) -> Bool { items.contains { $0.serverId == serverId && $0.ratingKey == ratingKey } }

    private func save() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: url, options: .atomic)
    }

    // MARK: Adding from the library

    enum Scope { case items, season, show }

    /// Adds a movie or episode, a season's episodes or a whole show's (in order, or shuffled). Seasons and shows come
    /// from the copy on this device when there is one, so it works offline too; there, only episodes that are here.
    func add(_ m: PlexMetadata, scope: Scope, shuffle: Bool = false, next: Bool = false, app: AppModel) async -> Int {
        guard let server = app.session.server else { return 0 }
        var episodes: [PlexMetadata] = [m]
        if scope != .items {
            guard let key = m.type == "show" ? m.ratingKey : (m.type == "season" ? m.parentRatingKey : m.grandparentRatingKey) else { return 0 }
            var pack = await app.library.show(key)
            if pack?.episodes.isEmpty ?? true || pack?.savedAt == .distantPast, app.session.isOnline {
                try? await app.library.syncShow(key)
                pack = await app.library.show(key)
            }
            guard let pack else { return 0 }
            episodes = scope == .season ? pack.episodes.filter { $0.parentRatingKey == m.ratingKey || $0.parentIndex == m.index } : pack.episodes
            if !app.session.isOnline { episodes = episodes.filter { app.isReady($0) } }
            episodes = PlaybackQueue.episodesInOrder(episodes, includeSpecials: scope == .season)
        }
        var queued = episodes.filter(\.isPlayable).map { QueueItem($0, serverId: server.id) }
        if shuffle { queued = PlaybackQueue.shuffled(queued, seed: UInt64.random(in: 0...UInt64.max)) }
        add(queued, next: next)
        return queued.count
    }

    /// A download added to the queue (works offline).
    func add(_ r: DownloadRecord, next: Bool = false) {
        add([QueueItem(serverId: r.serverId, ratingKey: r.ratingKey, type: r.type, title: r.title, showTitle: r.showTitle,
                       episodeLabel: r.episodeLabel, thumb: nil, durationMs: r.source.durationMs)], next: next)
    }
}

extension AppModel {
    /// Downloaded here, or its server answers.
    func canPlay(_ item: QueueItem) -> Bool {
        if downloads.marks.items[DownloadRecord.makeId(serverId: item.serverId, ratingKey: item.ratingKey)] == .ready { return true }
        return session.isOnline && session.server?.id == item.serverId
    }

    /// Plays a queued item: the download when it's ready here, otherwise a stream from the server. Returns false when
    /// it can't play now (not downloaded and no server), so the caller can go on to the next one.
    @discardableResult
    func play(_ item: QueueItem) -> Bool {
        if let r = downloads.record(serverId: item.serverId, ratingKey: item.ratingKey), r.state == .ready {
            open(r)
            return true
        }
        guard canPlay(item) else {
            show(item.displayTitle + " isn't downloaded, and the server is out of reach.")
            return false
        }
        open(StreamRequest(serverId: item.serverId, ratingKey: item.ratingKey, title: item.displayTitle))
        return true
    }

    /// Starts the queue from its first item that can play now.
    func playQueue() {
        guard let next = PlayQueue.shared.take(for: self) else {
            if !PlayQueue.shared.isEmpty { show("Nothing in your queue is on this \(Device.model), and your server is out of reach.") }
            return
        }
        play(next)
    }

    /// Opens the player for a download or a stream, whatever is playing now.
    func open(_ r: DownloadRecord) { switchPlayer { $0.playing = r } }
    func open(_ s: StreamRequest) { switchPlayer { $0.streaming = s } }

    /// iOS can't present one full-screen player while dismissing the other, so a change of player waits a moment.
    private func switchPlayer(_ set: @escaping (AppModel) -> Void) {
        if playing == nil && streaming == nil { set(self); return }
        playing = nil
        streaming = nil
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 700_000_000)
            set(self)
        }
    }
}
