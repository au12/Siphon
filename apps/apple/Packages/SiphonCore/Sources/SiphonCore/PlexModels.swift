import Foundation

// Plex Media Server JSON (Accept: application/json). Plex is loose with types: the same field can be a
// number, a numeric string or a boolean spelled "1", so everything decodes through the Flex helpers.

public struct PlexContainer<T: Decodable>: Decodable {
    public var mediaContainer: T
    enum CodingKeys: String, CodingKey { case mediaContainer = "MediaContainer" }
}

public struct PlexMetadataContainer: Decodable {
    public var size: Int?
    public var totalSize: Int?
    public var offset: Int?
    public var allowSync: Bool?
    public var librarySectionID: Int?
    public var metadata: [PlexMetadata]
    public var directories: [PlexDirectory]
    public var hubs: [PlexHub]
    /// Subtitle search results come back as bare streams.
    public var streams: [PlexStream]

    enum CodingKeys: String, CodingKey {
        case size, totalSize, offset, allowSync, librarySectionID
        case metadata = "Metadata", directories = "Directory", hubs = "Hub", streams = "Stream"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        size = c.flexInt(.size)
        totalSize = c.flexInt(.totalSize)
        offset = c.flexInt(.offset)
        allowSync = c.flexBool(.allowSync)
        librarySectionID = c.flexInt(.librarySectionID)
        metadata = (try? c.decodeIfPresent([PlexMetadata].self, forKey: .metadata)) ?? []
        directories = (try? c.decodeIfPresent([PlexDirectory].self, forKey: .directories)) ?? []
        hubs = (try? c.decodeIfPresent([PlexHub].self, forKey: .hubs)) ?? []
        streams = (try? c.decodeIfPresent([PlexStream].self, forKey: .streams)) ?? []
    }
}

public struct PlexHub: Decodable, Hashable, Sendable {
    public var key: String?
    public var title: String
    public var type: String?
    public var hubIdentifier: String?
    public var size: Int?
    public var more: Bool?
    public var metadata: [PlexMetadata]

    enum CodingKeys: String, CodingKey { case key, title, type, hubIdentifier, size, more, metadata = "Metadata" }

    /// A row Siphon makes itself (playlists on Home, for example).
    public init(title: String, type: String?, metadata: [PlexMetadata], key: String? = nil, hubIdentifier: String? = nil) {
        self.key = key; self.title = title; self.type = type; self.hubIdentifier = hubIdentifier
        size = metadata.count; more = false; self.metadata = metadata
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        key = c.flexString(.key)
        title = c.flexString(.title) ?? ""
        type = c.flexString(.type)
        hubIdentifier = c.flexString(.hubIdentifier)
        size = c.flexInt(.size)
        more = c.flexBool(.more)
        metadata = (try? c.decodeIfPresent([PlexMetadata].self, forKey: .metadata)) ?? []
    }
}

/// A library section (GET /library/sections) or any other directory entry.
public struct PlexDirectory: Decodable, Hashable, Sendable, Identifiable {
    public var key: String
    public var title: String
    public var type: String?
    public var agent: String?
    public var uuid: String?
    public var thumb: String?
    public var art: String?
    public var id: String { key }

    enum CodingKeys: String, CodingKey { case key, title, type, agent, uuid, thumb, art }

    public init(key: String, title: String, type: String?) {
        self.key = key; self.title = title; self.type = type
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        key = c.flexString(.key) ?? ""
        title = c.flexString(.title) ?? ""
        type = c.flexString(.type)
        agent = c.flexString(.agent)
        uuid = c.flexString(.uuid)
        thumb = c.flexString(.thumb)
        art = c.flexString(.art)
    }
}

public struct PlexMetadata: Decodable, Hashable, Sendable, Identifiable {
    public var ratingKey: String
    public var key: String?
    public var guid: String?
    public var type: String
    public var title: String
    public var titleSort: String?
    public var summary: String?
    public var year: Int?
    public var duration: Int64?
    public var thumb: String?
    public var art: String?
    public var viewOffset: Int64?
    public var viewCount: Int?
    public var leafCount: Int?
    public var viewedLeafCount: Int?
    public var childCount: Int?
    public var index: Int?
    public var parentIndex: Int?
    public var parentTitle: String?
    public var parentRatingKey: String?
    public var parentThumb: String?
    public var grandparentTitle: String?
    public var grandparentRatingKey: String?
    public var grandparentThumb: String?
    public var grandparentArt: String?
    public var contentRating: String?
    public var audienceRating: Double?
    public var originallyAvailableAt: String?
    public var addedAt: Int64?
    public var updatedAt: Int64?
    public var lastViewedAt: Int64?
    public var librarySectionID: Int?
    public var studio: String?
    public var tagline: String?
    /// "video" or "audio" for playlists.
    public var playlistType: String?
    /// A playlist's mosaic artwork.
    public var composite: String?
    /// For collections: what they hold ("movie", "show").
    public var subtype: String?
    public var parentYear: Int?
    /// The person's own rating, 0 to 10 (five stars are 10).
    public var userRating: Double?
    /// The critics' rating, 0 to 10.
    public var rating: Double?
    public var media: [PlexMedia]
    public var markers: [PlexMarker]
    public var chapters: [PlexChapter]
    public var genres: [String]
    public var directors: [String]
    public var roles: [PlexRole]
    /// IDs at other databases, from Plex's Guid list: "imdb" -> "tt…", "tmdb" -> "…", "tvdb" -> "…".
    public var externalIds: [String: String] = [:]

