import Foundation

/// Can one player show this file properly on this device, and if not, why.
public struct EngineVerdict: Codable, Hashable, Sendable {
    public var engine: String
    public var playable: Bool
    /// "hardware", "software" or "none".
    public var decode: String
    public var issues: [String]
    public var notes: [String]
}

/// What Siphon will do for one download: take the file as it is, have Plex remux or convert it, or nothing.
public struct DownloadPlan: Codable, Hashable, Sendable {
    public enum Kind: String, Codable, Sendable { case original, remux, convert, unavailable }
    public var kind: Kind
    public var container: String?
    public var videoCodec: String?
    public var width: Int?
    public var height: Int?
    public var videoKbps: Int?
    public var hdr: Bool?
    public var audioCodec: String?
    public var audioChannels: Int?
    public var audioKbps: Int?
    public var audioCopy: Bool?
    public var bytes: Int64
    public var exact: Bool
    /// The player that will play an original download (nil for conversions until the file exists).
    public var engine: String?
    public var reasons: [String]
    public var warning: Bool

    public var needsServer: Bool { kind == .remux || kind == .convert }

    public init(kind: Kind, container: String? = nil, videoCodec: String? = nil, width: Int? = nil, height: Int? = nil,
                videoKbps: Int? = nil, hdr: Bool? = nil, audioCodec: String? = nil, audioChannels: Int? = nil,
                audioKbps: Int? = nil, audioCopy: Bool? = nil, bytes: Int64, exact: Bool, engine: String?,
                reasons: [String], warning: Bool) {
        self.kind = kind; self.container = container; self.videoCodec = videoCodec; self.width = width; self.height = height
        self.videoKbps = videoKbps; self.hdr = hdr; self.audioCodec = audioCodec; self.audioChannels = audioChannels
        self.audioKbps = audioKbps; self.audioCopy = audioCopy; self.bytes = bytes; self.exact = exact; self.engine = engine
        self.reasons = reasons; self.warning = warning
    }
}

public enum Compatibility {
    static func accepts(_ list: [String], _ value: String) -> Bool { list.contains("*") || list.contains(value) }

    static func hardwareDecode(_ engine: EngineCaps, _ v: VideoTrack) -> (Bool, [String]) {
        var why: [String] = []
        for d in engine.video where d.codec == v.codec && d.hardware {
            if v.width > d.maxWidth || v.height > d.maxHeight { why.append("resolution"); continue }
            if v.bitDepth > d.maxBitDepth { why.append("bit-depth"); continue }
            return (true, [])
        }
        return (false, why)
    }

    public static func evaluate(_ m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy, engine: EngineCaps) -> EngineVerdict {
        var issues: [String] = []
        var notes: [String] = []
        if !accepts(engine.containers, m.container) { issues.append("container") }
        var decode = "none"
        if let v = m.video {
            let (hw, why) = hardwareDecode(engine, v)
            if hw {
                decode = "hardware"
            } else if accepts(engine.softwareVideo, v.codec) {
                decode = "software"
                let fps = (v.frameRate ?? 0) > 0 ? v.frameRate! : 30
                let pps = Double(v.width * v.height) * fps
                if pps > Double(caps.softwareBudget) {
                    issues.append("software-too-heavy")
                } else if policy.avoidSoftwareDecode {
                    issues.append("software-decode")
                } else {
                    notes.append("software-decode")
                }
            } else {
                issues.append("video-" + (why.first ?? "codec"))
            }
            if v.hdr == .dolbyvision {
                let profile = v.dvProfile
                if let p = profile, engine.dolbyVisionProfiles.contains(p) {
                    // Rendered properly.
                } else if [1, 2, 4, 6].contains(v.dvCompat ?? -1) || profile == 7 || profile == 8 {
                    notes.append("dv-base-layer")
                } else {
                    issues.append("dolby-vision")
                }
            }
            if v.hdr != .none && !caps.hdrDisplay {
                if engine.toneMapsHdr { notes.append("hdr-tonemapped") } else { issues.append("hdr-needs-display") }
            }
        }
        if !m.audio.isEmpty {
            let ok = m.audio.indices.filter { accepts(engine.audio, m.audio[$0].codec) }
            if ok.isEmpty {
                issues.append("audio-codec")
            } else if let d = m.defaultAudioIndex, !ok.contains(d) {
                notes.append("audio-alternate")
            }
        }
        for s in m.subtitles where (s.isDefault || s.forced) && !accepts(engine.subtitles, s.codec) {
            notes.append("subtitle-unsupported")
            break
        }
        return EngineVerdict(engine: engine.name, playable: issues.isEmpty, decode: decode, issues: issues, notes: notes)
    }

