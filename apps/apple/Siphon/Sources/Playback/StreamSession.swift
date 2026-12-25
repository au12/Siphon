import Foundation
import SiphonCore

/// A title to stream, and what to play after it.
struct StreamRequest: Identifiable, Hashable {
    let id = UUID()
    var serverId: String
    var ratingKey: String
    var title: String
    /// Rating keys to play after this one (a playlist or collection); empty means "the next episode", when there is one.
    var queue: [String] = []
    /// A quality to start with instead of the one Settings picks for this network.
    var quality: String? = nil
}

/// Turns a stream request into something the player can open: the plan (the file itself, or the server's transcoder),
/// the URLs, and subtitle files fetched for it. Streaming needs no Plex Pass of the viewer's own; the server decides.
@MainActor
enum StreamPreparer {
    /// "lan" on the server's home network, "cellular" on mobile data, otherwise "remote".
    static func network(for client: PlexServerClient) -> String {
        if let host = client.base.host, NetworkPolicy.isPrivate(host: host) { return "lan" }
        return AppModel.shared.conditions.current.metered ? "cellular" : "remote"
    }

    /// Where to start: Plex's resume point, unless it's in the first 20 seconds or past 95 %.
    static func resumePoint(_ item: PlexMetadata) -> Int64 {
        guard let offset = item.viewOffset, let duration = item.duration, offset > 20_000, offset < Int64(Double(duration) * 0.95) else { return 0 }
        return offset
    }

    static func prepare(_ request: StreamRequest, quality: String?, offsetMs: Int64?, tracks asked: ServerTracks? = nil, stage: (String) -> Void) async throws -> (PlaybackItem, String) {
        let app = AppModel.shared
        let prefs = app.prefs
        guard let server = app.session.servers.first(where: { $0.id == request.serverId }) else { throw PlexError.notFound }
        stage("Connecting to \(server.name)…")
        guard let client = await app.session.client(for: request.serverId) else { throw PlexError.noConnection(server.name) }
        let meta = try await client.metadata(request.ratingKey)
        let mediaIndex = meta.bestMediaIndex
        guard meta.isPlayable, let source = meta.sourceMedia(mediaIndex: mediaIndex) else { throw PlexError.badResponse }
        let network = network(for: client)
        let chosen = quality ?? prefs.streamQuality(for: network)
        let plan = Streaming.plan(source, caps: DeviceProfile.current(), policy: prefs.policy, quality: chosen, network: network,
                                  hlsEngine: prefs.engine == "mpv" ? "mpv" : "native")
        let offset = offsetMs ?? resumePoint(meta)
        var urls: [URL]
        var engine: String
        var session: String?
        let part = meta.media.indices.contains(mediaIndex) ? meta.media[mediaIndex].parts.first : nil
        var tracks = ServerTracks()
        switch plan.kind {
        case .direct:
            let parts = meta.media.indices.contains(mediaIndex) ? meta.media[mediaIndex].parts.compactMap(\.key) : []
            guard !parts.isEmpty else { throw PlexError.badResponse }
            urls = parts.map { client.directPlayURL($0) }
            engine = parts.count > 1 ? "mpv" : plan.engine
        case .transcode:
            stage("Asking \(server.name) to convert it…")
            let id = UUID().uuidString.lowercased()
            // A conversion carries the tracks picked on the server: what was asked for now, else this show's remembered languages.
            tracks = asked ?? remembered(meta, source: source, serverId: request.serverId)
            if let part, tracks != ServerTracks() {
                do { try await client.selectStreams(partId: part.id, audio: tracks.audio, subtitle: tracks.burn) } catch {
                    Log.error("Streaming: the server didn't take the chosen tracks: \(error.localizedDescription)")
                    tracks = ServerTracks()
                }
            }
            let burn = tracks.burn != nil
            _ = try await client.streamDecision(plan, ratingKey: meta.ratingKey, mediaIndex: mediaIndex, network: network, session: id, offsetMs: offset, burn: burn)
            urls = [client.streamURL(plan, ratingKey: meta.ratingKey, mediaIndex: mediaIndex, network: network, session: id, offsetMs: offset, burn: burn)]
            engine = plan.engine
            session = id
        }
        stage("Starting…")
        let subtitles = await fetchSubtitles(source, ratingKey: meta.ratingKey, client: client)
        var context = StreamContext(client: client, ratingKey: meta.ratingKey, mediaIndex: mediaIndex, plan: plan, network: network,
                                    quality: chosen, session: session, timeBase: plan.kind == .transcode ? Double(offset) / 1000 : 0)
        context.partId = part?.id
        context.hasPreviews = part?.hasPreviews ?? false
        context.tracks = tracks
        let item = PlaybackItem(stream: context, item: meta, source: source, serverId: request.serverId, urls: urls, subtitles: subtitles, offsetMs: offset)
        Log.info("Streaming \(item.displayTitle.isEmpty ? meta.title : item.displayTitle): \(plan.kind.rawValue) at \(chosen) on \(network), \(engine)")
        return (item, engine)
    }

