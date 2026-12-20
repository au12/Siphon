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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

data class TrackOption(val id: String, val title: String, val selected: Boolean)

/** One playback of a download, on ExoPlayer or mpv, behind one set of controls. */
class PlayerModel(private val context: Context, val record: DownloadRecord, val engine: String, private val files: List<File>,
                  private val subtitles: List<Pair<com.au12.siphon.core.LocalSubtitle, File>>, val style: SubtitleStyle,
                  private val preferSubtitles: Boolean = false) {
    var position by mutableStateOf(0.0)
    var duration by mutableStateOf(record.source.durationMs / 1000.0)
    var paused by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var speed by mutableStateOf(1.0)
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
                position = p.currentPosition / 1000.0
                if (p.duration > 0) duration = p.duration / 1000.0
                saveProgress()
            }
            main.postDelayed(this, 500)
        }
    }

    val startAt: Double
        get() {
            val offset = record.viewOffsetMs / 1000.0
            return if (offset > 20 && (duration <= 0 || offset < duration * 0.95)) offset else 0.0
        }

    val currentMarker: Marker?
        get() {
            val ms = (position * 1000).toLong()
            return record.source.markers.firstOrNull { (it.type == "intro" || it.type == "credits") && ms >= it.startMs && ms < it.endMs - 1000 }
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
    }

    fun pause() {
        paused = true
        exo?.pause() ?: mpv?.setPropertyBoolean("pause", true)
        saveProgress(force = true)
    }

    fun seek(seconds: Double) {
        val t = seconds.coerceIn(0.0, if (duration > 0) duration - 1 else seconds)
        position = t
        exo?.seekTo((t * 1000).toLong()) ?: mpv?.command(arrayOf("seek", "%.3f".format(java.util.Locale.US, t), "absolute"))
    }

    fun skip(delta: Double) = seek(position + delta)

    fun changeSpeed(s: Double) {
        speed = s
        exo?.setPlaybackSpeed(s.toFloat()) ?: mpv?.setPropertyString("speed", s.toString())
    }

    fun selectAudio(id: String) {
        if (exo != null) selectExo(C.TRACK_TYPE_AUDIO, id) else { mpv?.setPropertyString("aid", id); refreshMpvTracks() }
    }

    fun selectSubtitle(id: String?) {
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
        mpv?.setPropertyString("sub-delay", "%.3f".format(java.util.Locale.US, subtitleDelayMs / 1000.0))
    }

    /** The overlay text at the playhead, or "". */
    fun overlayText(): String {
        val cues = overlayCues ?: return ""
        val ms = exo?.currentPosition ?: (position * 1000).toLong()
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
        SiphonApp.instance.downloads.saveProgress(record.id, (position * 1000).toLong(), (duration * 1000).toLong())
    }

    fun release() {
        saveProgress(force = true)
        pendingLoad = null
        main.removeCallbacks(ticker)
        exo?.release()
        exo = null
        mpv?.let { m -> runCatching { m.removeObserver(mpvObserver) }; runCatching { m.destroy() } }
        mpv = null
    }

    // ExoPlayer

    private fun startExo() {
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo = player
        // Sidecar files are drawn by Siphon (styling and timing like mpv); ExoPlayer handles the tracks inside the file.
        player.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(files[0])).build(), (startAt * 1000).toLong())
        val defaultSub = record.source.subtitles.firstOrNull { it.isDefault }?.id
        subtitles.firstOrNull { it.first.forced || it.first.streamId == defaultSub || preferSubtitles }?.let { loadOverlay(it.first.streamId) }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) paused = false }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) { ended = true; paused = true; saveProgress(force = true) }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { paused = !playWhenReady }
            override fun onPlayerError(e: PlaybackException) { error = "This file couldn't be played: ${e.errorCodeName}"; AppLog.error("ExoPlayer: ${e.message}") }
            override fun onTracksChanged(tracks: Tracks) { refreshExoTracks(tracks) }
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
                TrackOption("$gi:$ti", name, g.isTrackSelected(ti))
            }
        }
        audio = options(C.TRACK_TYPE_AUDIO)
        val inside = options(C.TRACK_TYPE_TEXT).map { if (overlayCues != null) it.copy(selected = false) else it }
        subs = inside + subtitles.map { (s, _) ->
            val name = listOfNotNull(s.title, s.language?.let { java.util.Locale(it).displayLanguage }).firstOrNull() ?: "Subtitles"
            TrackOption("f:${s.streamId}", name + (if (s.forced) " (forced)" else "") + " (file)", overlayStreamId == s.streamId)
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
                    "time-pos" -> { position = value; saveProgress() }
                    "duration" -> if (value > 0) duration = value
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
                val default = record.source.subtitles.firstOrNull { it.isDefault }?.id
                subtitles.forEachIndexed { i, (s, f) ->
                    val select = s.forced || s.streamId == default || (preferSubtitles && i == 0)
                    mpv?.command(arrayOf("sub-add", f.path, if (select) "select" else "auto", s.title ?: "Subtitles", s.language ?: ""))
                }
                refreshMpvTracks()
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
            "sub-auto" to "no", "subs-fallback" to "yes", "force-window" to "no", "demuxer-max-bytes" to "150MiB", "save-position-on-quit" to "no")
        options += style.mpvOptions
        when (style.font) {
            "serif" -> options += "sub-font" to "serif"
            "mono" -> options += "sub-font" to "monospace"
            else -> options += "sub-font" to "sans-serif"
        }
        if (startAt > 0) options += "start" to "%.1f".format(java.util.Locale.US, startAt)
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
        val target = if (files.size == 1) files[0].path else "edl://" + files.joinToString(";") { "%${it.path.toByteArray().size}%${it.path}" }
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
            Triple(type, TrackOption("$id", name, m.getPropertyBoolean("track-list/$i/selected") == true), Unit)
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
        fun start(context: Context, id: String) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private var model by mutableStateOf<PlayerModel?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (!open(intent.getStringExtra("id"))) { finish(); return }
        if (com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.next) {
            Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) { AppLog.info("Demo: going on to the next episode"); playNext() } }, 6000)
        }
        setContent {
            SiphonTheme {
                // Keyed by the model: the next episode gets a fresh surface and controls (the old ones belonged to the
                // released player, so the picture stayed black and taps went nowhere).
                model?.let { m -> key(m) { PlayerScreen(m, next = SiphonApp.instance.downloads.nextEpisode(m.record), onClose = { finish() }, onNext = { playNext() }, onPip = { enterPip() }) } }
            }
        }
    }

    private fun open(id: String?): Boolean {
        val engine = SiphonApp.instance.downloads
        val r = id?.let { engine.record(it) } ?: return false
        val prefs = SiphonApp.instance.prefs
        val choice = if (prefs.engine.value == "auto") r.engine else if (r.parts.size > 1) "mpv" else prefs.engine.value
        val files = r.parts.indices.map { engine.file(r, it) }
        val subs = r.subtitles.map { it to File(engine.dir(r), it.fileName) }
        model?.release()
        model = PlayerModel(this, r, choice, files, subs, prefs.subtitleStyle.value,
            preferSubtitles = com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.subs).also { it.start() }
        SiphonApp.instance.rules.playingId = r.id
        AppLog.info("Playing ${r.displayTitle} in $choice")
        return true
    }

    private fun playNext() {
        val current = model ?: return
        val next = SiphonApp.instance.downloads.nextEpisode(current.record) ?: return
        open(next.id)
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
