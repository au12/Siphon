package com.au12.siphon.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class DownloadState {
    @SerialName("queued") QUEUED,
    @SerialName("waitingForServer") WAITING_FOR_SERVER,
    @SerialName("converting") CONVERTING,
    @SerialName("downloading") DOWNLOADING,
    @SerialName("verifying") VERIFYING,
    @SerialName("ready") READY,
    @SerialName("paused") PAUSED,
    @SerialName("failed") FAILED;

    val isActive: Boolean get() = this in setOf(QUEUED, WAITING_FOR_SERVER, CONVERTING, DOWNLOADING, VERIFYING)

    /** The name used in record.json and the shared spec. */
    val wire: String get() = when (this) {
        QUEUED -> "queued"; WAITING_FOR_SERVER -> "waitingForServer"; CONVERTING -> "converting"; DOWNLOADING -> "downloading"
        VERIFYING -> "verifying"; READY -> "ready"; PAUSED -> "paused"; FAILED -> "failed"
    }
}

/** One file of a download; multi-part movies have several. */
@Serializable
data class DownloadPart(
    val index: Int,
    val fileName: String,
    val remotePath: String? = null,
    val queueItem: Long? = null,
    val total: Long? = null,
    val chunkSize: Long? = null,
    val done: List<Int> = emptyList(),
    val validator: String? = null,
) {
    val ranges: List<ByteRange> get() = if (total != null && chunkSize != null) Chunking.ranges(total, chunkSize) else emptyList()
    val bytesDone: Long get() = ranges.let { r -> done.sumOf { i -> r.getOrNull(i)?.length ?: 0L } }
    val isComplete: Boolean get() = total != null && chunkSize != null && done.toSet().size == ranges.size
    val missing: List<Int> get() { val have = done.toSet(); return ranges.indices.filter { it !in have } }

    fun markDone(chunk: Int) = if (chunk in done) this else copy(done = (done + chunk).sorted())

    /** Starts the part over: the server's file changed. */
    fun reset(newTotal: Long?) = copy(total = newTotal, chunkSize = newTotal?.let { Chunking.chunkSize(it) }, done = emptyList(), validator = null)
}

@Serializable
data class LocalSubtitle(val streamId: Int, val fileName: String, val codec: String, val language: String? = null,
                         val title: String? = null, val forced: Boolean = false)

@Serializable
data class VerifyResult(val ok: Boolean, val engine: String, val detail: String, val checkedAt: Long = System.currentTimeMillis())

