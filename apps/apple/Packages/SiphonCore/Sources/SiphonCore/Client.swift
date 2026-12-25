import Foundation

// MARK: - Streaming (v0.3)

/// One streaming quality: the original file, or Plex's transcoder at a bitrate and size.
public struct StreamQuality: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var videoKbps: Int?
    public var maxWidth: Int?
    public var maxHeight: Int?
    public init(id: String, name: String, videoKbps: Int? = nil, maxWidth: Int? = nil, maxHeight: Int? = nil) {
        self.id = id; self.name = name; self.videoKbps = videoKbps; self.maxWidth = maxWidth; self.maxHeight = maxHeight
    }
}

/// How a title plays without downloading it: the file itself, or Plex's transcoder (HLS).
public struct StreamPlan: Codable, Hashable, Sendable {
    public enum Kind: String, Codable, Sendable { case direct, transcode }
    public var kind: Kind
    public var engine: String
    public var kbps: Int
    public var width: Int
    public var height: Int
    public var reasons: [String]
}

public enum Streaming {
    /// The file's own bitrate: its video plus the default audio track.
    public static func totalKbps(_ m: SourceMedia) -> Int {
        Planner.sourceVideoKbps(m) + (m.defaultAudio.map { Planner.audioKbps($0) } ?? 0)
    }

    /// `network` is "lan", "remote" or "cellular". `hlsEngine` is the player that plays the transcoder's HLS.
    public static func plan(_ m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy, quality: String, network: String,
                            hlsEngine: String) -> StreamPlan {
        var reasons: [String] = []
        var qid = quality
        if quality == "auto" {
            qid = Spec.streamingAuto[network] ?? "original"
            reasons.append("auto-" + network)
        }
        let verdicts = Compatibility.evaluateAll(m, caps: caps, policy: policy)
        let engine = Compatibility.chooseEngine(verdicts, preference: policy.engine)
        let playable = verdicts.contains { $0.playable }
        let w = m.video?.width ?? 0, h = m.video?.height ?? 0
        let total = totalKbps(m)
        guard qid != "original", let p = Spec.streamQuality(qid), let pk = p.videoKbps, let pw = p.maxWidth, let ph = p.maxHeight else {
            reasons.append(playable ? "original" : "original-unplayable")
            return StreamPlan(kind: .direct, engine: engine, kbps: total, width: w, height: h, reasons: reasons)
        }
        if !playable {
            reasons.append("unplayable")
        } else if total <= pk && h <= ph && w <= pw {
            reasons.append("fits")
            return StreamPlan(kind: .direct, engine: engine, kbps: total, width: w, height: h, reasons: reasons)
        } else {
            reasons.append(total > pk ? "over-bitrate" : "over-resolution")
        }
        let (tw, th) = w > 0 && h > 0 ? Planner.fit(w, h, pw, ph) : (0, 0)
        return StreamPlan(kind: .transcode, engine: hlsEngine, kbps: pk, width: tw, height: th, reasons: reasons)
    }

    /// The transcoder request, less the per-session parts (offset, session) the player adds. `burn` draws the subtitle
    /// track picked on the server into the picture: the only way to see subtitles inside the file in a conversion.
    public static func query(_ sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, burn: Bool = false) -> [(String, String)] {
        [("path", "/library/metadata/\(ratingKey)"), ("mediaIndex", "\(mediaIndex)"), ("partIndex", "0"), ("protocol", "hls"),
         ("fastSeek", "1"), ("directPlay", "0"), ("directStream", "1"), ("directStreamAudio", "1"), ("videoQuality", "100"),
         ("maxVideoBitrate", "\(sp.kbps)"), ("videoResolution", "\(sp.width)x\(sp.height)"), ("subtitles", burn ? "burn" : "none"),
         ("location", network == "lan" ? "lan" : "wan"), ("autoAdjustQuality", "0")]
    }

    /// HLS in MPEG-TS: H.264 for the built-in player (AVPlayer can't take HEVC in TS), H.264 or HEVC for mpv.
    public static func profileExtra(_ sp: StreamPlan) -> String {
        let video = sp.engine == "native" ? "h264" : "h264,hevc"
        return "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts"
            + "&videoCodec=\(video)&audioCodec=aac,ac3,eac3&replace=true)"
    }
}

// MARK: - Languages and remembered tracks (v0.3)

