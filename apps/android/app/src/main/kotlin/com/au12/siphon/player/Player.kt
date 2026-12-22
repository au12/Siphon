package com.au12.siphon.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Format
import com.au12.siphon.core.Marker
import com.au12.siphon.core.PlexCodec
import com.au12.siphon.core.SubtitleCue
import com.au12.siphon.core.SubtitleCues
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.ui.PlayerScreen
import com.au12.siphon.ui.SiphonTheme
import dev.jdtech.mpv.MPVLib
import java.io.File

data class TrackOption(val id: String, val title: String, val selected: Boolean, val language: String? = null)

/** One playback of a download or a stream, on ExoPlayer or mpv, behind one set of controls. */
class PlayerModel(private val context: Context, val item: PlaybackItem, val engine: String, val style: SubtitleStyle,
                  private val preferSubtitles: Boolean = false) {
    /** The download being played, if it is one. */
    val record: DownloadRecord? get() = item.record
    private val files: List<File> get() = item.files
    private val subtitles = item.subtitles.toMutableList()
    /** A conversion starts at the resume point; positions on screen are from the start of the title. */
    private val timeBase: Double = (item.stream?.timeBaseMs ?: 0) / 1000.0
    private val isTranscode = item.stream?.isTranscode == true
    private val reporter = item.stream?.let { StreamReporter(it) }
    private val remembers = SiphonApp.instance.prefs.rememberTracks.value
    private var appliedMemory = false
    private var reportedWatched = false
    /** A seek in a stream the server converts: the stream restarts at the new point. */
    var onTranscodeSeek: ((Double) -> Unit)? = null
    var position by mutableStateOf((item.stream?.timeBaseMs ?: 0) / 1000.0)
    var duration by mutableStateOf(item.source.durationMs / 1000.0)
    var paused by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var speed by mutableStateOf(1.0)
    /** "fit" (the whole picture), "fill" (fills the screen, trimming the edges) or "stretch". */
    var scaling by mutableStateOf(SiphonApp.instance.prefs.videoScaling.value)
    var audio by mutableStateOf<List<TrackOption>>(emptyList())
    var subs by mutableStateOf<List<TrackOption>>(emptyList())
    var cues by mutableStateOf<List<String>>(emptyList())
    var cueBitmaps by mutableStateOf<List<Bitmap>>(emptyList())
    var inPip by mutableStateOf(false)
    /** The picture's shape on the built-in player, which draws to the whole surface; mpv letterboxes by itself. */
    var videoAspect by mutableStateOf<Float?>(null)
    /** Subtitle timing offset; positive shows them later. */
    var subtitleDelayMs by mutableStateOf(0)
        private set
    /** A sidecar subtitle file drawn by Siphon over ExoPlayer, so styling and timing work the same as in mpv. */
    var overlayCues by mutableStateOf<List<SubtitleCue>?>(null)
        private set
    private var overlayStreamId: Int? = null

    var exo: ExoPlayer? = null
        private set
    private var mpv: MPVLib? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastSaved = 0L
    private val ticker = object : Runnable {
        override fun run() {
            exo?.let { p ->
                position = p.currentPosition / 1000.0 + timeBase
                if (!isTranscode && p.duration > 0) duration = p.duration / 1000.0
                saveProgress()
            }
            main.postDelayed(this, 500)
        }
    }

    val startAt: Double
        get() {
            if (isTranscode) return 0.0
            val offset = item.offsetMs / 1000.0
            // A stream's offset was chosen already (resume point, or where a quality change happened).
            if (item.record == null) return maxOf(0.0, offset)
            return if (offset > 20 && (duration <= 0 || offset < duration * 0.95)) offset else 0.0
        }

    val currentMarker: Marker?
        get() {
            val ms = (position * 1000).toLong()
            return item.source.markers.firstOrNull { (it.type == "intro" || it.type == "credits") && ms >= it.startMs && ms < it.endMs - 1000 }
        }

    fun start() {
        if (engine == "native") startExo() else startMpv()
        main.post(ticker)
    }

    // Controls

    fun togglePause() = if (paused) play() else pause()

    fun play() {
        if (ended) seek(0.0)
        ended = false
        paused = false
        exo?.play() ?: mpv?.setPropertyBoolean("pause", false)
        together("play")
    }

    fun pause() {
        paused = true
        exo?.pause() ?: mpv?.setPropertyBoolean("pause", true)
        saveProgress(force = true)
        together("pause")
    }

    fun seek(seconds: Double) {
        val t = seconds.coerceIn(0.0, if (duration > 0) duration - 1 else seconds)
        position = t
        together("seek", t)
        if (isTranscode) onTranscodeSeek?.let { it(t); return }
        val local = maxOf(0.0, t - timeBase)
        exo?.seekTo((local * 1000).toLong()) ?: mpv?.command(arrayOf("seek", "%.3f".format(java.util.Locale.US, local), "absolute"))
    }

    fun skip(delta: Double) = seek(position + delta)

    /** Tells Watch Together about a change the person made, when this is the player it keeps in step. */
    private fun together(op: String, pos: Double? = null) {
        if (WatchTogether.player === this) WatchTogether.localChange(op, pos)
    }

    /** Changes how the picture sits on screen and remembers it for the next video. */
    fun changeScaling(mode: String) {
        scaling = mode
        SiphonApp.instance.prefs.set("videoScaling", mode)
        applyMpvScaling()
    }

    /** mpv fills by zooming to the screen's shape (panscan) and stretches by dropping the picture's shape. */
    private fun applyMpvScaling() {
        mpv?.setPropertyString("panscan", if (scaling == "fill") "1.0" else "0.0")
        mpv?.setPropertyString("keepaspect", if (scaling == "stretch") "no" else "yes")
    }

    fun changeSpeed(s: Double) {
        speed = s
        exo?.setPlaybackSpeed(s.toFloat()) ?: mpv?.setPropertyString("speed", s.toString())
    }

    fun selectAudio(id: String) {
        if (remembers) audio.firstOrNull { it.id == id }?.language?.let { TrackMemoryStore.rememberAudio(item.serverId, item.showKey, it) }
        if (exo != null) selectExo(C.TRACK_TYPE_AUDIO, id) else { mpv?.setPropertyString("aid", id); refreshMpvTracks() }
    }

    fun selectSubtitle(id: String?) {
        if (remembers) TrackMemoryStore.rememberSubtitles(item.serverId, item.showKey, id?.let { i -> subs.firstOrNull { it.id == i }?.language ?: "und" })
        applySubtitle(id)
    }

    /** Adds a subtitle file found while watching (subtitle search) and shows it. */
    fun addSubtitleFile(sub: com.au12.siphon.core.LocalSubtitle, file: File) {
        subtitles += sub to file
        val m = mpv
        if (m != null) {
            m.command(arrayOf("sub-add", file.path, "select", sub.title ?: "Subtitles", sub.language ?: ""))
            refreshMpvTracks()
        } else {
            applySubtitle("f:${sub.streamId}")
        }
    }

    // Remembered audio and subtitle choices: applied once, when the file's tracks are known.

    private fun applyMemoryOnExo(tracks: Tracks) {
        if (appliedMemory || !remembers || tracks.groups.isEmpty()) return
        val memory = TrackMemoryStore.memory(item.serverId, item.showKey) ?: run { appliedMemory = true; return }
        appliedMemory = true
        val audioIds = mutableListOf<String>()
        val audioInfo = mutableListOf<com.au12.siphon.core.TrackOptionInfo>()
        val subIds = mutableListOf<String>()
        val subInfo = mutableListOf<com.au12.siphon.core.TrackOptionInfo>()
        tracks.groups.forEachIndexed { gi, g ->
            for (ti in 0 until g.length) {
                val f = g.getTrackFormat(ti)
                when (g.type) {
                    C.TRACK_TYPE_AUDIO -> {
                        audioInfo += com.au12.siphon.core.TrackOptionInfo(audioIds.size, f.language, f.channelCount.takeIf { it > 0 },
                            default = f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, selected = g.isTrackSelected(ti))
                        audioIds += "$gi:$ti"
                    }
                    C.TRACK_TYPE_TEXT -> {
                        subInfo += com.au12.siphon.core.TrackOptionInfo(subIds.size, f.language, forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                            text = f.sampleMimeType?.contains("pgs") != true)
                        subIds += "$gi:$ti"
                    }
                }
            }
        }
        for ((sub, _) in subtitles) {
            subInfo += com.au12.siphon.core.TrackOptionInfo(subIds.size, sub.language, forced = sub.forced, selected = overlayStreamId == sub.streamId, text = true)
            subIds += "f:${sub.streamId}"
        }
        val (a, sIdx) = com.au12.siphon.core.TrackPicker.pick(audioInfo, subInfo, memory)
        a?.let { idx -> if (audioInfo.getOrNull(idx)?.selected != true) audioIds.getOrNull(idx)?.let { selectExo(C.TRACK_TYPE_AUDIO, it) } }
        applySubtitle(sIdx?.let { subIds.getOrNull(it) })
    }

    private fun applyMemoryOnMpv() {
        if (appliedMemory || !remembers) return
        val m = mpv ?: return
        val memory = TrackMemoryStore.memory(item.serverId, item.showKey) ?: run { appliedMemory = true; return }
        appliedMemory = true
        val n = m.getPropertyInt("track-list/count") ?: 0
        val audioInfo = mutableListOf<com.au12.siphon.core.TrackOptionInfo>()
        val subInfo = mutableListOf<com.au12.siphon.core.TrackOptionInfo>()
        val textCodecs = setOf("subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "ttml")
        for (i in 0 until n) {
            val id = m.getPropertyInt("track-list/$i/id") ?: continue
            val lang = m.getPropertyString("track-list/$i/lang")
            when (m.getPropertyString("track-list/$i/type")) {
                "audio" -> audioInfo += com.au12.siphon.core.TrackOptionInfo(id, lang, m.getPropertyInt("track-list/$i/demux-channel-count"),
                    default = m.getPropertyBoolean("track-list/$i/default"), selected = m.getPropertyBoolean("track-list/$i/selected"))
                "sub" -> subInfo += com.au12.siphon.core.TrackOptionInfo(id, lang, forced = m.getPropertyBoolean("track-list/$i/forced"),
                    text = m.getPropertyString("track-list/$i/codec") in textCodecs)
            }
        }
        val (a, sub) = com.au12.siphon.core.TrackPicker.pick(audioInfo, subInfo, memory)
        a?.let { if (audioInfo.firstOrNull { o -> o.id == it }?.selected != true) m.setPropertyString("aid", "$it") }
        m.setPropertyString("sid", sub?.toString() ?: "no")
        refreshMpvTracks()
    }

    private fun applySubtitle(id: String?) {
        val p = exo
        if (p == null) { mpv?.setPropertyString("sid", id ?: "no"); refreshMpvTracks(); return }
        if (id != null && id.startsWith("f:")) {
            selectExo(C.TRACK_TYPE_TEXT, null)
            id.drop(2).toIntOrNull()?.let { loadOverlay(it) }
        } else {
            overlayCues = null
            overlayStreamId = null
            selectExo(C.TRACK_TYPE_TEXT, id)
        }
        refreshExoTracks(p.currentTracks)
    }

    /** Moves subtitles earlier (negative) or later (positive), on either player. */
    fun setSubtitleDelay(ms: Int) {
        subtitleDelayMs = ms.coerceIn(-60_000, 60_000)
        mpv?.setPropertyString("sub-delay", "%.3f".format(java.util.Locale.US, subtitleDelayMs / 1000.0 - timeBase))
    }

    /** The overlay text at the playhead, or "". */
    fun overlayText(): String {
        val cues = overlayCues ?: return ""
        val ms = exo?.currentPosition?.let { it + (item.stream?.timeBaseMs ?: 0) } ?: (position * 1000).toLong()
        return SubtitleCues.activeText(cues, ms, subtitleDelayMs.toLong())
    }

    private fun loadOverlay(streamId: Int) {
        val (sub, file) = subtitles.firstOrNull { it.first.streamId == streamId } ?: return
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
        overlayCues = SubtitleCues.parse(text, sub.codec)
        overlayStreamId = streamId
    }

    fun saveProgress(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSaved < 10_000 || duration <= 0) return
        lastSaved = now
        val r = item.record
        if (r != null) SiphonApp.instance.downloads.saveProgress(r.id, (position * 1000).toLong(), (duration * 1000).toLong())
        else reporter?.progress((position * 1000).toLong(), (duration * 1000).toLong(), paused)
        // A stream watched past 90 % goes to the trackers (a download does through its record).
        if (item.stream != null && !reportedWatched && position >= duration * 0.9) {
            reportedWatched = true
            com.au12.siphon.trackers.TrackerSync.watched(item.serverId, item.ratingKey)
        }
    }

    fun release() {
        saveProgress(force = true)
        reporter?.stop((position * 1000).toLong(), (duration * 1000).toLong())
        pendingLoad = null
        main.removeCallbacks(ticker)
        exo?.release()
        exo = null
        mpv?.let { m -> runCatching { m.removeObserver(mpvObserver) }; runCatching { m.destroy() } }
        mpv = null
    }

    // ExoPlayer

    private fun startExo() {
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context, http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo = player
        // Sidecar files are drawn by Siphon (styling and timing like mpv); ExoPlayer handles the tracks inside the file.
        val media = item.url?.let { url ->
            MediaItem.Builder().setUri(url).apply { if (isTranscode) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        } ?: MediaItem.Builder().setUri(Uri.fromFile(files[0])).build()
        player.setMediaItem(media, (startAt * 1000).toLong())
        val defaultSub = item.source.subtitles.firstOrNull { it.isDefault }?.id
        subtitles.firstOrNull { it.first.forced || it.first.streamId == defaultSub || preferSubtitles }?.let { loadOverlay(it.first.streamId) }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) paused = false }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) { ended = true; paused = true; saveProgress(force = true) }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { paused = !playWhenReady }
            override fun onPlayerError(e: PlaybackException) { error = "This file couldn't be played: ${e.errorCodeName}"; AppLog.error("ExoPlayer: ${e.message}") }
            override fun onTracksChanged(tracks: Tracks) { refreshExoTracks(tracks); applyMemoryOnExo(tracks) }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            override fun onCues(cueGroup: CueGroup) {
                cues = cueGroup.cues.mapNotNull { it.text?.toString() }
                cueBitmaps = cueGroup.cues.mapNotNull { it.bitmap }
            }
        })
        player.prepare()
        player.playWhenReady = true
    }

    private fun refreshExoTracks(tracks: Tracks) {
        fun options(type: Int) = tracks.groups.withIndex().filter { it.value.type == type }.flatMap { (gi, g) ->
            (0 until g.length).map { ti ->
                val f = g.getTrackFormat(ti)
                val name = listOfNotNull(f.label, f.language?.let { java.util.Locale(it).displayLanguage }, f.sampleMimeType?.substringAfter('/')?.uppercase())
                    .distinct().joinToString(" · ").ifEmpty { "Track ${ti + 1}" }
                TrackOption("$gi:$ti", name, g.isTrackSelected(ti), f.language)
            }
        }
        audio = options(C.TRACK_TYPE_AUDIO)
        val inside = options(C.TRACK_TYPE_TEXT).map { if (overlayCues != null) it.copy(selected = false) else it }
        subs = inside + subtitles.map { (s, _) ->
            val name = listOfNotNull(s.title, s.language?.let { java.util.Locale(it).displayLanguage }).firstOrNull() ?: "Subtitles"
            TrackOption("f:${s.streamId}", name + (if (s.forced) " (forced)" else "") + " (file)", overlayStreamId == s.streamId, s.language)
        }
    }

    private fun selectExo(type: Int, id: String?) {
        val p = exo ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (id == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            val (gi, ti) = id.split(":").map { it.toInt() }
            val group = p.currentTracks.groups.getOrNull(gi) ?: return
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
        }
        p.trackSelectionParameters = b.build()
    }

    // mpv

    private val mpvObserver = object : MPVLib.EventObserver {
        override fun eventProperty(property: String, value: Double) {
            main.post {
                when (property) {
                    "time-pos" -> { position = value + timeBase; saveProgress() }
                    "duration" -> if (value > 0 && !isTranscode) duration = value
                }
            }
        }
        override fun eventProperty(property: String, value: Boolean) {
            main.post {
                when (property) {
                    "pause" -> paused = value
                    "paused-for-cache" -> buffering = value
                    "eof-reached" -> if (value) { ended = true; paused = true; saveProgress(force = true) }
                }
            }
        }
        override fun eventProperty(property: String, value: Long) { main.post { refreshMpvTracks() } }
        override fun eventProperty(property: String) {}
        override fun eventProperty(property: String, value: String) {}
        override fun event(eventId: Int) {
            // keep-open means the end of the file pauses there; END_FILE only comes from an error.
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_END_FILE && !ended && mpv != null) main.post {
                if (!ended && mpv != null) this@PlayerModel.error = "This file couldn't be played."
            }
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) main.post {
                val default = item.source.subtitles.firstOrNull { it.isDefault }?.id
                subtitles.forEachIndexed { i, (s, f) ->
                    val select = s.forced || s.streamId == default || (preferSubtitles && i == 0)
                    mpv?.command(arrayOf("sub-add", f.path, if (select) "select" else "auto", s.title ?: "Subtitles", s.language ?: ""))
                }
                refreshMpvTracks()
                applyMemoryOnMpv()
            }
        }
    }

    private fun startMpv() {
        val m = runCatching { MPVLib.create(context) }.getOrNull() ?: run { error = "The player couldn't start."; return }
        mpv = m
        // libass needs fonts: a config folder with a fonts.conf over the system fonts, and one font as the fallback.
        val configDir = MpvFonts.configDir(context)
        // No video output until the SurfaceView's surface exists: with "gpu" and no surface, mpv gives up on the
        // picture for the whole file ("Missing surface pointer"). surfaceCreated switches to "gpu".
        val options = mutableListOf("vo" to "null", "gpu-context" to "android", "opengl-es" to "yes", "hwdec" to "mediacodec,mediacodec-copy",
            "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1", "ao" to "audiotrack,opensles", "keep-open" to "yes", "idle" to "yes",
            "config" to "yes", "config-dir" to configDir.path, "terminal" to "no", "input-default-bindings" to "no", "load-scripts" to "no",
            "sub-auto" to "no", "subs-fallback" to "yes", "force-window" to "no", "demuxer-max-bytes" to "150MiB", "save-position-on-quit" to "no",
            "panscan" to (if (scaling == "fill") "1.0" else "0.0"), "keepaspect" to (if (scaling == "stretch") "no" else "yes"))
        options += style.mpvOptions
        when (style.font) {
            "serif" -> options += "sub-font" to "serif"
            "mono" -> options += "sub-font" to "monospace"
            else -> options += "sub-font" to "sans-serif"
        }
        if (startAt > 0) options += "start" to "%.1f".format(java.util.Locale.US, startAt)
        // Subtitle files are timed from the start of the title; a conversion starts at the resume point.
        if (timeBase > 0) options += "sub-delay" to "%.3f".format(java.util.Locale.US, -timeBase)
        if (item.url != null) options += listOf("cache" to "yes", "network-timeout" to "20")
        for ((k, v) in options) {
            // mpv 0.39 renamed a few subtitle options; an older libmpv refuses the new name, so try the old one.
            if (m.setOptionString(k, v) < 0) SubtitleStyle.legacyNames[k]?.let { m.setOptionString(it, v) }
        }
        m.init()
        m.addObserver(mpvObserver)
        if (SiphonApp.instance.prefs.debugLog.value) m.addLogObserver(MpvLog())
        m.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        m.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        m.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        m.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        m.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        m.observeProperty("track-list/count", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        m.observeProperty("aid", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        m.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        val target = item.url ?: if (files.size == 1) files[0].path else "edl://" + files.joinToString(";") { "%${it.path.toByteArray().size}%${it.path}" }
        // Load once the surface is there (mpv-android does the same), or after a moment regardless, so sound never waits on it.
        pendingLoad = target
        if (surfaceReady) loadPending()
        else main.postDelayed({ loadPending() }, 3000)
    }

    private var pendingLoad: String? = null
    private var surfaceReady = false

    private fun loadPending() {
        val target = pendingLoad ?: return
        pendingLoad = null
        mpv?.command(arrayOf("loadfile", target, "replace"))
    }

    fun refreshMpvTracks() {
        val m = mpv ?: return
        val n = m.getPropertyInt("track-list/count") ?: 0
        val list = (0 until n).mapNotNull { i ->
            val id = m.getPropertyInt("track-list/$i/id") ?: return@mapNotNull null
            val type = m.getPropertyString("track-list/$i/type") ?: return@mapNotNull null
            val lang = m.getPropertyString("track-list/$i/lang")
            val title = m.getPropertyString("track-list/$i/title")
            val codec = m.getPropertyString("track-list/$i/codec")
            val name = listOfNotNull(title, lang?.let { java.util.Locale(it).displayLanguage }, codec?.let { Format.codec(PlexCodec.normalize(it)) })
                .distinct().joinToString(" · ").ifEmpty { "Track $id" }
            Triple(type, TrackOption("$id", name, m.getPropertyBoolean("track-list/$i/selected") == true, lang), Unit)
        }
        audio = list.filter { it.first == "audio" }.map { it.second }
        subs = list.filter { it.first == "sub" }.map { it.second }
    }

    /** SurfaceView plumbing for whichever engine is playing. */
    val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceReady = true
            exo?.setVideoSurfaceHolder(holder)
            mpv?.let { it.attachSurface(holder.surface); it.setOptionString("force-window", "yes"); it.setPropertyString("vo", "gpu") }
            loadPending()
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            mpv?.setPropertyString("android-surface-size", "${width}x$height")
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
            mpv?.let { it.setPropertyString("vo", "null"); it.setOptionString("force-window", "no"); it.detachSurface() }
        }
    }

    fun attach(view: SurfaceView) {
        view.holder.addCallback(surfaceCallback)
        if (view.holder.surface?.isValid == true) surfaceCallback.surfaceCreated(view.holder)
    }
}

