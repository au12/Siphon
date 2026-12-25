package com.au12.siphon.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// Plex Media Server JSON (Accept: application/json). Plex is loose with types: the same field can be a
// number, a numeric string or a boolean spelled "1", so everything is read through the flex helpers.

internal val plexJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }
internal fun JsonObject.str(key: String): String? = prim(key)?.content
internal fun JsonObject.long(key: String): Long? = prim(key)?.let { p ->
    p.longOrNull ?: p.doubleOrNull?.takeIf { it.isFinite() }?.toLong() ?: p.booleanOrNull?.let { if (it) 1L else 0L }
}
internal fun JsonObject.int(key: String): Int? = long(key)?.toInt()
internal fun JsonObject.double(key: String): Double? = prim(key)?.doubleOrNull
internal fun JsonObject.bool(key: String): Boolean? = prim(key)?.let { p ->
    p.booleanOrNull ?: p.longOrNull?.let { it != 0L } ?: p.content.let { it == "1" || it.equals("true", ignoreCase = true) }
}
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

@Serializable
data class PlexDirectory(val key: String, val title: String, val type: String? = null, val thumb: String? = null, val art: String? = null) {
    companion object {
        fun from(o: JsonObject) = PlexDirectory(o.str("key") ?: "", o.str("title") ?: "", o.str("type"), o.str("thumb"), o.str("art"))
    }
}

@Serializable
data class PlexStream(
    val id: Int, val streamType: Int, val codec: String? = null, val bitrate: Int? = null, val bitDepth: Int? = null,
    val width: Int? = null, val height: Int? = null, val frameRate: Double? = null, val colorTrc: String? = null,
    val doviPresent: Boolean? = null, val doviProfile: Int? = null, val doviBLCompatID: Int? = null,
    val channels: Int? = null, val languageCode: String? = null, val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null, val isDefault: Boolean? = null, val selected: Boolean? = null,
    val forced: Boolean? = null, val key: String? = null, val format: String? = null,
    /** Subtitle search results: where it came from, how well it matches, and whether it's for the hard of hearing. */
    val providerTitle: String? = null, val score: Double? = null, val hearingImpaired: Boolean? = null,
) {
    companion object {
        fun from(o: JsonObject) = PlexStream(
            o.int("id") ?: 0, o.int("streamType") ?: 0, o.str("codec"), o.int("bitrate"), o.int("bitDepth"), o.int("width"),
            o.int("height"), o.double("frameRate"), o.str("colorTrc"), o.bool("DOVIPresent"), o.int("DOVIProfile"),
            o.int("DOVIBLCompatID"), o.int("channels"), o.str("languageCode"), o.str("displayTitle"),
            o.str("extendedDisplayTitle"), o.bool("default"), o.bool("selected"), o.bool("forced"), o.str("key"), o.str("format"),
            o.str("providerTitle"), o.double("score"), o.bool("hearingImpaired"),
        )
    }
}

@Serializable
data class PlexPart(val id: Int, val key: String? = null, val file: String? = null, val size: Long? = null,
                    val container: String? = null, val streams: List<PlexStream> = emptyList(),
                    /** "sd" when the server has preview pictures for the timeline. */
                    val indexes: String? = null) {
    val hasPreviews: Boolean get() = indexes?.split(",")?.contains("sd") == true

    /** The file's extension on the server, for a direct download. */
    val fileExtension: String
        get() {
            key?.let { k -> val dot = k.lastIndexOf('.'); if (dot >= 0 && '/' !in k.substring(dot)) return k.substring(dot + 1).lowercase() }
            file?.let { f -> val dot = f.lastIndexOf('.'); if (dot >= 0) return f.substring(dot + 1).lowercase() }
            return container ?: "mkv"
        }
    companion object {
        fun from(o: JsonObject) = PlexPart(o.int("id") ?: 0, o.str("key"), o.str("file"), o.long("size"), o.str("container"),
            o.objects("Stream").map(PlexStream::from), o.str("indexes"))
    }
}