    public var id: String { ratingKey }

    enum CodingKeys: String, CodingKey {
        case ratingKey, key, guid, type, title, titleSort, summary, year, duration, thumb, art, viewOffset, viewCount
        case leafCount, viewedLeafCount, childCount, index, parentIndex, parentTitle, parentRatingKey, parentThumb
        case grandparentTitle, grandparentRatingKey, grandparentThumb, grandparentArt, contentRating, audienceRating
        case originallyAvailableAt, addedAt, updatedAt, lastViewedAt, librarySectionID, studio, tagline
        case playlistType, composite, subtype, parentYear, userRating, rating
        case media = "Media", markers = "Marker", chapters = "Chapter", genres = "Genre", directors = "Director", roles = "Role"
        case guids = "Guid"
    }

    struct GuidTag: Decodable { var id: String? }

    struct Tag: Decodable { var tag: String? }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ratingKey = c.flexString(.ratingKey) ?? ""
        key = c.flexString(.key)
        guid = c.flexString(.guid)
        type = c.flexString(.type) ?? ""
        title = c.flexString(.title) ?? ""
        titleSort = c.flexString(.titleSort)
        summary = c.flexString(.summary)
        year = c.flexInt(.year)
        duration = c.flexInt64(.duration)
        thumb = c.flexString(.thumb)
        art = c.flexString(.art)
        viewOffset = c.flexInt64(.viewOffset)
        viewCount = c.flexInt(.viewCount)
        leafCount = c.flexInt(.leafCount)
        viewedLeafCount = c.flexInt(.viewedLeafCount)
        childCount = c.flexInt(.childCount)
        index = c.flexInt(.index)
        parentIndex = c.flexInt(.parentIndex)
        parentTitle = c.flexString(.parentTitle)
        parentRatingKey = c.flexString(.parentRatingKey)
        parentThumb = c.flexString(.parentThumb)
        grandparentTitle = c.flexString(.grandparentTitle)
        grandparentRatingKey = c.flexString(.grandparentRatingKey)
        grandparentThumb = c.flexString(.grandparentThumb)
        grandparentArt = c.flexString(.grandparentArt)
        contentRating = c.flexString(.contentRating)
        audienceRating = c.flexDouble(.audienceRating)
        originallyAvailableAt = c.flexString(.originallyAvailableAt)
        addedAt = c.flexInt64(.addedAt)
        updatedAt = c.flexInt64(.updatedAt)
        lastViewedAt = c.flexInt64(.lastViewedAt)
        librarySectionID = c.flexInt(.librarySectionID)
        studio = c.flexString(.studio)
        tagline = c.flexString(.tagline)
        playlistType = c.flexString(.playlistType)
        composite = c.flexString(.composite)
        subtype = c.flexString(.subtype)
        parentYear = c.flexInt(.parentYear)
        userRating = c.flexDouble(.userRating)
        rating = c.flexDouble(.rating)
        media = (try? c.decodeIfPresent([PlexMedia].self, forKey: .media)) ?? []
        markers = (try? c.decodeIfPresent([PlexMarker].self, forKey: .markers)) ?? []
        for g in ((try? c.decodeIfPresent([GuidTag].self, forKey: .guids)) ?? []).compactMap(\.id) {
            guard let r = g.range(of: "://"), r.lowerBound > g.startIndex, r.upperBound < g.endIndex else { continue }
            externalIds[String(g[..<r.lowerBound])] = String(g[r.upperBound...])
        }
        chapters = (try? c.decodeIfPresent([PlexChapter].self, forKey: .chapters)) ?? []
        genres = ((try? c.decodeIfPresent([Tag].self, forKey: .genres)) ?? []).compactMap { $0.tag }
        directors = ((try? c.decodeIfPresent([Tag].self, forKey: .directors)) ?? []).compactMap { $0.tag }
        roles = (try? c.decodeIfPresent([PlexRole].self, forKey: .roles)) ?? []
    }

    /// True once played to the end at least once (movies, episodes).
    public var isWatched: Bool { (viewCount ?? 0) > 0 }
    public var isPlayable: Bool { type == "movie" || type == "episode" || type == "clip" }
    public var isTrack: Bool { type == "track" }
    /// The lyrics stream Plex has for a track (LRC from LyricFind or a sidecar file), if any.
    public var lyricsKey: String? {
        media.first?.parts.first?.streams.first(where: { $0.streamType == 4 && $0.key != nil })?.key
    }

    /// "S2 E4" for episodes.
    public var episodeLabel: String? {
        guard type == "episode", let s = parentIndex, let e = index else { return nil }
        return "S\(s) E\(e)"
    }

    /// The version to use by default: the one with the most pixels, then the highest bitrate.
    public var bestMediaIndex: Int {
        guard !media.isEmpty else { return 0 }
        var best = 0
        for (i, m) in media.enumerated() {
            let a = (m.width ?? 0) * (m.height ?? 0), b = (media[best].width ?? 0) * (media[best].height ?? 0)
            if a > b || (a == b && (m.bitrate ?? 0) > (media[best].bitrate ?? 0)) { best = i }
        }
        return best
    }

    /// The shape the playback checks and download plans use.
    public func sourceMedia(mediaIndex: Int) -> SourceMedia? {
        guard media.indices.contains(mediaIndex) else { return nil }
        let m = media[mediaIndex]
        let parts = m.parts
        let streams = parts.first?.streams ?? []
        let container = PlexCodec.container(m.container ?? parts.first?.container ?? "")
        let sizes = parts.compactMap { $0.size }
        let size: Int64? = sizes.isEmpty ? nil : sizes.reduce(0, +)

        var video: VideoTrack?
        if let s = streams.first(where: { $0.streamType == 1 }) {
            var hdr = HDRFormat.none
            if s.doviPresent == true { hdr = .dolbyvision }
            else if s.colorTrc == "smpte2084" { hdr = .hdr10 }
            else if s.colorTrc == "arib-std-b67" { hdr = .hlg }
            video = VideoTrack(codec: PlexCodec.normalize(s.codec ?? m.videoCodec ?? ""),
                               width: s.width ?? m.width ?? 0, height: s.height ?? m.height ?? 0,
                               bitDepth: s.bitDepth ?? 8, frameRate: s.frameRate, bitrateKbps: s.bitrate,
                               hdr: hdr, dvProfile: hdr == .dolbyvision ? s.doviProfile : nil,
                               dvCompat: hdr == .dolbyvision ? s.doviBLCompatID : nil)
        }
        let audioStreams = streams.filter { $0.streamType == 2 }
        let anySelected = audioStreams.contains { $0.selected == true }
        let audio = audioStreams.map { s in
            AudioTrack(id: s.id, codec: PlexCodec.normalize(s.codec ?? ""), channels: s.channels, bitrateKbps: s.bitrate,
                       isDefault: anySelected ? (s.selected == true) : (s.isDefault == true),
                       language: s.languageCode, title: s.extendedDisplayTitle ?? s.displayTitle)
        }
        let subtitles = streams.filter { $0.streamType == 3 }.map { s in
            SubtitleTrack(id: s.id, codec: PlexCodec.normalize(s.codec ?? s.format ?? ""), forced: s.forced == true,
                          isDefault: s.isDefault == true || s.selected == true, external: s.key != nil, key: s.key,
                          language: s.languageCode, title: s.extendedDisplayTitle ?? s.displayTitle)
        }
        return SourceMedia(container: container, durationMs: m.duration ?? duration ?? 0, bitrateKbps: m.bitrate,
                           sizeBytes: size, partCount: parts.count, video: video, audio: audio, subtitles: subtitles,
                           markers: markers.compactMap { mk in
                               guard let t = mk.type, let s = mk.startTimeOffset, let e = mk.endTimeOffset else { return nil }
                               return Marker(type: t, startMs: s, endMs: e)
                           },
                           chapters: chapters.compactMap { ch in
                               guard let s = ch.startTimeOffset, let e = ch.endTimeOffset else { return nil }
                               return Chapter(title: ch.tag, startMs: s, endMs: e)
                           })
    }
}