    /// The tracks to ask a conversion for from the languages remembered for this show; nothing when they're what the
    /// server would use anyway. Subtitle files aren't asked for: the player draws those itself.
    private static func remembered(_ meta: PlexMetadata, source: SourceMedia, serverId: String) -> ServerTracks {
        guard AppModel.shared.prefs.rememberTracks, meta.type == "episode",
              let memory = TrackMemoryStore.shared.memory(serverId: serverId, showKey: meta.grandparentRatingKey) else { return ServerTracks() }
        let audio = source.audio.map { TrackOptionInfo(id: $0.id, language: $0.language, channels: $0.channels, default: $0.isDefault, selected: $0.isDefault) }
        let subs = source.subtitles.map { TrackOptionInfo(id: $0.id, language: $0.language, forced: $0.forced, text: $0.isText && $0.external) }
        let pick = TrackPicker.pick(audio: audio, subtitles: subs, memory: memory)
        var out = ServerTracks()
        if let a = pick.audio, source.audio.first(where: { $0.id == a })?.isDefault != true { out.audio = a }
        if memory.subtitleMode == "language", let s = pick.subtitles, source.subtitles.first(where: { $0.id == s })?.external == false { out.burn = s }
        return out
    }

    /// Text subtitle files the server keeps next to the title, saved to a temporary folder so both players can load them.
    static func fetchSubtitles(_ source: SourceMedia, ratingKey: String, client: PlexServerClient) async -> [SubtitleFile] {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("stream-subtitles/\(ratingKey)")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var out: [SubtitleFile] = []
        for s in source.subtitles where s.external && s.isText {
            guard let key = s.key else { continue }
            let file = dir.appendingPathComponent("sub-\(s.id).\(s.codec == "webvtt" ? "vtt" : s.codec)")
            if let (data, _) = try? await client.http.send("GET", client.absolute(key), token: client.token, timeout: 20), !data.isEmpty {
                try? data.write(to: file, options: .atomic)
                out.append(SubtitleFile(sub: LocalSubtitle(streamId: s.id, fileName: file.lastPathComponent, codec: s.codec, language: s.language,
                                                           title: s.title, forced: s.forced), url: file))
            }
        }
        return out
    }

    /// The episode after this one on the server (the next in the season, or the first of the next season).
    static func nextEpisode(after item: PlexMetadata, client: PlexServerClient) async -> PlexMetadata? {
        guard item.type == "episode", let show = item.grandparentRatingKey,
              let leaves = try? await client.allLeaves(show) else { return nil }
        let key = (item.parentIndex ?? 0, item.index ?? 0)
        return leaves.filter { ($0.parentIndex ?? 0, $0.index ?? 0) > key }
            .min { ($0.parentIndex ?? 0, $0.index ?? 0) < ($1.parentIndex ?? 0, $1.index ?? 0) }
    }
}

/// Tells the server how a stream is going (so its resume point and "now playing" stay right) and ends transcodes.
@MainActor
final class StreamReporter {
    private let context: StreamContext
    private var stopped = false
    private var lastPing = Date()

    init(context: StreamContext) { self.context = context }

    func progress(ms: Int64, durationMs: Int64, paused: Bool) {
        guard !stopped else { return }
        let c = context
        // The server ends a conversion nobody has asked for in a few minutes; this keeps it through a pause.
        if let s = c.session, Date().timeIntervalSince(lastPing) > 30 {
            lastPing = Date()
            Task { await c.client.pingStream(session: s) }
        }
        Task { try? await c.client.timeline(ratingKey: c.ratingKey, state: paused ? "paused" : "playing", timeMs: ms, durationMs: durationMs, session: c.session) }
    }

    func stop(ms: Int64, durationMs: Int64) {
        guard !stopped else { return }
        stopped = true
        let c = context
        Task {
            try? await c.client.timeline(ratingKey: c.ratingKey, state: "stopped", timeMs: ms, durationMs: durationMs, session: c.session)
            if let s = c.session { await c.client.stopStream(session: s) }
        }
    }
}
