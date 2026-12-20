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

    /// Takes the next item off the front.
    func popFirst() -> QueueItem? {
        guard !items.isEmpty else { return nil }
        let first = items.removeFirst()
        save()
        return first
    }

    private func save() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: url, options: .atomic)
    }

    // MARK: Adding from the server

    enum Scope { case items, season, show }

    /// Adds a movie or episode, a season's episodes or a whole show's (in order, or shuffled).
    func add(_ m: PlexMetadata, scope: Scope, shuffle: Bool = false, next: Bool = false, session: Session) async -> Int {
        guard let server = session.server else { return 0 }
        var episodes: [PlexMetadata]
        switch scope {
        case .items:
            episodes = [m]
        case .season:
            guard let client = session.client, let eps = try? await client.children(m.ratingKey) else { return 0 }
            episodes = PlaybackQueue.episodesInOrder(eps, includeSpecials: true)
        case .show:
            let key = m.type == "season" ? (m.parentRatingKey ?? m.ratingKey) : m.ratingKey
            guard let client = session.client, let eps = try? await client.allLeaves(key) else { return 0 }
            episodes = PlaybackQueue.episodesInOrder(eps, includeSpecials: false)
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
    /// Plays a queued item: the download when it's ready here, otherwise a stream from the server. Returns false when
    /// it can't play now (not downloaded and no server), so the caller can go on to the next one.
    @discardableResult
    func play(_ item: QueueItem) -> Bool {
        if let r = downloads.record(serverId: item.serverId, ratingKey: item.ratingKey), r.state == .ready {
            switchPlayer { $0.playing = r }
            return true
        }
        guard session.isOnline, session.server?.id == item.serverId else {
            show(item.displayTitle + " isn't downloaded, and the server is out of reach.")
            return false
        }
        switchPlayer { $0.streaming = StreamRequest(serverId: item.serverId, ratingKey: item.ratingKey, title: item.displayTitle) }
        return true
    }

    /// Starts the queue from its first playable item.
    func playQueue() {
        while let next = PlayQueue.shared.popFirst() {
            if play(next) { return }
        }
    }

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