/// One spelling per language (ISO 639-2/T): "en", "eng" and "EN" are the same, and so are "ger" and "deu".
/// The tables are spec/languages.json, built in; `ClientTests` checks they match.
public enum Languages {
    public static let twoLetter: [String: String] = [
        "ar": "ara", "bg": "bul", "bn": "ben", "ca": "cat", "cs": "ces", "cy": "cym", "da": "dan", "de": "deu", "el": "ell",
        "en": "eng", "es": "spa", "et": "est", "eu": "eus", "fa": "fas", "fi": "fin", "fil": "fil", "fr": "fra", "ga": "gle",
        "gl": "glg", "he": "heb", "hi": "hin", "hr": "hrv", "hu": "hun", "hy": "hye", "id": "ind", "is": "isl", "it": "ita",
        "ja": "jpn", "ka": "kat", "kk": "kaz", "km": "khm", "kn": "kan", "ko": "kor", "lt": "lit", "lv": "lav", "mk": "mkd",
        "ml": "mal", "mr": "mar", "ms": "msa", "my": "mya", "nb": "nob", "ne": "nep", "nl": "nld", "nn": "nno", "no": "nor",
        "pa": "pan", "pl": "pol", "pt": "por", "ro": "ron", "ru": "rus", "si": "sin", "sk": "slk", "sl": "slv", "sq": "sqi",
        "sr": "srp", "sv": "swe", "sw": "swa", "ta": "tam", "te": "tel", "th": "tha", "tl": "tgl", "tr": "tur", "uk": "ukr",
        "ur": "urd", "vi": "vie", "zh": "zho", "zu": "zul",
    ]
    public static let bibliographic: [String: String] = [
        "alb": "sqi", "arm": "hye", "baq": "eus", "bur": "mya", "chi": "zho", "cze": "ces", "dut": "nld", "fre": "fra",
        "geo": "kat", "ger": "deu", "gre": "ell", "ice": "isl", "mac": "mkd", "mao": "mri", "may": "msa", "per": "fas",
        "rum": "ron", "slo": "slk", "tib": "bod", "wel": "cym",
    ]

    public static func key(_ code: String?) -> String? {
        guard let code else { return nil }
        let trimmed = code.trimmingCharacters(in: .whitespaces).lowercased().replacingOccurrences(of: "_", with: "-")
        let c = String(trimmed.split(separator: "-", omittingEmptySubsequences: false).first ?? "")
        guard !c.isEmpty else { return nil }
        if let t = twoLetter[c] { return t }
        return bibliographic[c] ?? c
    }
}

/// An audio or subtitle stream as the track picker sees it.
public struct TrackOptionInfo: Codable, Hashable, Sendable {
    public var id: Int
    public var language: String?
    public var channels: Int?
    public var forced: Bool?
    public var `default`: Bool?
    public var selected: Bool?
    /// A text subtitle (SRT, ASS, WebVTT…) rather than a picture one (PGS, VobSub).
    public var text: Bool?
    public init(id: Int, language: String? = nil, channels: Int? = nil, forced: Bool? = nil, default: Bool? = nil,
                selected: Bool? = nil, text: Bool? = nil) {
        self.id = id; self.language = language; self.channels = channels; self.forced = forced; self.default = `default`
        self.selected = selected; self.text = text
    }
}

/// What the person last chose for a show: an audio language, and subtitles off or in a language.
public struct TrackMemory: Codable, Hashable, Sendable {
    public var audioLanguage: String?
    /// "off" or "language"; nil when they haven't chosen.
    public var subtitleMode: String?
    public var subtitleLanguage: String?
    public init(audioLanguage: String? = nil, subtitleMode: String? = nil, subtitleLanguage: String? = nil) {
        self.audioLanguage = audioLanguage; self.subtitleMode = subtitleMode; self.subtitleLanguage = subtitleLanguage
    }
}

public enum TrackPicker {
    /// The audio and subtitle streams to start with: the person's last choice for this show, else the file's own.
    public static func pick(audio: [TrackOptionInfo], subtitles: [TrackOptionInfo], memory: TrackMemory?) -> (audio: Int?, subtitles: Int?) {
        var chosen: TrackOptionInfo?
        if let want = Languages.key(memory?.audioLanguage) {
            let same = audio.filter { Languages.key($0.language) == want }
            if !same.isEmpty {
                chosen = same.first { $0.default == true }
                if chosen == nil {
                    var best = same[0]
                    for a in same.dropFirst() where (a.channels ?? 2) > (best.channels ?? 2) { best = a }
                    chosen = best
                }
            }
        }
        if chosen == nil {
            chosen = audio.first { $0.selected == true } ?? audio.first { $0.default == true } ?? audio.first
        }
        var sub: TrackOptionInfo?
        switch memory?.subtitleMode {
        case "off":
            if let heard = Languages.key(chosen?.language) {
                sub = subtitles.first { $0.forced == true && Languages.key($0.language) == heard }
            }
        case "language":
            if let lang = Languages.key(memory?.subtitleLanguage) {
                let same = subtitles.filter { Languages.key($0.language) == lang }
                let full = same.filter { $0.forced != true }
                let pool = full.isEmpty ? same : full
                sub = pool.first { $0.text == true } ?? pool.first
            }
        default:
            sub = subtitles.first { $0.selected == true }
        }
        return (chosen?.id, sub?.id)
    }
}

