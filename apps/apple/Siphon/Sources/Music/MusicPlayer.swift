import Foundation
import AVFoundation
import MediaPlayer
import Observation
import Libmpv
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// One track in the music queue: a downloaded file when there is one, otherwise the file on the server.
struct MusicTrack: Identifiable, Hashable {
    var id: String { "\(serverId)-\(ratingKey)" }
    var serverId: String
    var ratingKey: String
    var title: String
    var artist: String?
    var album: String?
    var thumb: String?
    var durationMs: Int64
    var url: URL
    var lyricsKey: String?
    /// The downloaded file plays without a connection.
    var offline: Bool
    /// Cover art saved with the download.
    var artworkFile: URL? = nil
}

/// Music playback: mpv with audio only, so every format plays and tracks follow each other without a gap
/// (mpv's gapless audio), in the background, with lock-screen and Control Center controls and synced lyrics.
@MainActor
@Observable
final class MusicPlayer {
    static let shared = MusicPlayer()

    private(set) var queue: [MusicTrack] = []
    private(set) var index = 0
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var paused = true
    private(set) var error: String?
    /// Lyrics for the current track: timed lines, or plain text, or nothing.
    private(set) var lyrics: Lyrics?
    private(set) var lyricsLoading = false

    var current: MusicTrack? { queue.indices.contains(index) ? queue[index] : nil }
    var isActive: Bool { !queue.isEmpty }
    var lyricIndex: Int { lyrics.map { LyricsParser.index($0.synced, at: Int64(position * 1000)) } ?? -1 }

    private var mpv: MPVHandle?
    private var pump: MPVEventPump?
    private var artwork: MPMediaItemArtwork?
    private let remote = RemoteCommands()
    private var interruptions: AudioInterruptions?
    private var pausedByInterruption = false
    /// Every track has played, so playing on means starting over.
    private var finished = false

    private init() {}

    // MARK: Queue

    /// Plays `tracks` from `start`. Replaces whatever was playing.
    func play(_ tracks: [MusicTrack], from start: Int = 0, shuffle: Bool = false) {
        guard !tracks.isEmpty else { return }
        var list = tracks
        var first = min(max(0, start), tracks.count - 1)
        if shuffle {
            list.shuffle()
            first = 0
        }
        queue = list
        index = first
        error = nil
        finished = false
        ensurePlayer()
        guard let mpv else { return }
        let paths = queue[first...].map(path)
        mpv.perform { m in
            m.command(["playlist-clear"])
            // The current track replaces anything playing; the rest queue behind it, so mpv can join them seamlessly.
            m.command(["loadfile", paths[0], "replace"])
            for p in paths.dropFirst() { m.command(["loadfile", p, "append"]) }
            m.set("pause", "no")
        }
        paused = false
        trackChanged()
    }

    /// Adds tracks after the current one.
    func playNext(_ tracks: [MusicTrack]) {
        guard isActive, let mpv else { play(tracks); return }
        let insertAt = index + 1
        queue.insert(contentsOf: tracks, at: insertAt)
        let paths = tracks.map(path), before = queue.count - tracks.count
        mpv.perform { m in
            for (i, p) in paths.enumerated() {
                m.command(["loadfile", p, "append"])
                // Appended at the end; move each into place behind the current track.
                m.command(["playlist-move", String(before + i), String(insertAt + i)])
            }
        }
    }

    func togglePause() { paused ? resume() : pause() }

    func resume() {
        guard let mpv else { return }
        let again = finished
        finished = false
        pausedByInterruption = false
        mpv.perform { m in
            if again { m.set("playlist-pos", "0") }
            m.set("pause", "no")
        }
        paused = false
        updateNowPlaying()
    }

    func pause() {
        mpv?.perform { $0.set("pause", "yes") }
        paused = true
        pausedByInterruption = false
        updateNowPlaying()
    }

    func next() {
        guard index + 1 < queue.count else { return }
        mpv?.perform { $0.command(["playlist-next", "force"]) }
    }

    /// Back to the start of the track, or the previous track in the first three seconds.
    func previous() {
        if position > 3 || index == 0 { seek(to: 0); return }
        mpv?.perform { $0.command(["playlist-prev", "force"]) }
    }

