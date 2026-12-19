package com.au12.siphon.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class HDRFormat {
    @SerialName("none") NONE,
    @SerialName("hdr10") HDR10,
    @SerialName("hlg") HLG,
    @SerialName("dolbyvision") DOLBY_VISION,
}

/** What Siphon knows about one version of a title, in the shape the playback checks use. */
@Serializable
data class SourceMedia(
    val container: String,
    val durationMs: Long,
    val bitrateKbps: Int? = null,
    val sizeBytes: Long? = null,
    val partCount: Int = 1,
    val video: VideoTrack? = null,
    val audio: List<AudioTrack> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val chapters: List<Chapter> = emptyList(),
) {
    val isHDR: Boolean get() = (video?.hdr ?: HDRFormat.NONE) != HDRFormat.NONE

    /** The audio track that plays by default: the one selected or marked default, else the first. */
    val defaultAudioIndex: Int?
        get() = if (audio.isEmpty()) null else audio.indexOfFirst { it.isDefault }.takeIf { it >= 0 } ?: 0

    val defaultAudio: AudioTrack? get() = defaultAudioIndex?.let { audio[it] }
}

@Serializable
data class VideoTrack(
    val codec: String,
    val width: Int,
    val height: Int,
    val bitDepth: Int = 8,
    val frameRate: Double? = null,
    val bitrateKbps: Int? = null,
    val hdr: HDRFormat = HDRFormat.NONE,
    val dvProfile: Int? = null,
    val dvCompat: Int? = null,
) {
    val resolutionLabel: String
        get() {
            val h = maxOf(height, width * 9 / 16)
            return when {
                h >= 2000 || width >= 3800 -> "4K"
                h >= 1400 -> "1440p"
                h >= 1000 || width >= 1900 -> "1080p"
                h >= 700 || width >= 1260 -> "720p"
                else -> "SD"
            }
        }
}

@Serializable
data class AudioTrack(
    val id: Int = 0,
    val codec: String,
    val channels: Int? = null,
    val bitrateKbps: Int? = null,
    @SerialName("default") val isDefault: Boolean = false,
    val language: String? = null,
    val title: String? = null,
)

@Serializable
data class SubtitleTrack(
    val id: Int = 0,
    val codec: String,
    val forced: Boolean = false,
    @SerialName("default") val isDefault: Boolean = false,
    val external: Boolean = false,
    val key: String? = null,
    val language: String? = null,
    val title: String? = null,
) {
    /** Text subtitles can be saved as files next to a download; picture ones (PGS, VobSub) can't. */
    val isText: Boolean get() = codec in setOf("srt", "ass", "webvtt", "mov_text", "ttml", "smi")
}

@Serializable
data class Marker(val type: String, val startMs: Long, val endMs: Long)

@Serializable
data class Chapter(val title: String? = null, val startMs: Long, val endMs: Long)

// ---------------------------------------------------------------- capabilities

@Serializable
data class VideoDecoder(
    val codec: String,
    val hardware: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxBitDepth: Int,
)

/** What one player (mpv or the built-in one) can do on this device. */
@Serializable
data class EngineCaps(
    val name: String,
    val containers: List<String>,
    val video: List<VideoDecoder>,
    val softwareVideo: List<String>,
    val audio: List<String>,
    val subtitles: List<String>,
    val dolbyVisionProfiles: List<Int>,
    val toneMapsHdr: Boolean,
)

@Serializable
data class DeviceCaps(
    val deviceClass: String,
    val hdrDisplay: Boolean,
    val softwareBudget: Long,
    val engines: List<EngineCaps>,
)

@Serializable
data class PlaybackPolicy(
    val avoidSoftwareDecode: Boolean = false,
    val preferNativeContainer: Boolean = false,
    /** "auto", "mpv" or "native". */
    val engine: String = "auto",
)

/** What the Plex server can do for downloads, as far as Siphon can tell. */
@Serializable
data class ServerCaps(
    /** Plex's Downloads feature (server conversions) is available to this account on this server. */
    val canConvert: Boolean,
    /** null while unknown: Siphon learns it from the first conversion. */
    val hevcEncoding: Boolean? = null,
)
