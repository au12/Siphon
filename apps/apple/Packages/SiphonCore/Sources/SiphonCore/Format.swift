import Foundation

/// Text shown to people: sizes, durations, codec names and what a plan means. Same rules on Android.
public enum Format {
    /// Decimal units, like the Files app: "19.4 GB", "563 MB".
    public static func bytes(_ b: Int64) -> String {
        let d = Double(b)
        if d >= 1_000_000_000 { return String(format: "%.1f GB", d / 1_000_000_000) }
        if d >= 1_000_000 { return String(format: "%.0f MB", d / 1_000_000) }
        return String(format: "%.0f KB", max(d, 0) / 1_000)
    }

    /// "≈19.4 GB" for estimates, "55.3 GB" when exact.
    public static func size(_ plan: DownloadPlan) -> String {
        plan.kind == .unavailable ? "—" : (plan.exact ? "" : "≈") + bytes(plan.bytes)
    }

    /// "2h 4m", "48m", "0:42".
    public static func duration(ms: Int64) -> String {
        let total = Int(ms / 1000)
        let h = total / 3600, m = (total % 3600) / 60
        if h > 0 { return "\(h)h \(m)m" }
        if m > 0 { return "\(m)m" }
        return String(format: "0:%02d", total % 60)
    }

    /// "1:02:03" / "2:03" for the player.
    public static func clock(seconds: Double) -> String {
        let t = max(0, Int(seconds.isFinite ? seconds : 0))
        let h = t / 3600, m = (t % 3600) / 60, s = t % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }

    public static func speed(bytesPerSecond: Double) -> String {
        bytesPerSecond >= 1_000_000 ? String(format: "%.0f MB/s", bytesPerSecond / 1_000_000)
            : String(format: "%.0f KB/s", bytesPerSecond / 1_000)
    }

    public static func codec(_ c: String) -> String {
        switch c {
        case "h264": return "H.264"
        case "hevc": return "HEVC"
        case "av1": return "AV1"
        case "vp9": return "VP9"
        case "mpeg2": return "MPEG-2"
        case "vc1": return "VC-1"
        case "aac": return "AAC"
        case "ac3": return "Dolby Digital"
        case "eac3": return "DD+"
        case "truehd": return "TrueHD"
        case "dts": return "DTS"
        case "flac": return "FLAC"
        case "opus": return "Opus"
        case "mp3": return "MP3"
        case "pcm": return "PCM"
        case "pgs": return "PGS"
        case "ass": return "ASS"
        case "srt": return "SRT"
        default: return c.uppercased()
        }
    }

    public static func channels(_ n: Int) -> String {
        switch n {
        case 1: return "mono"
        case 2: return "stereo"
        case 6: return "5.1"
        case 8: return "7.1"
        default: return "\(n) ch"
        }
    }

    public static func hdr(_ h: HDRFormat) -> String? {
        switch h {
        case .none: return nil
        case .hdr10: return "HDR10"
        case .hlg: return "HLG"
        case .dolbyvision: return "Dolby Vision"
        }
    }

    /// The detail line for a quality choice: "HEVC 20 Mbps · HDR10 · DD+ 5.1".
    public static func detail(_ plan: DownloadPlan, source: SourceMedia) -> String {
        switch plan.kind {
        case .original:
            var bits: [String] = []
            if let v = source.video {
                bits.append(v.resolutionLabel)
                if let h = hdr(v.hdr) { bits.append(h) }
                bits.append(codec(v.codec))
            }
            if let a = source.defaultAudio { bits.append("\(codec(a.codec)) \(channels(a.channels ?? 2))") }
            return bits.joined(separator: " · ")
        case .remux, .convert:
            var bits: [String] = []
            let kbps = plan.videoKbps ?? 0
            let rate = kbps >= 1000 ? String(format: kbps % 1000 == 0 ? "%.0f Mbps" : "%.1f Mbps", Double(kbps) / 1000) : "\(kbps) kbps"
            bits.append(plan.kind == .remux ? "\(codec(plan.videoCodec ?? "")) as-is" : "\(codec(plan.videoCodec ?? "")) \(rate)")
            if plan.hdr == true { bits.append("HDR") } else if source.isHDR { bits.append("SDR") }
            bits.append("\(codec(plan.audioCodec ?? "")) \(channels(plan.audioChannels ?? 2))")
            return bits.joined(separator: " · ")
        case .unavailable:
            return "Needs Plex Pass conversions"
        }
    }

    /// One plain sentence on what will happen, for the note under the quality list.
    public static func explanation(_ plan: DownloadPlan, serverName: String, hardware: Bool?) -> String {
        let encoder = hardware == true ? " with hardware encoding" : ""
        let hdrPart = plan.reasons.contains("hdr-kept") ? " HDR is kept."
            : plan.reasons.contains("hdr-to-sdr") ? " Plex converts the HDR to SDR so it looks right on this screen." : ""
        switch plan.kind {
        case .original:
            if plan.reasons.contains("no-conversion-available") {
                return "This file may not play smoothly here, and converting it needs Plex Pass. Downloading the original anyway."
            }
            if plan.reasons.contains("original-smaller") { return "The original is already this small, so it downloads as-is with nothing converted." }
            if plan.engine == "native" { return "Downloads the file as-is. It plays in the built-in player with hardware decoding." }
            return "Downloads the file as-is. It plays on this device with mpv."
        case .remux:
            return "Plex repackages the file as MP4 without re-encoding, so it plays in the built-in player with picture-in-picture and AirPlay."
        case .convert:
            var s = "Converted by Plex on \(serverName)\(encoder), then downloaded.\(hdrPart)"
            if plan.reasons.contains("needs-conversion") { s = "The original won't play properly here, so Plex converts it at similar quality\(encoder).\(hdrPart)" }
            if plan.reasons.contains("hevc-off") { s += " HEVC encoding is off on the server, so it uses H.264." }
            if plan.reasons.contains("hevc-unknown") { s += " Needs HEVC encoding turned on in Plex's transcoder settings." }
            return s
        case .unavailable:
            return "Converting downloads needs Plex Pass. The original is bigger than this quality."
        }
    }

    /// Why a file can't play as it is, in plain words (first issue only).
    public static func issue(_ code: String) -> String {
        switch code {
        case "container": return "this player can't open the file type"
        case "software-too-heavy": return "it would need software decoding beyond this device"
        case "software-decode": return "it would need software decoding"
        case "video-codec": return "this device can't decode the video"
        case "video-resolution": return "the resolution is beyond this device's decoder"
        case "video-bit-depth": return "this device can't decode 10-bit video"
        case "dolby-vision": return "this Dolby Vision profile would show wrong colors"
        case "hdr-needs-display": return "HDR needs an HDR screen with this player"
        case "audio-codec": return "this player can't decode the audio"
        default: return code
        }
    }
}