    /// Reorders the queue (a drag in Up next): the list here and mpv's playlist move together, and what's playing keeps playing.
    func move(from: IndexSet, to: Int) {
        let moving = from.sorted().filter { queue.indices.contains($0) }
        var order = Array(queue.indices).filter { !from.contains($0) }
        let target = max(0, min(order.count, to - from.filter { $0 < to }.count))
        order.insert(contentsOf: moving, at: target)
        var current = Array(queue.indices)
        for p in order.indices where current[p] != order[p] {
            guard let at = current.firstIndex(of: order[p]) else { continue }
            mpv?.perform { $0.command(["playlist-move", String(at), String(p)]) }
            current.insert(current.remove(at: at), at: p)
        }
        let playing = index
        queue = order.map { queue[$0] }
        if let i = order.firstIndex(of: playing) { index = i }
    }

    func jump(to i: Int) {
        guard queue.indices.contains(i) else { return }
        finished = false
        mpv?.perform { $0.set("playlist-pos", String(i)) }
    }

    func seek(to seconds: Double) {
        let t = max(0, seconds)
        position = t
        mpv?.perform { $0.command(["seek", String(format: "%.3f", t), "absolute"]) }
        updateNowPlaying()
    }

    func stop() {
        if let h = mpv {
            let p = pump
            mpv = nil
            pump = nil
            h.queue.async { h.destroy(); _ = p }
        }
        queue = []
        index = 0
        position = 0
        duration = 0
        paused = true
        lyrics = nil
        finished = false
        interruptions?.stop()
        interruptions = nil
        if !remote.isEmpty {
            remote.removeAll()
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        }
        PlayerModel.releaseSound()
    }

    // MARK: Making way for video

    /// A video starts: the music stops, and the lock screen's buttons are the video's.
    func videoStarted() {
        guard isActive else { return }
        if !paused { pause() }
        remote.removeAll()
    }

    /// The last video closed: the music is there to go on with.
    func videoEnded() {
        guard isActive, remote.isEmpty else { return }
        setupRemoteCommands()
        updateNowPlaying()
    }

    private func interrupted(_ began: Bool) {
        if began {
            guard !paused else { return }
            pause()
            pausedByInterruption = true
        } else if pausedByInterruption {
            #if os(iOS)
            try? AVAudioSession.sharedInstance().setActive(true)
            #endif
            resume()
        }
    }

    // MARK: mpv

    private func path(_ t: MusicTrack) -> String { t.url.isFileURL ? t.url.path : t.url.absoluteString }

    private func ensurePlayer() {
        guard mpv == nil else { return }
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        try? AVAudioSession.sharedInstance().setActive(true)
        #endif
        let opts: [(String, String)] = [
            ("vo", "null"), ("vid", "no"), ("video", "no"), ("audio-display", "no"), ("gapless-audio", "yes"), ("prefetch-playlist", "yes"),
            ("keep-open", "no"), ("idle", "yes"), ("config", "no"), ("terminal", "no"), ("input-default-bindings", "no"),
            ("load-scripts", "no"), ("cache", "yes"), ("demuxer-max-bytes", "32MiB"), ("replaygain", "album"),
        ]
        guard let h = MPVHandle(options: opts) else { error = "The music player couldn't start."; return }
        mpv = h
        let pump = MPVEventPump(handle: h) { [weak self] change in
            MainActor.assumeIsolated { self?.apply(change) }
        }
        self.pump = pump
        h.perform { h in
            for (name, format) in [("time-pos", MPV_FORMAT_DOUBLE), ("duration", MPV_FORMAT_DOUBLE), ("pause", MPV_FORMAT_FLAG),
                                   ("playlist-pos", MPV_FORMAT_INT64), ("idle-active", MPV_FORMAT_FLAG)] {
                h.observe(name, format)
            }
            pump.attach()
        }
        interruptions = AudioInterruptions(interrupted: { [weak self] began in self?.interrupted(began) },
                                           unplugged: { [weak self] in if self?.paused == false { self?.pause() } })
        setupRemoteCommands()
    }

