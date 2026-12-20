package com.au12.siphon.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Can one player show this file properly on this device, and if not, why. */
@Serializable
data class EngineVerdict(
    val engine: String,
    val playable: Boolean,
    /** "hardware", "software" or "none". */
    val decode: String,
    val issues: List<String>,
    val notes: List<String>,
)

/** What Siphon will do for one download: take the file as it is, have Plex remux or convert it, or nothing. */
@Serializable
data class DownloadPlan(
    val kind: Kind,
    val container: String? = null,
    val videoCodec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val videoKbps: Int? = null,
    val hdr: Boolean? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioKbps: Int? = null,
    val audioCopy: Boolean? = null,
    val bytes: Long,
    val exact: Boolean,
    /** The player that will play an original download (null for conversions until the file exists). */
    val engine: String? = null,
    val reasons: List<String>,
    val warning: Boolean,
) {
    @Serializable
    enum class Kind {
        @SerialName("original") ORIGINAL, @SerialName("remux") REMUX,
        @SerialName("convert") CONVERT, @SerialName("unavailable") UNAVAILABLE;
        val wire: String get() = name.lowercase()
    }
    val needsServer: Boolean get() = kind == Kind.REMUX || kind == Kind.CONVERT
}

object Compatibility {
    internal fun accepts(list: List<String>, value: String) = "*" in list || value in list

    private fun hardwareDecode(engine: EngineCaps, v: VideoTrack): Pair<Boolean, List<String>> {
        val why = mutableListOf<String>()
        for (d in engine.video) {
            if (d.codec != v.codec || !d.hardware) continue
            if (v.width > d.maxWidth || v.height > d.maxHeight) { why.add("resolution"); continue }
            if (v.bitDepth > d.maxBitDepth) { why.add("bit-depth"); continue }
            return true to emptyList()
        }
        return false to why
    }

    fun evaluate(m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy, engine: EngineCaps): EngineVerdict {
        val issues = mutableListOf<String>()
        val notes = mutableListOf<String>()
        if (!accepts(engine.containers, m.container)) issues.add("container")
        var decode = "none"
        val v = m.video
        if (v != null) {
            val (hw, why) = hardwareDecode(engine, v)
            if (hw) {
                decode = "hardware"
            } else if (accepts(engine.softwareVideo, v.codec)) {
                decode = "software"
                val fps = v.frameRate?.takeIf { it > 0 } ?: 30.0
                val pps = (v.width * v.height).toDouble() * fps
                when {
                    pps > caps.softwareBudget.toDouble() -> issues.add("software-too-heavy")
                    policy.avoidSoftwareDecode -> issues.add("software-decode")
                    else -> notes.add("software-decode")
                }
            } else {
                issues.add("video-" + (why.firstOrNull() ?: "codec"))
            }
            if (v.hdr == HDRFormat.DOLBY_VISION) {
                val profile = v.dvProfile
                if (profile != null && profile in engine.dolbyVisionProfiles) {
                    // Rendered properly.
                } else if ((v.dvCompat ?: -1) in listOf(1, 2, 4, 6) || profile == 7 || profile == 8) {
                    notes.add("dv-base-layer")
                } else {
                    issues.add("dolby-vision")
                }
            }
            if (v.hdr != HDRFormat.NONE && !caps.hdrDisplay) {
                if (engine.toneMapsHdr) notes.add("hdr-tonemapped") else issues.add("hdr-needs-display")
            }
        }
        if (m.audio.isNotEmpty()) {
            val ok = m.audio.indices.filter { accepts(engine.audio, m.audio[it].codec) }
            if (ok.isEmpty()) {
                issues.add("audio-codec")
            } else {
                val d = m.defaultAudioIndex
                if (d != null && d !in ok) notes.add("audio-alternate")
            }
        }
        for (s in m.subtitles) {
            if ((s.isDefault || s.forced) && !accepts(engine.subtitles, s.codec)) {
                notes.add("subtitle-unsupported")
                break
            }
        }
        return EngineVerdict(engine.name, issues.isEmpty(), decode, issues, notes)
    }

    fun evaluateAll(m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy): List<EngineVerdict> =
        caps.engines.map { evaluate(m, caps, policy, it) }