public struct PlexRole: Decodable, Hashable, Sendable {
    public var tag: String?
    public var role: String?
    public var thumb: String?
}

public struct PlexMedia: Decodable, Hashable, Sendable {
    public var id: Int
    public var duration: Int64?
    public var bitrate: Int?
    public var width: Int?
    public var height: Int?
    public var audioChannels: Int?
    public var audioCodec: String?
    public var videoCodec: String?
    public var videoResolution: String?
    public var container: String?
    public var videoProfile: String?
    public var optimizedForStreaming: Bool?
    public var parts: [PlexPart]

    enum CodingKeys: String, CodingKey {
        case id, duration, bitrate, width, height, audioChannels, audioCodec, videoCodec, videoResolution, container
        case videoProfile, optimizedForStreaming, parts = "Part"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.flexInt(.id) ?? 0
        duration = c.flexInt64(.duration)
        bitrate = c.flexInt(.bitrate)
        width = c.flexInt(.width)
        height = c.flexInt(.height)
        audioChannels = c.flexInt(.audioChannels)
        audioCodec = c.flexString(.audioCodec)
        videoCodec = c.flexString(.videoCodec)
        videoResolution = c.flexString(.videoResolution)
        container = c.flexString(.container)
        videoProfile = c.flexString(.videoProfile)
        optimizedForStreaming = c.flexBool(.optimizedForStreaming)
        parts = (try? c.decodeIfPresent([PlexPart].self, forKey: .parts)) ?? []
    }
}