    private func apply(_ change: MPVEventPump.Change) {
        switch change {
        case .double("time-pos", let v):
            // Often enough for the bar and the lyrics, without redrawing them for every packet of sound.
            if abs(v - position) >= 0.2 { position = v }
        case .double("duration", let v) where v > 0:
            duration = v
            updateNowPlaying()
        case .flag("pause", let v):
            paused = v
        case .int("playlist-pos", let v):
            if v >= 0, Int(v) != index, queue.indices.contains(Int(v)) {
                index = Int(v)
                trackChanged()
            }
        case .flag("idle-active", let v):
            // The end of the queue.
            if v, !queue.isEmpty, index == queue.count - 1, position > 0 { finished = true; paused = true; updateNowPlaying() }
        case .endFile(let failed, let message):
            if failed { error = "\(current?.title ?? "This track") couldn't be played: \(message)" }
        default:
            break
        }
    }

    private func trackChanged() {
        position = 0
        duration = Double(current?.durationMs ?? 0) / 1000
        lyrics = nil
        artwork = nil
        updateNowPlaying()
        guard let track = current else { return }
        Task { await loadLyrics(track) }
        Task { await loadArtwork(track) }
        Log.info("Playing \(track.artist.map { "\($0) · " } ?? "")\(track.title)\(track.offline ? " (downloaded)" : "")")
    }

    private func loadLyrics(_ track: MusicTrack) async {
        // Lyrics saved with a download (or from an earlier play) show without a connection.
        if let cached = LyricsCache.load(track) {
            if current == track { lyrics = LyricsParser.parse(cached) }
            return
        }
        guard let key = track.lyricsKey else { return }
        lyricsLoading = true
        defer { lyricsLoading = false }
        guard let client = await AppModel.shared.session.client(for: track.serverId), let text = try? await client.lyrics(key) else { return }
        LyricsCache.save(text, for: track)
        if current == track { lyrics = LyricsParser.parse(text) }
    }

    private func loadArtwork(_ track: MusicTrack) async {
        let data = track.artworkFile.flatMap { try? Data(contentsOf: $0) }
        if data == nil, let thumb = track.thumb, let request = AppModel.shared.session.cover(thumb), let image = await ImageCache.shared.load(request) {
            guard current == track else { return }
            artwork = PlayerModel.lockScreenArtwork(image)
            updateNowPlaying()
            return
        }
        guard let data else { return }
        #if os(iOS)
        guard let image = UIImage(data: data) else { return }
        #else
        guard let image = NSImage(data: data) else { return }
        #endif
        guard current == track else { return }
        artwork = PlayerModel.lockScreenArtwork(image)
        updateNowPlaying()
    }

    // MARK: Lock screen and Control Center

    private func setupRemoteCommands() {
        guard remote.isEmpty else { return }
        let c = MPRemoteCommandCenter.shared()
        remote.on(c.playCommand) { [weak self] in self?.resume() }
        remote.on(c.pauseCommand) { [weak self] in self?.pause() }
        remote.on(c.togglePlayPauseCommand) { [weak self] in self?.togglePause() }
        remote.on(c.nextTrackCommand) { [weak self] in self?.next() }
        remote.on(c.previousTrackCommand) { [weak self] in self?.previous() }
        remote.onSeek { [weak self] t in self?.seek(to: t) }
    }

    private func updateNowPlaying() {
        guard let track = current, !remote.isEmpty else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: paused ? 0.0 : 1.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyPlaybackQueueIndex: index,
            MPNowPlayingInfoPropertyPlaybackQueueCount: queue.count,
        ]
        if let a = track.artist { info[MPMediaItemPropertyArtist] = a }
        if let a = track.album { info[MPMediaItemPropertyAlbumTitle] = a }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        #if os(macOS)
        MPNowPlayingInfoCenter.default().playbackState = paused ? .paused : .playing
        #endif
    }
}