    /**
     * Which player to use: the one asked for when it can play the file; otherwise, on Automatic, the
     * built-in player when it decodes in hardware and shows the subtitles; otherwise mpv.
     */
    fun chooseEngine(verdicts: List<EngineVerdict>, preference: String = "auto"): String {
        val by = LinkedHashMap<String, EngineVerdict>()
        for (v in verdicts) by.putIfAbsent(v.engine, v)
        by[preference]?.let { if (it.playable) return preference }
        if (preference == "auto") {
            val n = by["native"]
            if (n != null && n.playable && n.decode == "hardware" && "subtitle-unsupported" !in n.notes) return "native"
        }
        by["mpv"]?.let { if (it.playable) return "mpv" }
        verdicts.firstOrNull { it.playable }?.let { return it.engine }
        return if (by.containsKey("mpv")) "mpv" else verdicts.firstOrNull()?.engine ?: "mpv"
    }
}

object Planner {
    internal fun audioKbps(a: AudioTrack): Int {
        val b = a.bitrateKbps
        if (b != null && b != 0) return b
        return Spec.audioKbpsGuess[a.codec] ?: 192
    }

    fun sourceVideoKbps(m: SourceMedia): Int {
        val vb = m.video?.bitrateKbps
        if (vb != null && vb != 0) return vb
        val audio = m.audio.sumOf { audioKbps(it) }
        val total = m.bitrateKbps
        if (total != null && total != 0) return maxOf(total - audio, 0)
        val size = m.sizeBytes
        if (size != null && size != 0L && m.durationMs != 0L) {
            val kbit = size.toDouble() * 8 / m.durationMs.toDouble()
            return maxOf(rnd(kbit) - audio, 0)
        }
        return 0
    }

    fun bytesFor(kbps: Int, durationMs: Long): Long = rnd64(kbps.toDouble() * durationMs.toDouble() / 8 * Spec.OVERHEAD)

    internal fun fit(w: Int, h: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        val scale = minOf(1.0, maxW.toDouble() / w.toDouble(), maxH.toDouble() / h.toDouble())
        return even(w.toDouble() * scale) to even(h.toDouble() * scale)
    }

    private fun deviceHW(caps: DeviceCaps, codec: String, bitDepth: Int): Boolean =
        caps.engines.any { e -> e.video.any { it.codec == codec && it.hardware && it.maxBitDepth >= bitDepth } }

    private fun deviceMaxDims(caps: DeviceCaps, codec: String): Pair<Int, Int> {
        var best: Pair<Int, Int>? = null
        for (e in caps.engines) for (d in e.video) {
            if (d.codec != codec || !d.hardware) continue
            val b = best
            if (b == null || d.maxWidth * d.maxHeight > b.first * b.second) best = d.maxWidth to d.maxHeight
        }
        return best ?: (1920 to 1080)
    }

    private fun matchedKbps(srcKbps: Int, srcCodec: String, target: String, srcPx: Int, dstPx: Int, height: Int, clamp: Boolean = true): Int {
        var v = srcKbps.toDouble() * Spec.eff(target) / Spec.eff(srcCodec)
        if (dstPx < srcPx) v *= pow075(dstPx.toDouble() / srcPx.toDouble())
        if (clamp) {
            val (lo, hi) = Spec.bounds(target, height)
            v = minOf(maxOf(v, lo.toDouble()), hi.toDouble())
        }
        return round100(v)
    }

    private fun originalPlan(m: SourceMedia, verdicts: List<EngineVerdict>, policy: PlaybackPolicy, reasons: List<String>, warning: Boolean = false): DownloadPlan {
        val size = m.sizeBytes ?: 0L
        return DownloadPlan(DownloadPlan.Kind.ORIGINAL, bytes = size, exact = size != 0L,
            engine = Compatibility.chooseEngine(verdicts, policy.engine), reasons = reasons, warning = warning)
    }

    private fun remuxPlan(m: SourceMedia, caps: DeviceCaps, policy: PlaybackPolicy): DownloadPlan? {
        val native = caps.engines.firstOrNull { it.name == "native" } ?: return null
        if (m.container in listOf("mp4", "mov", "m4v")) return null
        val v = m.video ?: return null
        val probe = m.copy(container = "mp4", subtitles = emptyList())
        val verdict = Compatibility.evaluate(probe, caps, policy.copy(avoidSoftwareDecode = true), native)
        val a = m.defaultAudio
        if (!verdict.playable || verdict.decode != "hardware" || a == null || !Compatibility.accepts(native.audio, a.codec)) return null
        val akbps = audioKbps(a)
        val vkbps = sourceVideoKbps(m)
        return DownloadPlan(DownloadPlan.Kind.REMUX, "mp4", v.codec, v.width, v.height, vkbps, v.hdr != HDRFormat.NONE,
            a.codec, a.channels ?: 2, akbps, true, bytesFor(vkbps + akbps, m.durationMs), false, "native", listOf("remux-for-native"), false)
    }

