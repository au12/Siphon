import Foundation

public enum HDRFormat: String, Codable, Hashable, Sendable { case none, hdr10, hlg, dolbyvision }

/// What Siphon knows about one version of a title, in the shape the playback checks use.
public struct SourceMedia: Codable, Hashable, Sendable {
    public var container: String
    public var durationMs: Int64
    public var bitrateKbps: Int?
    public var sizeBytes: Int64?
    public var partCount: Int
    public var video: VideoTrack?
    public var audio: [AudioTrack]
    public var subtitles: [SubtitleTrack]
    public var markers: [Marker]
    public var chapters: [Chapter]

    public init(container: String, durationMs: Int64, bitrateKbps: Int? = nil, sizeBytes: Int64? = nil, partCount: Int = 1,
                video: VideoTrack? = nil, audio: [AudioTrack] = [], subtitles: [SubtitleTrack] = [],
                markers: [Marker] = [], chapters: [Chapter] = []) {
        self.container = container; self.durationMs = durationMs; self.bitrateKbps = bitrateKbps; self.sizeBytes = sizeBytes
        self.partCount = partCount; self.video = video; self.audio = audio; self.subtitles = subtitles
        self.markers = markers; self.chapters = chapters
    }

    enum CodingKeys: String, CodingKey { case container, durationMs, bitrateKbps, sizeBytes, partCount, video, audio, subtitles, markers, chapters }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        container = try c.decode(String.self, forKey: .container)
        durationMs = try c.decode(Int64.self, forKey: .durationMs)
        bitrateKbps = try c.decodeIfPresent(Int.self, forKey: .bitrateKbps)
        sizeBytes = try c.decodeIfPresent(Int64.self, forKey: .sizeBytes)
        partCount = try c.decodeIfPresent(Int.self, forKey: .partCount) ?? 1
        video = try c.decodeIfPresent(VideoTrack.self, forKey: .video)
        audio = try c.decodeIfPresent([AudioTrack].self, forKey: .audio) ?? []
        subtitles = try c.decodeIfPresent([SubtitleTrack].self, forKey: .subtitles) ?? []
        markers = try c.decodeIfPresent([Marker].self, forKey: .markers) ?? []
        chapters = try c.decodeIfPresent([Chapter].self, forKey: .chapters) ?? []
    }

    public var isHDR: Bool { (video?.hdr ?? .none) != .none }

    /// The audio track that plays by default: the one selected or marked default, else the first.
    public var defaultAudioIndex: Int? {
        if audio.isEmpty { return nil }
        return audio.firstIndex { $0.isDefault } ?? 0
    }
    public var defaultAudio: AudioTrack? { defaultAudioIndex.map { audio[$0] } }
}

public struct VideoTrack: Codable, Hashable, Sendable {
    public var codec: String
    public var width: Int
    public var height: Int
    public var bitDepth: Int
    public var frameRate: Double?
    public var bitrateKbps: Int?
    public var hdr: HDRFormat
    public var dvProfile: Int?
    public var dvCompat: Int?

    public init(codec: String, width: Int, height: Int, bitDepth: Int = 8, frameRate: Double? = nil, bitrateKbps: Int? = nil,
                hdr: HDRFormat = .none, dvProfile: Int? = nil, dvCompat: Int? = nil) {
        self.codec = codec; self.width = width; self.height = height; self.bitDepth = bitDepth; self.frameRate = frameRate
        self.bitrateKbps = bitrateKbps; self.hdr = hdr; self.dvProfile = dvProfile; self.dvCompat = dvCompat
    }

    enum CodingKeys: String, CodingKey { case codec, width, height, bitDepth, frameRate, bitrateKbps, hdr, dvProfile, dvCompat }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        codec = try c.decode(String.self, forKey: .codec)
        width = try c.decode(Int.self, forKey: .width)
        height = try c.decode(Int.self, forKey: .height)
        bitDepth = try c.decodeIfPresent(Int.self, forKey: .bitDepth) ?? 8
        frameRate = try c.decodeIfPresent(Double.self, forKey: .frameRate)
        bitrateKbps = try c.decodeIfPresent(Int.self, forKey: .bitrateKbps)
        hdr = try c.decodeIfPresent(HDRFormat.self, forKey: .hdr) ?? .none
        dvProfile = try c.decodeIfPresent(Int.self, forKey: .dvProfile)
        dvCompat = try c.decodeIfPresent(Int.self, forKey: .dvCompat)
    }

    public var resolutionLabel: String {
        let h = max(height, width * 9 / 16)
        if h >= 2000 || width >= 3800 { return "4K" }
        if h >= 1400 { return "1440p" }
        if h >= 1000 || width >= 1900 { return "1080p" }
        if h >= 700 || width >= 1260 { return "720p" }
        return "SD"
    }
}

public struct AudioTrack: Codable, Hashable, Sendable, Identifiable {
    public var id: Int
    public var codec: String
    public var channels: Int?
    public var bitrateKbps: Int?
    public var isDefault: Bool
    public var language: String?
    public var title: String?

    public init(id: Int, codec: String, channels: Int? = nil, bitrateKbps: Int? = nil, isDefault: Bool = false,
                language: String? = nil, title: String? = nil) {
        self.id = id; self.codec = codec; self.channels = channels; self.bitrateKbps = bitrateKbps
        self.isDefault = isDefault; self.language = language; self.title = title
    }