    public static func evaluateAll(_ m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy) -> [EngineVerdict] {
        caps.engines.map { evaluate(m, caps: caps, policy: policy, engine: $0) }
    }

    /// Which player to use: the one asked for when it can play the file; otherwise, on Automatic, the
    /// built-in player when it decodes in hardware and shows the subtitles; otherwise mpv.
    public static func chooseEngine(_ verdicts: [EngineVerdict], preference: String = "auto") -> String {
        let by = Dictionary(verdicts.map { ($0.engine, $0) }, uniquingKeysWith: { a, _ in a })
        if let v = by[preference], v.playable { return preference }
        if preference == "auto", let n = by["native"], n.playable, n.decode == "hardware", !n.notes.contains("subtitle-unsupported") {
            return "native"
        }
        if let m = by["mpv"], m.playable { return "mpv" }
        if let p = verdicts.first(where: { $0.playable }) { return p.engine }
        return by["mpv"] != nil ? "mpv" : (verdicts.first?.engine ?? "mpv")
    }
}

public enum Planner {
    // MARK: helpers (mirror spec/reference.py)

    static func audioKbps(_ a: AudioTrack) -> Int {
        if let b = a.bitrateKbps, b != 0 { return b }
        return Spec.audioKbpsGuess[a.codec] ?? 192
    }

    public static func sourceVideoKbps(_ m: SourceMedia) -> Int {
        if let b = m.video?.bitrateKbps, b != 0 { return b }
        let audio = m.audio.reduce(0) { $0 + audioKbps($1) }
        if let total = m.bitrateKbps, total != 0 { return max(total - audio, 0) }
        if let size = m.sizeBytes, size != 0, m.durationMs != 0 {
            let total = Double(size) * 8 / Double(m.durationMs)
            return max(rnd(total) - audio, 0)
        }
        return 0
    }

    public static func bytesFor(kbps: Int, durationMs: Int64) -> Int64 {
        rnd64(Double(kbps) * Double(durationMs) / 8 * Spec.overhead)
    }

    static func fit(_ w: Int, _ h: Int, _ maxW: Int, _ maxH: Int) -> (Int, Int) {
        let scale = min(1.0, Double(maxW) / Double(w), Double(maxH) / Double(h))
        return (even(Double(w) * scale), even(Double(h) * scale))
    }

    static func deviceHW(_ caps: DeviceCaps, _ codec: String, _ bitDepth: Int) -> Bool {
        for e in caps.engines { for d in e.video where d.codec == codec && d.hardware && d.maxBitDepth >= bitDepth { return true } }
        return false
    }

    static func deviceMaxDims(_ caps: DeviceCaps, _ codec: String) -> (Int, Int) {
        var best: (Int, Int)?
        for e in caps.engines {
            for d in e.video where d.codec == codec && d.hardware {
                if best == nil || d.maxWidth * d.maxHeight > best!.0 * best!.1 { best = (d.maxWidth, d.maxHeight) }
            }
        }
        return best ?? (1920, 1080)
    }

    static func matchedKbps(_ srcKbps: Int, _ srcCodec: String, _ target: String, _ srcPx: Int, _ dstPx: Int,
                            _ height: Int, clamp: Bool = true) -> Int {
        var val = Double(srcKbps) * Spec.eff(target) / Spec.eff(srcCodec)
        if dstPx < srcPx { val = val * pow075(Double(dstPx) / Double(srcPx)) }
        if clamp {
            let (lo, hi) = Spec.bounds(target, height)
            val = min(max(val, Double(lo)), Double(hi))
        }
        return round100(val)
    }

    // MARK: plans

    static func originalPlan(_ m: SourceMedia, _ verdicts: [EngineVerdict], _ policy: PlaybackPolicy,
                             _ reasons: [String], warning: Bool = false) -> DownloadPlan {
        let size = m.sizeBytes ?? 0
        return DownloadPlan(kind: .original, bytes: size, exact: size != 0,
                            engine: Compatibility.chooseEngine(verdicts, preference: policy.engine),
                            reasons: reasons, warning: warning)
    }

    static func remuxPlan(_ m: SourceMedia, _ caps: DeviceCaps, _ policy: PlaybackPolicy) -> DownloadPlan? {
        guard let native = caps.engines.first(where: { $0.name == "native" }),
              !["mp4", "mov", "m4v"].contains(m.container), let v = m.video else { return nil }
        var probe = m
        probe.container = "mp4"
        probe.subtitles = []
        var strict = policy
        strict.avoidSoftwareDecode = true
        let verdict = Compatibility.evaluate(probe, caps: caps, policy: strict, engine: native)
        guard verdict.playable, verdict.decode == "hardware", let a = m.defaultAudio,
              Compatibility.accepts(native.audio, a.codec) else { return nil }
        let akbps = audioKbps(a)
        let vkbps = sourceVideoKbps(m)
        return DownloadPlan(kind: .remux, container: "mp4", videoCodec: v.codec, width: v.width, height: v.height,
                            videoKbps: vkbps, hdr: v.hdr != .none, audioCodec: a.codec, audioChannels: a.channels ?? 2,
                            audioKbps: akbps, audioCopy: true, bytes: bytesFor(kbps: vkbps + akbps, durationMs: m.durationMs),
                            exact: false, engine: "native", reasons: ["remux-for-native"], warning: false)
    }