    private data class AudioChoice(val codec: String, val channels: Int, val kbps: Int, val copy: Boolean)

    private fun audioForCopy(m: SourceMedia, caps: DeviceCaps): AudioChoice {
        val a = m.defaultAudio ?: return AudioChoice("aac", 2, 0, false)
        if (caps.engines.any { Compatibility.accepts(it.audio, a.codec) }) return AudioChoice(a.codec, a.channels ?: 2, audioKbps(a), true)
        return AudioChoice("aac", 2, Spec.stereoKbps["aac"]!!, false)
    }

    private fun convertPlan(m: SourceMedia, target: String, w: Int, h: Int, kbps: Int, hdr: Boolean, audio: AudioChoice, reasons: List<String>) =
        DownloadPlan(DownloadPlan.Kind.CONVERT, "mkv", target, w, h, kbps, hdr, audio.codec, audio.channels, audio.kbps, audio.copy,
            bytesFor(kbps + audio.kbps, m.durationMs), false, null, reasons, false)

    private fun matchedPlan(m: SourceMedia, caps: DeviceCaps, server: ServerCaps): DownloadPlan {
        val v = m.video!!
        val srcHDR = v.hdr != HDRFormat.NONE
        val want10 = srcHDR && caps.hdrDisplay
        val target = if (server.hevcEncoding != false && deviceHW(caps, "hevc", if (want10) 10 else 8)) "hevc" else "h264"
        val (mw, mh) = deviceMaxDims(caps, target)
        val (w, h) = fit(v.width, v.height, mw, mh)
        val keepHDR = srcHDR && target == "hevc" && caps.hdrDisplay
        val kbps = matchedKbps(sourceVideoKbps(m), v.codec, target, v.width * v.height, w * h, h)
        val reasons = mutableListOf("needs-conversion")
        if (keepHDR) reasons.add("hdr-kept") else if (srcHDR) reasons.add("hdr-to-sdr")
        if (target == "hevc" && server.hevcEncoding == null) reasons.add("hevc-unknown")
        return convertPlan(m, target, w, h, kbps, keepHDR, audioForCopy(m, caps), reasons)
    }

    private fun fits(m: SourceMedia, p: Preset): Boolean {
        val v = m.video ?: return true
        if (v.width > p.maxWidth!! || v.height > p.maxHeight!!) return false
        // By size, not by efficiency: the original only wins when its file is no bigger than the conversion.
        return sourceVideoKbps(m).toDouble() <= p.videoKbps!!.toDouble() * Spec.FIT_TOLERANCE
    }

    private fun presetPlan(m: SourceMedia, p: Preset, caps: DeviceCaps, server: ServerCaps): DownloadPlan {
        val v = m.video!!
        val reasons = mutableListOf<String>()
        val presetCodec = p.videoCodec!!
        var target = presetCodec
        if (target == "hevc" && server.hevcEncoding == false) {
            target = "h264"; reasons.add("hevc-off")
        } else if (target == "hevc" && !deviceHW(caps, "hevc", if (p.hdr == true) 10 else 8)) {
            target = "h264"; reasons.add("hevc-unsupported")
        }
        val (mw, mh) = deviceMaxDims(caps, target)
        val (w, h) = fit(v.width, v.height, minOf(p.maxWidth!!, mw), minOf(p.maxHeight!!, mh))
        val srcHDR = v.hdr != HDRFormat.NONE
        val keepHDR = p.hdr == true && target == "hevc" && srcHDR && caps.hdrDisplay
        val cap = if (target == presetCodec) p.videoKbps!! else round100(p.videoKbps!!.toDouble() * Spec.eff(target) / Spec.eff(presetCodec))
        val equiv = matchedKbps(sourceVideoKbps(m), v.codec, target, v.width * v.height, w * h, h, clamp = false)
        val (lo, _) = Spec.bounds(target, h)
        val kbps = maxOf(minOf(cap, equiv), lo)
        if (keepHDR) reasons.add("hdr-kept") else if (srcHDR) reasons.add("hdr-to-sdr")
        if (target == "hevc" && server.hevcEncoding == null) reasons.add("hevc-unknown")
        val channels = minOf(p.audioChannels!!, m.defaultAudio?.channels ?: 2)
        val akbps = if (channels == p.audioChannels) p.audioKbps!! else Spec.stereoKbps[p.audioCodec!!] ?: 192
        return convertPlan(m, target, w, h, kbps, keepHDR, AudioChoice(p.audioCodec!!, channels, akbps, false), reasons)
    }

