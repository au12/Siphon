import Foundation

// MARK: - The offline library

public enum DownloadState: String, Codable, Sendable, CaseIterable {
    /// In line, nothing asked of the server yet.
    case queued
    /// Added to the server's Downloads queue, waiting for its turn.
    case waitingForServer
    /// The server is converting it.
    case converting
    /// Bytes are coming down.
    case downloading
    /// Every byte is here; the test decode is running or hasn't run yet.
    case verifying
    /// Checked and playable offline.
    case ready
    /// Stopped by the user.
    case paused
    /// Something went wrong; `error` says what.
    case failed

    public var isActive: Bool { [.queued, .waitingForServer, .converting, .downloading, .verifying].contains(self) }
}

/// One file of a download. Most items have one; multi-part movies (CD1/CD2 rips) have several.
public struct DownloadPart: Codable, Hashable, Sendable {
    public var index: Int
    public var fileName: String
    /// The part's path on the server (`/library/parts/…`) for an original download.
    public var remotePath: String?
    /// The server's Downloads queue item converting this part, when converting.
    public var queueItem: Int?
    public var total: Int64?
    public var chunkSize: Int64?
    /// Chunk numbers already written and synced to disk.
    public var done: [Int]
    /// ETag or Last-Modified of the file when the first chunk arrived; a change means the file was replaced.
    public var validator: String?

    public init(index: Int, fileName: String, remotePath: String? = nil) {
        self.index = index; self.fileName = fileName; self.remotePath = remotePath; self.done = []
    }

    public var bytesDone: Int64 {
        guard let total, let chunkSize else { return 0 }
        let ranges = Chunking.ranges(total: total, chunk: chunkSize)
        return done.reduce(Int64(0)) { $0 + (ranges.indices.contains($1) ? ranges[$1].length : 0) }
    }

    public var isComplete: Bool {
        guard let total, let chunkSize else { return false }
        return Set(done).count == Chunking.ranges(total: total, chunk: chunkSize).count
    }

    /// Chunks still to fetch, in file order.
    public var missing: [Int] {
        guard let total, let chunkSize else { return [] }
        let have = Set(done)
        return Chunking.ranges(total: total, chunk: chunkSize).indices.filter { !have.contains($0) }
    }

    public mutating func markDone(_ chunk: Int) {
        if !done.contains(chunk) { done.append(chunk); done.sort() }
    }

    /// Starts the part over: called when the server's file changed under us.
    public mutating func reset(total: Int64?) {
        self.total = total
        chunkSize = total.map { Chunking.chunkSize(total: $0) }
        done = []
        validator = nil
    }
}

public struct LocalSubtitle: Codable, Hashable, Sendable {
    public var streamId: Int
    public var fileName: String
    public var codec: String
    public var language: String?
    public var title: String?
    public var forced: Bool

    public init(streamId: Int, fileName: String, codec: String, language: String?, title: String?, forced: Bool) {
        self.streamId = streamId; self.fileName = fileName; self.codec = codec; self.language = language; self.title = title; self.forced = forced
    }
}

public struct VerifyResult: Codable, Hashable, Sendable {
    public var ok: Bool
    public var engine: String
    public var detail: String
    public var checkedAt: Date
    public init(ok: Bool, engine: String, detail: String, checkedAt: Date = Date()) {
        self.ok = ok; self.engine = engine; self.detail = detail; self.checkedAt = checkedAt
    }
}