    struct AudioChoice { var codec: String; var channels: Int; var kbps: Int; var copy: Bool }

    static func audioForCopy(_ m: SourceMedia, _ caps: DeviceCaps) -> AudioChoice {
        guard let a = m.defaultAudio else { return AudioChoice(codec: "aac", channels: 2, kbps: 0, copy: false) }
        if caps.engines.contains(where: { Compatibility.accepts($0.audio, a.codec) }) {
            return AudioChoice(codec: a.codec, channels: a.channels ?? 2, kbps: audioKbps(a), copy: true)
        }
        return AudioChoice(codec: "aac", channels: 2, kbps: Spec.stereoKbps["aac"]!, copy: false)
    }

    static func convertPlan(_ m: SourceMedia, _ target: String, _ w: Int, _ h: Int, _ kbps: Int, _ hdr: Bool,
                            _ audio: AudioChoice, _ reasons: [String]) -> DownloadPlan {
        DownloadPlan(kind: .convert, container: "mkv", videoCodec: target, width: w, height: h, videoKbps: kbps, hdr: hdr,
                     audioCodec: audio.codec, audioChannels: audio.channels, audioKbps: audio.kbps, audioCopy: audio.copy,
                     bytes: bytesFor(kbps: kbps + audio.kbps, durationMs: m.durationMs), exact: false, engine: nil,
                     reasons: reasons, warning: false)
    }

    static func matchedPlan(_ m: SourceMedia, _ caps: DeviceCaps, _ server: ServerCaps) -> DownloadPlan {
        let v = m.video!
        let srcHDR = v.hdr != .none
        let want10 = srcHDR && caps.hdrDisplay
        let target = server.hevcEncoding != false && deviceHW(caps, "hevc", want10 ? 10 : 8) ? "hevc" : "h264"
        let (mw, mh) = deviceMaxDims(caps, target)
        let (w, h) = fit(v.width, v.height, mw, mh)
        let keepHDR = srcHDR && target == "hevc" && caps.hdrDisplay
        let kbps = matchedKbps(sourceVideoKbps(m), v.codec, target, v.width * v.height, w * h, h)
        var reasons = ["needs-conversion"]
        if keepHDR { reasons.append("hdr-kept") } else if srcHDR { reasons.append("hdr-to-sdr") }
        if target == "hevc" && server.hevcEncoding == nil { reasons.append("hevc-unknown") }
        return convertPlan(m, target, w, h, kbps, keepHDR, audioForCopy(m, caps), reasons)
    }

    static func fits(_ m: SourceMedia, _ p: Preset) -> Bool {
        guard let v = m.video else { return true }
        if v.width > p.maxWidth! || v.height > p.maxHeight! { return false }
        // By size, not by efficiency: the original only wins when its file is no bigger than the conversion.
        return Double(sourceVideoKbps(m)) <= Double(p.videoKbps!) * Spec.fitTolerance
    }

    static func presetPlan(_ m: SourceMedia, _ p: Preset, _ caps: DeviceCaps, _ server: ServerCaps) -> DownloadPlan {
        let v = m.video!
        var reasons: [String] = []
        let presetCodec = p.videoCodec!
        var target = presetCodec
        if target == "hevc" && server.hevcEncoding == false {
            target = "h264"
            reasons.append("hevc-off")
        } else if target == "hevc" && !deviceHW(caps, "hevc", (p.hdr ?? false) ? 10 : 8) {
            target = "h264"
            reasons.append("hevc-unsupported")
        }
        let (mw, mh) = deviceMaxDims(caps, target)
        let (w, h) = fit(v.width, v.height, min(p.maxWidth!, mw), min(p.maxHeight!, mh))
        let srcHDR = v.hdr != .none
        let keepHDR = (p.hdr ?? false) && target == "hevc" && srcHDR && caps.hdrDisplay
        let cap = target == presetCodec ? p.videoKbps! : round100(Double(p.videoKbps!) * Spec.eff(target) / Spec.eff(presetCodec))
        let equiv = matchedKbps(sourceVideoKbps(m), v.codec, target, v.width * v.height, w * h, h, clamp: false)
        let (lo, _) = Spec.bounds(target, h)
        let kbps = max(min(cap, equiv), lo)
        if keepHDR { reasons.append("hdr-kept") } else if srcHDR { reasons.append("hdr-to-sdr") }
        if target == "hevc" && server.hevcEncoding == nil { reasons.append("hevc-unknown") }
        let channels = min(p.audioChannels!, m.defaultAudio?.channels ?? 2)
        let akbps = channels == p.audioChannels! ? p.audioKbps! : (Spec.stereoKbps[p.audioCodec!] ?? 192)
        let audio = AudioChoice(codec: p.audioCodec!, channels: channels, kbps: akbps, copy: false)
        return convertPlan(m, target, w, h, kbps, keepHDR, audio, reasons)
    }