    /** The download plan for one title version and one quality choice. */
    fun plan(m: SourceMedia, p: Preset, caps: DeviceCaps, server: ServerCaps, policy: PlaybackPolicy): DownloadPlan {
        val verdicts = Compatibility.evaluateAll(m, caps, policy)
        val plays = verdicts.any { it.playable }
        if (m.video == null) return originalPlan(m, verdicts, policy, listOf("no-video"))
        if (p.kind == Preset.Kind.ORIGINAL) {
            if (plays) {
                if (policy.preferNativeContainer && server.canConvert) remuxPlan(m, caps, policy)?.let { return it }
                return originalPlan(m, verdicts, policy, listOf("plays-as-is"))
            }
            if (!server.canConvert) return originalPlan(m, verdicts, policy, listOf("no-conversion-available"), warning = true)
            return matchedPlan(m, caps, server)
        }
        if (plays && fits(m, p)) return originalPlan(m, verdicts, policy, listOf("original-smaller"))
        if (!server.canConvert) return DownloadPlan(DownloadPlan.Kind.UNAVAILABLE, bytes = 0, exact = false, reasons = listOf("conversion-unavailable"), warning = true)
        return presetPlan(m, p, caps, server)
    }

    fun plan(m: SourceMedia, presetId: String, caps: DeviceCaps, server: ServerCaps, policy: PlaybackPolicy): DownloadPlan? =
        Spec.preset(presetId)?.let { plan(m, it, caps, server, policy) }
}

/** The Plex request for a remux or conversion. */
object PlexDownloadRequest {
    /** Query items for POST /downloadQueue/{id}/add. */
    fun query(pl: DownloadPlan, ratingKey: String, mediaIndex: Int, location: String): List<Pair<String, String>> {
        val q = mutableListOf("keys" to "/library/metadata/$ratingKey", "mediaIndex" to mediaIndex.toString(),
            "protocol" to "http", "location" to location, "directPlay" to "0")
        if (pl.kind == DownloadPlan.Kind.REMUX) {
            q += listOf("directStream" to "1", "directStreamAudio" to "1", "subtitles" to "embedded")
        } else {
            q += listOf("directStream" to "0", "directStreamAudio" to if (pl.audioCopy == true) "1" else "0",
                "videoBitrate" to (pl.videoKbps ?: 0).toString(), "videoResolution" to "${pl.width ?: 0}x${pl.height ?: 0}",
                "audioChannelCount" to (pl.audioChannels ?: 2).toString(), "subtitles" to "embedded",
                "advancedSubtitles" to "text", "autoAdjustQuality" to "0")
        }
        return q
    }

    /** The X-Plex-Client-Profile-Extra header: what the converted file may contain. */
    fun profileExtra(pl: DownloadPlan): String {
        val container = pl.container ?: "mkv"
        val video = pl.videoCodec ?: "h264"
        val vcodecs = mutableListOf(video)
        if (pl.kind == DownloadPlan.Kind.CONVERT && video == "hevc") vcodecs.add("h264")
        val acodecs = mutableListOf(pl.audioCodec ?: "aac")
        if ("aac" !in acodecs) acodecs.add("aac")
        val parts = mutableListOf("add-transcode-target(type=videoProfile&context=all&protocol=http&container=$container" +
            "&videoCodec=${vcodecs.joinToString(",")}&audioCodec=${acodecs.joinToString(",")}&replace=true)")
        if ("hevc" in vcodecs) {
            val depth = if (pl.hdr == true) "10" else "8"
            parts.add("add-limitation(scope=videoTranscodeTarget&scopeName=hevc&scopeType=videoCodec&context=all" +
                "&protocol=http&type=upperBound&name=video.bitDepth&value=$depth)")
        }
        if (container == "mkv") parts.add("add-transcode-target-settings(type=videoProfile&context=all&protocol=http&CopyMatroskaAttachments=true)")
        return parts.joinToString("+")
    }
}
