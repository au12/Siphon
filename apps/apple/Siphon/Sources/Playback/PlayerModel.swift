import Foundation
import AVFoundation
import AVKit
import MediaPlayer
import Observation
import Libmpv
import SiphonCore
#if os(iOS)
import UIKit
#endif

struct TrackOption: Identifiable, Hashable {
    var id: String
    var title: String
    var selected: Bool
}

/// One playback of a download or a stream, on mpv or the built-in player, behind one set of controls.
@MainActor
@Observable
final class PlayerModel {
    /// This playback, so a screen can tell a new one from the one before it.
    let id = UUID()
    let item: PlaybackItem
    let engine: String
    var files: [URL] { item.urls }
    /// Subtitle files: saved with a download, fetched for a stream, or found by subtitle search while watching.
    private(set) var subtitleFiles: [(LocalSubtitle, URL)]

    /// Where the playhead is, for the screen: it moves in quarter-second steps, so the controls aren't redrawn for every
    /// frame. `now` is exact.
    private(set) var position: Double
    @ObservationIgnored private(set) var now: Double
    var duration: Double
    private(set) var paused = false { didSet { if paused != oldValue { pausedAt = paused ? Date() : nil; keepAwake() } } }
    private(set) var buffering = false
    private(set) var ended = false
    var error: String? { didSet { keepAwake() } }
    private(set) var speed: Double = 1
    /// Playing fast for as long as a finger is held down.
    private(set) var holdingFast = false
    /// Fit, fill or stretch, for both players.
    var scaling = VideoScaling.saved {
        didSet {
            host.scaling = scaling
            avLayer?.videoGravity = scaling.videoGravity
        }
    }
    private(set) var audio: [TrackOption] = []
    private(set) var subtitles: [TrackOption] = []
    private(set) var chapters: [Chapter]
    /// The intro or credits the playhead is in, for the Skip button.
    private(set) var currentMarker: Marker?
    /// How subtitles look (set before start).
    var subtitleStyle = SubtitleStyle()
    /// Subtitle timing offset; positive shows them later.
    private(set) var subtitleDelayMs = 0
    /// Sound timing offset; positive plays it later. mpv only.
    private(set) var audioDelayMs = 0
    /// A sidecar subtitle file drawn by Siphon over the built-in player (AVPlayer can't load sidecar files).
    private(set) var overlayCues: [SubtitleCue]?
    private var overlayStreamId: Int?
    /// Turn on the first subtitle file even if it isn't the default (screenshot runs).
    var preferSubtitles = false
    let previews: PreviewPictures

    let host = MPVHostView()
    /// The shape of mpv's canvas (width / height).
    private var canvasAspect = 16.0 / 9.0
    private(set) var avPlayer: AVPlayer?
    var avLayer: AVPlayerLayer?
    private var pip: AVPictureInPictureController?
    private var mpv: MPVHandle?
    private var pump: MPVEventPump?
    private var mpvTracks: [MPVHandle.Track] = []
    private var timeObserver: Any?
    private var notes: [NSObjectProtocol] = []
    private var watching: [NSKeyValueObservation] = []
    private var lastSaved = Date.distantPast
    private var started = false
    private var closed = false
    /// The picture has moved at least once: until then there's no position worth saving, and saving one would wipe out
    /// the resume point.
    private(set) var hasPlayed = false
    /// The built-in player has been told to play, so a stop from here on comes from the system or the person.
    private var nativeRunning = false
    /// Where a seek is heading. Positions from before it arrive are ignored, so the playhead never jumps back.
    private var pendingSeek: Double?
    private var pendingUntil = Date.distantPast
    private var pausedAt: Date?
    private var pausedByInterruption = false
    /// When AVPlayer last stopped without being asked: it hears about a phone call before we do.
    private var stoppedBySystem = Date.distantPast
    private var pictureOff = false
    /// Remembered audio and subtitle choices are applied once, when the tracks are first known.
    private var appliedMemory = false
    /// Intros and credits already skipped by themselves, so going back into one plays it.
    private var skippedMarkers = Set<Int64>()
    private let carried: PlayerCarry?
    private let remote = RemoteCommands()
    private var interruptions: AudioInterruptions?
    private var heartbeat: Task<Void, Never>?
    private var artwork: MPMediaItemArtwork?
    private let onProgress: (Int64, Int64, Bool) -> Void

    /// A seek in a transcoded stream restarts the stream at the new time (the server converts from there).
    @ObservationIgnored var onTranscodeSeek: ((Double) -> Void)?
    /// A conversion carries one audio track and no subtitles of its own; another choice restarts it.
    @ObservationIgnored var onServerTracks: ((ServerTracks, PlayerCarry) -> Void)?
    /// The built-in player can't go on with this file; mpv takes over from here.
    @ObservationIgnored var onFallback: (() -> Void)?

    /// Transcoded HLS starts at the offset it was asked for; the player's own clock starts at zero there.
    private var timeBase: Double { item.stream?.timeBase ?? 0 }
    var isTranscode: Bool { item.stream?.isTranscode == true }
    /// True until the first picture, and while a seek is on its way.
    var isSettling: Bool { !hasPlayed || pendingSeek != nil }

    /// `startAt` overrides the resume point (the other player taking over, or a second try).
    /// `onProgress(positionMs, durationMs, paused)` runs every ten seconds, on pause, and at the end.
    init(item: PlaybackItem, engine: String, startAt: Double? = nil, carry: PlayerCarry? = nil, onProgress: @escaping (Int64, Int64, Bool) -> Void) {
        self.item = item
        self.subtitleFiles = item.subtitles.map { ($0.sub, $0.url) }
        self.engine = engine
        self.onProgress = onProgress
        self.carried = carry
        chapters = item.source.chapters
        previews = PreviewPictures(file: item.previewsFile, remote: item.stream.flatMap { s in s.hasPreviews ? s.partId.map { (s.client, $0) } : nil })
        let length = Double(item.source.durationMs) / 1000
        duration = length
        let offset = Double(item.viewOffsetMs) / 1000
        let first: Double
        if let base = item.stream?.timeBase, item.stream?.isTranscode == true { first = base }
        else if let startAt { first = startAt }
        // A stream's offset was chosen already (the resume point, or where another quality was picked).
        else if item.stream != nil { first = offset }
        // A download resumes unless that's in the first moments or nearly the end.
        else { first = offset > 20 && (length <= 0 || offset < length * 0.95) ? offset : 0 }
        position = first
        now = first
        if let carry {
            speed = carry.speed
            subtitleDelayMs = carry.subtitleDelayMs
            audioDelayMs = carry.audioDelayMs
            paused = carry.paused
        }
        host.scaling = scaling
    }

