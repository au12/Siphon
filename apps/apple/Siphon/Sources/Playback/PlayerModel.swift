import Foundation
import AVFoundation
import AVKit
import MediaPlayer
import Observation
import Libmpv
import SiphonCore

struct TrackOption: Identifiable, Hashable {
    var id: String
    var title: String
    var selected: Bool
}

/// One playback of a downloaded item, on mpv or the built-in player, behind one set of controls.
@MainActor
@Observable
final class PlayerModel {
    let record: DownloadRecord
    let engine: String
    let files: [URL]
    let subtitleFiles: [(LocalSubtitle, URL)]

    var position: Double = 0
    var duration: Double
    var paused = false
    var buffering = false
    var ended = false
    var error: String?
    var speed: Double = 1
    var fill = false
    var audio: [TrackOption] = []
    var subtitles: [TrackOption] = []
    /// How subtitles look (set before start).
    var subtitleStyle = SubtitleStyle()
    /// Subtitle timing offset; positive shows them later.
    private(set) var subtitleDelayMs = 0
    /// A sidecar subtitle file drawn by Siphon over the built-in player (AVPlayer can't load sidecar files).
    private(set) var overlayCues: [SubtitleCue]?
    private var overlayStreamId: Int?
    /// Turn on the first subtitle file even if it isn't the default (screenshot runs).
    var preferSubtitles = false

    let host = MPVHostView()
    private(set) var avPlayer: AVPlayer?
    var avLayer: AVPlayerLayer?
    private var pip: AVPictureInPictureController?
    private var mpv: MPVHandle?
    private var pump: MPVEventPump?
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    private var lastSaved = Date.distantPast
    private var started = false
    private let onProgress: (Int64, Int64) -> Void

    init(record: DownloadRecord, files: [URL], subtitles: [(LocalSubtitle, URL)], engine: String, onProgress: @escaping (Int64, Int64) -> Void) {
        self.record = record
        self.files = files
        self.subtitleFiles = subtitles
        self.engine = engine
        self.duration = Double(record.source.durationMs) / 1000
        self.onProgress = onProgress
    }

    /// Where to start: the resume point unless it's nearly the end.
    var startAt: Double {
        let offset = Double(record.viewOffsetMs) / 1000
        return offset > 20 && (duration <= 0 || offset < duration * 0.95) ? offset : 0
    }

    func start(style: SubtitleStyle) {
        guard !started else { return }
        started = true
        subtitleStyle = style
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        #endif
        if engine == "native" { startNative() } else { startMPV() }
        setupRemoteCommands()
    }

    // MARK: Controls

    func togglePause() { paused ? play() : pause() }

    func play() {
        if ended { seek(to: 0) }
        ended = false
        paused = false
        if let avPlayer { avPlayer.rate = Float(speed) } else { mpv?.set("pause", "no") }
        updateNowPlaying()
    }

    func pause() {
        paused = true
        if let avPlayer { avPlayer.pause() } else { mpv?.set("pause", "yes") }
        saveProgress(force: true)
        updateNowPlaying()
    }

