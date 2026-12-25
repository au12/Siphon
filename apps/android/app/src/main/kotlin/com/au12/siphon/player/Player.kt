package com.au12.siphon.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.Chapter
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Format
import com.au12.siphon.core.LocalSubtitle
import com.au12.siphon.core.Marker
import com.au12.siphon.core.PlayerRules
import com.au12.siphon.core.PlexCodec
import com.au12.siphon.core.Spec
import com.au12.siphon.core.SubtitleCue
import com.au12.siphon.core.SubtitleCues
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.core.TrackMemory
import com.au12.siphon.core.TrackOptionInfo
import com.au12.siphon.core.TrackPicker
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class TrackOption(val id: String, val title: String, val selected: Boolean, val language: String? = null)

/** One playback of a download or a stream, on ExoPlayer or mpv, behind one set of controls. */
@OptIn(UnstableApi::class)
class PlayerModel(context: Context, val item: PlaybackItem, val engine: String, val style: SubtitleStyle,
                  private val preferSubtitles: Boolean = false,
                  /** Overrides the resume point: the other player taking over, or a second try. */
                  startAt: Double? = null, private val carried: PlayerCarry? = null) {
    private val context: Context = context.applicationContext
    /** The download being played, if it is one. */
    val record: DownloadRecord? get() = item.record
    private val files: List<File> get() = item.files
    private val subtitles = item.subtitles.toMutableList()
    /** A conversion starts at the resume point; positions on screen are from the start of the title. */
    private val timeBase: Double = (item.stream?.timeBaseMs ?: 0) / 1000.0
    val isTranscode = item.stream?.isTranscode == true
    private val reporter = item.stream?.let { StreamReporter(it) }
    private val remembers = SiphonApp.instance.prefs.rememberTracks.value
    private var appliedMemory = false
    private var reportedWatched = false

    /** A seek in a stream the server converts: the stream restarts at the new point. */
    var onTranscodeSeek: ((Double) -> Unit)? = null
    /** A conversion carries one audio track and no subtitles of its own; another choice restarts it. */
    var onServerTracks: ((ServerTracks, PlayerCarry) -> Unit)? = null
    /** The built-in player can't go on with this file; mpv takes over from here. */
    var onFallback: (() -> Unit)? = null

    var duration by mutableDoubleStateOf(item.source.durationMs / 1000.0); private set
    private val first: Double = when {
        isTranscode -> timeBase
        startAt != null -> startAt
        // A stream's offset was chosen already (the resume point, or where another quality was picked).
        item.record == null -> maxOf(0.0, item.offsetMs / 1000.0)
        // A download resumes unless that's in the first moments or nearly the end.
        else -> (item.offsetMs / 1000.0).let { if (it > 20 && (duration <= 0 || it < duration * 0.95)) it else 0.0 }
    }
    /** Where the playhead is, exactly. */
    @Volatile var now: Double = first; private set
    /** The same for the screen, in quarter-second steps, so the controls aren't redrawn for every frame. */
    var position by mutableDoubleStateOf(first); private set
    var paused by mutableStateOf(carried?.paused ?: false); private set
    var buffering by mutableStateOf(false); private set
    var ended by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var speed by mutableDoubleStateOf(carried?.speed ?: 1.0); private set
    /** Playing fast for as long as a finger is held down. */
    var holdingFast by mutableStateOf(false); private set
    /** The picture has moved at least once: until then there's no position worth saving, and saving one would wipe out the resume point. */
    var hasPlayed by mutableStateOf(false); private set
    /** The intro or credits the playhead is in, for the Skip button. */
    var currentMarker by mutableStateOf<Marker?>(null); private set
    var chapters by mutableStateOf<List<Chapter>>(item.source.chapters); private set
    /** "fit" (the whole picture), "fill" (fills the screen, trimming the edges) or "stretch". */
    var scaling by mutableStateOf(SiphonApp.instance.prefs.videoScaling.value); private set
    var audio by mutableStateOf<List<TrackOption>>(emptyList()); private set
    var subs by mutableStateOf<List<TrackOption>>(emptyList()); private set
    var cues by mutableStateOf<List<String>>(emptyList()); private set
    var cueBitmaps by mutableStateOf<List<Bitmap>>(emptyList()); private set
    var inPip by mutableStateOf(false)
    /** The picture's shape. The built-in player draws to the whole surface; mpv letterboxes by itself. */
    var videoAspect by mutableStateOf<Float?>(null); private set
    /** Subtitle timing offset; positive shows them later. */
    var subtitleDelayMs by mutableStateOf(carried?.subtitleDelayMs ?: 0); private set
    /** Sound timing offset; positive plays it later. mpv only. */
    var audioDelayMs by mutableStateOf(carried?.audioDelayMs ?: 0); private set
    /** A sidecar subtitle file drawn by Siphon over ExoPlayer, so styling and timing work the same as in mpv. */
    var overlayCues by mutableStateOf<List<SubtitleCue>?>(null); private set
    private var overlayStreamId: Int? = null
    val previews = PreviewPictures(item.previews, item.stream?.client, item.stream?.takeIf { it.hasPreviews }?.partId)

    var exo: ExoPlayer? = null
        private set
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var lastSaved = 0L
    /** Where a seek is heading. Positions from before it arrives are ignored, so the playhead never jumps back. */
    private var pendingSeek: Double? = null
    private var pendingUntil = 0L
    private var pausedAt = 0L
    private val skippedMarkers = HashSet<Long>()
    val remote = VideoRemote(this)
    private var session: MediaSession? = null
    private var sound: SoundFocus? = null

    /** True until the first picture, and while a seek is on its way. */
    val isSettling: Boolean get() = !hasPlayed || pendingSeek != null

    private val ticker = object : Runnable {
        override fun run() {
            exo?.let { p ->
                if (!isTranscode && p.duration > 0 && p.duration / 1000.0 != duration) { duration = p.duration / 1000.0; remote.changed() }
                if (p.playbackState == Player.STATE_READY) report(p.currentPosition / 1000.0 + timeBase)
            }
            // Players report nothing while paused, and the server gives up on a conversion it hears nothing about.
            if (item.stream != null && paused && !ended && !pausedTooLong()) saveProgress()
            main.postDelayed(this, 250)
        }
    }

    /** After this long, a paused conversion is let go on the server and starts again when playing goes on. */
    private fun pausedTooLong() = pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt > 30 * 60_000L

    fun start() {
        if (paused) pausedAt = SystemClock.elapsedRealtime()
        if (engine == "native") startExo() else startMpv()
        main.post(ticker)
        // Two sessions can't share an id, and the player before this one may still be closing.
        session = runCatching { MediaSession.Builder(context, remote).setId("siphon-video-${nextSession++}").build() }.getOrNull()
        SleepTimer.pause = stopForSleep
    }

    private val stopForSleep: () -> Unit = { pause() }

    // Controls

    private fun markPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        pausedAt = if (value) SystemClock.elapsedRealtime() else 0
        remote.changed()
    }

    fun togglePause() = if (paused) play() else pause()

    fun play() {
        if (closed) return
        if (ended) seek(0.0)
        val restart = onTranscodeSeek
        if (isTranscode && pausedTooLong() && restart != null) {
            markPaused(false)
            restart(now)
            return
        }
        if (sound?.take() == false) return
        markPaused(false)
        exo?.play() ?: onMpv { it.setPropertyBoolean("pause", false) }
        together("play")
    }

    fun pause() {
        if (closed) return
        sound?.forgetInterruption()
        markPaused(true)
        exo?.pause() ?: onMpv { it.setPropertyBoolean("pause", true) }
        saveProgress(force = true)
        together("pause")
    }

    fun seek(seconds: Double) {
        if (closed) return
        val t = seconds.coerceIn(0.0, if (duration > 0) maxOf(0.0, duration - 1) else maxOf(0.0, seconds))
        // The end stopped the picture, not the person, so going back from there plays on.
        val wasEnded = ended
        ended = false
        pendingSeek = t
        pendingUntil = SystemClock.elapsedRealtime() + 4000
        now = t
        position = t
        updateMarker()
        together("seek", t)
        if (wasEnded) markPaused(false)
        val local = maxOf(0.0, t - timeBase)
        val restart = onTranscodeSeek
        val p = exo
        // Ahead or behind what the server has converted, the stream restarts there; within what's loaded, it needn't.
        val loaded = p != null && t >= timeBase && local >= p.currentPosition / 1000.0 && local < p.bufferedPosition / 1000.0 - 1
        if (isTranscode && restart != null && !loaded) { restart(t); return }
        if (p != null) {
            p.seekTo((local * 1000).toLong())
            if (wasEnded) p.play()
        } else {
            onMpv {
                it.command(arrayOf("seek", "%.3f".format(Locale.US, local), "absolute"))
                if (wasEnded) it.setPropertyBoolean("pause", false)
            }
        }
        remote.changed()
    }

    fun skip(delta: Double) = seek(PlayerRules.skipTarget(now, pendingSeek, delta, duration))

    fun nextChapter() { PlayerRules.nextChapter(chapters, (now * 1000).toLong())?.let { seek(it / 1000.0) } }
    fun previousChapter() = seek(PlayerRules.previousChapter(chapters, (now * 1000).toLong()) / 1000.0)

    /** Tells Watch Together about a change the person made, when this is the player it keeps in step. */
    private fun together(op: String, pos: Double? = null) {
        if (WatchTogether.player === this) WatchTogether.localChange(op, pos)
    }

    /** Changes how the picture sits on screen and remembers it for the next video. */
    fun changeScaling(mode: String) {
        scaling = mode
        SiphonApp.instance.prefs.set("videoScaling", mode)
        // mpv fills by zooming to the screen's shape (panscan) and stretches by dropping the picture's shape.
        onMpv {
            it.setPropertyString("panscan", if (mode == "fill") "1.0" else "0.0")
            it.setPropertyString("keepaspect", if (mode == "stretch") "no" else "yes")
        }
    }

    fun changeSpeed(s: Double) { speed = s; applySpeed() }

    /** Double speed while a finger is held down. */
    fun holdFast(on: Boolean) {
        if (on == holdingFast || on && paused) return
        holdingFast = on
        applySpeed()
    }

    private fun applySpeed() {
        val s = if (holdingFast) maxOf(2.0, speed) else speed
        exo?.setPlaybackSpeed(s.toFloat()) ?: onMpv { it.setPropertyString("speed", s.toString()) }
    }

    // Tracks

    private val asked: ServerTracks get() = item.stream?.tracks ?: ServerTracks()

    fun selectAudio(id: String) {
        val language = audio.firstOrNull { it.id == id }?.language
        if (remembers) language?.let { TrackMemoryStore.rememberAudio(item.serverId, item.showKey, it) }
        val streamId = if (id.startsWith("s:")) id.drop(2).toIntOrNull() else null
        when {
            streamId != null -> {
                val c = carry()
                onServerTracks?.invoke(ServerTracks(streamId, asked.burn), c.copy(tracks = (c.tracks ?: TrackMemory()).copy(audioLanguage = language)))
            }
            exo != null -> selectExo(C.TRACK_TYPE_AUDIO, id)
            else -> { onMpv { it.setPropertyString("aid", id) }; refreshMpvTracks() }
        }
    }

    fun selectSubtitle(id: String?) {
        if (remembers) TrackMemoryStore.rememberSubtitles(item.serverId, item.showKey, id?.let { i -> subs.firstOrNull { it.id == i }?.language ?: "und" })
        val burn = if (id?.startsWith("b:") == true) id.drop(2).toIntOrNull() else null
        val restart = onServerTracks
        if (burn != null) {
            val c = carry()
            restart?.invoke(ServerTracks(asked.audio, burn), c.copy(subtitleFile = null, tracks = c.tracks?.copy(subtitleMode = null)))
        } else if (asked.burn != null && restart != null) {
            // The subtitles in the picture go away only with a new conversion.
            val c = carry()
            val file = id?.let(::fileStreamId)
            restart(ServerTracks(asked.audio, null), c.copy(subtitleFile = file, tracks = c.tracks?.copy(subtitleMode = if (file == null) "off" else null)))
        } else {
            applySubtitle(id)
        }
    }

    /** Next subtitle track, then off (the C key). */
    fun cycleSubtitles() = selectSubtitle(subs.getOrNull(subs.indexOfFirst { it.selected } + 1)?.id)

    /** Adds a subtitle file found while watching (subtitle search) and shows it. */
    fun addSubtitleFile(sub: LocalSubtitle, file: File) {
        subtitles += sub to file
        if (exo == null) {
            onMpv { it.command(arrayOf("sub-add", file.path, "select", sub.title ?: "Subtitles", sub.language ?: "")) }
            refreshMpvTracks()
        } else {
            applySubtitle("f:${sub.streamId}")
        }
    }

    /** The subtitle file behind a track id, on either player. */
    private fun fileStreamId(id: String): Int? {
        if (id.startsWith("f:")) return id.drop(2).toIntOrNull()
        val path = mpvTracks.firstOrNull { it.type == "sub" && "${it.id}" == id }?.file ?: return null
        return subtitles.firstOrNull { it.second.path == path }?.first?.streamId
    }

    /** What the person has chosen so far, for the player that takes over. */
    fun carry(): PlayerCarry {
        val base = PlayerCarry(speed, subtitleDelayMs, audioDelayMs, paused && !ended)
        // Its own tracks weren't known yet, so what came in goes on.
        if (!appliedMemory) return base.copy(tracks = carried?.tracks, subtitleFile = carried?.subtitleFile)
        val sub = subs.firstOrNull { it.selected }
        return base.copy(
            tracks = TrackMemory(audio.firstOrNull { it.selected }?.language,
                if (sub == null) "off" else if (sub.language != null) "language" else null, sub?.language),
            subtitleFile = sub?.let { fileStreamId(it.id) })
    }

    // Remembered audio and subtitle choices: applied once, when the file's tracks are known.

    private val memory: TrackMemory?
        get() = carried?.tracks ?: if (remembers) TrackMemoryStore.memory(item.serverId, item.showKey) else null

    private fun applyMemoryOnExo(tracks: Tracks) {
        if (appliedMemory || tracks.groups.isEmpty()) return
        appliedMemory = true
        val memory = memory ?: return
        val audioIds = mutableListOf<String>()
        val audioInfo = mutableListOf<TrackOptionInfo>()
        val subIds = mutableListOf<String>()
        val subInfo = mutableListOf<TrackOptionInfo>()
        tracks.groups.forEachIndexed { gi, g ->
            for (ti in 0 until g.length) {
                val f = g.getTrackFormat(ti)
                when (g.type) {
                    C.TRACK_TYPE_AUDIO -> {
                        audioInfo += TrackOptionInfo(audioIds.size, f.language, f.channelCount.takeIf { it > 0 },
                            default = f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, selected = g.isTrackSelected(ti))
                        audioIds += "$gi:$ti"
                    }
                    C.TRACK_TYPE_TEXT -> {
                        subInfo += TrackOptionInfo(subIds.size, f.language, forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                            text = f.sampleMimeType?.contains("pgs") != true)
                        subIds += "$gi:$ti"
                    }
                }
            }
        }
        for ((sub, _) in subtitles) {
            subInfo += TrackOptionInfo(subIds.size, sub.language, forced = sub.forced, selected = overlayStreamId == sub.streamId, text = true)
            subIds += "f:${sub.streamId}"
        }
        val (a, s) = TrackPicker.pick(audioInfo, subInfo, memory)
        a?.let { idx -> if (audioInfo.getOrNull(idx)?.selected != true) audioIds.getOrNull(idx)?.let { selectExo(C.TRACK_TYPE_AUDIO, it) } }
        // The file that was showing is up already.
        if (carried?.subtitleFile != null && overlayStreamId == carried.subtitleFile) return
        applySubtitle(s?.let { subIds.getOrNull(it) })
    }

    private fun applyMemoryOnMpv() {
        if (appliedMemory) return
        appliedMemory = true
        val tracks = mpvTracks
        memory?.let { memory ->
            val textCodecs = setOf("subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "ttml")
            val audioInfo = tracks.filter { it.type == "audio" }.map { TrackOptionInfo(it.id, it.lang, it.channels, default = it.default, selected = it.selected) }
            val subInfo = tracks.filter { it.type == "sub" }.map { TrackOptionInfo(it.id, it.lang, forced = it.forced, text = it.codec in textCodecs) }
            val (a, sub) = TrackPicker.pick(audioInfo, subInfo, memory)
            onMpv { m ->
                a?.let { if (audioInfo.firstOrNull { o -> o.id == it }?.selected != true) m.setPropertyString("aid", "$it") }
                m.setPropertyString("sid", sub?.toString() ?: "no")
            }
        }
        val path = carried?.subtitleFile?.let { id -> subtitles.firstOrNull { it.first.streamId == id }?.second?.path }
        tracks.firstOrNull { path != null && it.file == path }?.let { t -> onMpv { it.setPropertyString("sid", "${t.id}") } }
        refreshMpvTracks()
    }

    private fun applySubtitle(id: String?) {
        val p = exo
        if (p == null) { onMpv { it.setPropertyString("sid", id ?: "no") }; refreshMpvTracks(); return }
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

    /** The file's audio tracks, for a conversion, which carries only one of them. */
    private fun serverAudio(): List<TrackOption>? {
        val all = item.source.audio
        if (!isTranscode || all.size < 2) return null
        val current = asked.audio ?: (all.firstOrNull { it.isDefault } ?: all.first()).id
        return all.map { TrackOption("s:${it.id}", it.title ?: languageName(it.language) ?: "Track ${it.id}", it.id == current, it.language) }
    }

    /** Subtitles inside the file, for a conversion: the server draws the chosen one into the picture. */
    private fun serverSubtitles(): List<TrackOption> = if (!isTranscode) emptyList() else item.source.subtitles.filter { !it.external || !it.isText }
        .map { TrackOption("b:${it.id}", it.title ?: languageName(it.language) ?: "Subtitles", it.id == asked.burn, it.language) }

    private fun languageName(code: String?) = code?.let { Locale.forLanguageTag(it).displayLanguage.ifEmpty { it } }

    /** Moves subtitles earlier (negative) or later (positive), on either player. */
    fun setSubtitleDelay(ms: Int) {
        subtitleDelayMs = ms.coerceIn(-60_000, 60_000)
        val delay = "%.3f".format(Locale.US, subtitleDelayMs / 1000.0 - timeBase)
        onMpv { it.setPropertyString("sub-delay", delay) }
    }

    /** Moves the sound earlier (negative) or later (positive), for Bluetooth and TVs that lag. mpv only. */
    fun setAudioDelay(ms: Int) {
        audioDelayMs = ms.coerceIn(-10_000, 10_000)
        val delay = "%.3f".format(Locale.US, audioDelayMs / 1000.0)
        onMpv { it.setPropertyString("audio-delay", delay) }
    }

    /** The overlay text at the playhead, or "". */
    fun overlayText(): String {
        val cues = overlayCues ?: return ""
        val ms = exo?.currentPosition?.let { it + (item.stream?.timeBaseMs ?: 0) } ?: (now * 1000).toLong()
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

    /** The other player, when it could play this too. */
    val otherEngine: String?
        get() = when {
            engine == "native" -> "mpv"
            files.size > 1 -> null
            else -> "native"
        }

    // Position and the end

    private fun report(seconds: Double) {
        if (closed || seconds.isNaN()) return
        pendingSeek?.let { target ->
            if (abs(seconds - target) > 1.5 && SystemClock.elapsedRealtime() < pendingUntil) return
            pendingSeek = null
        }
        if (!hasPlayed) hasPlayed = true
        now = seconds
        if (abs(seconds - position) >= 0.25) {
            position = seconds
            updateMarker()
        }
        saveProgress()
    }

    private fun updateMarker() { currentMarker = PlayerRules.marker(item.source.markers, (position * 1000).toLong()) }

    /** True the first time the playhead comes to these credits or this intro, for skipping them without a tap. */
    fun shouldSkipByItself(marker: Marker): Boolean = skippedMarkers.add(marker.startMs)

    private fun reachedEnd() {
        if (closed || ended) return
        // A stream whose connection dies looks like one that's over.
        if (item.stream != null && duration - now > maxOf(30.0, duration * 0.05)) { fail("The connection to the server was lost.", fallback = false); return }
        ended = true
        markPaused(true)
        saveProgress(force = true)
    }

    private fun fail(message: String, fallback: Boolean = true) {
        if (closed || error != null) return
        AppLog.error("Player ($engine): $message at ${now.toInt()} s of ${item.displayTitle}")
        val next = onFallback
        if (fallback && engine == "native" && next != null) {
            onFallback = null
            // Not from inside the failing player's own callback.
            main.post { if (!closed) next() }
            return
        }
        saveProgress(force = true)
        error = message
    }

    fun saveProgress(force: Boolean = false) {
        val clock = SystemClock.elapsedRealtime()
        if (closed || !hasPlayed || duration <= 0 || !force && clock - lastSaved < 10_000) return
        lastSaved = clock
        val ms = (now * 1000).toLong()
        val r = item.record
        if (r != null) SiphonApp.instance.downloads.saveProgress(r.id, ms, (duration * 1000).toLong())
        else reporter?.progress(ms, (duration * 1000).toLong(), paused)
        // A stream watched past 90 % goes to the trackers (a download does through its record).
        if (item.stream != null && !reportedWatched && now >= duration * 0.9) {
            reportedWatched = true
            com.au12.siphon.trackers.TrackerSync.watched(item.serverId, item.ratingKey)
        }
    }

    fun release() {
        if (closed) return
        saveProgress(force = true)
        closed = true
        reporter?.stop((now * 1000).toLong(), (duration * 1000).toLong())
        onTranscodeSeek = null
        onServerTracks = null
        onFallback = null
        remote.onNext = null
        // The timer goes on for the next title, but mustn't keep this one in memory.
        if (SleepTimer.pause === stopForSleep) SleepTimer.pause = null
        main.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        remote.release()
        sound?.release()
        exo?.release()
        exo = null
        if (engine != "native") {
            // Off the main thread: mpv can take seconds to give up on a slow server. surfaceDestroyed waits for the picture part.
            detached = mpvQueue.submit {
                val m = mpv ?: return@submit
                runCatching { m.removeObserver(mpvObserver) }
                runCatching { m.setPropertyString("vo", "null"); m.detachSurface() }
            }
            mpvQueue.execute { mpv?.let { m -> mpv = null; runCatching { m.destroy() } } }
            mpvQueue.shutdown()
        }
    }

    // Playback info

    /** What's playing and how, for the Playback info panel. */
    suspend fun facts(): List<Pair<String, String>> {
        val out = mutableListOf("Player" to if (engine == "native") "Built-in" else "mpv")
        val s = item.stream
        out += "From" to when {
            s == null -> "This device"
            s.isTranscode -> "Server, converted to ${Spec.streaming.firstOrNull { it.id == s.quality }?.name ?: s.quality}"
            else -> "Server, original file"
        }
        val v = item.source.video
        out += (if (s == null) "Made from" else "File") to listOfNotNull(item.source.container.uppercase(), v?.let { Format.codec(it.codec) },
            v?.let { "${it.width} × ${it.height}" }, v?.let { Format.hdr(it.hdr) }).joinToString(" · ")
        val p = exo
        if (p != null) {
            p.videoFormat?.let { f ->
                out += "Video" to listOfNotNull(f.sampleMimeType?.substringAfter('/')?.uppercase(), "${f.width} × ${f.height}".takeIf { f.width > 0 },
                    f.frameRate.takeIf { it > 0 }?.let { "%.3g fps".format(Locale.US, it) }).joinToString(" · ")
            }
            p.audioFormat?.let { f ->
                out += "Audio" to listOfNotNull(f.sampleMimeType?.substringAfter('/')?.uppercase(), f.channelCount.takeIf { it > 0 }?.let { "$it channels" }).joinToString(" · ")
            }
            p.videoDecoderCounters?.let { out += "Dropped frames" to "${it.droppedBufferCount}" }
            out += "Loaded ahead" to "${p.totalBufferedDuration / 1000} s"
            return out
        }
        val answer = CompletableDeferred<List<Pair<String, String>>>()
        val asked = onMpv { m -> answer.complete(runCatching { mpvFacts(m) }.getOrDefault(emptyList())) }
        return if (asked) out + answer.await() else out
    }

    private fun mpvFacts(m: MPVLib): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        m.getPropertyString("video-codec")?.let { out += "Video" to it }
        val decoder = m.getPropertyString("hwdec-current")
        out += "Decoding" to if (decoder.isNullOrEmpty() || decoder == "no") "Software" else "Hardware ($decoder)"
        val w = m.getPropertyInt("video-params/w")
        val h = m.getPropertyInt("video-params/h")
        if (w != null && h != null) out += "Picture" to "$w × $h" + (m.getPropertyDouble("container-fps")?.let { " at %.3g fps".format(Locale.US, it) } ?: "")
        m.getPropertyString("audio-codec-name")?.let { out += "Audio" to listOfNotNull(it.uppercase(), m.getPropertyString("audio-params/hr-channels")).joinToString(" · ") }
        val rate = (m.getPropertyDouble("video-bitrate") ?: 0.0) + (m.getPropertyDouble("audio-bitrate") ?: 0.0)
        if (rate > 0) out += "Bitrate now" to "%.1f Mbps".format(Locale.US, rate / 1_000_000)
        out += "Dropped frames" to "${(m.getPropertyInt("frame-drop-count") ?: 0) + (m.getPropertyInt("decoder-frame-drop-count") ?: 0)}"
        m.getPropertyDouble("demuxer-cache-duration")?.let { out += "Loaded ahead" to "%.0f s".format(Locale.US, it) }
        return out
    }

    // ExoPlayer

    private fun startExo() {
        val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Streams keep the network awake too, or Wi-Fi can doze off under them.
            .setWakeMode(if (item.url != null) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
            .build()
        exo = player
        // Sidecar files are drawn by Siphon (styling and timing like mpv); ExoPlayer handles the tracks inside the file.
        val media = item.url?.let { url ->
            MediaItem.Builder().setUri(url).apply { if (isTranscode) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        } ?: MediaItem.Builder().setUri(Uri.fromFile(files[0])).build()
        player.setMediaItem(media, ((first - timeBase) * 1000).toLong())
        val defaultSub = item.source.subtitles.firstOrNull { it.isDefault }?.id
        (subtitles.firstOrNull { it.first.streamId == carried?.subtitleFile }
            ?: subtitles.firstOrNull { it.first.forced || it.first.streamId == defaultSub || preferSubtitles })?.let { loadOverlay(it.first.streamId) }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) markPaused(false) }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) reachedEnd()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (closed || ended || paused != playWhenReady) return
                // Headphones pulled out, or another app took the sound for good.
                markPaused(!playWhenReady)
                if (!playWhenReady) saveProgress(force = true)
                together(if (playWhenReady) "play" else "pause")
            }
            override fun onPlayerError(e: PlaybackException) {
                AppLog.error("ExoPlayer: ${e.errorCodeName}")
                // The other player can't do better with a connection that's gone.
                val network = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                fail(if (network) "The connection to the server was lost." else "This file couldn't be played: ${e.errorCodeName}", fallback = !network)
            }
            override fun onTracksChanged(tracks: Tracks) { refreshExoTracks(tracks); applyMemoryOnExo(tracks) }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            override fun onCues(cueGroup: CueGroup) {
                cues = cueGroup.cues.mapNotNull { it.text?.toString() }
                cueBitmaps = cueGroup.cues.mapNotNull { it.bitmap }
            }
        })
        if (speed != 1.0) player.setPlaybackSpeed(speed.toFloat())
        player.prepare()
        player.playWhenReady = !paused
    }

    private fun refreshExoTracks(tracks: Tracks) {
        fun options(type: Int) = tracks.groups.withIndex().filter { it.value.type == type }.flatMap { (gi, g) ->
            (0 until g.length).map { ti ->
                val f = g.getTrackFormat(ti)
                val name = listOfNotNull(f.label, languageName(f.language), f.sampleMimeType?.substringAfter('/')?.uppercase())
                    .distinct().joinToString(" · ").ifEmpty { "Track ${ti + 1}" }
                TrackOption("$gi:$ti", name, g.isTrackSelected(ti), f.language)
            }
        }
        audio = serverAudio() ?: options(C.TRACK_TYPE_AUDIO)
        val inside = options(C.TRACK_TYPE_TEXT).map { if (overlayCues != null) it.copy(selected = false) else it }
        subs = inside + subtitles.map { (s, _) ->
            val name = s.title ?: languageName(s.language) ?: "Subtitles"
            TrackOption("f:${s.streamId}", name + (if (s.forced) " (forced)" else "") + " (file)", overlayStreamId == s.streamId, s.language)
        } + serverSubtitles()
    }

    private fun selectExo(type: Int, id: String?) {
        val p = exo ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (id == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            val (gi, ti) = id.split(":").map { it.toIntOrNull() ?: return }
            val group = p.currentTracks.groups.getOrNull(gi) ?: return
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
        }
        p.trackSelectionParameters = b.build()
    }

    // mpv. Every call runs on its own thread: mpv can take a moment to answer (a slow server, a decoder starting), and
    // the main thread must never wait for it.

    private val mpvQueue by lazy { Executors.newSingleThreadExecutor { Thread(it, "siphon-mpv") } }
    /** Touched only on [mpvQueue]. */
    private var mpv: MPVLib? = null
    /** Done once mpv has let go of the surface, after [release]. */
    @Volatile private var detached: Future<*>? = null

    private fun onMpv(work: (MPVLib) -> Unit): Boolean {
        if (engine == "native") return false
        return try { mpvQueue.execute { mpv?.let(work) }; true } catch (e: RejectedExecutionException) { false }
    }

    private data class MpvTrack(val id: Int, val type: String, val lang: String?, val title: String?, val codec: String?, val selected: Boolean,
                                val forced: Boolean, val default: Boolean, val channels: Int?, val file: String?)
    private var mpvTracks: List<MpvTrack> = emptyList()

    @Volatile private var latest = 0.0
    private val reporting = AtomicBoolean(false)

    private val mpvObserver = object : MPVLib.EventObserver {
        override fun eventProperty(property: String, value: Double) {
            if (property == "time-pos") {
                // Once per frame from mpv; the main thread takes only the newest.
                latest = value
                if (reporting.compareAndSet(false, true)) main.post { reporting.set(false); report(latest + timeBase) }
                return
            }
            main.post {
                when (property) {
                    "duration" -> if (value > 0 && !isTranscode && value != duration) { duration = value; remote.changed() }
                    "video-params/aspect" -> if (value > 0) videoAspect = value.toFloat()
                }
            }
        }
        override fun eventProperty(property: String, value: Boolean) {
            main.post {
                if (closed) return@post
                when (property) {
                    "pause" -> if (!ended) markPaused(value)
                    "paused-for-cache" -> buffering = value
                    "eof-reached" -> if (value) reachedEnd()
                }
            }
        }
        override fun eventProperty(property: String, value: Long) { refreshMpvTracks() }
        override fun eventProperty(property: String) {}
        override fun eventProperty(property: String, value: String) {}
        override fun event(eventId: Int) {
            // keep-open means the end of the file pauses there; END_FILE only comes from an error.
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_END_FILE) main.post { if (!ended) fail("This file couldn't be played.") }
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) main.post { if (!closed) loadedInMpv() }
        }
    }

    private fun loadedInMpv() {
        val default = item.source.subtitles.firstOrNull { it.isDefault }?.id
        val adds = subtitles.mapIndexed { i, (s, f) ->
            val select = s.forced || s.streamId == default || (preferSubtitles && i == 0)
            arrayOf("sub-add", f.path, if (select) "select" else "auto", s.title ?: "Subtitles", s.language ?: "")
        }
        val wantsChapters = chapters.isEmpty() && !isTranscode
        onMpv { m ->
            adds.forEach { m.command(it) }
            val tracks = readTracks(m)
            val found = if (wantsChapters) readChapters(m) else emptyList()
            main.post {
                if (closed) return@post
                if (found.size > 1) chapters = found
                show(tracks)
                applyMemoryOnMpv()
            }
        }
    }

    private fun startMpv() {
        val focus = SoundFocus(context, movie = true, pause = { if (!paused) pause() }, resume = { play() })
        sound = focus
        // On a call: ready, but quiet until the person plays it.
        if (!paused && !focus.take()) markPaused(true)
        val app = context
        val streaming = item.url != null
        // No video output until the SurfaceView's surface exists: with "gpu" and no surface, mpv gives up on the
        // picture for the whole file ("Missing surface pointer"). surfaceCreated switches to "gpu".
        val options = mutableListOf("vo" to "null", "gpu-context" to "android", "opengl-es" to "yes", "hwdec" to "mediacodec,mediacodec-copy",
            "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1", "ao" to "audiotrack,opensles", "keep-open" to "yes", "idle" to "yes",
            "config" to "yes", "terminal" to "no", "input-default-bindings" to "no", "load-scripts" to "no",
            "sub-auto" to "no", "subs-fallback" to "yes", "force-window" to "no", "save-position-on-quit" to "no",
            "panscan" to (if (scaling == "fill") "1.0" else "0.0"), "keepaspect" to (if (scaling == "stretch") "no" else "yes"))
        options += if (streaming) listOf("cache" to "yes", "demuxer-max-bytes" to "96MiB", "demuxer-max-back-bytes" to "32MiB", "network-timeout" to "30",
            // Picks the connection up again when it drops.
            "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=8")
        // A file on the device needs no big cache: that only takes memory from everything else.
        else listOf("cache" to "no", "demuxer-max-bytes" to "48MiB", "demuxer-max-back-bytes" to "16MiB")
        options += style.mpvOptions
        options += "sub-font" to when (style.font) { "serif" -> "serif"; "mono" -> "monospace"; else -> "sans-serif" }
        if (first - timeBase > 0) {
            options += "start" to "%.1f".format(Locale.US, first - timeBase)
            // Until it's there, whatever mpv reports isn't where the person was.
            pendingSeek = first
            pendingUntil = SystemClock.elapsedRealtime() + 20_000
        }
        if (speed != 1.0) options += "speed" to speed.toString()
        if (paused) options += "pause" to "yes"
        if (audioDelayMs != 0) options += "audio-delay" to "%.3f".format(Locale.US, audioDelayMs / 1000.0)
        // Subtitle files are timed from the start of the title; a conversion starts at the resume point.
        val subDelay = subtitleDelayMs / 1000.0 - timeBase
        if (subDelay != 0.0) options += "sub-delay" to "%.3f".format(Locale.US, subDelay)
        val log = SiphonApp.instance.prefs.debugLog.value
        mpvQueue.execute {
            val m = runCatching { MPVLib.create(app) }.getOrNull() ?: run { main.post { fail("The player couldn't start.") }; return@execute }
            mpv = m
            // libass needs fonts: a config folder with a fonts.conf over the system fonts, and one font as the fallback.
            m.setOptionString("config-dir", MpvFonts.configDir(app).path)
            for ((k, v) in options) {
                // mpv 0.39 renamed a few subtitle options; an older libmpv refuses the new name, so try the old one.
                if (m.setOptionString(k, v) < 0) SubtitleStyle.legacyNames[k]?.let { m.setOptionString(it, v) }
            }
            m.init()
            m.addObserver(mpvObserver)
            if (log) m.addLogObserver(MpvLog())
            for ((name, format) in listOf("time-pos" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE, "duration" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
                "video-params/aspect" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE, "pause" to MPVLib.MpvFormat.MPV_FORMAT_FLAG,
                "paused-for-cache" to MPVLib.MpvFormat.MPV_FORMAT_FLAG, "eof-reached" to MPVLib.MpvFormat.MPV_FORMAT_FLAG,
                "track-list/count" to MPVLib.MpvFormat.MPV_FORMAT_INT64, "aid" to MPVLib.MpvFormat.MPV_FORMAT_INT64,
                "sid" to MPVLib.MpvFormat.MPV_FORMAT_INT64)) m.observeProperty(name, format)
        }
        // Load once the surface is there (mpv-android does the same), or after a moment regardless, so sound never waits on it.
        pendingLoad = item.url ?: if (files.size == 1) files[0].path else "edl://" + files.joinToString(";") { "%${it.path.toByteArray().size}%${it.path}" }
        if (surfaceReady) loadPending() else main.postDelayed({ loadPending() }, 3000)
    }

    private var pendingLoad: String? = null
    private var surfaceReady = false

    private fun loadPending() {
        val target = pendingLoad ?: return
        pendingLoad = null
        onMpv { it.command(arrayOf("loadfile", target, "replace")) }
    }

    private val refreshing = AtomicBoolean(false)

    /** Reads the tracks on mpv's thread; several changes at once are read together. */
    private fun refreshMpvTracks() {
        if (!refreshing.compareAndSet(false, true)) return
        val asked = onMpv { m ->
            refreshing.set(false)
            val tracks = readTracks(m)
            main.post { if (!closed) show(tracks) }
        }
        if (!asked) refreshing.set(false)
    }

    private fun readTracks(m: MPVLib): List<MpvTrack> = (0 until (m.getPropertyInt("track-list/count") ?: 0)).mapNotNull { i ->
        val at = "track-list/$i"
        MpvTrack(m.getPropertyInt("$at/id") ?: return@mapNotNull null, m.getPropertyString("$at/type") ?: return@mapNotNull null,
            m.getPropertyString("$at/lang"), m.getPropertyString("$at/title"), m.getPropertyString("$at/codec"),
            m.getPropertyBoolean("$at/selected") == true, m.getPropertyBoolean("$at/forced") == true, m.getPropertyBoolean("$at/default") == true,
            m.getPropertyInt("$at/demux-channel-count"), m.getPropertyString("$at/external-filename"))
    }

    /** The chapters inside the file, for a title Plex has none for. */
    private fun readChapters(m: MPVLib): List<Chapter> {
        val n = m.getPropertyInt("chapter-list/count") ?: 0
        val starts = (0 until n).map { ((m.getPropertyDouble("chapter-list/$it/time") ?: 0.0) * 1000).toLong() }
        val end = ((m.getPropertyDouble("duration") ?: 0.0) * 1000).toLong()
        return starts.mapIndexed { i, s -> Chapter(m.getPropertyString("chapter-list/$i/title"), s, starts.getOrNull(i + 1) ?: maxOf(end, s)) }
    }

    private fun show(tracks: List<MpvTrack>) {
        mpvTracks = tracks
        fun options(type: String) = tracks.filter { it.type == type }.map { t ->
            val name = listOfNotNull(t.title, languageName(t.lang), t.codec?.let { Format.codec(PlexCodec.normalize(it)) })
                .distinct().joinToString(" · ").ifEmpty { "Track ${t.id}" }
            TrackOption("${t.id}", name, t.selected, t.lang)
        }
        audio = serverAudio() ?: options("audio")
        subs = options("sub") + serverSubtitles()
    }

    /** SurfaceView plumbing for whichever engine is playing. */
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (closed) return
            surfaceReady = true
            exo?.setVideoSurfaceHolder(holder)
            val surface = holder.surface
            onMpv { it.attachSurface(surface); it.setOptionString("force-window", "yes"); it.setPropertyString("vo", "gpu") }
            loadPending()
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            onMpv { it.setPropertyString("android-surface-size", "${width}x$height") }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
            if (engine == "native") return
            // The surface is gone when this returns, so mpv has to have let go of it by then.
            val gone = detached ?: try {
                mpvQueue.submit { mpv?.let { it.setPropertyString("vo", "null"); it.setOptionString("force-window", "no"); it.detachSurface() } }
            } catch (e: RejectedExecutionException) { return }
            runCatching { gone.get(3, TimeUnit.SECONDS) }.onFailure { AppLog.error("mpv took too long to let go of the screen") }
        }
    }

    fun attach(view: SurfaceView) {
        view.holder.addCallback(surfaceCallback)
        if (view.holder.surface?.isValid == true) surfaceCallback.surfaceCreated(view.holder)
    }

    private companion object { var nextSession = 0 }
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