    func start(style: SubtitleStyle) {
        guard !started else { return }
        started = true
        subtitleStyle = style
        MusicPlayer.shared.videoStarted()
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        // The video closed just before this one may still be letting go of the sound, so it's asked for again after that.
        Self.soundQueue.async { try? AVAudioSession.sharedInstance().setActive(true) }
        #endif
        interruptions = AudioInterruptions(interrupted: { [weak self] began in self?.soundInterrupted(began) },
                                           unplugged: { [weak self] in if self?.paused == false { self?.pause() } })
        if engine == "native" { startNative() } else { startMPV() }
        setupRemoteCommands()
        keepAwake()
        SleepTimer.shared.pause = { [weak self] in self?.pause() }
        if item.stream != nil {
            // Players report nothing while paused, and the server gives up on a conversion it hears nothing about.
            heartbeat = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 10_000_000_000)
                    guard let self, !Task.isCancelled else { return }
                    if let since = self.pausedAt, Date().timeIntervalSince(since) < Self.longPause { self.saveProgress(force: true) }
                }
            }
        }
        if let file = item.artworkFile { Task { await loadArtwork(file) } }
    }

    /// After this long, a paused conversion is let go on the server and starts again when playing goes on.
    private static let longPause: TimeInterval = 30 * 60

    private func keepAwake() { DisplayAwake.set(started && !closed && !paused && error == nil, for: self) }

    // MARK: Controls

    func togglePause() { paused ? play() : pause() }

    func play() {
        guard !closed else { return }
        if ended { seek(to: 0) }
        if isTranscode, let since = pausedAt, Date().timeIntervalSince(since) > Self.longPause, let onTranscodeSeek {
            paused = false
            onTranscodeSeek(now)
            return
        }
        paused = false
        pausedByInterruption = false
        resumeEngine()
        updateNowPlaying()
        together("play")
    }

    private func resumeEngine() {
        if let avPlayer {
            if nativeRunning { avPlayer.rate = Float(rate) }
        } else {
            mpv?.perform { $0.set("pause", "no") }
        }
    }

    func pause() {
        guard !closed else { return }
        paused = true
        pausedByInterruption = false
        if let avPlayer { avPlayer.pause() } else { mpv?.perform { $0.set("pause", "yes") } }
        saveProgress(force: true)
        updateNowPlaying()
        together("pause")
    }

    func seek(to seconds: Double) {
        guard !closed else { return }
        let t = max(0, min(seconds, duration > 0 ? max(0, duration - 1) : seconds))
        Log.info(String(format: "Seek: to %.1f s of %.1f (from %.1f, %@)", t, duration, now, engine))
        // The end stopped the picture, not the person, so going back from there plays on.
        let wasEnded = ended
        ended = false
        pendingSeek = t
        pendingUntil = Date().addingTimeInterval(4)
        now = t
        position = t
        updateMarker()
        together("seek", pos: t)
        if wasEnded { paused = false }
        let local = max(0, t - timeBase)
        if isTranscode, let onTranscodeSeek, t < timeBase || !hasLoaded(local) {
            // Ahead or behind what the server has converted: restart the stream there.
            onTranscodeSeek(t)
            return
        }
        if let avPlayer {
            avPlayer.seek(to: CMTime(seconds: local, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        } else {
            mpv?.perform { $0.command(["seek", String(format: "%.3f", local), "absolute"]) }
        }
        if wasEnded { resumeEngine() }
        updateNowPlaying()
    }

    /// Already loaded by the built-in player, so a skip in a conversion can stay within it.
    private func hasLoaded(_ local: Double) -> Bool {
        guard let ranges = avPlayer?.currentItem?.loadedTimeRanges.map(\.timeRangeValue) else { return false }
        return ranges.contains { $0.start.seconds <= local && local < $0.end.seconds - 1 }
    }

    func skip(_ delta: Double) {
        seek(to: PlayerRules.skipTarget(position: now, pending: pendingSeek, delta: delta, duration: duration))
    }

    func nextChapter() {
        if let ms = PlayerRules.nextChapter(chapters, from: Int64(now * 1000)) { seek(to: Double(ms) / 1000) }
    }

    func previousChapter() { seek(to: Double(PlayerRules.previousChapter(chapters, from: Int64(now * 1000))) / 1000) }

    /// Tells Watch Together about a change the person made, when this is the player it keeps in step.
    private func together(_ op: String, pos: Double? = nil) {
        let t = WatchTogether.shared
        if t.player === self { t.localChange(op, pos: pos) }
    }

    private var rate: Double { holdingFast ? max(2, speed) : speed }

    func setSpeed(_ s: Double) {
        speed = s
        applyRate()
    }

    /// Double speed while a finger is held down.
    func holdFast(_ on: Bool) {
        guard on != holdingFast, !on || !paused else { return }
        holdingFast = on
        applyRate()
    }

    private func applyRate() {
        let r = rate
        if let avPlayer { if !paused && nativeRunning { avPlayer.rate = Float(r) } } else { mpv?.perform { $0.set("speed", String(r)) } }
        updateNowPlaying()
    }

    #if os(macOS)
    /// 0 to 1, for the Mac's volume keys in the player.
    private(set) var volume = 1.0
    private(set) var muted = false
    func setVolume(_ v: Double) {
        volume = min(1, max(0, v))
        muted = false
        applyVolume()
    }
    func toggleMute() { muted.toggle(); applyVolume() }
    private func applyVolume() {
        let v = volume, off = muted
        if let avPlayer { avPlayer.volume = Float(v); avPlayer.isMuted = off } else {
            mpv?.perform { $0.set("volume", String(format: "%.0f", v * 100)); $0.set("mute", off ? "yes" : "no") }
        }
    }
    #endif

    // MARK: Tracks

    private var asked: ServerTracks { item.stream?.tracks ?? ServerTracks() }

    func selectAudio(_ id: String) {
        if id.hasPrefix("s:"), let streamId = Int(id.dropFirst(2)) {
            guard let track = item.source.audio.first(where: { $0.id == streamId }) else { return }
            if remembers { TrackMemoryStore.shared.rememberAudio(track.language, serverId: item.serverId, showKey: item.showKey) }
            var c = carry()
            c.tracks?.audioLanguage = track.language
            onServerTracks?(ServerTracks(audio: streamId, burn: asked.burn), c)
            return
        }
        rememberAudio(id)
        if engine == "native" { selectNative(.audible, id) } else { mpv?.perform { $0.set("aid", id) }; refreshMPVTracks() }
    }

    func selectSubtitle(_ id: String?) {
        rememberSubtitle(id)
        if let id, id.hasPrefix("b:"), let streamId = Int(id.dropFirst(2)) {
            var c = carry()
            c.subtitleFile = nil
            c.tracks?.subtitleMode = nil
            onServerTracks?(ServerTracks(audio: asked.audio, burn: streamId), c)
        } else if asked.burn != nil, let onServerTracks {
            // The subtitles in the picture go away only with a new conversion.
            var c = carry()
            c.subtitleFile = id.flatMap(fileStreamId)
            c.tracks?.subtitleMode = c.subtitleFile == nil ? "off" : nil
            onServerTracks(ServerTracks(audio: asked.audio, burn: nil), c)
        } else {
            applySubtitle(id)
        }
    }

    /// Next subtitle track, then off (the C key).
    func cycleSubtitles() {
        let i = subtitles.firstIndex(where: \.selected)
        let next = i.map { $0 + 1 } ?? 0
        selectSubtitle(subtitles.indices.contains(next) ? subtitles[next].id : nil)
    }

    private func applySubtitle(_ id: String?) {
        guard engine == "native" else { mpv?.perform { $0.set("sid", id ?? "no") }; refreshMPVTracks(); return }
        if let id, id.hasPrefix("f:"), let streamId = Int(id.dropFirst(2)) {
            selectNative(.legible, nil)
            loadOverlay(streamId)
        } else {
            overlayCues = nil
            overlayStreamId = nil
            selectNative(.legible, id.map { String($0.dropFirst(2)) })
        }
    }

    /// A subtitle file found while watching (subtitle search): loaded and shown at once.
    func addSubtitleFile(_ sub: LocalSubtitle, url: URL) {
        subtitleFiles.append((sub, url))
        if engine == "native" {
            selectNative(.legible, nil)
            loadOverlay(sub.streamId)
        } else {
            mpv?.perform { $0.command(["sub-add", url.path, "select", sub.title ?? "Subtitles", sub.language ?? ""]) }
            refreshMPVTracks()
        }
    }

    /// The subtitle file behind a track id, on either player.
    private func fileStreamId(_ id: String) -> Int? {
        if id.hasPrefix("f:") { return Int(id.dropFirst(2)) }
        guard let path = mpvTracks.first(where: { $0.type == "sub" && String($0.id) == id })?.file else { return nil }
        return subtitleFiles.first { $0.1.path == path }?.0.streamId
    }

    private func audioLanguage(_ id: String) -> String? {
        if id.hasPrefix("s:") { return item.source.audio.first { "s:\($0.id)" == id }?.language }
        return engine == "native" ? nativeAudioLanguages[id] : mpvTracks.first { $0.type == "audio" && String($0.id) == id }?.lang
    }

    private func subtitleLanguage(_ id: String) -> String? {
        if id.hasPrefix("b:") { return item.source.subtitles.first { "b:\($0.id)" == id }?.language }
        if id.hasPrefix("f:") { return subtitleFiles.first { "f:\($0.0.streamId)" == id }?.0.language }
        return engine == "native" ? nativeSubtitleLanguages[id] : mpvTracks.first { $0.type == "sub" && String($0.id) == id }?.lang
    }

    /// What the person has chosen so far, for the player that takes over.
    func carry() -> PlayerCarry {
        var c = PlayerCarry(speed: speed, subtitleDelayMs: subtitleDelayMs, audioDelayMs: audioDelayMs, paused: paused && !ended)
        guard appliedMemory else {
            // Its own tracks weren't known yet, so what came in goes on.
            c.tracks = carried?.tracks
            c.subtitleFile = carried?.subtitleFile
            return c
        }
        var t = TrackMemory()
        t.audioLanguage = audio.first(where: \.selected).flatMap { audioLanguage($0.id) }
        if let sub = subtitles.first(where: \.selected) {
            c.subtitleFile = fileStreamId(sub.id)
            if let lang = subtitleLanguage(sub.id) { t.subtitleMode = "language"; t.subtitleLanguage = lang }
        } else {
            t.subtitleMode = "off"
        }
        c.tracks = t
        return c
    }

    // MARK: Remembered choices

    private var remembers: Bool { AppModel.shared.prefs.rememberTracks && item.isEpisode && item.showKey != nil }

    /// What to start with: the choices of the player before this one, else what's remembered for the show.
    private var memory: TrackMemory? {
        if let t = carried?.tracks { return t }
        return remembers ? TrackMemoryStore.shared.memory(serverId: item.serverId, showKey: item.showKey) : nil
    }

    private func rememberAudio(_ id: String) {
        guard remembers else { return }
        TrackMemoryStore.shared.rememberAudio(audioLanguage(id), serverId: item.serverId, showKey: item.showKey)
    }

    private func rememberSubtitle(_ id: String?) {
        guard remembers else { return }
        guard let id else {
            TrackMemoryStore.shared.rememberSubtitles(nil, serverId: item.serverId, showKey: item.showKey)
            return
        }
        if let language = subtitleLanguage(id) { TrackMemoryStore.shared.rememberSubtitles(language, serverId: item.serverId, showKey: item.showKey) }
    }

    /// Picks the tracks remembered for this show, once, using the same rules on every platform (`TrackPicker`).
    private func applyMemoryOnMPV() {
        guard !appliedMemory, let mpv else { return }
        appliedMemory = true
        let tracks = mpvTracks
        if let memory {
            let audio = tracks.filter { $0.type == "audio" }.map {
                TrackOptionInfo(id: $0.id, language: $0.lang, channels: $0.channels, default: $0.isDefault, selected: $0.selected)
            }
            let subs = tracks.filter { $0.type == "sub" }.map {
                TrackOptionInfo(id: $0.id, language: $0.lang, forced: $0.forced, default: $0.isDefault, selected: $0.selected, text: $0.isTextSubtitle)
            }
            let pick = TrackPicker.pick(audio: audio, subtitles: subs, memory: memory)
            if let a = pick.audio, !(audio.first { $0.id == a }?.selected ?? false) { mpv.perform { $0.set("aid", String(a)) } }
            mpv.perform { $0.set("sid", pick.subtitles.map(String.init) ?? "no") }
        }
        if let file = carried?.subtitleFile, let path = subtitleFiles.first(where: { $0.0.streamId == file })?.1.path,
           let track = tracks.first(where: { $0.file == path }) {
            mpv.perform { $0.set("sid", String(track.id)) }
        }
        refreshMPVTracks()
    }

    /// Moves subtitles earlier (negative) or later (positive), on either player.
    func setSubtitleDelay(_ ms: Int) {
        subtitleDelayMs = max(-60_000, min(60_000, ms))
        let delay = String(format: "%.3f", Double(subtitleDelayMs) / 1000 - timeBase)
        mpv?.perform { $0.set("sub-delay", delay) }
    }

    /// Moves the sound earlier (negative) or later (positive), for Bluetooth and TVs that lag. mpv only.
    func setAudioDelay(_ ms: Int) {
        audioDelayMs = max(-10_000, min(10_000, ms))
        let delay = String(format: "%.3f", Double(audioDelayMs) / 1000)
        mpv?.perform { $0.set("audio-delay", delay) }
    }

    /// The overlay text at the playhead, or "".
    func overlayText() -> String {
        guard let cues = overlayCues else { return "" }
        let raw = avPlayer?.currentTime().seconds
        let t = raw.map { $0.isFinite ? $0 + timeBase : now } ?? now
        return SubtitleCues.activeText(cues, timeMs: Int64(t * 1000), delayMs: Int64(subtitleDelayMs))
    }

    private func loadOverlay(_ streamId: Int) {
        guard let file = subtitleFiles.first(where: { $0.0.streamId == streamId }),
              let data = try? Data(contentsOf: file.1) else { return }
        let sub = file.0
        let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        overlayCues = SubtitleCues.parse(text, format: sub.codec)
        overlayStreamId = streamId
        Task { await loadNativeTracks() }
    }

    func togglePictureInPicture() {
        guard let pip else { return }
        if pip.isPictureInPictureActive { pip.stopPictureInPicture() } else { pip.startPictureInPicture() }
    }
    var canPictureInPicture: Bool { pip != nil && AVPictureInPictureController.isPictureInPictureSupported() }

    /// The other player, when it could play this too.
    var otherEngine: String? {
        if engine == "native" { return "mpv" }
        guard files.count == 1, let ext = files.first?.pathExtension.lowercased() else { return nil }
        return ["mp4", "m4v", "mov", "m3u8"].contains(ext) ? "native" : nil
    }

    // MARK: Closing

    func close() {
        guard !closed else { return }
        saveProgress(force: true)
        closed = true
        onTranscodeSeek = nil
        onServerTracks = nil
        onFallback = nil
        heartbeat?.cancel()
        interruptions?.stop()
        watching.forEach { $0.invalidate() }
        watching = []
        notes.forEach(NotificationCenter.default.removeObserver)
        notes = []
        if let timeObserver, let avPlayer { avPlayer.removeTimeObserver(timeObserver) }
        timeObserver = nil
        avPlayer?.pause()
        avPlayer?.replaceCurrentItem(with: nil)
        avPlayer = nil
        avLayer?.player = nil
        pip = nil
        if let h = mpv {
            let p = pump
            let view = host
            mpv = nil
            pump = nil
            h.queue.async {
                h.destroy()
                // mpv draws into the view's layer until the line above returns, and its wakeup callback calls the pump, so
                // both must outlive it; the view has to go on the main thread.
                DispatchQueue.main.async { _ = p; _ = view; PlayerModel.releaseSound() }
            }
        } else if engine == "native" {
            PlayerModel.releaseSound()
        }
        remote.removeAll()
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        PlayerModel.open.remove(ObjectIdentifier(self))
        MusicPlayer.shared.videoEnded()
        keepAwake()
    }

    /// Taking and letting go of the sound, one at a time and in the order they were asked for.
    private nonisolated static let soundQueue = DispatchQueue(label: "siphon.sound", qos: .userInitiated)

    /// Players open now, so closing one episode doesn't take the sound from the next.
    private static var open = Set<ObjectIdentifier>()

    /// Lets another app's music come back once no video is open.
    static func releaseSound() {
        #if os(iOS)
        guard open.isEmpty, !MusicPlayer.shared.isActive else { return }
        // Taking the session down can wait on the audio hardware, so not on the main thread.
        soundQueue.async { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        #endif
    }

    private var reportedWatched = false

    func saveProgress(force: Bool = false) {
        guard !closed, hasPlayed, duration > 0, force || Date().timeIntervalSince(lastSaved) > 10 else { return }
        lastSaved = Date()
        onProgress(Int64(now * 1000), Int64(duration * 1000), paused)
        // A stream watched past 90 % goes to the trackers (a download does through its record).
        if item.stream != nil, !reportedWatched, now >= duration * 0.9 {
            reportedWatched = true
            TrackerSync.shared.watched(serverId: item.serverId, ratingKey: item.ratingKey)
        }
    }

    func appDidEnterBackground() {
        // mpv keeps playing sound; it draws again when we return.
        if engine == "mpv", !pictureOff { pictureOff = true; mpv?.perform { $0.set("vid", "no") } }
    }

    func appWillEnterForeground() {
        if pictureOff { pictureOff = false; mpv?.perform { $0.set("vid", "auto") } }
    }

    // MARK: What the players report

    private func report(_ seconds: Double) {
        guard !closed, seconds.isFinite else { return }
        if let target = pendingSeek {
            if abs(seconds - target) > 1.5 && Date() < pendingUntil { return }
            pendingSeek = nil
        }
        if !hasPlayed { hasPlayed = true }
        now = seconds
        if abs(seconds - position) >= 0.25 {
            position = seconds
            updateMarker()
        }
        saveProgress()
    }

    private func updateMarker() {
        let m = PlayerRules.marker(item.source.markers, at: Int64(position * 1000))
        if m != currentMarker { currentMarker = m }
    }

    /// True the first time the playhead comes to these credits or this intro, for skipping them without a tap.
    func shouldSkipByItself(_ marker: Marker) -> Bool { skippedMarkers.insert(marker.startMs).inserted }

    private func reachedEnd() {
        guard !closed, !ended else { return }
        // A stream whose connection dies looks like one that's over.
        if item.stream != nil, duration - now > max(30, duration * 0.05) {
            fail("The connection to the server was lost.")
            return
        }
        ended = true
        paused = true
        saveProgress(force: true)
        updateNowPlaying()
    }

    private func fail(_ message: String) {
        guard !closed, error == nil else { return }
        Log.error("Player (\(engine)): \(message) at \(Int(now)) s of \(item.displayTitle)")
        if engine == "native", let onFallback {
            self.onFallback = nil
            onFallback()
            return
        }
        saveProgress(force: true)
        error = message
    }

    /// A call, Siri or another app takes the sound, and gives it back.
    private func soundInterrupted(_ began: Bool) {
        if began {
            guard !paused || Date().timeIntervalSince(stoppedBySystem) < 2 else { return }
            if !paused { pause() }
            pausedByInterruption = true
        } else if pausedByInterruption {
            #if os(iOS)
            try? AVAudioSession.sharedInstance().setActive(true)
            #endif
            play()
        }
    }

    // MARK: Playback info

    /// What's playing and how, for the Playback info panel.
    func facts() async -> [(String, String)] {
        var out: [(String, String)] = [("Player", engine == "native" ? "Built-in" : "mpv")]
        if let s = item.stream {
            out.append(("From", s.isTranscode ? "Server, converted to \(Spec.streamQuality(s.quality)?.name ?? s.quality)" : "Server, original file"))
        } else {
            out.append(("From", "This \(Device.model)"))
        }
        let v = item.source.video
        let file = [item.source.container.uppercased(), v.map { Format.codec($0.codec) }, v.map { "\($0.width) × \($0.height)" }, v.flatMap { $0.hdr == .none ? nil : "HDR" }]
        out.append((item.stream == nil ? "Made from" : "File", file.compactMap { $0 }.joined(separator: " · ")))
        if let avItem = avPlayer?.currentItem {
            let size = avItem.presentationSize
            if size.width > 0 { out.append(("Picture", "\(Int(size.width)) × \(Int(size.height))")) }
            if let e = avItem.accessLog()?.events.last {
                if e.numberOfDroppedVideoFrames >= 0 { out.append(("Dropped frames", "\(e.numberOfDroppedVideoFrames)")) }
                if e.observedBitrate > 0 { out.append(("Connection", String(format: "%.1f Mbps", e.observedBitrate / 1_000_000))) }
            }
            let t = avItem.currentTime().seconds
            if let r = avItem.loadedTimeRanges.map(\.timeRangeValue).first(where: { $0.start.seconds <= t + 0.5 && t <= $0.end.seconds }) {
                out.append(("Loaded ahead", "\(Int(r.end.seconds - t)) s"))
            }
        } else if let mpv {
            out += await withCheckedContinuation { cont in
                mpv.queue.async { cont.resume(returning: mpv.mpv == nil ? [] : mpv.facts()) }
            }
        }
        return out
    }

    // MARK: mpv

    private func startMPV() {
        let hdr = Device.hasHDRDisplay
        let streaming = item.stream != nil
        var opts: [(String, String)] = [
            ("vo", "gpu-next"), ("gpu-api", "vulkan"), ("gpu-context", "moltenvk"), ("hwdec", "videotoolbox"),
            ("video-rotate", "no"), ("keep-open", "yes"), ("idle", "yes"), ("config", "no"), ("terminal", "no"),
            ("input-default-bindings", "no"), ("input-vo-keyboard", "no"), ("osc", "no"), ("load-scripts", "no"),
            ("sub-auto", "no"), ("subs-fallback", "yes"), ("subs-match-os-language", "yes"),
            ("target-colorspace-hint", hdr ? "yes" : "no"),
        ]
        if streaming {
            // Room for a bad minute on the network, and picking the connection up again when it drops.
            opts += [("cache", "yes"), ("demuxer-max-bytes", Device.isPhone ? "96MiB" : "150MiB"), ("demuxer-max-back-bytes", "32MiB"),
                     ("network-timeout", "30"), ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=8")]
        } else {
            // A file on the device needs no big cache: that only takes memory from everything else.
            opts += [("cache", "no"), ("demuxer-max-bytes", "48MiB"), ("demuxer-max-back-bytes", "16MiB")]
        }
        // End-to-end runs keep mpv's own account of what it did beside the app's log.
        if Demo.server != nil { opts.append(("log-file", Log.shared.fileURL.deletingLastPathComponent().appendingPathComponent("mpv-log.txt").path)) }
        opts += subtitleStyle.mpvOptions
        switch subtitleStyle.font {
        case "serif": opts.append(("sub-font", "Georgia"))
        case "rounded": opts.append(("sub-font", "Arial Rounded MT Bold"))
        case "mono": opts.append(("sub-font", "Menlo"))
        default: break
        }
        if now - timeBase > 0 {
            opts.append(("start", String(format: "%.1f", now - timeBase)))
            // Until it's there, whatever mpv reports isn't where the person was.
            pendingSeek = now
            pendingUntil = Date().addingTimeInterval(20)
        }
        #if os(iOS)
        // The next title starting while the app is in the background: the graphics chip is off limits there.
        if UIApplication.shared.applicationState == .background { pictureOff = true; opts.append(("vid", "no")) }
        #endif
        if speed != 1 { opts.append(("speed", String(speed))) }
        if paused { opts.append(("pause", "yes")) }
        if audioDelayMs != 0 { opts.append(("audio-delay", String(format: "%.3f", Double(audioDelayMs) / 1000))) }
        // A conversion starts at the resume point, but subtitle files are timed from the start of the title.
        let subDelay = Double(subtitleDelayMs) / 1000 - timeBase
        if subDelay != 0 { opts.append(("sub-delay", String(format: "%.3f", subDelay))) }
        // mpv draws on a canvas of the picture's own shape; the view scales it (see MPVHostView).
        if let v = item.source.video, v.width > 0, v.height > 0 {
            canvasAspect = Double(v.width) / Double(v.height)
        }
        host.canvas = VideoScaling.canvas(aspect: canvasAspect)
        guard let h = MPVHandle(options: opts, wid: host.metalLayer) else {
            error = "The player couldn't start."
            return
        }
        mpv = h
        PlayerModel.open.insert(ObjectIdentifier(self))
        let pump = MPVEventPump(handle: h) { [weak self] change in
            MainActor.assumeIsolated { self?.apply(change) }
        }
        self.pump = pump
        let paths = files.map { $0.isFileURL ? $0.path : $0.absoluteString }
        let target = paths.count == 1 ? paths[0] : "edl://" + paths.map { "%\($0.utf8.count)%\($0)" }.joined(separator: ";")
        h.perform { h in
            for (name, format) in [("time-pos", MPV_FORMAT_DOUBLE), ("duration", MPV_FORMAT_DOUBLE), ("pause", MPV_FORMAT_FLAG),
                                   ("paused-for-cache", MPV_FORMAT_FLAG), ("eof-reached", MPV_FORMAT_FLAG), ("track-list/count", MPV_FORMAT_INT64),
                                   ("aid", MPV_FORMAT_INT64), ("sid", MPV_FORMAT_INT64), ("video-params/aspect", MPV_FORMAT_DOUBLE)] {
                h.observe(name, format)
            }
            pump.attach()
            h.command(["loadfile", target, "replace"])
        }
    }

    private func apply(_ change: MPVEventPump.Change) {
        guard !closed else { return }
        switch change {
        case .double("time-pos", let v):
            report(v + timeBase)
        case .double("duration", let v) where v > 0:
            // A transcode's own length is what's left from where it started; the title's length stays.
            if !isTranscode { duration = v }
        case .flag("pause", let v):
            if !ended { paused = v }
        case .flag("paused-for-cache", let v):
            buffering = v
        case .flag("eof-reached", let v):
            if v { reachedEnd() }
        case .double("video-params/aspect", let a) where a > 0:
            // The picture's real shape (an anamorphic DVD isn't the shape its pixel size says). If the canvas was
            // made for another shape, remake it and have mpv set up its picture again, once, as the video starts.
            if abs(a - canvasAspect) / canvasAspect > 0.015 {
                Log.info(String(format: "Player: picture is %.3f:1, canvas was %.3f:1; reshaping", a, canvasAspect))
                canvasAspect = a
                host.canvas = VideoScaling.canvas(aspect: a)
                if !pictureOff { mpv?.perform { $0.set("vid", "no"); $0.set("vid", "auto") } }
            }
        case .int("track-list/count", _), .int("aid", _), .int("sid", _):
            refreshMPVTracks()
        case .fileLoaded:
            loadedInMPV()
        case .endFile(let failed, let message):
            if failed { fail("This file couldn't be played: \(message)") }
        default:
            break
        }
    }

    private func loadedInMPV() {
        let defaultSub = item.source.subtitles.first(where: \.isDefault)?.id
        let commands = subtitleFiles.enumerated().map { i, file -> [String] in
            let (sub, url) = file
            let select = sub.forced || sub.streamId == defaultSub || (preferSubtitles && i == 0)
            return ["sub-add", url.path, select ? "select" : "auto", sub.title ?? "Subtitles", sub.language ?? ""]
        }
        let wantsChapters = chapters.isEmpty && !isTranscode
        mpv?.perform { [weak self] h in
            for c in commands { h.command(c) }
            let tracks = h.tracks()
            let found = wantsChapters ? h.chapters() : []
            DispatchQueue.main.async {
                guard let self, !self.closed else { return }
                if found.count > 1 { self.chapters = found }
                self.show(tracks)
                self.applyMemoryOnMPV()
                self.updateNowPlaying()
            }
        }
    }

    private var refreshing = false
    /// Reads the tracks on mpv's queue. Several changes at once are read together.
    private func refreshMPVTracks() {
        guard let mpv, !refreshing else { return }
        refreshing = true
        mpv.perform { [weak self] _ in
            DispatchQueue.main.async {
                guard let self else { return }
                self.refreshing = false
                self.mpv?.perform { h in
                    let tracks = h.tracks()
                    DispatchQueue.main.async { if !self.closed { self.show(tracks) } }
                }
            }
        }
    }

    private func show(_ tracks: [MPVHandle.Track]) {
        mpvTracks = tracks
        audio = serverAudio() ?? tracks.filter { $0.type == "audio" }.map { t in
            TrackOption(id: String(t.id), title: [t.title, t.codec.map { Format.codec(PlexCodec.normalize($0)) }].compactMap { $0 }.joined(separator: " · "), selected: t.selected)
        }
        subtitles = tracks.filter { $0.type == "sub" }.map { TrackOption(id: String($0.id), title: $0.title + ($0.external ? " (file)" : ""), selected: $0.selected) }
            + serverSubtitles()
    }

    // MARK: Tracks of a conversion

    /// The file's audio tracks, for a conversion, which carries only one of them.
    private func serverAudio() -> [TrackOption]? {
        guard isTranscode, item.source.audio.count > 1 else { return nil }
        let current = asked.audio ?? item.source.audio.first(where: \.isDefault)?.id ?? item.source.audio.first?.id
        return item.source.audio.map { a in
            let language = a.language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }
            return TrackOption(id: "s:\(a.id)", title: a.title ?? language ?? "Track \(a.id)", selected: a.id == current)
        }
    }

    /// Subtitles inside the file, for a conversion: the server draws the chosen one into the picture.
    private func serverSubtitles() -> [TrackOption] {
        guard isTranscode else { return [] }
        return item.source.subtitles.filter { !$0.external || !$0.isText }.map { s in
            let language = s.language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }
            return TrackOption(id: "b:\(s.id)", title: s.title ?? language ?? "Subtitles", selected: s.id == asked.burn)
        }
    }

    // MARK: Built-in player

    private func startNative() {
        let avItem = AVPlayerItem(url: files[0])
        avItem.preferredForwardBufferDuration = 30
        avItem.textStyleRules = nativeTextStyle()
        let player = AVPlayer(playerItem: avItem)
        player.allowsExternalPlayback = true
        player.appliesMediaSelectionCriteriaAutomatically = true
        avPlayer = player
        PlayerModel.open.insert(ObjectIdentifier(self))
        let layer = AVPlayerLayer(player: player)
        layer.videoGravity = scaling.videoGravity
        avLayer = layer
        if AVPictureInPictureController.isPictureInPictureSupported() {
            let controller = AVPictureInPictureController(playerLayer: layer)
            #if os(iOS)
            controller?.canStartPictureInPictureAutomaticallyFromInline = true
            #endif
            pip = controller
        }
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated {
                // Before the resume point is reached the clock says zero, which isn't where the person was.
                guard let self, self.nativeRunning else { return }
                if !self.isTranscode, let d = self.avPlayer?.currentItem?.duration.seconds, d.isFinite, d > 0, d != self.duration { self.duration = d }
                self.report(time.seconds + self.timeBase)
            }
        }
        // Broken files and lost connections, and stops the system makes by itself (a call, headphones pulled out, the
        // picture-in-picture window's own buttons). The callbacks come from any thread, so the state is read on the main one.
        watching.append(avItem.observe(\.status) { [weak self] _, _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.nativeStatusChanged() } }
        })
        watching.append(player.observe(\.timeControlStatus) { [weak self] _, _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.nativeStateChanged() } }
        })
        let center = NotificationCenter.default
        notes.append(center.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: avItem, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.reachedEnd() }
        })
        notes.append(center.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: avItem, queue: .main) { [weak self] note in
            let why = (note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?.localizedDescription
            MainActor.assumeIsolated { self?.fail("Playback stopped: \(why ?? "the file or the connection gave out.")") }
        })
        let resume = now - timeBase
        // The subtitle file that was showing, else a forced or default one, as mpv would choose it.
        let defaultSub = item.source.subtitles.first(where: { $0.isDefault })?.id
        if let first = subtitleFiles.first(where: { $0.0.streamId == carried?.subtitleFile })
            ?? subtitleFiles.first(where: { $0.0.forced || $0.0.streamId == defaultSub || preferSubtitles }) { loadOverlay(first.0.streamId) }
        Task { [weak self] in
            if resume > 0 { _ = await player.seek(to: CMTime(seconds: resume, preferredTimescale: 600)) }
            await self?.loadNativeTracks()
            await self?.applyMemoryOnNative()
            // Closed meanwhile: a player that starts now would play on with nothing on the screen.
            guard let self, !self.closed else { return }
            if let target = self.pendingSeek {
                await player.seek(to: CMTime(seconds: max(0, target - self.timeBase), preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
                guard !self.closed else { return }
            }
            self.nativeRunning = true
            self.hasPlayed = true
            if !self.paused { player.rate = Float(self.rate) }
            self.updateNowPlaying()
            if self.chapters.isEmpty, !self.isTranscode { await self.loadNativeChapters() }
        }
    }

    private func nativeStatusChanged() {
        guard let avItem = avPlayer?.currentItem, avItem.status == .failed else { return }
        fail("This file couldn't be played: \(avItem.error?.localizedDescription ?? "unknown error")")
    }

    private func nativeStateChanged() {
        guard let player = avPlayer, nativeRunning, !closed, error == nil else { return }
        let waiting = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
        if buffering != waiting { buffering = waiting }
        let stopped = player.timeControlStatus == .paused
        if stopped == paused || ended { return }
        // At the very end the player stops just before it says that it's over.
        if stopped, let d = player.currentItem?.duration.seconds, d.isFinite, d - player.currentTime().seconds < 0.5 { return }
        paused = stopped
        if stopped { stoppedBySystem = Date(); saveProgress(force: true) }
        updateNowPlaying()
        together(stopped ? "pause" : "play")
    }

    private func loadNativeChapters() async {
        guard let asset = avPlayer?.currentItem?.asset,
              let groups = try? await asset.loadChapterMetadataGroups(bestMatchingPreferredLanguages: Locale.preferredLanguages), groups.count > 1 else { return }
        var found: [Chapter] = []
        for g in groups {
            let title = try? await AVMetadataItem.metadataItems(from: g.items, filteredByIdentifier: .commonIdentifierTitle).first?.load(.stringValue)
            found.append(Chapter(title: title, startMs: Int64(g.timeRange.start.seconds * 1000), endMs: Int64(g.timeRange.end.seconds * 1000)))
        }
        if !closed { chapters = found }
    }

    /// Option index → language, for remembering what was picked in the built-in player.
    private var nativeAudioLanguages: [String: String] = [:]
    private var nativeSubtitleLanguages: [String: String] = [:]

    private func applyMemoryOnNative() async {
        guard !appliedMemory, let avItem = avPlayer?.currentItem else { return }
        appliedMemory = true
        guard let memory, carried?.subtitleFile == nil || memory.audioLanguage != nil else { return }
        let asset = avItem.asset
        var audio: [TrackOptionInfo] = []
        var audioOptions: [AVMediaSelectionOption] = []
        if let group = try? await asset.loadMediaSelectionGroup(for: .audible) {
            let current = avItem.currentMediaSelection.selectedMediaOption(in: group)
            audioOptions = group.options
            audio = group.options.enumerated().map { i, o in
                TrackOptionInfo(id: i, language: o.extendedLanguageTag ?? o.locale?.identifier, default: i == 0, selected: o == current)
            }
        }
        var subs: [TrackOptionInfo] = []
        var subOptions: [AVMediaSelectionOption] = []
        if let group = try? await asset.loadMediaSelectionGroup(for: .legible) {
            subOptions = group.options
            subs = group.options.enumerated().map { i, o in
                TrackOptionInfo(id: i, language: o.extendedLanguageTag ?? o.locale?.identifier,
                                forced: o.hasMediaCharacteristic(.containsOnlyForcedSubtitles), text: true)
            }
        }
        // Subtitle files drawn by Siphon count too: they get ids past the file's own options.
        for (sub, _) in subtitleFiles {
            subs.append(TrackOptionInfo(id: 100_000 + sub.streamId, language: sub.language, forced: sub.forced, selected: overlayStreamId == sub.streamId, text: true))
        }
        let pick = TrackPicker.pick(audio: audio, subtitles: subs, memory: memory)
        if let a = pick.audio, audioOptions.indices.contains(a), !(audio.first { $0.id == a }?.selected ?? false) { selectNative(.audible, String(a)) }
        // The file that was showing is up already.
        if carried?.subtitleFile != nil, overlayStreamId == carried?.subtitleFile { return }
        if let s = pick.subtitles {
            if s >= 100_000 { applySubtitle("f:\(s - 100_000)") } else if subOptions.indices.contains(s) { applySubtitle("e:\(s)") }
        } else {
            applySubtitle(nil)
        }
    }

    private func loadNativeTracks() async {
        guard let avItem = avPlayer?.currentItem else { return }
        let asset = avItem.asset
        if let group = try? await asset.loadMediaSelectionGroup(for: .audible) {
            let current = avItem.currentMediaSelection.selectedMediaOption(in: group)
            audio = group.options.enumerated().map { TrackOption(id: String($0.offset), title: $0.element.displayName, selected: $0.element == current) }
            nativeAudioLanguages = Dictionary(uniqueKeysWithValues: group.options.enumerated().compactMap { i, o in
                (o.extendedLanguageTag ?? o.locale?.identifier).map { (String(i), $0) }
            })
        }
        if let fromServer = serverAudio() { audio = fromServer }
        var subs: [TrackOption] = []
        if let group = try? await asset.loadMediaSelectionGroup(for: .legible) {
            let current = avItem.currentMediaSelection.selectedMediaOption(in: group)
            subs = group.options.enumerated().map { TrackOption(id: "e:\($0.offset)", title: $0.element.displayName, selected: $0.element == current && overlayCues == nil) }
            nativeSubtitleLanguages = Dictionary(uniqueKeysWithValues: group.options.enumerated().compactMap { i, o in
                (o.extendedLanguageTag ?? o.locale?.identifier).map { ("e:\(i)", $0) }
            })
        }
        for (sub, _) in subtitleFiles {
            let name = [sub.title, sub.language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }].compactMap { $0 }.first ?? "Subtitles"
            subs.append(TrackOption(id: "f:\(sub.streamId)", title: name + (sub.forced ? " (forced)" : "") + " (file)", selected: overlayStreamId == sub.streamId))
        }
        subtitles = subs + serverSubtitles()
    }

    /// The subtitle style for subtitles inside the file, as AVPlayer understands it (best effort: AVPlayer has no outline width).
    private func nativeTextStyle() -> [AVTextStyleRule] {
        let s = subtitleStyle
        func argb(_ hex: String, _ alpha: Double) -> [Double] {
            let c = ThemeMath.parseHex(hex) ?? RGB(255, 255, 255)
            return [alpha, Double(c.r) / 255, Double(c.g) / 255, Double(c.b) / 255]
        }
        var attrs: [String: Any] = [
            kCMTextMarkupAttribute_RelativeFontSize as String: s.clampedSize,
            kCMTextMarkupAttribute_ForegroundColorARGB as String: argb(s.color, 1),
        ]
        if s.bold { attrs[kCMTextMarkupAttribute_BoldStyle as String] = true }
        switch s.edge {
        case "box": attrs[kCMTextMarkupAttribute_BackgroundColorARGB as String] = argb(s.edgeColor, Double(s.clampedOpacity) / 100)
        case "shadow": attrs[kCMTextMarkupAttribute_CharacterEdgeStyle as String] = kCMTextMarkupCharacterEdgeStyle_DropShadow
        case "none": attrs[kCMTextMarkupAttribute_CharacterEdgeStyle as String] = kCMTextMarkupCharacterEdgeStyle_None
        default: attrs[kCMTextMarkupAttribute_CharacterEdgeStyle as String] = kCMTextMarkupCharacterEdgeStyle_Uniform
        }
        if s.edge == "outline" || s.edge == "shadow" { attrs[kCMTextMarkupAttribute_CharacterBackgroundColorARGB as String] = [0.0, 0.0, 0.0, 0.0] }
        switch s.font {
        case "serif": attrs[kCMTextMarkupAttribute_GenericFontFamilyName as String] = kCMTextMarkupGenericFontName_ProportionalSerif
        case "mono": attrs[kCMTextMarkupAttribute_GenericFontFamilyName as String] = kCMTextMarkupGenericFontName_MonospaceSansSerif
        case "rounded": attrs[kCMTextMarkupAttribute_GenericFontFamilyName as String] = kCMTextMarkupGenericFontName_Casual
        default: attrs[kCMTextMarkupAttribute_GenericFontFamilyName as String] = kCMTextMarkupGenericFontName_ProportionalSansSerif
        }
        return AVTextStyleRule(textMarkupAttributes: attrs).map { [$0] } ?? []
    }

    private func selectNative(_ characteristic: AVMediaCharacteristic, _ id: String?) {
        guard let avItem = avPlayer?.currentItem else { return }
        Task {
            guard let group = try? await avItem.asset.loadMediaSelectionGroup(for: characteristic) else { return }
            let option = id.flatMap(Int.init).flatMap { group.options.indices.contains($0) ? group.options[$0] : nil }
            avItem.select(option, in: group)
            await loadNativeTracks()
        }
    }

    // MARK: Lock screen and Control Center

    private func setupRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        remote.on(c.playCommand) { [weak self] in self?.play() }
        remote.on(c.pauseCommand) { [weak self] in self?.pause() }
        remote.on(c.togglePlayPauseCommand) { [weak self] in self?.togglePause() }
        c.skipForwardCommand.preferredIntervals = [10]
        c.skipBackwardCommand.preferredIntervals = [10]
        remote.on(c.skipForwardCommand) { [weak self] in self?.skip(10) }
        remote.on(c.skipBackwardCommand) { [weak self] in self?.skip(-10) }
        remote.onSeek { [weak self] t in self?.seek(to: t) }
    }

    private func loadArtwork(_ file: URL) async {
        guard let image = await ImageCache.shared.load(file: file), !closed else { return }
        artwork = Self.lockScreenArtwork(image)
        updateNowPlaying()
    }

    /// The system asks for the picture on a thread of its own, so nothing here may belong to the main actor.
    nonisolated static func lockScreenArtwork(_ image: PlatformImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }

    private func updateNowPlaying() {
        guard started, !closed else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: item.isEpisode ? (item.episodeLabel.map { "\($0) · \(item.title)" } ?? item.title) : item.title,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: now,
            MPNowPlayingInfoPropertyPlaybackRate: paused ? 0.0 : rate,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.video.rawValue,
        ]
        if let show = item.showTitle { info[MPMediaItemPropertyArtist] = show }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        #if os(macOS)
        MPNowPlayingInfoCenter.default().playbackState = paused ? .paused : .playing
        #endif
    }
}

