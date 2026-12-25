import Foundation
import SiphonCore

/// A subtitle file the player can load: saved with a download, or fetched for a stream.
struct SubtitleFile: Hashable {
    var sub: LocalSubtitle
    var url: URL
}

/// What a stream needs beyond its URLs: the server, the plan, the transcode session, and where it started.
struct StreamContext {
    var client: PlexServerClient
    var ratingKey: String
    var mediaIndex: Int
    var plan: StreamPlan
    /// "lan", "remote" or "cellular".
    var network: String
    /// The quality asked for (an id from `Spec.streaming`).
    var quality: String
    /// The transcode session, for timeline reports and stopping it; nil for direct play.
    var session: String?
    /// Transcoded HLS starts at the offset it was asked for, so the player's clock starts at zero there.
    var timeBase: Double

    /// The file on the server, for its preview pictures and for picking tracks.
    var partId: Int?
    var hasPreviews = false
    /// The tracks a conversion was asked for.
    var tracks = ServerTracks()

    var isTranscode: Bool { plan.kind == .transcode }
}

/// What the player plays: a download's files, or a stream from the server.
struct PlaybackItem {
    var id: String
    var title: String
    var showTitle: String?
    var episodeLabel: String?
    var isEpisode: Bool
    var source: SourceMedia
    var viewOffsetMs: Int64
    var urls: [URL]
    var subtitles: [SubtitleFile]
    var serverId: String
    var ratingKey: String
    /// The show an episode belongs to, for remembered audio and subtitle choices.
    var showKey: String?
    var stream: StreamContext?
    /// Saved with a download: the poster for the lock screen, and the pictures shown while dragging the timeline.
    var artworkFile: URL?
    var previewsFile: URL?

    var displayTitle: String { isEpisode ? [showTitle, episodeLabel].compactMap { $0 }.joined(separator: " · ") : title }

    init(record: DownloadRecord, files: [URL], subtitles: [SubtitleFile]) {
        id = record.id
        title = record.title
        showTitle = record.showTitle
        episodeLabel = record.episodeLabel
        isEpisode = record.isEpisode
        source = record.source
        viewOffsetMs = record.viewOffsetMs
        urls = files
        self.subtitles = subtitles
        serverId = record.serverId
        ratingKey = record.ratingKey
        showKey = record.showRatingKey
        stream = nil
    }

    init(stream: StreamContext, item: PlexMetadata, source: SourceMedia, serverId: String, urls: [URL], subtitles: [SubtitleFile], offsetMs: Int64) {
        id = "stream-\(serverId)-\(item.ratingKey)"
        title = item.title
        showTitle = item.grandparentTitle
        episodeLabel = item.episodeLabel
        isEpisode = item.type == "episode"
        self.source = source
        // Transcoded HLS already starts at the offset; direct play seeks there.
        viewOffsetMs = stream.isTranscode ? 0 : offsetMs
        self.urls = urls
        self.subtitles = subtitles
        self.serverId = serverId
        ratingKey = item.ratingKey
        showKey = item.grandparentRatingKey
        self.stream = stream
    }
}

/// The audio and subtitle language chosen for each show, so the next episode starts the same way. On this device only.
@MainActor
final class TrackMemoryStore {
    static let shared = TrackMemoryStore()
    private var memories: [String: TrackMemory]
    private let url: URL

    private init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        url = dir.appendingPathComponent("track-memory.json")
        memories = (try? JSONDecoder().decode([String: TrackMemory].self, from: Data(contentsOf: url))) ?? [:]
    }

    private func key(_ serverId: String, _ showKey: String) -> String { "\(serverId)|\(showKey)" }

    func memory(serverId: String, showKey: String?) -> TrackMemory? {
        guard let showKey else { return nil }
        return memories[key(serverId, showKey)]
    }

    func rememberAudio(_ language: String?, serverId: String, showKey: String?) {
        guard let showKey, let language = Languages.key(language) else { return }
        var m = memories[key(serverId, showKey)] ?? TrackMemory()
        m.audioLanguage = language
        memories[key(serverId, showKey)] = m
        save()
    }

    /// `language` nil means subtitles off.
    func rememberSubtitles(_ language: String?, serverId: String, showKey: String?) {
        guard let showKey else { return }
        var m = memories[key(serverId, showKey)] ?? TrackMemory()
        if let lang = Languages.key(language) {
            m.subtitleMode = "language"
            m.subtitleLanguage = lang
        } else {
            m.subtitleMode = "off"
            m.subtitleLanguage = nil
        }
        memories[key(serverId, showKey)] = m
        save()
    }

    private func save() {
        if let data = try? JSONEncoder().encode(memories) { try? data.write(to: url, options: .atomic) }
    }
}
