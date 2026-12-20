import Foundation

/// The constants of spec/presets.json, built in. `SpecTests` checks every value against the JSON,
/// so the two can't drift apart.
public enum Spec {
    public static let overhead = 1.01
    public static let fitTolerance = 1.15

    public static let efficiency: [String: Double] = [
        "h264": 1.0, "hevc": 0.6, "av1": 0.5, "vp9": 0.6, "vp8": 1.0, "mpeg2": 2.0, "mpeg4": 1.4, "vc1": 1.4,
    ]

    /// [max height, lowest kbps, highest kbps] per bucket.
    public static let bitrateBounds: [String: [[Int]]] = [
        "h264": [[576, 1000, 4000], [720, 2000, 8000], [1080, 4000, 20000], [1440, 8000, 30000], [2160, 16000, 60000]],
        "hevc": [[576, 700, 3000], [720, 1500, 6000], [1080, 3000, 15000], [1440, 6000, 22000], [2160, 10000, 40000]],
    ]

    public static let stereoKbps: [String: Int] = ["aac": 256, "eac3": 224, "ac3": 192]

    public static let audioKbpsGuess: [String: Int] = [
        "aac": 192, "ac3": 640, "eac3": 768, "dts": 1536, "truehd": 4000, "flac": 1000, "opus": 128,
        "mp3": 192, "vorbis": 160, "pcm": 1536, "alac": 1000,
    ]

    public static let softwareBudget: [String: Int64] = ["phone": 62_208_000, "tablet": 62_208_000, "desktop": 497_664_000]

    public static let presets: [Preset] = [
        Preset(id: "original", name: "Original", kind: .original),
        Preset(id: "4k-hdr", name: "4K HDR", kind: .convert, videoCodec: "hevc", maxWidth: 3840, maxHeight: 2160,
               videoKbps: 20000, hdr: true, audioCodec: "eac3", audioChannels: 6, audioKbps: 640),
        Preset(id: "1080-hdr", name: "1080p HDR", kind: .convert, videoCodec: "hevc", maxWidth: 1920, maxHeight: 1080,
               videoKbps: 10000, hdr: true, audioCodec: "eac3", audioChannels: 6, audioKbps: 640),
        Preset(id: "1080", name: "1080p", kind: .convert, videoCodec: "h264", maxWidth: 1920, maxHeight: 1080,
               videoKbps: 8000, hdr: false, audioCodec: "aac", audioChannels: 2, audioKbps: 256),
        Preset(id: "720", name: "720p", kind: .convert, videoCodec: "h264", maxWidth: 1280, maxHeight: 720,
               videoKbps: 4000, hdr: false, audioCodec: "aac", audioChannels: 2, audioKbps: 192),
        Preset(id: "480", name: "Data saver", kind: .convert, videoCodec: "h264", maxWidth: 854, maxHeight: 480,
               videoKbps: 1500, hdr: false, audioCodec: "aac", audioChannels: 2, audioKbps: 128),
    ]

    public static func preset(_ id: String) -> Preset? { presets.first { $0.id == id } }

    /// Streaming qualities (v0.3), best first.
    public static let streaming: [StreamQuality] = [
        StreamQuality(id: "original", name: "Original"),
        StreamQuality(id: "20m", name: "20 Mbps 1080p", videoKbps: 20000, maxWidth: 1920, maxHeight: 1080),
        StreamQuality(id: "12m", name: "12 Mbps 1080p", videoKbps: 12000, maxWidth: 1920, maxHeight: 1080),
        StreamQuality(id: "8m", name: "8 Mbps 1080p", videoKbps: 8000, maxWidth: 1920, maxHeight: 1080),
        StreamQuality(id: "4m", name: "4 Mbps 720p", videoKbps: 4000, maxWidth: 1280, maxHeight: 720),
        StreamQuality(id: "2m", name: "2 Mbps 720p", videoKbps: 2000, maxWidth: 1280, maxHeight: 720),
        StreamQuality(id: "1m", name: "1 Mbps 480p", videoKbps: 1000, maxWidth: 854, maxHeight: 480),
    ]

    /// What Automatic means on each kind of network.
    public static let streamingAuto: [String: String] = ["lan": "original", "remote": "12m", "cellular": "4m"]

    public static func streamQuality(_ id: String) -> StreamQuality? { streaming.first { $0.id == id } }

    static func eff(_ codec: String) -> Double { efficiency[codec] ?? 1.0 }

    static func bounds(_ codec: String, _ height: Int) -> (Int, Int) {
        let table = bitrateBounds[codec == "hevc" ? "hevc" : "h264"]!
        for row in table where height <= row[0] { return (row[1], row[2]) }
        return (table[table.count - 1][1], table[table.count - 1][2])
    }
}

public struct Preset: Codable, Hashable, Identifiable, Sendable {
    public enum Kind: String, Codable, Sendable { case original, convert }
    public var id: String
    public var name: String
    public var kind: Kind
    public var videoCodec: String?
    public var maxWidth: Int?
    public var maxHeight: Int?
    public var videoKbps: Int?
    public var hdr: Bool?
    public var audioCodec: String?
    public var audioChannels: Int?
    public var audioKbps: Int?

    public init(id: String, name: String, kind: Kind, videoCodec: String? = nil, maxWidth: Int? = nil, maxHeight: Int? = nil,
                videoKbps: Int? = nil, hdr: Bool? = nil, audioCodec: String? = nil, audioChannels: Int? = nil, audioKbps: Int? = nil) {
        self.id = id; self.name = name; self.kind = kind; self.videoCodec = videoCodec; self.maxWidth = maxWidth
        self.maxHeight = maxHeight; self.videoKbps = videoKbps; self.hdr = hdr; self.audioCodec = audioCodec
        self.audioChannels = audioChannels; self.audioKbps = audioKbps
    }
}

// MARK: - Arithmetic shared with spec/reference.py (bit-identical on every platform)

/// Half away from zero for the positive values Siphon rounds.
@inline(__always) func rnd(_ x: Double) -> Int { Int((x + 0.5).rounded(.down)) }
@inline(__always) func rnd64(_ x: Double) -> Int64 { Int64((x + 0.5).rounded(.down)) }
@inline(__always) func round100(_ x: Double) -> Int { rnd(x / 100.0) * 100 }
/// x^0.75 from square roots, which IEEE 754 rounds the same everywhere (pow doesn't).
@inline(__always) func pow075(_ x: Double) -> Double { let s = x.squareRoot(); return s * s.squareRoot() }
@inline(__always) func even(_ x: Double) -> Int { let r = rnd(x); return r - r % 2 }
