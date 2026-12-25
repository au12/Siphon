import Foundation
import QuartzCore
import Metal
import Libmpv
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// A small, safe wrapper over one libmpv instance. The video player makes every call after the first on `queue`: mpv can
/// take a moment to answer (a slow server, a decoder starting), and the main thread must never wait for it.
final class MPVHandle: @unchecked Sendable {
    private(set) var mpv: OpaquePointer?
    let queue = DispatchQueue(label: "siphon.mpv", qos: .userInitiated)

    /// A Mac running in a virtual machine has a graphics driver without argument encoders, and MoltenVK ends the app
    /// when it asks for one. Told not to use them, it draws there too.
    private static let graphicsReady: Void = {
        #if os(macOS)
        if let gpu = MTLCreateSystemDefaultDevice(), gpu.name.localizedCaseInsensitiveContains("paravirtual") {
            setenv("MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS", "0", 0)
        }
        #elseif targetEnvironment(simulator) && arch(x86_64)
        // The simulator on a virtual Intel Mac draws through the same driver.
        setenv("MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS", "0", 0)
        #endif
    }()

    init?(options: [(String, String)], wid: CAMetalLayer? = nil) {
        if wid != nil { Self.graphicsReady }
        guard let m = mpv_create() else { return nil }
        mpv = m
        for (k, v) in options {
            // mpv 0.39 renamed a few subtitle options; an older libmpv refuses the new name, so try the old one.
            if mpv_set_option_string(m, k, v) < 0, let legacy = SubtitleStyle.legacyNames[k] { mpv_set_option_string(m, legacy, v) }
        }
        if let wid {
            var layer = wid
            mpv_set_option(m, "wid", MPV_FORMAT_INT64, &layer)
        }
        guard mpv_initialize(m) >= 0 else {
            mpv_terminate_destroy(m)
            mpv = nil
            return nil
        }
    }

    deinit { destroy() }

    /// Runs on mpv's own queue, in order; nothing happens once it's closed.
    func perform(_ work: @escaping (MPVHandle) -> Void) {
        queue.async { [self] in if mpv != nil { work(self) } }
    }

    func destroy() {
        guard let m = mpv else { return }
        mpv = nil
        mpv_set_wakeup_callback(m, nil, nil)
        mpv_terminate_destroy(m)
    }

    @discardableResult
    func command(_ args: [String]) -> Int32 {
        guard let m = mpv else { return -1 }
        var cargs: [UnsafePointer<CChar>?] = args.map { UnsafePointer(strdup($0)) }
        cargs.append(nil)
        defer { for p in cargs where p != nil { free(UnsafeMutablePointer(mutating: p)) } }
        return cargs.withUnsafeMutableBufferPointer { mpv_command(m, $0.baseAddress) }
    }

    func set(_ name: String, _ value: String) {
        guard let m = mpv else { return }
        mpv_set_property_string(m, name, value)
    }

    func string(_ name: String) -> String? {
        guard let m = mpv, let c = mpv_get_property_string(m, name) else { return nil }
        defer { mpv_free(c) }
        return String(cString: c)
    }

    func double(_ name: String) -> Double? {
        guard let m = mpv else { return nil }
        var v = Double()
        return mpv_get_property(m, name, MPV_FORMAT_DOUBLE, &v) >= 0 ? v : nil
    }

    func int(_ name: String) -> Int? {
        guard let m = mpv else { return nil }
        var v = Int64()
        return mpv_get_property(m, name, MPV_FORMAT_INT64, &v) >= 0 ? Int(v) : nil
    }

    func flag(_ name: String) -> Bool {
        guard let m = mpv else { return false }
        var v = Int32()
        return mpv_get_property(m, name, MPV_FORMAT_FLAG, &v) >= 0 && v != 0
    }

    func observe(_ name: String, _ format: mpv_format) {
        guard let m = mpv else { return }
        mpv_observe_property(m, 0, name, format)
    }

    struct Track: Identifiable, Hashable {
        var id: Int
        var type: String
        var title: String
        var lang: String?
        var codec: String?
        var selected: Bool
        var external: Bool
        var forced = false
        var isDefault = false
        var channels: Int?
        /// The path of a subtitle file added while playing.
        var file: String?

        /// Picture subtitles (Blu-ray PGS, DVD VobSub, DVB) can't be restyled or searched like text ones.
        var isTextSubtitle: Bool {
            !["hdmv_pgs_subtitle", "pgs", "dvd_subtitle", "dvdsub", "vobsub", "dvb_subtitle", "xsub"].contains(codec ?? "")
        }
    }