// MARK: - Synced lyrics (v0.3)

public struct LyricLine: Codable, Hashable, Sendable {
    public var ms: Int64
    public var text: String
    public init(ms: Int64, text: String) { self.ms = ms; self.text = text }
}

public struct Lyrics: Codable, Hashable, Sendable {
    /// Timed lines, in order. Empty when the lyrics have no times.
    public var synced: [LyricLine]
    /// Lines without times, shown as plain text; empty when `synced` has lines.
    public var plain: [String]
}

public enum LyricsParser {
    private static let time = try! NSRegularExpression(pattern: "\\[([0-9]+):([0-9]{1,2})(?:[.:]([0-9]{1,3}))?\\]")
    private static let meta = try! NSRegularExpression(pattern: "^\\[([A-Za-z]+):(.*)\\]$")
    private static let word = try! NSRegularExpression(pattern: "<[0-9]+:[0-9]{1,2}(?:[.:][0-9]{1,3})?>")
    private static let signedInt = try! NSRegularExpression(pattern: "^[+-]?[0-9]+$")

    private static func strip(_ s: String) -> String { s.trimmingCharacters(in: CharacterSet(charactersIn: " \t")) }

    /// LRC: [mm:ss.xx] lines (several tags may share one line), [offset:±ms], word tags removed.
    public static func parse(_ input: String) -> Lyrics {
        var text = input
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        text = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        var offset: Int64 = 0
        var synced: [(Int64, Int, String)] = []
        var plain: [String] = []
        var order = 0
        for raw in text.components(separatedBy: "\n") {
            let line = strip(raw)
            if line.isEmpty { continue }
            let ns = line as NSString
            var pos = 0
            var tags: [NSTextCheckingResult] = []
            while pos <= ns.length, let m = time.firstMatch(in: line, options: .anchored, range: NSRange(location: pos, length: ns.length - pos)) {
                tags.append(m)
                pos = m.range.location + m.range.length
            }
            if !tags.isEmpty {
                let rest = ns.substring(from: pos)
                let body = strip(word.stringByReplacingMatches(in: rest, range: NSRange(location: 0, length: (rest as NSString).length), withTemplate: ""))
                for m in tags {
                    let minutes = Int64(ns.substring(with: m.range(at: 1)))!
                    let seconds = Int64(ns.substring(with: m.range(at: 2)))!
                    let frac = m.range(at: 3).location == NSNotFound ? "0" : ns.substring(with: m.range(at: 3))
                    let ms = Int64(String((frac + "00").prefix(3)))!
                    synced.append((minutes * 60000 + seconds * 1000 + ms, order, body))
                    order += 1
                }
                continue
            }
            if let m = meta.firstMatch(in: line, range: NSRange(location: 0, length: ns.length)) {
                if ns.substring(with: m.range(at: 1)).lowercased() == "offset" {
                    let v = strip(ns.substring(with: m.range(at: 2)))
                    if signedInt.firstMatch(in: v, range: NSRange(location: 0, length: (v as NSString).length)) != nil, let n = Int64(v) { offset = n }
                }
                continue
            }
            plain.append(line)
        }
        synced.sort { $0.0 != $1.0 ? $0.0 < $1.0 : $0.1 < $1.1 }
        let lines = synced.map { LyricLine(ms: max(0, $0.0 - offset), text: $0.2) }
        return Lyrics(synced: lines, plain: lines.isEmpty ? plain : [])
    }

    /// The line being sung at `timeMs`: the last one that has started, or -1 before the first.
    public static func index(_ lines: [LyricLine], at timeMs: Int64) -> Int {
        var found = -1
        for (i, l) in lines.enumerated() {
            if l.ms <= timeMs { found = i } else { break }
        }
        return found
    }
}