class PlayerActivity : ComponentActivity() {
    companion object {
        /** The open player, so a Watch Together guest can swap it when the host moves on to another title. */
        private var current: java.lang.ref.WeakReference<PlayerActivity>? = null

        /** A guest opens what the host plays: their download when they have it, otherwise a stream from the server. */
        fun openForTogether(context: Context, item: WatchTogetherSession.HostItem) {
            // An open player takes the new title in place (onNewIntent).
            val r = SiphonApp.instance.downloads.record(item.serverId, item.ratingKey)?.takeIf { it.state == com.au12.siphon.core.DownloadState.READY }
            if (r != null) start(context, r.id) else stream(context, item.serverId, item.ratingKey)
        }

        fun start(context: Context, id: String) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Streams a title from the server; [queue] is what plays after it (a playlist or collection). */
        fun stream(context: Context, serverId: String, ratingKey: String, queue: List<String> = emptyList(), quality: String? = null) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("serverId", serverId).putExtra("ratingKey", ratingKey)
                .putExtra("queue", queue.toTypedArray()).putExtra("quality", quality).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private var model by mutableStateOf<PlayerModel?>(null)
    private var stage by mutableStateOf<String?>(null)
    private var failure by mutableStateOf<String?>(null)
    private var streamNext by mutableStateOf<com.au12.siphon.ui.UpNext?>(null)
    private var streamNextKey: String? = null
    private var request: StreamRequest? = null
    private var preparing: kotlinx.coroutines.Job? = null
    private val scope = kotlinx.coroutines.MainScope()
    private var replacedByTogether = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = java.lang.ref.WeakReference(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val serverId = intent.getStringExtra("serverId")
        val ratingKey = intent.getStringExtra("ratingKey")
        if (serverId != null && ratingKey != null) {
            request = StreamRequest(serverId, ratingKey, intent.getStringArrayExtra("queue")?.toList() ?: emptyList())
            startStream(intent.getStringExtra("quality"), null)
        } else if (!open(intent.getStringExtra("id"))) { finish(); return }
        if (com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.together) {
            com.au12.siphon.Demo.together = false
            scope.launch { demoTogether() }
        }
        if (com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.next) {
            Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) { AppLog.info("Demo: going on to the next episode"); playNext() } }, 6000)
        }
        setContent {
            SiphonTheme {
                // Keyed by the model: the next episode gets a fresh surface and controls (the old ones belonged to the
                // released player, so the picture stayed black and taps went nowhere).
                val m = model
                if (m != null) {
                    key(m) {
                        val stream = m.item.stream
                        val queued by PlayQueue.items.collectAsState()
                        val fromQueue = queued.firstOrNull(PlayQueue::canPlay)?.takeIf { m.record != null || request?.queue.isNullOrEmpty() }
                        PlayerScreen(m,
                            next = fromQueue?.let { com.au12.siphon.ui.UpNext(if (it.type == "episode") it.showTitle ?: it.title else it.title, it.episodeLabel) }
                                ?: m.record?.let { r -> SiphonApp.instance.downloads.nextEpisode(r)?.let { com.au12.siphon.ui.UpNext.of(it) } } ?: streamNext,
                            stream = stream?.let { s -> com.au12.siphon.ui.StreamControls(s.quality, if (s.isTranscode) "Converting on the server" else "Playing the original from the server") { q -> startStream(q, (m.position * 1000).toLong()) } },
                            onClose = { finish() }, onNext = { playNext() }, onPip = { enterPip() })
                    }
                } else {
                    com.au12.siphon.ui.StreamLoading(stage, failure, onClose = { finish() }, onRetry = { startStream(null, null) })
                }
            }
        }
    }

    /** The player is single-task: a new title while it's open (the queue, a Watch Together guest) replaces this one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val serverId = intent.getStringExtra("serverId")
        val ratingKey = intent.getStringExtra("ratingKey")
        if (serverId != null && ratingKey != null) {
            preparing?.cancel()
            model?.release(); model = null
            streamNext = null; streamNextKey = null
            request = StreamRequest(serverId, ratingKey, intent.getStringArrayExtra("queue")?.toList() ?: emptyList())
            startStream(intent.getStringExtra("quality"), null)
        } else {
            intent.getStringExtra("id")?.let { open(it) }
        }
    }

    /** End-to-end runs: host, join from a second session over loopback, pause from the guest, check the host paused. */
    private suspend fun demoTogether() {
        val together = WatchTogether.get(this)
        for (i in 0 until 40) { if ((model?.duration ?: 0.0) > 0) break; kotlinx.coroutines.delay(500) }
        val host = model ?: run { AppLog.error("Demo: Watch Together had no player to host"); return }
        together.startHosting(this, host)
        kotlinx.coroutines.delay(2000)
        val guest = WatchTogetherSession("Demo guest", opensPlayer = false)
        guest.join("127.0.0.1")
        for (i in 0 until 20) { if (guest.hostItem != null) break; kotlinx.coroutines.delay(500) }
        if (guest.hostItem == null) { AppLog.error("Demo: Watch Together guest couldn't join"); guest.stop(); return }
        guest.command("pause")
        for (i in 0 until 20) { if (host.paused) break; kotlinx.coroutines.delay(250) }
        AppLog.info("Demo: Watch Together guest saw ${guest.hostItem?.title}, ${together.people.size} joined, host ${if (host.paused) "paused" else "still playing"} after the guest paused")
        guest.command("play")
        kotlinx.coroutines.delay(4000)
        AppLog.info("Demo: Watch Together guest got ${guest.received} messages; host ${if (host.paused) "paused" else "playing"}")
        guest.stop()
    }

    private fun open(id: String?): Boolean {
        val engine = SiphonApp.instance.downloads
        val r = id?.let { engine.record(it) } ?: return false
        val prefs = SiphonApp.instance.prefs
        val choice = if (prefs.engine.value == "auto") r.engine else if (r.parts.size > 1) "mpv" else prefs.engine.value
        val files = r.parts.indices.map { engine.file(r, it) }
        val subs = r.subtitles.map { it to File(engine.dir(r), it.fileName) }
        model?.release()
        model = PlayerModel(this, PlaybackItem.of(r, files, subs), choice, prefs.subtitleStyle.value,
            preferSubtitles = com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.subs).also { it.start() }
        SiphonApp.instance.rules.playingId = r.id
        AppLog.info("Playing ${r.displayTitle} in $choice")
        return true
    }

    private fun playNext() {
        val current = model ?: return
        val r = current.record
        // The playback queue comes first, unless a stream is playing its own list (a playlist or collection).
        if (r != null || request?.queue.isNullOrEmpty()) {
            val q = PlayQueue.take()
            if (q != null) {
                val d = PlayQueue.download(q)
                if (d != null) { open(d.id); return }
                request = StreamRequest(q.serverId, q.ratingKey)
                model?.release(); model = null
                startStream(null, 0)
                return
            }
        }
        if (r != null) {
            val next = SiphonApp.instance.downloads.nextEpisode(r) ?: return
            open(next.id)
            return
        }
        val key = streamNextKey ?: return
        val req = request ?: return
        request = req.copy(ratingKey = key, queue = req.queue.dropWhile { it != key }.drop(1))
        startStream(current.item.stream?.quality.takeIf { it != null && request?.queue?.isNotEmpty() == true }, 0)
    }

    /** Prepares a stream (the original, or a conversion by the server) and plays it; again for a new quality or a seek in a conversion. */
    private fun startStream(quality: String?, offsetMs: Long?) {
        val req = request ?: return
        preparing?.cancel()
        failure = null
        stage = "Starting…"
        preparing = scope.launch {
            try {
                val p = StreamPreparer.prepare(req, quality, offsetMs) { stage = it }
                model?.release()
                val prefs = SiphonApp.instance.prefs
                val m = PlayerModel(this@PlayerActivity, p.item, p.engine, prefs.subtitleStyle.value)
                val chosen = p.item.stream?.quality
                m.onTranscodeSeek = { t -> startStream(chosen, (t * 1000).toLong()) }
                model = m.also { it.start() }
                stage = null
                findNext(req, p)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("Stream failed: ${e.message}")
                failure = e.message ?: "The stream couldn't start."
                stage = null
            }
        }
    }

    private suspend fun findNext(req: StreamRequest, p: StreamPreparer.Prepared) {
        streamNext = null
        streamNextKey = null
        val client = p.item.stream?.client ?: return
        val nextKey = req.queue.firstOrNull() ?: StreamPreparer.nextEpisode(p.meta, client)?.ratingKey ?: return
        val meta = runCatching { client.metadata(nextKey) }.getOrNull() ?: return
        streamNextKey = nextKey
        streamNext = com.au12.siphon.ui.UpNext(meta.title, meta.episodeLabel)
    }

    private fun enterPip() {
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) params.setAutoEnterEnabled(true).setSeamlessResizeEnabled(true)
        runCatching { enterPictureInPictureMode(params.build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && model?.paused == false) enterPip()
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching { setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).setAutoEnterEnabled(true).build()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        model?.inPip = isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        model?.saveProgress(force = true)
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode) model?.pause()
    }

    override fun onDestroy() {
        // Leaving the player leaves Watch Together, unless a guest is only switching to the host's next title.
        if (isFinishing && !replacedByTogether) WatchTogether.get(this).stop()
        if (current?.get() === this) current = null
        preparing?.cancel()
        scope.cancel()
        model?.release()
        model = null
        val app = SiphonApp.instance
        app.rules.playingId = null
        app.scope.launch {
            app.downloads.syncWatchState()
            app.rules.refresh(force = true, reason = "player closed")
        }
        super.onDestroy()
    }
}