/// Reads mpv's events on its queue and hands property changes to the main thread.
final class MPVEventPump: @unchecked Sendable {
    enum Change {
        case double(String, Double)
        case flag(String, Bool)
        case int(String, Int64)
        case fileLoaded
        case endFile(failed: Bool, message: String)
    }

    private let handle: MPVHandle
    private let deliver: (Change) -> Void

    init(handle: MPVHandle, deliver: @escaping (Change) -> Void) {
        self.handle = handle
        self.deliver = deliver
    }

    deinit {
        // mpv must not call into a pump that's gone, however this one went.
        if let m = handle.mpv { mpv_set_wakeup_callback(m, nil, nil) }
    }

    func attach() {
        guard let m = handle.mpv else { return }
        mpv_set_wakeup_callback(m, { ctx in
            guard let ctx else { return }
            Unmanaged<MPVEventPump>.fromOpaque(ctx).takeUnretainedValue().drain()
        }, Unmanaged.passUnretained(self).toOpaque())
    }

    private func drain() {
        handle.queue.async { [self] in
            guard let m = handle.mpv else { return }
            var changes: [Change] = []
            while true {
                guard let ev = mpv_wait_event(m, 0) else { break }
                let id = ev.pointee.event_id
                if id == MPV_EVENT_NONE { break }
                if id == MPV_EVENT_SHUTDOWN { break }
                if id == MPV_EVENT_FILE_LOADED { changes.append(.fileLoaded) }
                if id == MPV_EVENT_END_FILE, let data = ev.pointee.data {
                    let end = data.assumingMemoryBound(to: mpv_event_end_file.self).pointee
                    if end.reason == MPV_END_FILE_REASON_ERROR {
                        changes.append(.endFile(failed: true, message: String(cString: mpv_error_string(end.error))))
                    }
                }
                if id == MPV_EVENT_PROPERTY_CHANGE, let data = ev.pointee.data {
                    let p = data.assumingMemoryBound(to: mpv_event_property.self).pointee
                    guard let raw = p.data, let cname = p.name else { continue }
                    let name = String(cString: cname)
                    switch p.format {
                    case MPV_FORMAT_DOUBLE: changes.append(.double(name, raw.assumingMemoryBound(to: Double.self).pointee))
                    case MPV_FORMAT_FLAG: changes.append(.flag(name, raw.assumingMemoryBound(to: Int32.self).pointee != 0))
                    case MPV_FORMAT_INT64: changes.append(.int(name, raw.assumingMemoryBound(to: Int64.self).pointee))
                    default: break
                    }
                }
            }
            guard !changes.isEmpty else { return }
            let deliver = self.deliver
            DispatchQueue.main.async { for c in changes { deliver(c) } }
        }
    }
}