/// Lyrics of downloaded tracks, kept so they show without a connection.
enum LyricsCache {
    private static var dir: URL {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Lyrics")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }
    static func load(_ t: MusicTrack) -> String? { try? String(contentsOf: dir.appendingPathComponent("\(t.id).lrc"), encoding: .utf8) }
    static func save(_ text: String, for t: MusicTrack) { save(text, id: t.id) }
    static func save(_ text: String, serverId: String, ratingKey: String) { save(text, id: "\(serverId)-\(ratingKey)") }
    private static func save(_ text: String, id: String) {
        try? text.write(to: dir.appendingPathComponent("\(id).lrc"), atomically: true, encoding: .utf8)
    }
}

/// Downloads music as it is on the server (every format plays in mpv) and keeps the lyrics for offline.
@MainActor
enum MusicDownloads {
    /// Adds the tracks that aren't downloaded yet; returns how many were added.
    static func add(_ tracks: [PlexMetadata]) async -> Int {
        let app = AppModel.shared
        guard let server = app.session.server, let client = app.session.client else { return 0 }
        let todo = tracks.filter { $0.isTrack && app.downloads.record(serverId: server.id, ratingKey: $0.ratingKey) == nil }
        guard !todo.isEmpty else { return 0 }
        // The full metadata has the streams (codecs, lyrics) that lists leave out; asked for 50 at a time.
        var full: [PlexMetadata] = []
        for start in stride(from: 0, to: todo.count, by: 50) {
            let chunk = Array(todo[start..<min(start + 50, todo.count)])
            let got = (try? await client.metadata(chunk.map(\.ratingKey))) ?? []
            full += chunk.map { t in got.first { $0.ratingKey == t.ratingKey } ?? t }
        }
        let caps = DeviceProfile.current()
        var added = 0
        for t in full {
            guard let source = t.sourceMedia(mediaIndex: 0),
                  let plan = Planner.plan(source, presetId: "original", caps: caps, server: app.session.serverCaps, policy: app.prefs.policy)
            else { continue }
            if await app.downloads.add(item: t, presetId: "original", plan: plan, source: source, mediaIndex: 0, server: server) != nil { added += 1 }
            if let key = t.lyricsKey, let text = try? await client.lyrics(key) {
                LyricsCache.save(text, serverId: server.id, ratingKey: t.ratingKey)
            }
        }
        Log.info("Music: \(added) of \(tracks.count) tracks added to downloads")
        return added
    }
}

extension MusicTrack {
    /// A track to play: the downloaded copy when it's ready, otherwise the server's file.
    @MainActor
    static func make(_ item: PlexMetadata, serverId: String, client: PlexServerClient?) -> MusicTrack? {
        let downloads = AppModel.shared.downloads
        let album = item.parentTitle
        if let r = downloads.record(serverId: serverId, ratingKey: item.ratingKey), r.state == .ready {
            return MusicTrack(serverId: serverId, ratingKey: item.ratingKey, title: item.title, artist: item.grandparentTitle, album: album,
                              thumb: item.parentThumb ?? item.thumb, durationMs: item.duration ?? r.source.durationMs,
                              url: downloads.fileURL(r, part: 0), lyricsKey: item.lyricsKey, offline: true,
                              artworkFile: r.posterFile.map { downloads.directory(r).appendingPathComponent($0) })
        }
        guard let client, let key = item.media.first?.parts.first?.key else { return nil }
        return MusicTrack(serverId: serverId, ratingKey: item.ratingKey, title: item.title, artist: item.grandparentTitle, album: album,
                          thumb: item.parentThumb ?? item.thumb, durationMs: item.duration ?? 0, url: client.directPlayURL(key),
                          lyricsKey: item.lyricsKey, offline: false)
    }

    /// A downloaded track, playable offline.
    @MainActor
    static func make(_ r: DownloadRecord) -> MusicTrack {
        let downloads = AppModel.shared.downloads
        return MusicTrack(serverId: r.serverId, ratingKey: r.ratingKey, title: r.title, artist: r.showTitle, album: r.albumTitle, thumb: nil,
                          durationMs: r.source.durationMs, url: downloads.fileURL(r, part: 0), lyricsKey: nil, offline: true,
                          artworkFile: r.posterFile.map { downloads.directory(r).appendingPathComponent($0) })
    }
}