/// Everything Siphon knows about one downloaded (or downloading) item. Self-contained so it plays offline.
public struct DownloadRecord: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    /// New for every time this item is added, so work left over from an earlier download of it is ignored.
    public var nonce: String
    public var serverId: String
    public var serverName: String
    public var ratingKey: String
    public var type: String
    public var title: String
    public var showTitle: String?
    public var showRatingKey: String?
    public var seasonIndex: Int?
    public var episodeIndex: Int?
    public var year: Int?
    public var summary: String?
    public var contentRating: String?
    public var presetId: String
    public var plan: DownloadPlan
    public var source: SourceMedia
    public var mediaIndex: Int
    public var engine: String
    public var parts: [DownloadPart]
    public var subtitles: [LocalSubtitle]
    public var state: DownloadState
    public var error: String?
    public var serverProgress: Double?
    public var hardwareConversion: Bool?
    public var verify: VerifyResult?
    public var order: Double
    public var addedAt: Date
    public var completedAt: Date?
    public var posterFile: String?
    public var backdropFile: String?
    public var viewOffsetMs: Int64
    public var watched: Bool
    /// Watch state changed here and hasn't reached the server yet.
    public var watchDirty: Bool
    public var watchChangedAt: Date?
    public var lastPlayedAt: Date?
    /// The keep-downloaded rule that added this download, or nil when the person added it.
    public var ruleId: String?
    /// When this device learned it was watched; keep-downloaded rules remove watched episodes from this time.
    public var watchedAt: Date?
    /// The person chose "Download now": Wi-Fi-only and charging-only don't hold this one back.
    public var downloadNow: Bool?
    /// For music: the album a track is on (the artist is `showTitle`).
    public var albumTitle: String?
    public var albumRatingKey: String?
    /// The Plex account (Plex Home profile) that downloaded it; its watch state syncs as that profile.
    public var accountId: Int?

    public init(serverId: String, serverName: String, item: PlexMetadata, presetId: String, plan: DownloadPlan,
                source: SourceMedia, mediaIndex: Int, order: Double) {
        id = DownloadRecord.makeId(serverId: serverId, ratingKey: item.ratingKey)
        nonce = UUID().uuidString
        self.serverId = serverId; self.serverName = serverName; ratingKey = item.ratingKey; type = item.type
        title = item.title; showTitle = item.grandparentTitle; showRatingKey = item.grandparentRatingKey
        if item.type == "track" { albumTitle = item.parentTitle; albumRatingKey = item.parentRatingKey }
        seasonIndex = item.parentIndex; episodeIndex = item.index; year = item.year; summary = item.summary
        contentRating = item.contentRating
        self.presetId = presetId; self.plan = plan; self.source = source; self.mediaIndex = mediaIndex
        // Several parts are joined with mpv's EDL, so they always play in mpv.
        engine = source.partCount > 1 ? "mpv" : (plan.engine ?? "mpv")
        let ext = plan.kind == .original ? (item.media.indices.contains(mediaIndex) ? item.media[mediaIndex].parts.first?.fileExtension : nil) ?? source.container
            : (plan.container ?? "mkv")
        let partCount = max(1, source.partCount)
        let remote = item.media.indices.contains(mediaIndex) ? item.media[mediaIndex].parts : []
        parts = (0..<partCount).map { i in
            var p = DownloadPart(index: i, fileName: partCount == 1 ? "media.\(ext)" : "media-\(i + 1).\(ext)",
                                 remotePath: plan.kind == .original && remote.indices.contains(i) ? remote[i].key : nil)
            // An original's size is known up front; a conversion's once the server has made it.
            if plan.kind == .original, remote.indices.contains(i), let size = remote[i].size, size > 0 { p.reset(total: size) }
            return p
        }
        subtitles = []
        state = .queued
        self.order = order
        addedAt = Date()
        viewOffsetMs = item.viewOffset ?? 0
        watched = item.isWatched
        watchedAt = item.isWatched ? item.lastViewedAt.map { Date(timeIntervalSince1970: TimeInterval($0)) } ?? Date() : nil
        watchDirty = false
    }

    /// Records a change of watched state, keeping `watchedAt` in step.
    public mutating func markWatched(_ value: Bool, at date: Date = Date()) {
        if value && !watched { watchedAt = date }
        if !value { watchedAt = nil }
        watched = value
    }

    /// What the keep-downloaded planner needs to know about this download.
    public func ruleRecord(playing: Bool) -> RuleRecord {
        RuleRecord(id: id, ratingKey: ratingKey, ruleId: ruleId, state: state.rawValue, watched: watched,
                   watchedAt: watchedAt.map { Int64($0.timeIntervalSince1970) }, playing: playing)
    }

    public static func makeId(serverId: String, ratingKey: String) -> String {
        "\(serverId)-\(ratingKey)".map { $0.isLetter || $0.isNumber || $0 == "-" ? $0 : "_" }.reduce(into: "") { $0.append($1) }
    }

    public var bytesDone: Int64 { parts.reduce(0) { $0 + $1.bytesDone } }
    /// Exact once the server has said how big each part is; the plan's estimate before that.
    public var bytesTotal: Int64 {
        parts.allSatisfy({ $0.total != nil }) ? parts.reduce(0) { $0 + ($1.total ?? 0) } : plan.bytes
    }
    public var fraction: Double {
        let t = bytesTotal
        return t > 0 ? min(1, Double(bytesDone) / Double(t)) : 0
    }
    public var isEpisode: Bool { type == "episode" }
    public var isTrack: Bool { type == "track" }
    public var displayTitle: String {
        if isEpisode, let show = showTitle { return "\(show) · \(episodeLabel ?? title)" }
        if isTrack, let artist = showTitle { return "\(artist) · \(title)" }
        return title
    }
    public var episodeLabel: String? {
        guard isEpisode, let s = seasonIndex, let e = episodeIndex else { return nil }
        return "S\(s) E\(e)"
    }
    public var resumeFraction: Double {
        source.durationMs > 0 ? min(1, Double(viewOffsetMs) / Double(source.durationMs)) : 0
    }
}

// MARK: - Chunks

public struct ByteRange: Codable, Hashable, Sendable {
    public var start: Int64
    /// Inclusive, like the HTTP Range header.
    public var end: Int64
    public var length: Int64 { end - start + 1 }
    public var header: String { "bytes=\(start)-\(end)" }
    public init(start: Int64, end: Int64) { self.start = start; self.end = end }
}

public enum Chunking {
    public static let minChunk: Int64 = 32 << 20
    public static let maxChunk: Int64 = 256 << 20