@Serializable
data class PlexMedia(val id: Int, val duration: Long? = null, val bitrate: Int? = null, val width: Int? = null, val height: Int? = null,
                     val videoCodec: String? = null, val audioCodec: String? = null, val container: String? = null,
                     val videoResolution: String? = null, val parts: List<PlexPart> = emptyList()) {
    companion object {
        fun from(o: JsonObject) = PlexMedia(o.int("id") ?: 0, o.long("duration"), o.int("bitrate"), o.int("width"), o.int("height"),
            o.str("videoCodec"), o.str("audioCodec"), o.str("container"), o.str("videoResolution"), o.objects("Part").map(PlexPart::from))
    }
}

@Serializable
data class PlexRole(val tag: String? = null, val role: String? = null, val thumb: String? = null)

@Serializable
data class PlexMetadata(
    val ratingKey: String, val key: String? = null, val guid: String? = null, val type: String, val title: String,
    val titleSort: String? = null, val summary: String? = null, val year: Int? = null, val duration: Long? = null,
    val thumb: String? = null, val art: String? = null, val viewOffset: Long? = null, val viewCount: Int? = null,
    val leafCount: Int? = null, val viewedLeafCount: Int? = null, val childCount: Int? = null, val index: Int? = null,
    val parentIndex: Int? = null, val parentTitle: String? = null, val parentRatingKey: String? = null, val parentThumb: String? = null,
    val grandparentTitle: String? = null, val grandparentRatingKey: String? = null, val grandparentThumb: String? = null,
    val grandparentArt: String? = null, val contentRating: String? = null, val audienceRating: Double? = null,
    val originallyAvailableAt: String? = null, val addedAt: Long? = null, val lastViewedAt: Long? = null,
    val librarySectionID: Int? = null, val studio: String? = null, val tagline: String? = null,
    /** "video" or "audio" for playlists; a playlist's mosaic artwork; what a collection holds. */
    val playlistType: String? = null, val composite: String? = null, val subtype: String? = null, val parentYear: Int? = null,
    /** The person's own rating and the critics', 0 to 10 (five stars are 10). */
    val userRating: Double? = null, val rating: Double? = null,
    val media: List<PlexMedia> = emptyList(), val markers: List<Marker> = emptyList(), val chapters: List<Chapter> = emptyList(),
    val genres: List<String> = emptyList(), val directors: List<String> = emptyList(), val roles: List<PlexRole> = emptyList(),
    /** IDs at other databases, from Plex's Guid list: "imdb" -> "tt…", "tmdb" -> "…", "tvdb" -> "…". */
    val externalIds: Map<String, String> = emptyMap(),
) {
    val isWatched: Boolean get() = (viewCount ?: 0) > 0
    val isPlayable: Boolean get() = type == "movie" || type == "episode" || type == "clip"
    val isTrack: Boolean get() = type == "track"

    /** The lyrics stream Plex has for a track (LRC from LyricFind or a sidecar file), if any. */
    val lyricsKey: String? get() = media.firstOrNull()?.parts?.firstOrNull()?.streams?.firstOrNull { it.streamType == 4 && it.key != null }?.key
    val episodeLabel: String? get() = if (type == "episode" && parentIndex != null && index != null) "S$parentIndex E$index" else null

    /** The version to use by default: the one with the most pixels, then the highest bitrate. */
    val bestMediaIndex: Int
        get() {
            if (media.isEmpty()) return 0
            var best = 0
            media.forEachIndexed { i, m ->
                val a = (m.width ?: 0) * (m.height ?: 0)
                val b = (media[best].width ?: 0) * (media[best].height ?: 0)
                if (a > b || (a == b && (m.bitrate ?: 0) > (media[best].bitrate ?: 0))) best = i
            }
            return best
        }

    /** The shape the playback checks and download plans use. */
    fun sourceMedia(mediaIndex: Int): SourceMedia? {
        val m = media.getOrNull(mediaIndex) ?: return null
        val parts = m.parts
        val streams = parts.firstOrNull()?.streams ?: emptyList()
        val sizes = parts.mapNotNull { it.size }
        val vs = streams.firstOrNull { it.streamType == 1 }
        val video = vs?.let { s ->
            val hdr = when {
                s.doviPresent == true -> HDRFormat.DOLBY_VISION
                s.colorTrc == "smpte2084" -> HDRFormat.HDR10
                s.colorTrc == "arib-std-b67" -> HDRFormat.HLG
                else -> HDRFormat.NONE
            }
            VideoTrack(PlexCodec.normalize(s.codec ?: m.videoCodec ?: ""), s.width ?: m.width ?: 0, s.height ?: m.height ?: 0,
                s.bitDepth ?: 8, s.frameRate, s.bitrate, hdr,
                if (hdr == HDRFormat.DOLBY_VISION) s.doviProfile else null, if (hdr == HDRFormat.DOLBY_VISION) s.doviBLCompatID else null)
        }
        val audioStreams = streams.filter { it.streamType == 2 }
        val anySelected = audioStreams.any { it.selected == true }
        val audio = audioStreams.map { s ->
            AudioTrack(s.id, PlexCodec.normalize(s.codec ?: ""), s.channels, s.bitrate,
                if (anySelected) s.selected == true else s.isDefault == true, s.languageCode, s.extendedDisplayTitle ?: s.displayTitle)
        }
        val subtitles = streams.filter { it.streamType == 3 }.map { s ->
            SubtitleTrack(s.id, PlexCodec.normalize(s.codec ?: s.format ?: ""), s.forced == true, s.isDefault == true || s.selected == true,
                s.key != null, s.key, s.languageCode, s.extendedDisplayTitle ?: s.displayTitle)
        }
        return SourceMedia(PlexCodec.container(m.container ?: parts.firstOrNull()?.container ?: ""), m.duration ?: duration ?: 0,
            m.bitrate, if (sizes.isEmpty()) null else sizes.sum(), parts.size, video, audio, subtitles, markers, chapters)
    }

    companion object {
        fun from(o: JsonObject): PlexMetadata = PlexMetadata(
            ratingKey = o.str("ratingKey") ?: "", key = o.str("key"), guid = o.str("guid"), type = o.str("type") ?: "",
            title = o.str("title") ?: "", titleSort = o.str("titleSort"), summary = o.str("summary"), year = o.int("year"),
            duration = o.long("duration"), thumb = o.str("thumb"), art = o.str("art"), viewOffset = o.long("viewOffset"),
            viewCount = o.int("viewCount"), leafCount = o.int("leafCount"), viewedLeafCount = o.int("viewedLeafCount"),
            childCount = o.int("childCount"), index = o.int("index"), parentIndex = o.int("parentIndex"),
            parentTitle = o.str("parentTitle"), parentRatingKey = o.str("parentRatingKey"), parentThumb = o.str("parentThumb"),
            grandparentTitle = o.str("grandparentTitle"), grandparentRatingKey = o.str("grandparentRatingKey"),
            grandparentThumb = o.str("grandparentThumb"), grandparentArt = o.str("grandparentArt"),
            contentRating = o.str("contentRating"), audienceRating = o.double("audienceRating"),
            originallyAvailableAt = o.str("originallyAvailableAt"), addedAt = o.long("addedAt"), lastViewedAt = o.long("lastViewedAt"),
            librarySectionID = o.int("librarySectionID"), studio = o.str("studio"), tagline = o.str("tagline"),
            playlistType = o.str("playlistType"), composite = o.str("composite"), subtype = o.str("subtype"), parentYear = o.int("parentYear"),
            userRating = o.double("userRating"), rating = o.double("rating"),
            media = o.objects("Media").map(PlexMedia::from),
            markers = o.objects("Marker").mapNotNull { mk ->
                val t = mk.str("type"); val s = mk.long("startTimeOffset"); val e = mk.long("endTimeOffset")
                if (t != null && s != null && e != null) Marker(t, s, e) else null
            },
            chapters = o.objects("Chapter").mapNotNull { ch ->
                val s = ch.long("startTimeOffset"); val e = ch.long("endTimeOffset")
                if (s != null && e != null) Chapter(ch.str("tag"), s, e) else null
            },
            genres = o.objects("Genre").mapNotNull { it.str("tag") },
            directors = o.objects("Director").mapNotNull { it.str("tag") },
            roles = o.objects("Role").map { PlexRole(it.str("tag"), it.str("role"), it.str("thumb")) },
            externalIds = o.objects("Guid").mapNotNull { it.str("id") }.mapNotNull { g ->
                val i = g.indexOf("://")
                if (i <= 0 || i + 3 >= g.length) null else g.substring(0, i) to g.substring(i + 3)
            }.toMap(),
        )
    }
}