public struct PlexPart: Decodable, Hashable, Sendable {
    public var id: Int
    public var key: String?
    public var duration: Int64?
    public var file: String?
    public var size: Int64?
    public var container: String?
    /// "sd" when the server has preview pictures for the timeline.
    public var indexes: String?
    public var streams: [PlexStream]

    public var hasPreviews: Bool { indexes?.split(separator: ",").contains("sd") ?? false }

    enum CodingKeys: String, CodingKey { case id, key, duration, file, size, container, indexes, streams = "Stream" }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.flexInt(.id) ?? 0
        key = c.flexString(.key)
        duration = c.flexInt64(.duration)
        file = c.flexString(.file)
        size = c.flexInt64(.size)
        container = c.flexString(.container)
        indexes = c.flexString(.indexes)
        streams = (try? c.decodeIfPresent([PlexStream].self, forKey: .streams)) ?? []
    }

    /// The file's name on the server, for the extension of a direct download.
    public var fileExtension: String {
        if let k = key, let dot = k.lastIndex(of: "."), !k[dot...].contains("/") { return String(k[k.index(after: dot)...]).lowercased() }
        if let f = file, let dot = f.lastIndex(of: ".") { return String(f[f.index(after: dot)...]).lowercased() }
        return container ?? "mkv"
    }
}

public struct PlexStream: Decodable, Hashable, Sendable {
    public var id: Int
    public var streamType: Int
    public var codec: String?
    public var index: Int?
    public var bitrate: Int?
    public var bitDepth: Int?
    public var width: Int?
    public var height: Int?
    public var frameRate: Double?
    public var colorTrc: String?
    public var doviPresent: Bool?
    public var doviProfile: Int?
    public var doviBLCompatID: Int?
    public var channels: Int?
    public var language: String?
    public var languageCode: String?
    public var title: String?
    public var displayTitle: String?
    public var extendedDisplayTitle: String?
    public var isDefault: Bool?
    public var selected: Bool?
    public var forced: Bool?
    public var key: String?
    public var format: String?
    public var profile: String?
    /// Subtitle search results: where it came from, how well it matches, and whether it's for the hard of hearing.
    public var providerTitle: String?
    public var score: Double?
    public var hearingImpaired: Bool?

    enum CodingKeys: String, CodingKey {
        case id, streamType, codec, index, bitrate, bitDepth, width, height, frameRate, colorTrc
        case doviPresent = "DOVIPresent", doviProfile = "DOVIProfile", doviBLCompatID = "DOVIBLCompatID"
        case channels, language, languageCode, title, displayTitle, extendedDisplayTitle
        case isDefault = "default", selected, forced, key, format, profile, providerTitle, score, hearingImpaired
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.flexInt(.id) ?? 0
        streamType = c.flexInt(.streamType) ?? 0
        codec = c.flexString(.codec)
        index = c.flexInt(.index)
        bitrate = c.flexInt(.bitrate)
        bitDepth = c.flexInt(.bitDepth)
        width = c.flexInt(.width)
        height = c.flexInt(.height)
        frameRate = c.flexDouble(.frameRate)
        colorTrc = c.flexString(.colorTrc)
        doviPresent = c.flexBool(.doviPresent)
        doviProfile = c.flexInt(.doviProfile)
        doviBLCompatID = c.flexInt(.doviBLCompatID)
        channels = c.flexInt(.channels)
        language = c.flexString(.language)
        languageCode = c.flexString(.languageCode)
        title = c.flexString(.title)
        displayTitle = c.flexString(.displayTitle)
        extendedDisplayTitle = c.flexString(.extendedDisplayTitle)
        isDefault = c.flexBool(.isDefault)
        selected = c.flexBool(.selected)
        forced = c.flexBool(.forced)
        key = c.flexString(.key)
        format = c.flexString(.format)
        profile = c.flexString(.profile)
        providerTitle = c.flexString(.providerTitle)
        score = c.flexDouble(.score)
        hearingImpaired = c.flexBool(.hearingImpaired)
    }
}