    enum CodingKeys: String, CodingKey { case id, codec, channels, bitrateKbps, isDefault = "default", language, title }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int.self, forKey: .id) ?? 0
        codec = try c.decode(String.self, forKey: .codec)
        channels = try c.decodeIfPresent(Int.self, forKey: .channels)
        bitrateKbps = try c.decodeIfPresent(Int.self, forKey: .bitrateKbps)
        isDefault = try c.decodeIfPresent(Bool.self, forKey: .isDefault) ?? false
        language = try c.decodeIfPresent(String.self, forKey: .language)
        title = try c.decodeIfPresent(String.self, forKey: .title)
    }
}

public struct SubtitleTrack: Codable, Hashable, Sendable, Identifiable {
    public var id: Int
    public var codec: String
    public var forced: Bool
    public var isDefault: Bool
    public var external: Bool
    public var key: String?
    public var language: String?
    public var title: String?

    public init(id: Int, codec: String, forced: Bool = false, isDefault: Bool = false, external: Bool = false,
                key: String? = nil, language: String? = nil, title: String? = nil) {
        self.id = id; self.codec = codec; self.forced = forced; self.isDefault = isDefault; self.external = external
        self.key = key; self.language = language; self.title = title
    }

    enum CodingKeys: String, CodingKey { case id, codec, forced, isDefault = "default", external, key, language, title }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int.self, forKey: .id) ?? 0
        codec = try c.decode(String.self, forKey: .codec)
        forced = try c.decodeIfPresent(Bool.self, forKey: .forced) ?? false
        isDefault = try c.decodeIfPresent(Bool.self, forKey: .isDefault) ?? false
        external = try c.decodeIfPresent(Bool.self, forKey: .external) ?? false
        key = try c.decodeIfPresent(String.self, forKey: .key)
        language = try c.decodeIfPresent(String.self, forKey: .language)
        title = try c.decodeIfPresent(String.self, forKey: .title)
    }

    /// Text subtitles can be saved as files next to a download; picture ones (PGS, VobSub) can't.
    public var isText: Bool { ["srt", "ass", "webvtt", "mov_text", "ttml", "smi"].contains(codec) }
}

public struct Marker: Codable, Hashable, Sendable {
    public var type: String
    public var startMs: Int64
    public var endMs: Int64
    public init(type: String, startMs: Int64, endMs: Int64) { self.type = type; self.startMs = startMs; self.endMs = endMs }
}

public struct Chapter: Codable, Hashable, Sendable {
    public var title: String?
    public var startMs: Int64
    public var endMs: Int64
    public init(title: String?, startMs: Int64, endMs: Int64) { self.title = title; self.startMs = startMs; self.endMs = endMs }
}

// MARK: - Device and server capabilities

public struct VideoDecoder: Codable, Hashable, Sendable {
    public var codec: String
    public var hardware: Bool
    public var maxWidth: Int
    public var maxHeight: Int
    public var maxBitDepth: Int
    public init(codec: String, hardware: Bool, maxWidth: Int, maxHeight: Int, maxBitDepth: Int) {
        self.codec = codec; self.hardware = hardware; self.maxWidth = maxWidth; self.maxHeight = maxHeight; self.maxBitDepth = maxBitDepth
    }
}

/// What one player (mpv or the built-in one) can do on this device.
public struct EngineCaps: Codable, Hashable, Sendable {
    public var name: String
    public var containers: [String]
    public var video: [VideoDecoder]
    public var softwareVideo: [String]
    public var audio: [String]
    public var subtitles: [String]
    public var dolbyVisionProfiles: [Int]
    public var toneMapsHdr: Bool

    public init(name: String, containers: [String], video: [VideoDecoder], softwareVideo: [String], audio: [String],
                subtitles: [String], dolbyVisionProfiles: [Int], toneMapsHdr: Bool) {
        self.name = name; self.containers = containers; self.video = video; self.softwareVideo = softwareVideo
        self.audio = audio; self.subtitles = subtitles; self.dolbyVisionProfiles = dolbyVisionProfiles; self.toneMapsHdr = toneMapsHdr
    }
}

public struct DeviceCaps: Codable, Hashable, Sendable {
    public var deviceClass: String
    public var hdrDisplay: Bool
    public var softwareBudget: Int64
    public var engines: [EngineCaps]
    public init(deviceClass: String, hdrDisplay: Bool, softwareBudget: Int64, engines: [EngineCaps]) {
        self.deviceClass = deviceClass; self.hdrDisplay = hdrDisplay; self.softwareBudget = softwareBudget; self.engines = engines
    }
}

public struct PlaybackPolicy: Codable, Hashable, Sendable {
    public var avoidSoftwareDecode: Bool
    public var preferNativeContainer: Bool
    /// "auto", "mpv" or "native".
    public var engine: String
    public init(avoidSoftwareDecode: Bool = false, preferNativeContainer: Bool = false, engine: String = "auto") {
        self.avoidSoftwareDecode = avoidSoftwareDecode; self.preferNativeContainer = preferNativeContainer; self.engine = engine
    }
    enum CodingKeys: String, CodingKey { case avoidSoftwareDecode, preferNativeContainer, engine }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        avoidSoftwareDecode = try c.decodeIfPresent(Bool.self, forKey: .avoidSoftwareDecode) ?? false
        preferNativeContainer = try c.decodeIfPresent(Bool.self, forKey: .preferNativeContainer) ?? false
        engine = try c.decodeIfPresent(String.self, forKey: .engine) ?? "auto"
    }
}

/// What the Plex server can do for downloads, as far as Siphon can tell.
public struct ServerCaps: Codable, Hashable, Sendable {
    /// Plex's Downloads feature (server conversions) is available to this account on this server.
    public var canConvert: Bool
    /// nil while unknown: Siphon learns it from the first conversion.
    public var hevcEncoding: Bool?
    public init(canConvert: Bool, hevcEncoding: Bool?) { self.canConvert = canConvert; self.hevcEncoding = hevcEncoding }
}