    func tracks() -> [Track] {
        let n = int("track-list/count") ?? 0
        return (0..<n).compactMap { i in
            guard let id = int("track-list/\(i)/id"), let type = string("track-list/\(i)/type") else { return nil }
            let lang = string("track-list/\(i)/lang")
            let title = string("track-list/\(i)/title")
            let codec = string("track-list/\(i)/codec")
            let name = [title, lang.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }].compactMap { $0 }.first ?? "Track \(id)"
            return Track(id: id, type: type, title: name, lang: lang, codec: codec, selected: flag("track-list/\(i)/selected"),
                         external: flag("track-list/\(i)/external"), forced: flag("track-list/\(i)/forced"),
                         isDefault: flag("track-list/\(i)/default"), channels: int("track-list/\(i)/demux-channel-count"),
                         file: string("track-list/\(i)/external-filename"))
        }
    }
}

/// Opens a file in a headless mpv and decodes a little at 2 %, 50 % and 95 %: the check behind "Ready".
enum MPVProbe {
    /// `inconclusive`: the check ran out of time (a busy device) rather than finding a fault in the file.
    struct Outcome { var ok: Bool; var detail: String; var duration: Double; var inconclusive = false }

    static func run(_ files: [URL], expectVideo: Bool, expectAudio: Bool) async -> Outcome {
        await withCheckedContinuation { cont in
            DispatchQueue.global(qos: .utility).async {
                cont.resume(returning: runSync(files, expectVideo: expectVideo, expectAudio: expectAudio))
            }
        }
    }

    private static func runSync(_ files: [URL], expectVideo: Bool, expectAudio: Bool) -> Outcome {
        guard let h = MPVHandle(options: [("vo", "null"), ("ao", "null"), ("hwdec", "no"), ("config", "no"), ("terminal", "no"),
                                          ("load-scripts", "no"), ("sub-auto", "no"), ("keep-open", "yes"), ("pause", "yes"),
                                          ("idle", "yes"), ("cache", "no"), ("msg-level", "all=error")]) else {
            return Outcome(ok: false, detail: "mpv couldn't start", duration: 0, inconclusive: true)
        }
        defer { h.destroy() }
        guard let m = h.mpv else { return Outcome(ok: false, detail: "mpv couldn't start", duration: 0, inconclusive: true) }
        mpv_request_log_messages(m, "error")
        let target = files.count == 1 ? files[0].path : "edl://" + files.map { "%\($0.path.utf8.count)%\($0.path)" }.joined(separator: ";")
        h.command(["loadfile", target, "replace"])

        var decodeErrors = 0
        func wait(for wanted: mpv_event_id, timeout: Double) -> (Bool, String?) {
            let deadline = Date().addingTimeInterval(timeout)
            while Date() < deadline {
                guard let ev = mpv_wait_event(m, 0.25) else { continue }
                let id = ev.pointee.event_id
                if id == wanted { return (true, nil) }
                if id == MPV_EVENT_END_FILE, let data = ev.pointee.data {
                    let end = data.assumingMemoryBound(to: mpv_event_end_file.self).pointee
                    if end.reason == MPV_END_FILE_REASON_ERROR {
                        return (false, String(cString: mpv_error_string(end.error)))
                    }
                }
                if id == MPV_EVENT_LOG_MESSAGE, let data = ev.pointee.data {
                    let msg = data.assumingMemoryBound(to: mpv_event_log_message.self).pointee
                    let text = msg.text.map { String(cString: $0) } ?? ""
                    if text.localizedCaseInsensitiveContains("error") { decodeErrors += 1 }
                }
                if id == MPV_EVENT_SHUTDOWN { return (false, "mpv stopped") }
            }
            return (false, "timed out")
        }

        let (loaded, why) = wait(for: MPV_EVENT_FILE_LOADED, timeout: 20)
        guard loaded else {
            return Outcome(ok: false, detail: "mpv couldn't open the file: \(why ?? "?")", duration: 0, inconclusive: why == "timed out")
        }
        let duration = h.double("duration") ?? 0
        let tracks = h.tracks()
        if expectVideo && !tracks.contains(where: { $0.type == "video" }) { return Outcome(ok: false, detail: "No video track", duration: duration) }
        if expectAudio && !tracks.contains(where: { $0.type == "audio" }) { return Outcome(ok: false, detail: "No audio track", duration: duration) }
        guard duration > 0 else { return Outcome(ok: false, detail: "The file reports no length", duration: 0) }

        for fraction in [0.02, 0.5, 0.95] {
            h.command(["seek", String(format: "%.2f", fraction * 100), "absolute-percent"])
            let (restarted, err) = wait(for: MPV_EVENT_PLAYBACK_RESTART, timeout: 15)
            guard restarted else {
                return Outcome(ok: false, detail: "Seeking to \(Int(fraction * 100)) % failed: \(err ?? "?")", duration: duration, inconclusive: err == "timed out")
            }
            let start = h.double("time-pos") ?? 0
            h.set("pause", "no")
            let deadline = Date().addingTimeInterval(8)
            var advanced = false
            while Date() < deadline {
                _ = mpv_wait_event(m, 0.1)
                if let t = h.double("time-pos"), t > start + 0.25 { advanced = true; break }
                if h.flag("eof-reached") { advanced = true; break }
            }
            h.set("pause", "yes")
            guard advanced else { return Outcome(ok: false, detail: "Playback stalled at \(Int(fraction * 100)) %", duration: duration, inconclusive: true) }
            if expectVideo, (h.int("video-params/w") ?? 0) <= 0 {
                return Outcome(ok: false, detail: "No picture decoded at \(Int(fraction * 100)) %", duration: duration)
            }
        }
        if decodeErrors > 25 { return Outcome(ok: false, detail: "\(decodeErrors) decoding errors", duration: duration) }
        return Outcome(ok: true, detail: "Decoded at 2 %, 50 % and 95 % in mpv", duration: duration)
    }
}

