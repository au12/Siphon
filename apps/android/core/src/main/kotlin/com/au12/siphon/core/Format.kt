package com.au12.siphon.core

import java.util.Locale

/** Text shown to people: sizes, durations, codec names and what a plan means. Same rules as the Apple apps. */
object Format {
    private fun f(pattern: String, vararg args: Any) = String.format(Locale.US, pattern, *args)

    /** Decimal units, like the Files app: "19.4 GB", "563 MB". */
    fun bytes(b: Long): String {
        val d = b.toDouble()
        return when {
            d >= 1_000_000_000 -> f("%.1f GB", d / 1_000_000_000)
            d >= 1_000_000 -> f("%.0f MB", d / 1_000_000)
            else -> f("%.0f KB", maxOf(d, 0.0) / 1_000)
        }
    }

    /** "≈19.4 GB" for estimates, "55.3 GB" when exact. */
    fun size(plan: DownloadPlan): String =
        if (plan.kind == DownloadPlan.Kind.UNAVAILABLE) "—" else (if (plan.exact) "" else "≈") + bytes(plan.bytes)

    /** "2h 4m", "48m", "0:42". */
    fun duration(ms: Long): String {
        val total = (ms / 1000).toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m"
            else -> f("0:%02d", total % 60)
        }
    }

    /** "1:02:03" / "2:03" for the player. */
    fun clock(seconds: Double): String {
        val t = maxOf(0, if (seconds.isFinite()) seconds.toInt() else 0)
        val h = t / 3600
        val m = (t % 3600) / 60
        val s = t % 60
        return if (h > 0) f("%d:%02d:%02d", h, m, s) else f("%d:%02d", m, s)
    }

    fun speed(bytesPerSecond: Double): String =
        if (bytesPerSecond >= 1_000_000) f("%.0f MB/s", bytesPerSecond / 1_000_000) else f("%.0f KB/s", bytesPerSecond / 1_000)

    fun codec(c: String): String = when (c) {
        "h264" -> "H.264"; "hevc" -> "HEVC"; "av1" -> "AV1"; "vp9" -> "VP9"; "mpeg2" -> "MPEG-2"; "vc1" -> "VC-1"
        "aac" -> "AAC"; "ac3" -> "Dolby Digital"; "eac3" -> "DD+"; "truehd" -> "TrueHD"; "dts" -> "DTS"; "flac" -> "FLAC"
        "opus" -> "Opus"; "mp3" -> "MP3"; "pcm" -> "PCM"; "pgs" -> "PGS"; "ass" -> "ASS"; "srt" -> "SRT"
        else -> c.uppercase(Locale.US)
    }

    fun channels(n: Int): String = when (n) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n ch" }

    fun hdr(h: HDRFormat): String? = when (h) {
        HDRFormat.NONE -> null; HDRFormat.HDR10 -> "HDR10"; HDRFormat.HLG -> "HLG"; HDRFormat.DOLBY_VISION -> "Dolby Vision"
    }

    /** The detail line for a quality choice: "HEVC 20 Mbps · HDR · DD+ 5.1". */
    fun detail(plan: DownloadPlan, source: SourceMedia): String = when (plan.kind) {
        DownloadPlan.Kind.ORIGINAL -> buildList {
            source.video?.let { v -> add(v.resolutionLabel); hdr(v.hdr)?.let(::add); add(codec(v.codec)) }
            source.defaultAudio?.let { a -> add("${codec(a.codec)} ${channels(a.channels ?: 2)}") }
        }.joinToString(" · ")
        DownloadPlan.Kind.REMUX, DownloadPlan.Kind.CONVERT -> buildList {
            val kbps = plan.videoKbps ?: 0
            val rate = if (kbps >= 1000) f(if (kbps % 1000 == 0) "%.0f Mbps" else "%.1f Mbps", kbps / 1000.0) else "$kbps kbps"
            add(if (plan.kind == DownloadPlan.Kind.REMUX) "${codec(plan.videoCodec ?: "")} as-is" else "${codec(plan.videoCodec ?: "")} $rate")
            if (plan.hdr == true) add("HDR") else if (source.isHDR) add("SDR")
            add("${codec(plan.audioCodec ?: "")} ${channels(plan.audioChannels ?: 2)}")
        }.joinToString(" · ")
        DownloadPlan.Kind.UNAVAILABLE -> "Needs Plex Pass conversions"
    }

    /** One plain sentence on what will happen, for the note under the quality list. */
    fun explanation(plan: DownloadPlan, serverName: String, hardware: Boolean?): String {
        val encoder = if (hardware == true) " with hardware encoding" else ""
        val hdrPart = when {
            "hdr-kept" in plan.reasons -> " HDR is kept."
            "hdr-to-sdr" in plan.reasons -> " Plex converts the HDR to SDR so it looks right on this screen."
            else -> ""
        }
        return when (plan.kind) {
            DownloadPlan.Kind.ORIGINAL -> when {
                "no-conversion-available" in plan.reasons -> "This file may not play smoothly here, and converting it needs Plex Pass. Downloading the original anyway."
                "original-smaller" in plan.reasons -> "The original is already this small, so it downloads as-is with nothing converted."
                plan.engine == "native" -> "Downloads the file as-is. It plays in the built-in player with hardware decoding."
                else -> "Downloads the file as-is. It plays on this device with mpv."
            }
            DownloadPlan.Kind.REMUX -> "Plex repackages the file as MP4 without re-encoding, so it plays in the built-in player with picture-in-picture."
            DownloadPlan.Kind.CONVERT -> {
                var s = "Converted by Plex on $serverName$encoder, then downloaded.$hdrPart"
                if ("needs-conversion" in plan.reasons) s = "The original won't play properly here, so Plex converts it at similar quality$encoder.$hdrPart"
                if ("hevc-off" in plan.reasons) s += " HEVC encoding is off on the server, so it uses H.264."
                if ("hevc-unknown" in plan.reasons) s += " Needs HEVC encoding turned on in Plex's transcoder settings."
                s
            }
            DownloadPlan.Kind.UNAVAILABLE -> "Converting downloads needs Plex Pass. The original is bigger than this quality."
        }
    }

    /** Why a file can't play as it is, in plain words. */
    fun issue(code: String): String = when (code) {
        "container" -> "this player can't open the file type"
        "software-too-heavy" -> "it would need software decoding beyond this device"
        "software-decode" -> "it would need software decoding"
        "video-codec" -> "this device can't decode the video"
        "video-resolution" -> "the resolution is beyond this device's decoder"
        "video-bit-depth" -> "this device can't decode 10-bit video"
        "dolby-vision" -> "this Dolby Vision profile would show wrong colors"
        "hdr-needs-display" -> "HDR needs an HDR screen with this player"
        "audio-codec" -> "this player can't decode the audio"
        else -> code
    }
}