    /// 32 MiB, growing for big files so no file has more than about 256 chunks (fewer background tasks), capped at 256 MiB.
    public static func chunkSize(total: Int64) -> Int64 {
        let target = (total + 255) / 256
        let rounded = ((target + (1 << 20) - 1) >> 20) << 20
        return min(maxChunk, max(minChunk, rounded))
    }

    public static func ranges(total: Int64, chunk: Int64) -> [ByteRange] {
        guard total > 0, chunk > 0 else { return [] }
        var out: [ByteRange] = []
        var start: Int64 = 0
        while start < total {
            let end = min(total, start + chunk) - 1
            out.append(ByteRange(start: start, end: end))
            start = end + 1
        }
        return out
    }
}

/// "bytes 0-99/1000" → (0, 99, 1000). `total` is nil for "*".
public struct ContentRange: Equatable, Sendable {
    public var start: Int64
    public var end: Int64
    public var total: Int64?

    public init?(_ header: String?) {
        guard let h = header?.trimmingCharacters(in: .whitespaces).lowercased(), h.hasPrefix("bytes ") else { return nil }
        let body = h.dropFirst(6)
        let halves = body.split(separator: "/", maxSplits: 1)
        guard halves.count == 2 else { return nil }
        let se = halves[0].split(separator: "-", maxSplits: 1)
        guard se.count == 2, let s = Int64(se[0]), let e = Int64(se[1]), s <= e else { return nil }
        start = s; end = e
        total = halves[1] == "*" ? nil : Int64(halves[1])
        if halves[1] != "*" && total == nil { return nil }
    }
}

/// Checks a file's first bytes against its container, which catches HTML error pages and truncated junk saved as media.
public enum ContainerSignature {
    public static func matches(_ head: Data, container: String) -> Bool {
        let b = [UInt8](head.prefix(400))
        switch container.lowercased() {
        case "mkv", "webm", "mka":
            return b.starts(with: [0x1A, 0x45, 0xDF, 0xA3])
        case "mp4", "m4v", "mov", "3gp", "m4a", "m4b":
            // An ISO BMFF file starts with a box: ftyp, or occasionally free/wide/mdat/moov.
            guard b.count >= 8 else { return false }
            let kind = String(bytes: b[4..<8], encoding: .ascii) ?? ""
            return ["ftyp", "free", "wide", "mdat", "moov", "skip"].contains(kind)
        case "ts", "m2ts", "mts":
            if b.count > 188, b[0] == 0x47, b[188] == 0x47 { return true }
            return b.count > 196 && b[4] == 0x47 && b[196] == 0x47 // m2ts: a 4-byte timestamp before each packet
        case "avi":
            return b.count >= 12 && b.starts(with: Array("RIFF".utf8)) && Array(b[8..<12]) == Array("AVI ".utf8)
        case "mpeg", "mpg", "vob":
            return b.starts(with: [0x00, 0x00, 0x01, 0xBA]) || b.starts(with: [0x00, 0x00, 0x01, 0xB3])
        case "wmv", "asf":
            return b.starts(with: [0x30, 0x26, 0xB2, 0x75])
        case "flac":
            return b.starts(with: Array("fLaC".utf8)) || b.starts(with: Array("ID3".utf8))
        case "mp3":
            return b.starts(with: Array("ID3".utf8)) || (b.count >= 2 && b[0] == 0xFF && b[1] & 0xE0 == 0xE0)
        case "ogg", "oga", "opus":
            return b.starts(with: Array("OggS".utf8))
        case "wav":
            return b.count >= 12 && b.starts(with: Array("RIFF".utf8)) && Array(b[8..<12]) == Array("WAVE".utf8)
        case "flv":
            return b.starts(with: Array("FLV".utf8))
        default:
            // Unknown containers are left to the test decode, but an HTML or JSON error page never passes.
            let text = String(bytes: b.prefix(64), encoding: .utf8)?.lowercased() ?? ""
            return !(text.contains("<html") || text.contains("<!doctype") || text.hasPrefix("{"))
        }
    }
}

/// Order values for the drag-to-reorder queue: always room between two neighbours.
public enum QueueOrder {
    public static func between(_ a: Double?, _ b: Double?) -> Double {
        switch (a, b) {
        case let (a?, b?): return (a + b) / 2
        case let (a?, nil): return a + 1
        case let (nil, b?): return b - 1
        default: return 0
        }
    }

    /// New orders after moving `from` indices to `to` in a list sorted by order. Returns (id, order) to save.
    public static func move<T>(_ items: [T], order: KeyPath<T, Double>, id: KeyPath<T, String>, from: IndexSet, to: Int) -> [(String, Double)] {
        var list = items
        let moving = from.sorted().map { list[$0] }
        let before = from.filter { $0 < to }.count
        for i in from.sorted(by: >) { list.remove(at: i) }
        let at = max(0, min(list.count, to - before))
        list.insert(contentsOf: moving, at: at)
        // Renumber everything: simple, and immune to running out of room between doubles.
        return list.enumerated().map { ($0.element[keyPath: id], Double($0.offset)) }
    }
}