public struct PlexMarker: Decodable, Hashable, Sendable {
    public var type: String?
    public var startTimeOffset: Int64?
    public var endTimeOffset: Int64?
    enum CodingKeys: String, CodingKey { case type, startTimeOffset, endTimeOffset }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        type = c.flexString(.type); startTimeOffset = c.flexInt64(.startTimeOffset); endTimeOffset = c.flexInt64(.endTimeOffset)
    }
}

public struct PlexChapter: Decodable, Hashable, Sendable {
    public var tag: String?
    public var startTimeOffset: Int64?
    public var endTimeOffset: Int64?
    public var thumb: String?
    enum CodingKeys: String, CodingKey { case tag, startTimeOffset, endTimeOffset, thumb }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        tag = c.flexString(.tag); startTimeOffset = c.flexInt64(.startTimeOffset)
        endTimeOffset = c.flexInt64(.endTimeOffset); thumb = c.flexString(.thumb)
    }
}

/// Plex's codec and container names mapped onto the ones the playback checks use.
public enum PlexCodec {
    static let aliases: [String: String] = [
        "h265": "hevc", "x265": "hevc", "hev1": "hevc", "hvc1": "hevc", "avc": "h264", "avc1": "h264", "x264": "h264",
        "mpeg2video": "mpeg2", "mpeg1video": "mpeg2", "dca": "dts", "dts-hd": "dts", "dtshd": "dts", "mp4a": "aac",
        "wmv3": "vc1", "wvc1": "vc1", "subrip": "srt", "pgssub": "pgs", "hdmv_pgs_subtitle": "pgs", "dvd_subtitle": "vobsub",
        "dvdsub": "vobsub", "ssa": "ass", "tx3g": "mov_text", "vp09": "vp9", "av01": "av1", "mlp": "truehd", "vtt": "webvtt",
    ]

    public static func normalize(_ codec: String) -> String {
        let c = codec.lowercased()
        if c.hasPrefix("pcm") { return "pcm" }
        return aliases[c] ?? c
    }

    public static func container(_ container: String) -> String {
        let c = container.lowercased()
        switch c {
        case "matroska", "mka": return "mkv"
        case "mpegts", "m2ts", "mts": return "ts"
        case "quicktime": return "mov"
        default: return c
        }
    }
}

// MARK: - Flexible decoding

extension KeyedDecodingContainer {
    func flexString(_ key: Key) -> String? {
        if let s = try? decodeIfPresent(String.self, forKey: key) { return s }
        if let i = try? decodeIfPresent(Int64.self, forKey: key) { return String(i) }
        if let d = try? decodeIfPresent(Double.self, forKey: key) { return String(d) }
        return nil
    }

    func flexInt64(_ key: Key) -> Int64? {
        if let i = try? decodeIfPresent(Int64.self, forKey: key) { return i }
        if let d = try? decodeIfPresent(Double.self, forKey: key), d.isFinite { return Int64(d) }
        if let s = try? decodeIfPresent(String.self, forKey: key) {
            if let i = Int64(s) { return i }
            if let d = Double(s), d.isFinite { return Int64(d) }
        }
        if let b = try? decodeIfPresent(Bool.self, forKey: key) { return b ? 1 : 0 }
        return nil
    }

    func flexInt(_ key: Key) -> Int? { flexInt64(key).map { Int(truncatingIfNeeded: $0) } }

    func flexDouble(_ key: Key) -> Double? {
        if let d = try? decodeIfPresent(Double.self, forKey: key) { return d }
        if let s = try? decodeIfPresent(String.self, forKey: key) { return Double(s) }
        return nil
    }

    func flexBool(_ key: Key) -> Bool? {
        if let b = try? decodeIfPresent(Bool.self, forKey: key) { return b }
        if let i = try? decodeIfPresent(Int.self, forKey: key) { return i != 0 }
        if let s = try? decodeIfPresent(String.self, forKey: key) { return s == "1" || s.lowercased() == "true" }
        return nil
    }
}