/** Everything Siphon knows about one download; self-contained so it plays offline. */
@Serializable
data class DownloadRecord(
    val id: String,
    val nonce: String = UUID.randomUUID().toString(),
    val serverId: String,
    val serverName: String,
    val ratingKey: String,
    val type: String,
    val title: String,
    val showTitle: String? = null,
    val showRatingKey: String? = null,
    val seasonIndex: Int? = null,
    val episodeIndex: Int? = null,
    val year: Int? = null,
    val summary: String? = null,
    val contentRating: String? = null,
    val presetId: String,
    val plan: DownloadPlan,
    val source: SourceMedia,
    val mediaIndex: Int,
    val engine: String,
    val parts: List<DownloadPart>,
    val subtitles: List<LocalSubtitle> = emptyList(),
    val state: DownloadState = DownloadState.QUEUED,
    val error: String? = null,
    val serverProgress: Double? = null,
    val hardwareConversion: Boolean? = null,
    val verify: VerifyResult? = null,
    val order: Double,
    val addedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val posterFile: String? = null,
    val backdropFile: String? = null,
    val viewOffsetMs: Long = 0,
    val watched: Boolean = false,
    val watchDirty: Boolean = false,
    val watchChangedAt: Long? = null,
    val lastPlayedAt: Long? = null,
    /** The keep-downloaded rule that added this download, or null when the person added it. */
    val ruleId: String? = null,
    /** When this device learned it was watched (ms); keep-downloaded rules remove watched episodes from this time. */
    val watchedAt: Long? = null,
    /** The person chose "Download now": Wi-Fi only and charging only don't hold this one back. */
    val downloadNow: Boolean = false,
    /** For music: the album a track is on (the artist is [showTitle]). */
    val albumTitle: String? = null,
    val albumRatingKey: String? = null,
    /** The Plex account (Plex Home profile) that downloaded it; its watch state syncs as that profile. */
    val accountId: Long? = null,
) {
    /** A change of watched state, keeping [watchedAt] in step. */
    fun markWatched(value: Boolean, at: Long = System.currentTimeMillis()): DownloadRecord = when {
        value && !watched -> copy(watched = true, watchedAt = at)
        !value -> copy(watched = false, watchedAt = null)
        else -> this
    }

    /** What the keep-downloaded planner needs to know about this download. */
    fun ruleRecord(playing: Boolean): RuleRecord =
        RuleRecord(id, ratingKey, ruleId, state.wire, watched, watchedAt?.let { it / 1000 }, playing)

    val bytesDone: Long get() = parts.sumOf { it.bytesDone }
    val bytesTotal: Long get() = if (parts.all { it.total != null }) parts.sumOf { it.total ?: 0L } else plan.bytes
    val isEpisode: Boolean get() = type == "episode"
    val isTrack: Boolean get() = type == "track"
    val episodeLabel: String? get() = if (isEpisode && seasonIndex != null && episodeIndex != null) "S$seasonIndex E$episodeIndex" else null
    val displayTitle: String get() = when {
        isEpisode && showTitle != null -> "$showTitle · ${episodeLabel ?: title}"
        isTrack && showTitle != null -> "$showTitle · $title"
        else -> title
    }
    val resumeFraction: Double get() = if (source.durationMs > 0) minOf(1.0, viewOffsetMs.toDouble() / source.durationMs) else 0.0
    val needsServer: Boolean get() = plan.kind == DownloadPlan.Kind.REMUX || plan.kind == DownloadPlan.Kind.CONVERT

    companion object {
        fun makeId(serverId: String, ratingKey: String): String =
            "$serverId-$ratingKey".map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("")

        fun create(serverId: String, serverName: String, item: PlexMetadata, presetId: String, plan: DownloadPlan,
                   source: SourceMedia, mediaIndex: Int, order: Double): DownloadRecord {
            val remote = item.media.getOrNull(mediaIndex)?.parts ?: emptyList()
            val ext = if (plan.kind == DownloadPlan.Kind.ORIGINAL) remote.firstOrNull()?.fileExtension ?: source.container else plan.container ?: "mkv"
            val count = maxOf(1, source.partCount)
            val parts = (0 until count).map { i ->
                var p = DownloadPart(i, if (count == 1) "media.$ext" else "media-${i + 1}.$ext",
                    remotePath = if (plan.kind == DownloadPlan.Kind.ORIGINAL) remote.getOrNull(i)?.key else null)
                val size = remote.getOrNull(i)?.size
                if (plan.kind == DownloadPlan.Kind.ORIGINAL && size != null && size > 0) p = p.reset(size)
                p
            }
            return DownloadRecord(
                id = makeId(serverId, item.ratingKey), serverId = serverId, serverName = serverName, ratingKey = item.ratingKey,
                type = item.type, title = item.title, showTitle = item.grandparentTitle, showRatingKey = item.grandparentRatingKey,
                seasonIndex = item.parentIndex, episodeIndex = item.index, year = item.year, summary = item.summary,
                contentRating = item.contentRating, presetId = presetId, plan = plan, source = source, mediaIndex = mediaIndex,
                engine = if (source.partCount > 1) "mpv" else plan.engine ?: "mpv", parts = parts, order = order,
                viewOffsetMs = item.viewOffset ?: 0, watched = item.isWatched,
                watchedAt = if (item.isWatched) (item.lastViewedAt?.let { it * 1000 } ?: System.currentTimeMillis()) else null,
                albumTitle = if (item.type == "track") item.parentTitle else null,
                albumRatingKey = if (item.type == "track") item.parentRatingKey else null,
            )
        }
    }
}

@Serializable
data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1
    val header: String get() = "bytes=$start-$end"
}

object Chunking {
    const val MIN_CHUNK: Long = 32L shl 20
    const val MAX_CHUNK: Long = 256L shl 20