    /// The download plan for one title version and one quality choice.
    public static func plan(_ m: SourceMedia, preset p: Preset, caps: DeviceCaps, server: ServerCaps,
                            policy: PlaybackPolicy) -> DownloadPlan {
        let verdicts = Compatibility.evaluateAll(m, caps: caps, policy: policy)
        let plays = verdicts.contains { $0.playable }
        if m.video == nil { return originalPlan(m, verdicts, policy, ["no-video"]) }
        if p.kind == .original {
            if plays {
                if policy.preferNativeContainer, server.canConvert, let r = remuxPlan(m, caps, policy) { return r }
                return originalPlan(m, verdicts, policy, ["plays-as-is"])
            }
            if !server.canConvert { return originalPlan(m, verdicts, policy, ["no-conversion-available"], warning: true) }
            return matchedPlan(m, caps, server)
        }
        if plays && fits(m, p) { return originalPlan(m, verdicts, policy, ["original-smaller"]) }
        if !server.canConvert {
            return DownloadPlan(kind: .unavailable, bytes: 0, exact: false, engine: nil, reasons: ["conversion-unavailable"], warning: true)
        }
        return presetPlan(m, p, caps, server)
    }

    public static func plan(_ m: SourceMedia, presetId: String, caps: DeviceCaps, server: ServerCaps,
                            policy: PlaybackPolicy) -> DownloadPlan? {
        guard let p = Spec.preset(presetId) else { return nil }
        return plan(m, preset: p, caps: caps, server: server, policy: policy)
    }
}

// MARK: - The Plex request for a remux or conversion

public enum PlexDownloadRequest {
    /// Query items for POST /downloadQueue/{id}/add.
    public static func query(_ pl: DownloadPlan, ratingKey: String, mediaIndex: Int, location: String) -> [(String, String)] {
        var q: [(String, String)] = [("keys", "/library/metadata/\(ratingKey)"), ("mediaIndex", String(mediaIndex)),
                                     ("protocol", "http"), ("location", location), ("directPlay", "0")]
        if pl.kind == .remux {
            q += [("directStream", "1"), ("directStreamAudio", "1"), ("subtitles", "embedded")]
        } else {
            q += [("directStream", "0"), ("directStreamAudio", (pl.audioCopy ?? false) ? "1" : "0"),
                  ("videoBitrate", String(pl.videoKbps ?? 0)), ("videoResolution", "\(pl.width ?? 0)x\(pl.height ?? 0)"),
                  ("audioChannelCount", String(pl.audioChannels ?? 2)), ("subtitles", "embedded"),
                  ("advancedSubtitles", "text"), ("autoAdjustQuality", "0")]
        }
        return q
    }

    /// The X-Plex-Client-Profile-Extra header: what the converted file may contain.
    public static func profileExtra(_ pl: DownloadPlan) -> String {
        let container = pl.container ?? "mkv"
        let video = pl.videoCodec ?? "h264"
        var vcodecs = [video]
        if pl.kind == .convert && video == "hevc" { vcodecs.append("h264") }
        var acodecs = [pl.audioCodec ?? "aac"]
        if !acodecs.contains("aac") { acodecs.append("aac") }
        var parts = ["add-transcode-target(type=videoProfile&context=all&protocol=http&container=\(container)"
                     + "&videoCodec=\(vcodecs.joined(separator: ","))&audioCodec=\(acodecs.joined(separator: ","))&replace=true)"]
        if vcodecs.contains("hevc") {
            let depth = (pl.hdr ?? false) ? "10" : "8"
            parts.append("add-limitation(scope=videoTranscodeTarget&scopeName=hevc&scopeType=videoCodec&context=all"
                         + "&protocol=http&type=upperBound&name=video.bitDepth&value=\(depth))")
        }
        if container == "mkv" {
            parts.append("add-transcode-target-settings(type=videoProfile&context=all&protocol=http&CopyMatroskaAttachments=true)")
        }
        return parts.joined(separator: "+")
    }
}
