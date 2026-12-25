package com.au12.siphon.core

import kotlinx.serialization.Serializable

// MARK: Streaming (v0.3)

/** One streaming quality: the original file, or Plex's transcoder at a bitrate and size. */
@Serializable
data class StreamQuality(val id: String, val name: String, val videoKbps: Int? = null, val maxWidth: Int? = null, val maxHeight: Int? = null)

/** How a title plays without downloading it: the file itself, or Plex's transcoder (HLS). */
@Serializable
data class StreamPlan(val kind: Kind, val engine: String, val kbps: Int, val width: Int, val height: Int, val reasons: List<String>) {
    enum class Kind { DIRECT, TRANSCODE }
}

object Streaming {
    /** The file's own bitrate: its video plus the default audio track. */
    fun totalKbps(m: SourceMedia): Int = Planner.sourceVideoKbps(m) + (m.defaultAudio?.let { Planner.audioKbps(it) } ?: 0)

    /** [network] is "lan", "remote" or "cellular". [hlsEngine] is the player that plays the transcoder's HLS. */
    fun plan(m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy, quality: String, network: String, hlsEngine: String): StreamPlan {
        val reasons = mutableListOf<String>()
        var qid = quality
        if (quality == "auto") {
            qid = Spec.streamingAuto[network] ?: "original"
            reasons += "auto-$network"
        }
        val verdicts = Compatibility.evaluateAll(m, caps, policy)
        val engine = Compatibility.chooseEngine(verdicts, policy.engine)
        val playable = verdicts.any { it.playable }
        val w = m.video?.width ?: 0
        val h = m.video?.height ?: 0
        val total = totalKbps(m)
        val p = if (qid == "original") null else Spec.streamQuality(qid)
        val pk = p?.videoKbps
        val pw = p?.maxWidth
        val ph = p?.maxHeight
        if (pk == null || pw == null || ph == null) {
            reasons += if (playable) "original" else "original-unplayable"
            return StreamPlan(StreamPlan.Kind.DIRECT, engine, total, w, h, reasons)
        }
        if (!playable) {
            reasons += "unplayable"
        } else if (total <= pk && h <= ph && w <= pw) {
            reasons += "fits"
            return StreamPlan(StreamPlan.Kind.DIRECT, engine, total, w, h, reasons)
        } else {
            reasons += if (total > pk) "over-bitrate" else "over-resolution"
        }
        val (tw, th) = if (w > 0 && h > 0) Planner.fit(w, h, pw, ph) else 0 to 0
        return StreamPlan(StreamPlan.Kind.TRANSCODE, hlsEngine, pk, tw, th, reasons)
    }

    /**
     * The transcoder request, less the per-session parts (offset, session) the player adds. [burn] draws the subtitle
     * track picked on the server into the picture: the only way to see subtitles inside the file in a conversion.
     */
    fun query(sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, burn: Boolean = false): List<Pair<String, String>> = listOf(
        "path" to "/library/metadata/$ratingKey", "mediaIndex" to "$mediaIndex", "partIndex" to "0", "protocol" to "hls",
        "fastSeek" to "1", "directPlay" to "0", "directStream" to "1", "directStreamAudio" to "1", "videoQuality" to "100",
        "maxVideoBitrate" to "${sp.kbps}", "videoResolution" to "${sp.width}x${sp.height}", "subtitles" to if (burn) "burn" else "none",
        "location" to if (network == "lan") "lan" else "wan", "autoAdjustQuality" to "0")

    /** HLS in MPEG-TS: H.264 for the built-in player, H.264 or HEVC for mpv. */
    fun profileExtra(sp: StreamPlan): String {
        val video = if (sp.engine == "native") "h264" else "h264,hevc"
        return "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts" +
            "&videoCodec=$video&audioCodec=aac,ac3,eac3&replace=true)"
    }
}

// MARK: Languages and remembered tracks (v0.3)

/** One spelling per language (ISO 639-2/T). The tables are spec/languages.json, built in; ClientTest checks they match. */
object Languages {
    val twoLetter: Map<String, String> = mapOf(
        "ar" to "ara", "bg" to "bul", "bn" to "ben", "ca" to "cat", "cs" to "ces", "cy" to "cym", "da" to "dan", "de" to "deu",
        "el" to "ell", "en" to "eng", "es" to "spa", "et" to "est", "eu" to "eus", "fa" to "fas", "fi" to "fin", "fil" to "fil",
        "fr" to "fra", "ga" to "gle", "gl" to "glg", "he" to "heb", "hi" to "hin", "hr" to "hrv", "hu" to "hun", "hy" to "hye",
        "id" to "ind", "is" to "isl", "it" to "ita", "ja" to "jpn", "ka" to "kat", "kk" to "kaz", "km" to "khm", "kn" to "kan",
        "ko" to "kor", "lt" to "lit", "lv" to "lav", "mk" to "mkd", "ml" to "mal", "mr" to "mar", "ms" to "msa", "my" to "mya",
        "nb" to "nob", "ne" to "nep", "nl" to "nld", "nn" to "nno", "no" to "nor", "pa" to "pan", "pl" to "pol", "pt" to "por",
        "ro" to "ron", "ru" to "rus", "si" to "sin", "sk" to "slk", "sl" to "slv", "sq" to "sqi", "sr" to "srp", "sv" to "swe",
        "sw" to "swa", "ta" to "tam", "te" to "tel", "th" to "tha", "tl" to "tgl", "tr" to "tur", "uk" to "ukr", "ur" to "urd",
        "vi" to "vie", "zh" to "zho", "zu" to "zul"
    )
    val bibliographic: Map<String, String> = mapOf(
        "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho", "cze" to "ces", "dut" to "nld",
        "fre" to "fra", "geo" to "kat", "ger" to "deu", "gre" to "ell", "ice" to "isl", "mac" to "mkd", "mao" to "mri",
        "may" to "msa", "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym"
    )