    /** 32 MiB, growing so no file has more than about 256 chunks, capped at 256 MiB. Same as the Apple apps. */
    fun chunkSize(total: Long): Long {
        val target = (total + 255) / 256
        val rounded = ((target + (1L shl 20) - 1) shr 20) shl 20
        return minOf(MAX_CHUNK, maxOf(MIN_CHUNK, rounded))
    }

    fun ranges(total: Long, chunk: Long): List<ByteRange> {
        if (total <= 0 || chunk <= 0) return emptyList()
        val out = ArrayList<ByteRange>()
        var start = 0L
        while (start < total) {
            val end = minOf(total, start + chunk) - 1
            out += ByteRange(start, end)
            start = end + 1
        }
        return out
    }
}

/** "bytes 0-99/1000". */
data class ContentRange(val start: Long, val end: Long, val total: Long?) {
    companion object {
        fun parse(header: String?): ContentRange? {
            val h = header?.trim()?.lowercase() ?: return null
            if (!h.startsWith("bytes ")) return null
            val halves = h.removePrefix("bytes ").split("/", limit = 2)
            if (halves.size != 2) return null
            val se = halves[0].split("-", limit = 2)
            if (se.size != 2) return null
            val s = se[0].toLongOrNull() ?: return null
            val e = se[1].toLongOrNull() ?: return null
            if (s > e) return null
            val total = if (halves[1] == "*") null else (halves[1].toLongOrNull() ?: return null)
            return ContentRange(s, e, total)
        }
    }
}

/** A file's first bytes against its container: catches HTML error pages and junk saved as media. */
object ContainerSignature {
    fun matches(head: ByteArray, container: String): Boolean {
        val b = head.copyOf(minOf(head.size, 400)).map { it.toInt() and 0xFF }
        fun startsWith(vararg x: Int) = b.size >= x.size && x.indices.all { b[it] == x[it] }
        fun ascii(from: Int, to: Int) = if (b.size >= to) String(ByteArray(to - from) { b[from + it].toByte() }, Charsets.US_ASCII) else ""
        return when (container.lowercase()) {
            "mkv", "webm", "mka" -> startsWith(0x1A, 0x45, 0xDF, 0xA3)
            "mp4", "m4v", "mov", "3gp", "m4a", "m4b" -> ascii(4, 8) in setOf("ftyp", "free", "wide", "mdat", "moov", "skip")
            "ts", "m2ts", "mts" -> (b.size > 188 && b[0] == 0x47 && b[188] == 0x47) || (b.size > 196 && b[4] == 0x47 && b[196] == 0x47)
            "avi" -> ascii(0, 4) == "RIFF" && ascii(8, 12) == "AVI "
            "mpeg", "mpg", "vob" -> startsWith(0, 0, 1, 0xBA) || startsWith(0, 0, 1, 0xB3)
            "wmv", "asf" -> startsWith(0x30, 0x26, 0xB2, 0x75)
            "flv" -> ascii(0, 3) == "FLV"
            "flac" -> ascii(0, 4) == "fLaC" || ascii(0, 3) == "ID3"
            "mp3" -> ascii(0, 3) == "ID3" || (b.size >= 2 && b[0] == 0xFF && (b[1] and 0xE0) == 0xE0)
            "ogg", "oga", "opus" -> ascii(0, 4) == "OggS"
            "wav" -> ascii(0, 4) == "RIFF" && ascii(8, 12) == "WAVE"
            else -> {
                val text = String(head.copyOf(minOf(head.size, 64)), Charsets.UTF_8).lowercase()
                !("<html" in text || "<!doctype" in text || text.startsWith("{"))
            }
        }
    }
}

object QueueOrder {
    /** New orders after moving one item from `from` to `to` in a list sorted by order. */
    fun move(ids: List<String>, from: Int, to: Int): List<Pair<String, Double>> {
        val list = ids.toMutableList()
        if (from !in list.indices) return emptyList()
        val item = list.removeAt(from)
        list.add(to.coerceIn(0, list.size), item)
        return list.mapIndexed { i, id -> id to i.toDouble() }
    }
}