/** Fonts for mpv's subtitles on Android, where libass finds none by itself. */
object MpvFonts {
    fun configDir(context: Context): File {
        val dir = File(context.filesDir, "mpv").apply { mkdirs() }
        val conf = File(dir, "fonts.conf")
        if (!conf.exists()) {
            val cache = File(context.cacheDir, "fontconfig").apply { mkdirs() }
            runCatching {
                conf.writeText("""
                    <?xml version="1.0"?>
                    <fontconfig>
                        <dir>/system/fonts</dir>
                        <dir>/product/fonts</dir>
                        <cachedir>${cache.path}</cachedir>
                        <alias><family>sans-serif</family><prefer><family>Roboto</family><family>Noto Sans</family></prefer></alias>
                        <alias><family>serif</family><prefer><family>Noto Serif</family></prefer></alias>
                        <alias><family>monospace</family><prefer><family>Droid Sans Mono</family><family>Cutive Mono</family></prefer></alias>
                    </fontconfig>
                """.trimIndent())
            }
        }
        // Without fontconfig, mpv uses subfont.ttf from its config folder as the font for everything.
        val fallback = File(dir, "subfont.ttf")
        if (!fallback.exists() || fallback.length() == 0L) {
            listOf("Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf")
                .map { File("/system/fonts", it) }.firstOrNull { it.exists() }
                ?.let { runCatching { it.copyTo(fallback, overwrite = true) } }
        }
        return dir
    }
}

/**
 * mpv's warnings and errors, plus which decoder and video output it chose, in the debug log (when it's on). Capped,
 * so a file full of decoding errors can't flood the log.
 */
private class MpvLog : MPVLib.LogObserver {
    private var lines = 0
    override fun logMessage(prefix: String, level: Int, text: String) {
        // mpv levels: fatal 10, error 20, warn 30, info 40, verbose 50 and up.
        val useful = level <= 30 || (level <= 40 && prefix in setOf("vd", "vo", "ad", "ao", "cplayer"))
        if (!useful || lines >= 150) return
        lines++
        AppLog.info("mpv [$prefix] ${text.trim()}" + if (lines == 150) " (no more mpv messages for this file)" else "")
    }
}