    fun key(code: String?): String? {
        if (code == null) return null
        val c = code.trim().lowercase(java.util.Locale.ROOT).replace("_", "-").split("-").first()
        if (c.isEmpty()) return null
        twoLetter[c]?.let { return it }
        return bibliographic[c] ?: c
    }
}

/** An audio or subtitle stream as the track picker sees it. */
@Serializable
data class TrackOptionInfo(
    val id: Int,
    val language: String? = null,
    val channels: Int? = null,
    val forced: Boolean? = null,
    val default: Boolean? = null,
    val selected: Boolean? = null,
    /** A text subtitle (SRT, ASS, WebVTT…) rather than a picture one (PGS, VobSub). */
    val text: Boolean? = null,
)

/** What the person last chose for a show: an audio language, and subtitles off or in a language. */
@Serializable
data class TrackMemory(val audioLanguage: String? = null, val subtitleMode: String? = null, val subtitleLanguage: String? = null)

object TrackPicker {
    /** The audio and subtitle streams to start with: the person's last choice for this show, else the file's own. */
    fun pick(audio: List<TrackOptionInfo>, subtitles: List<TrackOptionInfo>, memory: TrackMemory?): Pair<Int?, Int?> {
        var chosen: TrackOptionInfo? = null
        val want = Languages.key(memory?.audioLanguage)
        if (want != null) {
            val same = audio.filter { Languages.key(it.language) == want }
            if (same.isNotEmpty()) {
                chosen = same.firstOrNull { it.default == true }
                if (chosen == null) {
                    var best = same[0]
                    for (a in same.drop(1)) if ((a.channels ?: 2) > (best.channels ?: 2)) best = a
                    chosen = best
                }
            }
        }
        if (chosen == null) chosen = audio.firstOrNull { it.selected == true } ?: audio.firstOrNull { it.default == true } ?: audio.firstOrNull()
        val sub: TrackOptionInfo? = when (memory?.subtitleMode) {
            "off" -> Languages.key(chosen?.language)?.let { heard -> subtitles.firstOrNull { it.forced == true && Languages.key(it.language) == heard } }
            "language" -> Languages.key(memory.subtitleLanguage)?.let { lang ->
                val same = subtitles.filter { Languages.key(it.language) == lang }
                val pool = same.filter { it.forced != true }.ifEmpty { same }
                pool.firstOrNull { it.text == true } ?: pool.firstOrNull()
            }
            else -> subtitles.firstOrNull { it.selected == true }
        }
        return chosen?.id to sub?.id
    }
}

// MARK: Synced lyrics (v0.3)

@Serializable
data class LyricLine(val ms: Long, val text: String)

@Serializable
data class Lyrics(val synced: List<LyricLine>, val plain: List<String>)

object LyricsParser {
    private val time = Regex("\\[([0-9]+):([0-9]{1,2})(?:[.:]([0-9]{1,3}))?\\]")
    private val meta = Regex("^\\[([A-Za-z]+):(.*)\\]$")
    private val word = Regex("<[0-9]+:[0-9]{1,2}(?:[.:][0-9]{1,3})?>")
    private val signedInt = Regex("[+-]?[0-9]+")

    private fun strip(s: String) = s.trim(' ', '\t')

    /** LRC: [mm:ss.xx] lines (several tags may share one line), [offset:±ms], word tags removed. */
    fun parse(input: String): Lyrics {
        val text = input.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
        var offset = 0L
        val synced = mutableListOf<Triple<Long, Int, String>>()
        val plain = mutableListOf<String>()
        var order = 0
        for (raw in text.split("\n")) {
            val line = strip(raw)
            if (line.isEmpty()) continue
            val tags = mutableListOf<MatchResult>()
            var pos = 0
            while (true) {
                val m = time.matchAt(line, pos) ?: break
                tags += m
                pos = m.range.last + 1
            }
            if (tags.isNotEmpty()) {
                val body = strip(word.replace(line.substring(pos), ""))
                for (m in tags) {
                    val frac = m.groups[3]?.value ?: "0"
                    val ms = m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 + (frac + "00").take(3).toLong()
                    synced += Triple(ms, order, body)
                    order++
                }
                continue
            }
            val mm = meta.find(line)
            if (mm != null) {
                if (mm.groupValues[1].lowercase(java.util.Locale.ROOT) == "offset") {
                    val v = strip(mm.groupValues[2])
                    if (signedInt.matches(v)) v.toLongOrNull()?.let { offset = it }
                }
                continue
            }
            plain += line
        }
        val sorted = synced.sortedWith(compareBy<Triple<Long, Int, String>> { it.first }.thenBy { it.second })
        val lines = sorted.map { LyricLine(maxOf(0L, it.first - offset), it.third) }
        return Lyrics(lines, if (lines.isEmpty()) plain else emptyList())
    }

    /** The line being sung at [timeMs]: the last one that has started, or -1 before the first. */
    fun index(lines: List<LyricLine>, timeMs: Long): Int {
        var found = -1
        for ((i, l) in lines.withIndex()) { if (l.ms <= timeMs) found = i else break }
        return found
    }
}
