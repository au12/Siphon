import Foundation

/// One thing waiting in the playback queue: a movie or an episode, from a download or the server.
public struct QueueItem: Codable, Equatable, Hashable, Identifiable, Sendable {
    /// Unique within the queue (the same episode can't be queued twice, so this is server and rating key).
    public var id: String { serverId + "/" + ratingKey }
    public var serverId: String
    public var ratingKey: String
    public var type: String
    public var title: String
    /// The show for an episode.
    public var showTitle: String?
    /// "S1 · E3" for an episode.
    public var episodeLabel: String?
    public var thumb: String?
    public var durationMs: Int64?

    public init(serverId: String, ratingKey: String, type: String, title: String, showTitle: String? = nil,
                episodeLabel: String? = nil, thumb: String? = nil, durationMs: Int64? = nil) {
        self.serverId = serverId; self.ratingKey = ratingKey; self.type = type; self.title = title
        self.showTitle = showTitle; self.episodeLabel = episodeLabel; self.thumb = thumb; self.durationMs = durationMs
    }

    public init(_ m: PlexMetadata, serverId: String) {
        self.init(serverId: serverId, ratingKey: m.ratingKey, type: m.type, title: m.title,
                  showTitle: m.type == "episode" ? m.grandparentTitle : nil, episodeLabel: m.type == "episode" ? m.episodeLabel : nil,
                  thumb: m.type == "episode" ? (m.thumb ?? m.grandparentThumb) : m.thumb, durationMs: m.duration)
    }

    public var displayTitle: String {
        if type == "episode", let show = showTitle { return "\(show) · \(episodeLabel ?? title)" }
        return title
    }
}

/// The rules of the playback queue, kept free of the app so both platforms behave the same and they can be tested.
public enum PlaybackQueue {
    /// Puts `adding` at the end (Add to Queue) or the front (Play Next). Anything already queued moves to the new place
    /// rather than appearing twice.
    public static func add(_ adding: [QueueItem], to queue: [QueueItem], next: Bool) -> [QueueItem] {
        var seen = Set<String>()
        let fresh = adding.filter { seen.insert($0.id).inserted }
        let rest = queue.filter { !seen.contains($0.id) }
        return next ? fresh + rest : rest + fresh
    }

    /// Episodes in watching order: by season, then episode number. Specials (season 0) only when asked, since a whole
    /// show normally means its seasons.
    public static func episodesInOrder(_ items: [PlexMetadata], includeSpecials: Bool) -> [PlexMetadata] {
        items.filter { $0.type == "episode" && (includeSpecials || ($0.parentIndex ?? 1) != 0) }
            .enumerated()
            .sorted { a, b in
                let ka = (a.element.parentIndex ?? 0, a.element.index ?? Int.max, a.offset)
                let kb = (b.element.parentIndex ?? 0, b.element.index ?? Int.max, b.offset)
                return ka < kb
            }
            .map(\.element)
    }

    /// A shuffle that gives the same order for the same seed on every platform (Fisher–Yates with SplitMix64).
    public static func shuffled<T>(_ items: [T], seed: UInt64) -> [T] {
        var out = items
        var state = seed
        func next() -> UInt64 {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return z ^ (z >> 31)
        }
        if out.count > 1 {
            for i in stride(from: out.count - 1, to: 0, by: -1) {
                let j = Int(next() % UInt64(i + 1))
                out.swapAt(i, j)
            }
        }
        return out
    }

    /// Moves the items at `from` to before `to` (as SwiftUI's onMove and a drag in a list give them).
    public static func move(_ queue: [QueueItem], from: IndexSet, to: Int) -> [QueueItem] {
        let moving = from.sorted().filter { $0 < queue.count }.map { queue[$0] }
        var rest: [QueueItem] = []
        var target = to
        for (i, item) in queue.enumerated() {
            if from.contains(i) { if i < to { target -= 1 } } else { rest.append(item) }
        }
        target = max(0, min(target, rest.count))
        rest.insert(contentsOf: moving, at: target)
        return rest
    }
}