/// The layer mpv draws into. Works around MoltenVK briefly setting a 1x1 drawable, and enables EDR from any thread.
final class MPVMetalLayer: CAMetalLayer {
    override var drawableSize: CGSize {
        get { super.drawableSize }
        set { if Int(newValue.width) > 1 && Int(newValue.height) > 1 { super.drawableSize = newValue } }
    }

    /// Set from mpv's video thread, but only the main thread may change it. Never wait for the main thread here: it may
    /// be asking mpv something, which mpv answers only once its video is set up, and the two would wait for good.
    override var wantsExtendedDynamicRangeContent: Bool {
        get { super.wantsExtendedDynamicRangeContent }
        set {
            if Thread.isMainThread { super.wantsExtendedDynamicRangeContent = newValue } else {
                DispatchQueue.main.async { self.wantsExtendedDynamicRangeContent = newValue }
            }
        }
    }
}

#if os(iOS)
/// Hosts mpv's layer. The layer keeps the picture's own shape at a fixed size (`canvas`), because MPVKit's mpv reads
/// its size only when a video starts: resizing it mid-play (turning an iPad from portrait to landscape) left mpv
/// drawing the old size into the new one. Instead the layer is scaled and centred to fit, fill or stretch the view,
/// which follows rotation and window changes by itself.
final class MPVHostView: UIView {
    let metalLayer = MPVMetalLayer()
    /// The picture's shape at the screen's size, in points. Set before mpv starts.
    var canvas = VideoScaling.canvas(aspect: 16.0 / 9.0) { didSet { applyCanvas(); setNeedsLayout() } }
    var scaling: VideoScaling = .fit { didSet { setNeedsLayout() } }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        clipsToBounds = true
        metalLayer.framebufferOnly = true
        metalLayer.backgroundColor = UIColor.black.cgColor
        layer.addSublayer(metalLayer)
        applyCanvas()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func applyCanvas() {
        CATransaction.begin(); CATransaction.setDisableActions(true)
        let scale = UIScreen.main.nativeScale
        metalLayer.contentsScale = scale
        metalLayer.bounds = CGRect(origin: .zero, size: canvas)
        metalLayer.drawableSize = CGSize(width: canvas.width * scale, height: canvas.height * scale)
        CATransaction.commit()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin(); CATransaction.setDisableActions(true)
        let (sx, sy) = scaling.scale(canvas: canvas, into: bounds.size)
        metalLayer.position = CGPoint(x: bounds.midX, y: bounds.midY)
        metalLayer.transform = CATransform3DMakeScale(sx, sy, 1)
        CATransaction.commit()
        if bounds.size != loggedSize || scaling != loggedScaling, bounds.width > 0 {
            loggedSize = bounds.size; loggedScaling = scaling
            let f = metalLayer.frame
            Log.info(String(format: "Player: view %.0f×%.0f, picture %.0f×%.0f at %.0f,%.0f (%@)",
                            bounds.width, bounds.height, f.width, f.height, f.minX, f.minY, scaling.label))
        }
    }
    private var loggedSize = CGSize.zero
    private var loggedScaling = VideoScaling.fit

}
#else
final class MPVHostView: NSView {
    let metalLayer = MPVMetalLayer()
    var canvas = VideoScaling.canvas(aspect: 16.0 / 9.0) { didSet { applyCanvas(); needsLayout = true } }
    var scaling: VideoScaling = .fit { didSet { needsLayout = true } }

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.backgroundColor = NSColor.black.cgColor
        layer?.masksToBounds = true
        metalLayer.framebufferOnly = true
        metalLayer.backgroundColor = NSColor.black.cgColor
        layer?.addSublayer(metalLayer)
        applyCanvas()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func applyCanvas() {
        CATransaction.begin(); CATransaction.setDisableActions(true)
        let scale = NSScreen.main?.backingScaleFactor ?? 2
        metalLayer.contentsScale = scale
        metalLayer.bounds = CGRect(origin: .zero, size: canvas)
        metalLayer.drawableSize = CGSize(width: canvas.width * scale, height: canvas.height * scale)
        CATransaction.commit()
    }