data class PlexHub(val key: String?, val title: String, val type: String?, val hubIdentifier: String?, val more: Boolean, val metadata: List<PlexMetadata>)

/** A MediaContainer response, read leniently. */
class PlexMediaContainer(val root: JsonObject) {
    val size: Int? get() = root.int("size")
    val totalSize: Int? get() = root.int("totalSize")
    val allowSync: Boolean? get() = root.bool("allowSync")
    val metadata: List<PlexMetadata> get() = root.objects("Metadata").map(PlexMetadata::from)
    val directories: List<PlexDirectory> get() = root.objects("Directory").map(PlexDirectory::from)
    /** Subtitle search results come back as bare streams. */
    val streams: List<PlexStream> get() = root.objects("Stream").map(PlexStream::from)
    val hubs: List<PlexHub>
        get() = root.objects("Hub").map {
            PlexHub(it.str("key"), it.str("title") ?: "", it.str("type"), it.str("hubIdentifier"), it.bool("more") ?: false,
                it.objects("Metadata").map(PlexMetadata::from))
        }

    companion object {
        fun parse(text: String): PlexMediaContainer {
            val obj = plexJson.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())
            return PlexMediaContainer(obj["MediaContainer"] as? JsonObject ?: JsonObject(emptyMap()))
        }
    }
}

