package com.au12.siphon.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The constants of spec/presets.json, built in. SpecTest checks every value against the JSON, so
 * the two can't drift apart.
 */
object Spec {
    const val OVERHEAD = 1.01
    const val FIT_TOLERANCE = 1.15

    val efficiency: Map<String, Double> = mapOf(
        "h264" to 1.0, "hevc" to 0.6, "av1" to 0.5, "vp9" to 0.6, "vp8" to 1.0, "mpeg2" to 2.0, "mpeg4" to 1.4, "vc1" to 1.4,
    )

    /** [max height, lowest kbps, highest kbps] per bucket. */
    val bitrateBounds: Map<String, List<List<Int>>> = mapOf(
        "h264" to listOf(listOf(576, 1000, 4000), listOf(720, 2000, 8000), listOf(1080, 4000, 20000), listOf(1440, 8000, 30000), listOf(2160, 16000, 60000)),
        "hevc" to listOf(listOf(576, 700, 3000), listOf(720, 1500, 6000), listOf(1080, 3000, 15000), listOf(1440, 6000, 22000), listOf(2160, 10000, 40000)),
    )

    val stereoKbps: Map<String, Int> = mapOf("aac" to 256, "eac3" to 224, "ac3" to 192)

    val audioKbpsGuess: Map<String, Int> = mapOf(
        "aac" to 192, "ac3" to 640, "eac3" to 768, "dts" to 1536, "truehd" to 4000, "flac" to 1000, "opus" to 128,
        "mp3" to 192, "vorbis" to 160, "pcm" to 1536, "alac" to 1000,
    )

    val softwareBudget: Map<String, Long> = mapOf("phone" to 62_208_000L, "tablet" to 62_208_000L, "desktop" to 497_664_000L)

    val presets: List<Preset> = listOf(
        Preset("original", "Original", Preset.Kind.ORIGINAL),
        Preset("4k-hdr", "4K HDR", Preset.Kind.CONVERT, "hevc", 3840, 2160, 20000, true, "eac3", 6, 640),
        Preset("1080-hdr", "1080p HDR", Preset.Kind.CONVERT, "hevc", 1920, 1080, 10000, true, "eac3", 6, 640),
        Preset("1080", "1080p", Preset.Kind.CONVERT, "h264", 1920, 1080, 8000, false, "aac", 2, 256),
        Preset("720", "720p", Preset.Kind.CONVERT, "h264", 1280, 720, 4000, false, "aac", 2, 192),
        Preset("480", "Data saver", Preset.Kind.CONVERT, "h264", 854, 480, 1500, false, "aac", 2, 128),
    )

    fun preset(id: String): Preset? = presets.firstOrNull { it.id == id }

    /** Streaming qualities (v0.3), best first. */
    val streaming: List<StreamQuality> = listOf(
        StreamQuality("original", "Original"),
        StreamQuality("20m", "20 Mbps 1080p", 20000, 1920, 1080),
        StreamQuality("12m", "12 Mbps 1080p", 12000, 1920, 1080),
        StreamQuality("8m", "8 Mbps 1080p", 8000, 1920, 1080),
        StreamQuality("4m", "4 Mbps 720p", 4000, 1280, 720),
        StreamQuality("2m", "2 Mbps 720p", 2000, 1280, 720),
        StreamQuality("1m", "1 Mbps 480p", 1000, 854, 480),
    )

    /** What Automatic means on each kind of network. */
    val streamingAuto: Map<String, String> = mapOf("lan" to "original", "remote" to "12m", "cellular" to "4m")

    fun streamQuality(id: String): StreamQuality? = streaming.firstOrNull { it.id == id }

    internal fun eff(codec: String): Double = efficiency[codec] ?: 1.0

    internal fun bounds(codec: String, height: Int): Pair<Int, Int> {
        val table = bitrateBounds[if (codec == "hevc") "hevc" else "h264"]!!
        for (row in table) if (height <= row[0]) return row[1] to row[2]
        return table.last()[1] to table.last()[2]
    }
}

@Serializable
data class Preset(
    val id: String,
    val name: String,
    val kind: Kind,
    val videoCodec: String? = null,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val videoKbps: Int? = null,
    val hdr: Boolean? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioKbps: Int? = null,
) {
    @Serializable
    enum class Kind { @SerialName("original") ORIGINAL, @SerialName("convert") CONVERT }
}

// ---------------------------------------------------------------- arithmetic shared with spec/reference.py

/** Half away from zero for the positive values Siphon rounds. */
internal fun rnd(x: Double): Int = floor(x + 0.5).toInt()
internal fun rnd64(x: Double): Long = floor(x + 0.5).toLong()
internal fun round100(x: Double): Int = rnd(x / 100.0) * 100
/** x^0.75 from square roots, which IEEE 754 rounds the same everywhere (pow doesn't). */
internal fun pow075(x: Double): Double { val s = sqrt(x); return s * sqrt(s) }
internal fun even(x: Double): Int { val r = rnd(x); return r - r % 2 }