    override func layout() {
        super.layout()
        CATransaction.begin(); CATransaction.setDisableActions(true)
        let (sx, sy) = scaling.scale(canvas: canvas, into: bounds.size)
        metalLayer.position = CGPoint(x: bounds.midX, y: bounds.midY)
        metalLayer.transform = CATransform3DMakeScale(sx, sy, 1)
        CATransaction.commit()
        if bounds.size != loggedSize || scaling != loggedScaling, bounds.width > 0 {
            loggedSize = bounds.size; loggedScaling = scaling
            let f = metalLayer.frame
            Log.info(String(format: "Player: view %.0f×%.0f, picture %.0f×%.0f at %.0f,%.0f (%@)",
                            bounds.width, bounds.height, f.width, f.height, f.minX, f.minY, scaling.label))
        }
    }
    private var loggedSize = CGSize.zero
    private var loggedScaling = VideoScaling.fit

}
#endif

extension MPVHandle {
    /// The chapters inside the file, for a title Plex has none for.
    func chapters() -> [Chapter] {
        let n = int("chapter-list/count") ?? 0
        let starts = (0..<n).map { Int64((double("chapter-list/\($0)/time") ?? 0) * 1000) }
        let end = Int64((double("duration") ?? 0) * 1000)
        return starts.enumerated().map { i, start in
            Chapter(title: string("chapter-list/\(i)/title"), startMs: start, endMs: i + 1 < n ? starts[i + 1] : max(end, start))
        }
    }

    /// What mpv is doing right now, for Playback info.
    func facts() -> [(String, String)] {
        var out: [(String, String)] = []
        if let codec = string("video-codec") {
            let decoder = string("hwdec-current") ?? "no"
            out.append(("Video", codec))
            out.append(("Decoding", decoder == "no" || decoder.isEmpty ? "Software" : "Hardware (\(decoder))"))
        }
        if let w = int("video-params/w"), let h = int("video-params/h") {
            let fps = double("container-fps").map { " at " + String(format: "%.3g", $0) + " fps" } ?? ""
            out.append(("Picture", "\(w) × \(h)\(fps)"))
        }
        if let gamma = string("video-params/gamma") { out.append(("Range", gamma == "pq" ? "HDR (PQ)" : gamma == "hlg" ? "HDR (HLG)" : "SDR")) }
        if let codec = string("audio-codec-name") {
            out.append(("Audio", [codec.uppercased(), string("audio-params/hr-channels")].compactMap { $0 }.joined(separator: " · ")))
        }
        let rate = (double("video-bitrate") ?? 0) + (double("audio-bitrate") ?? 0)
        if rate > 0 { out.append(("Bitrate now", String(format: "%.1f Mbps", rate / 1_000_000))) }
        out.append(("Dropped frames", "\((int("frame-drop-count") ?? 0) + (int("decoder-frame-drop-count") ?? 0))"))
        if let ahead = double("demuxer-cache-duration") { out.append(("Loaded ahead", String(format: "%.0f s", ahead))) }
        return out
    }
}