/** Plex's codec and container names mapped onto the ones the playback checks use. */
object PlexCodec {
    private val aliases = mapOf(
        "h265" to "hevc", "x265" to "hevc", "hev1" to "hevc", "hvc1" to "hevc", "avc" to "h264", "avc1" to "h264", "x264" to "h264",
        "mpeg2video" to "mpeg2", "mpeg1video" to "mpeg2", "dca" to "dts", "dts-hd" to "dts", "dtshd" to "dts", "mp4a" to "aac",
        "wmv3" to "vc1", "wvc1" to "vc1", "subrip" to "srt", "pgssub" to "pgs", "hdmv_pgs_subtitle" to "pgs", "dvd_subtitle" to "vobsub",
        "dvdsub" to "vobsub", "ssa" to "ass", "tx3g" to "mov_text", "vp09" to "vp9", "av01" to "av1", "mlp" to "truehd", "vtt" to "webvtt",
    )

    fun normalize(codec: String): String {
        val c = codec.lowercase()
        if (c.startsWith("pcm")) return "pcm"
        return aliases[c] ?: c
    }

    fun container(container: String): String = when (val c = container.lowercase()) {
        "matroska", "mka" -> "mkv"
        "mpegts", "m2ts", "mts" -> "ts"
        "quicktime" -> "mov"
        else -> c
    }
}

internal fun JsonElement.asObjectList(): List<JsonObject> = (this as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