    func seek(to seconds: Double) {
        let t = max(0, min(seconds, duration > 0 ? duration - 1 : seconds))
        position = t
        if let avPlayer {
            avPlayer.seek(to: CMTime(seconds: t, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        } else {
            mpv?.command(["seek", String(format: "%.3f", t), "absolute"])
        }
        updateNowPlaying()
    }

    func skip(_ delta: Double) { seek(to: position + delta) }

    func setSpeed(_ s: Double) {
        speed = s
        if let avPlayer { if !paused { avPlayer.rate = Float(s) } } else { mpv?.set("speed", String(s)) }
    }

    func selectAudio(_ id: String) {
        if engine == "native" { selectNative(.audible, id) } else { mpv?.set("aid", id); refreshMPVTracks() }
    }

    func selectSubtitle(_ id: String?) {
        guard engine == "native" else { mpv?.set("sid", id ?? "no"); refreshMPVTracks(); return }
        if let id, id.hasPrefix("f:"), let streamId = Int(id.dropFirst(2)) {
            selectNative(.legible, nil)
            loadOverlay(streamId)
        } else {
            overlayCues = nil
            overlayStreamId = nil
            selectNative(.legible, id.map { String($0.dropFirst(2)) })
        }
    }

    /// Moves subtitles earlier (negative) or later (positive), on either player.
    func setSubtitleDelay(_ ms: Int) {
        subtitleDelayMs = max(-60_000, min(60_000, ms))
        mpv?.set("sub-delay", String(format: "%.3f", Double(subtitleDelayMs) / 1000))
    }

    /// The overlay text at the playhead, or "".
    func overlayText() -> String {
        guard let cues = overlayCues else { return "" }
        let t = avPlayer?.currentTime().seconds ?? position
        return SubtitleCues.activeText(cues, timeMs: Int64((t.isFinite ? t : position) * 1000), delayMs: Int64(subtitleDelayMs))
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

    /// The marker the playhead is in, for the Skip button.
    var currentMarker: Marker? {
        let ms = Int64(position * 1000)
        return record.source.markers.first { ($0.type == "intro" || $0.type == "credits") && ms >= $0.startMs && ms < $0.endMs - 1000 }
    }

    func close() {
        saveProgress(force: true)
        if let timeObserver, let avPlayer { avPlayer.removeTimeObserver(timeObserver) }
        timeObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        avPlayer?.pause()
        avPlayer = nil
        pip = nil
        if let h = mpv {
            let p = pump
            mpv = nil
            pump = nil
            // The pump must outlive mpv's wakeup callback, which destroy() removes.
            h.queue.async { h.destroy(); _ = p }
        }
        clearRemoteCommands()
    }

    func saveProgress(force: Bool = false) {
        guard force || Date().timeIntervalSince(lastSaved) > 10, duration > 0 else { return }
        lastSaved = Date()
        onProgress(Int64(position * 1000), Int64(duration * 1000))
    }

    func appDidEnterBackground() {
        // mpv keeps playing sound; it draws again when we return.
        if engine == "mpv" { mpv?.set("vid", "no") }
    }

    func appWillEnterForeground() {
        if engine == "mpv" { mpv?.set("vid", "auto") }
    }

    // MARK: mpv

    private func startMPV() {
        let hdr = Device.hasHDRDisplay
        var opts: [(String, String)] = [
            ("vo", "gpu-next"), ("gpu-api", "vulkan"), ("gpu-context", "moltenvk"), ("hwdec", "videotoolbox"),
            ("video-rotate", "no"), ("keep-open", "yes"), ("idle", "yes"), ("config", "no"), ("terminal", "no"),
            ("input-default-bindings", "no"), ("input-vo-keyboard", "no"), ("osc", "no"), ("load-scripts", "no"),
            ("sub-auto", "no"), ("subs-fallback", "yes"), ("subs-match-os-language", "yes"),
            ("target-colorspace-hint", hdr ? "yes" : "no"), ("demuxer-max-bytes", "150MiB"), ("cache", "yes"),
        ]
        opts += subtitleStyle.mpvOptions
        switch subtitleStyle.font {
        case "serif": opts.append(("sub-font", "Georgia"))
        case "rounded": opts.append(("sub-font", "Arial Rounded MT Bold"))
        case "mono": opts.append(("sub-font", "Menlo"))
        default: break
        }
        if startAt > 0 { opts.append(("start", String(format: "%.1f", startAt))) }
        guard let h = MPVHandle(options: opts, wid: host.metalLayer) else {
            error = "The player couldn't start."
            return
        }
        mpv = h
        for (name, format) in [("time-pos", MPV_FORMAT_DOUBLE), ("duration", MPV_FORMAT_DOUBLE), ("pause", MPV_FORMAT_FLAG),
                               ("paused-for-cache", MPV_FORMAT_FLAG), ("eof-reached", MPV_FORMAT_FLAG), ("track-list/count", MPV_FORMAT_INT64),
                               ("aid", MPV_FORMAT_INT64), ("sid", MPV_FORMAT_INT64)] {
            h.observe(name, format)
        }
        let pump = MPVEventPump(handle: h) { [weak self] change in
            MainActor.assumeIsolated { self?.apply(change) }
        }
        self.pump = pump
        pump.attach()
        let target = files.count == 1 ? files[0].path : "edl://" + files.map { "%\($0.path.utf8.count)%\($0.path)" }.joined(separator: ";")
        h.command(["loadfile", target, "replace"])
    }

    private func apply(_ change: MPVEventPump.Change) {
        switch change {
        case .double("time-pos", let v):
            position = v
            saveProgress()
        case .double("duration", let v) where v > 0:
            duration = v
        case .flag("pause", let v):
            paused = v
        case .flag("paused-for-cache", let v):
            buffering = v
        case .flag("eof-reached", let v):
            if v { ended = true; paused = true; saveProgress(force: true) }
        case .int("track-list/count", _), .int("aid", _), .int("sid", _):
            refreshMPVTracks()
        case .fileLoaded:
            let defaultSub = record.source.subtitles.first(where: \.isDefault)?.id
            for (i, (sub, url)) in subtitleFiles.enumerated() {
                let select = sub.forced || sub.streamId == defaultSub || (preferSubtitles && i == 0)
                mpv?.command(["sub-add", url.path, select ? "select" : "auto", sub.title ?? "Subtitles", sub.language ?? ""])
            }
            refreshMPVTracks()
            updateNowPlaying()
        case .endFile(let failed, let message):
            if failed { error = "This file couldn't be played: \(message)" }
        default:
            break
        }
    }

    private func refreshMPVTracks() {
        guard let mpv else { return }
        let tracks = mpv.tracks()
        audio = tracks.filter { $0.type == "audio" }.map { t in
            TrackOption(id: String(t.id), title: [t.title, t.codec.map { Format.codec(PlexCodec.normalize($0)) }].compactMap { $0 }.joined(separator: " · "), selected: t.selected)
        }
        subtitles = tracks.filter { $0.type == "sub" }.map { TrackOption(id: String($0.id), title: $0.title + ($0.external ? " (file)" : ""), selected: $0.selected) }
    }

    // MARK: Built-in player

    private func startNative() {
        let item = AVPlayerItem(url: files[0])
        item.preferredForwardBufferDuration = 30
        item.textStyleRules = nativeTextStyle()
        let player = AVPlayer(playerItem: item)
        player.allowsExternalPlayback = true
        player.appliesMediaSelectionCriteriaAutomatically = true
        avPlayer = player
        let layer = AVPlayerLayer(player: player)
        layer.videoGravity = .resizeAspect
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
                guard let self else { return }
                self.position = time.seconds.isFinite ? time.seconds : 0
                if let d = player.currentItem?.duration.seconds, d.isFinite, d > 0 { self.duration = d }
                self.buffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
                self.saveProgress()
            }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.ended = true
                self?.paused = true
                self?.saveProgress(force: true)
            }
        }
        let resume = startAt
        // A forced or default sidecar file shows from the start, as mpv would choose it.
        let defaultSub = record.source.subtitles.first(where: \.isDefault)?.id
        if let first = subtitleFiles.first(where: { $0.0.forced || $0.0.streamId == defaultSub || preferSubtitles }) { loadOverlay(first.0.streamId) }
        Task {
            if resume > 0 { _ = await player.seek(to: CMTime(seconds: resume, preferredTimescale: 600)) }
            await loadNativeTracks()
            player.play()
            updateNowPlaying()
        }
    }

    private func loadNativeTracks() async {
        guard let item = avPlayer?.currentItem else { return }
        let asset = item.asset
        if let group = try? await asset.loadMediaSelectionGroup(for: .audible) {
            let current = item.currentMediaSelection.selectedMediaOption(in: group)
            audio = group.options.enumerated().map { TrackOption(id: String($0.offset), title: $0.element.displayName, selected: $0.element == current) }
        }
        var subs: [TrackOption] = []
        if let group = try? await asset.loadMediaSelectionGroup(for: .legible) {
            let current = item.currentMediaSelection.selectedMediaOption(in: group)
            subs = group.options.enumerated().map { TrackOption(id: "e:\($0.offset)", title: $0.element.displayName, selected: $0.element == current && overlayCues == nil) }
        }
        for (sub, _) in subtitleFiles {
            let name = [sub.title, sub.language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }].compactMap { $0 }.first ?? "Subtitles"
            subs.append(TrackOption(id: "f:\(sub.streamId)", title: name + (sub.forced ? " (forced)" : "") + " (file)", selected: overlayStreamId == sub.streamId))
        }
        subtitles = subs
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
        guard let item = avPlayer?.currentItem else { return }
        Task {
            guard let group = try? await item.asset.loadMediaSelectionGroup(for: characteristic) else { return }
            let option = id.flatMap(Int.init).flatMap { group.options.indices.contains($0) ? group.options[$0] : nil }
            item.select(option, in: group)
            await loadNativeTracks()
        }
    }

    // MARK: Lock screen and Control Center

    private func setupRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in Task { @MainActor in self?.play() }; return .success }
        c.pauseCommand.addTarget { [weak self] _ in Task { @MainActor in self?.pause() }; return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in Task { @MainActor in self?.togglePause() }; return .success }
        c.skipForwardCommand.preferredIntervals = [10]
        c.skipBackwardCommand.preferredIntervals = [10]
        c.skipForwardCommand.addTarget { [weak self] _ in Task { @MainActor in self?.skip(10) }; return .success }
        c.skipBackwardCommand.addTarget { [weak self] _ in Task { @MainActor in self?.skip(-10) }; return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            Task { @MainActor in self?.seek(to: t) }
            return .success
        }
    }

    private func clearRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        for cmd in [c.playCommand, c.pauseCommand, c.togglePlayPauseCommand, c.skipForwardCommand, c.skipBackwardCommand, c.changePlaybackPositionCommand] {
            cmd.removeTarget(nil)
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    private func updateNowPlaying() {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: record.isEpisode ? (record.episodeLabel.map { "\($0) · \(record.title)" } ?? record.title) : record.title,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: paused ? 0.0 : speed,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.video.rawValue,
        ]
        if let show = record.showTitle { info[MPMediaItemPropertyArtist] = show }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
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
