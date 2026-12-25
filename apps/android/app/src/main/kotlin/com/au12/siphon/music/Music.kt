package com.au12.siphon.music

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Lyrics
import com.au12.siphon.core.LyricsParser
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.player.MpvFonts
import com.au12.siphon.player.SoundFocus
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/** One track in the music queue: the downloaded file when there is one, otherwise the file on the server. */
data class MusicTrack(
    val serverId: String,
    val ratingKey: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    /** A file path or a URL (the server's file, with the sign-in in it: never logged). */
    val source: String,
    val artwork: String?,
    val lyricsKey: String?,
    val offline: Boolean,
) {
    val id: String get() = "$serverId-$ratingKey"

    companion object {
        /** The downloaded copy when it's ready, otherwise the server's file. */
        fun make(item: PlexMetadata, serverId: String, client: PlexServerClient?): MusicTrack? {
            val downloads = SiphonApp.instance.downloads
            val r = downloads.record(serverId, item.ratingKey)?.takeIf { it.state == com.au12.siphon.core.DownloadState.READY }
            if (r != null) return make(r, item.lyricsKey)
            val key = item.media.firstOrNull()?.parts?.firstOrNull()?.key ?: return null
            client ?: return null
            val art = (item.parentThumb ?: item.thumb)?.let { client.imageUrl(it, 600, 600) + "&X-Plex-Token=" + client.token }
            return MusicTrack(serverId, item.ratingKey, item.title, item.grandparentTitle, item.parentTitle, item.duration ?: 0,
                client.directPlayUrl(key), art, item.lyricsKey, offline = false)
        }

        fun make(r: DownloadRecord, lyricsKey: String? = null): MusicTrack {
            val downloads = SiphonApp.instance.downloads
            return MusicTrack(r.serverId, r.ratingKey, r.title, r.showTitle, r.albumTitle, r.source.durationMs, downloads.file(r, 0).path,
                r.posterFile?.let { Uri.fromFile(File(downloads.dir(r), it)).toString() }, lyricsKey, offline = true)
        }
    }
}

/** Lyrics kept on the device, so downloaded music shows them offline. */
object LyricsCache {
    private fun file(id: String) = File(SiphonApp.instance.filesDir, "lyrics").apply { mkdirs() }.let { File(it, "$id.lrc") }
    fun load(id: String): String? = runCatching { file(id).readText() }.getOrNull()
    fun save(id: String, text: String) { runCatching { file(id).writeText(text) } }
}

/**
 * Music playback: mpv with audio only, so every format plays and tracks follow each other without a gap. It is a
 * Media3 player, so the media session gives lock-screen, notification, headset and Bluetooth controls.
 */
class MpvAudioPlayer(private val context: Context) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val main = Handler(Looper.getMainLooper())
    /** Every mpv call runs here, so the main thread never waits for it. */
    private val mpvQueue = Executors.newSingleThreadExecutor { Thread(it, "siphon-music-mpv") }
    /** Touched only on [mpvQueue]. */
    private var mpv: MPVLib? = null
    private var ready = false
    private val sound = SoundFocus(context, movie = false, pause = { if (!paused.value) pauseNow() }, resume = { resumeNow() })
    private var queue: List<MusicTrack> = emptyList()
    private var index = 0
    private var wantPlay = false
    private var playback = Player.STATE_IDLE
    private var position = 0.0

    val tracks = MutableStateFlow<List<MusicTrack>>(emptyList())
    val current = MutableStateFlow(0)
    val positionSeconds = MutableStateFlow(0.0)
    val durationSeconds = MutableStateFlow(0.0)
    val paused = MutableStateFlow(true)
    val lyrics = MutableStateFlow<Lyrics?>(null)
    val error = MutableStateFlow<String?>(null)

    private val observer = object : MPVLib.EventObserver {
        override fun eventProperty(property: String, value: Double) {
            main.post {
                when (property) {
                    // Often enough for the bar and the lyrics, without redrawing them for every packet of sound.
                    "time-pos" -> { position = value; if (kotlin.math.abs(value - positionSeconds.value) >= 0.2) positionSeconds.value = value }
                    "duration" -> if (value > 0) durationSeconds.value = value
                }
            }
        }
        override fun eventProperty(property: String, value: Long) {
            main.post {
                if (property == "playlist-pos" && value >= 0 && value.toInt() != index) {
                    index = value.toInt()
                    current.value = index
                    position = 0.0
                    positionSeconds.value = 0.0
                    loadLyrics()
                    invalidateState()
                }
            }
        }
        override fun eventProperty(property: String, value: Boolean) {
            main.post {
                when (property) {
                    "pause" -> { paused.value = value; wantPlay = !value; invalidateState() }
                    "idle-active" -> if (value && queue.isNotEmpty() && playback == Player.STATE_READY) { playback = Player.STATE_ENDED; paused.value = true; invalidateState() }
                }
            }
        }
        override fun eventProperty(property: String) {}
        override fun eventProperty(property: String, value: String) {}
        override fun event(eventId: Int) {
            if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) main.post { if (queue.isNotEmpty()) { playback = Player.STATE_READY; error.value = null; invalidateState() } }
        }
    }

    private fun onMpv(work: (MPVLib) -> Unit) { mpvQueue.execute { mpv?.let(work) } }

    private fun ensureMpv() {
        if (ready) return
        ready = true
        mpvQueue.execute {
            val m = runCatching { MPVLib.create(context) }.getOrNull() ?: run {
                main.post { ready = false; error.value = "The music player couldn't start." }
                return@execute
            }
            for ((k, v) in listOf("vo" to "null", "vid" to "no", "ao" to "audiotrack,opensles", "gapless-audio" to "yes", "prefetch-playlist" to "yes",
                "replaygain" to "album", "idle" to "yes", "keep-open" to "no", "config" to "yes", "config-dir" to MpvFonts.configDir(context).path,
                "terminal" to "no", "load-scripts" to "no", "audio-display" to "no", "cache" to "yes", "demuxer-max-bytes" to "32MiB", "network-timeout" to "20")) {
                m.setOptionString(k, v)
            }
            m.init()
            m.addObserver(observer)
            for ((name, format) in listOf("time-pos" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE, "duration" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
                "pause" to MPVLib.MpvFormat.MPV_FORMAT_FLAG, "idle-active" to MPVLib.MpvFormat.MPV_FORMAT_FLAG, "playlist-pos" to MPVLib.MpvFormat.MPV_FORMAT_INT64)) {
                m.observeProperty(name, format)
            }
            mpv = m
        }
    }

    /** Plays [list] from [start]. Replaces whatever was playing. */
    fun play(list: List<MusicTrack>, start: Int = 0, shuffle: Boolean = false) {
        if (list.isEmpty()) return
        ensureMpv()
        // A call is on: it's queued and waits for Play.
        val may = sound.take()
        val order = if (shuffle) list.shuffled() else list
        queue = order
        index = if (shuffle) 0 else start.coerceIn(0, order.lastIndex)
        tracks.value = order
        current.value = index
        playback = Player.STATE_BUFFERING
        wantPlay = may
        val first = index
        onMpv { m ->
            m.command(arrayOf("playlist-clear"))
            order.forEachIndexed { i, t -> m.command(arrayOf("loadfile", t.source, if (i == 0) "replace" else "append")) }
            m.setPropertyString("playlist-pos", "$first")
            m.setPropertyBoolean("pause", !may)
        }
        AppLog.info("Music: playing ${order.size} track(s)")
        loadLyrics()
        invalidateState()
        MusicService.start(context)
    }

    fun togglePause() { if (paused.value) resumeNow() else { sound.forgetInterruption(); pauseNow() } }

    private fun resumeNow() {
        // The queue has played to its end: from the top again.
        if (playback == Player.STATE_ENDED && queue.isNotEmpty()) { play(queue, 0); return }
        if (queue.isEmpty() || !sound.take()) return
        wantPlay = true
        onMpv { it.setPropertyBoolean("pause", false) }
    }

    private fun pauseNow() {
        wantPlay = false
        onMpv { it.setPropertyBoolean("pause", true) }
    }

    fun next() { if (index + 1 < queue.size) onMpv { it.command(arrayOf("playlist-next")) } }
    fun previous() { if (position > 3 || index == 0) seekTo(0.0) else onMpv { it.command(arrayOf("playlist-prev")) } }
    fun jump(i: Int) { if (i in queue.indices) onMpv { it.setPropertyString("playlist-pos", "$i") } }

    /** Reorders Up next (a drag): the list here and mpv's playlist move together, and what's playing keeps playing. */
    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        // mpv puts the entry where `to` was, counting before the move: one further along when moving down.
        onMpv { it.command(arrayOf("playlist-move", "$from", "${if (to > from) to + 1 else to}")) }
        val list = queue.toMutableList()
        list.add(to, list.removeAt(from))
        val playing = queue[index]
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        queue = list
        tracks.value = list
        current.value = index
        invalidateState()
        if (queue[index] !== playing) AppLog.error("Music: lost track of what's playing after a move")
    }
    fun seekTo(seconds: Double) {
        positionSeconds.value = seconds
        onMpv { it.command(arrayOf("seek", "%.2f".format(java.util.Locale.US, seconds), "absolute")) }
    }

    private fun loadLyrics() {
        val t = queue.getOrNull(index) ?: return
        lyrics.value = null
        LyricsCache.load(t.id)?.let { lyrics.value = LyricsParser.parse(it); return }
        val key = t.lyricsKey ?: return
        SiphonApp.instance.scope.launch {
            val client = SiphonApp.instance.session.client(t.serverId) ?: return@launch
            val text = runCatching { client.lyrics(key) }.getOrNull() ?: return@launch
            LyricsCache.save(t.id, text)
            if (queue.getOrNull(index)?.id == t.id) lyrics.value = LyricsParser.parse(text)
        }
    }

    // Media3

    override fun getState(): State {
        val commands = Player.Commands.Builder().addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_RELEASE).build()
        val b = State.Builder().setAvailableCommands(commands).setPlayWhenReady(wantPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        if (queue.isEmpty()) return b.setPlaybackState(Player.STATE_IDLE).build()
        val items = queue.map { t ->
            val meta = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
                .setArtworkUri(t.artwork?.let(Uri::parse)).build()
            MediaItemData.Builder(t.id).setMediaItem(MediaItem.Builder().setMediaId(t.id).setMediaMetadata(meta).build())
                .setDurationUs(if (t.durationMs > 0) t.durationMs * 1000 else C.TIME_UNSET).build()
        }
        return b.setPlaybackState(playback).setPlaylist(items).setCurrentMediaItemIndex(index.coerceIn(0, items.lastIndex))
            .setContentPositionMs { (position * 1000).toLong() }.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) resumeNow() else { sound.forgetInterruption(); pauseNow() }
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (mediaItemIndex != index && mediaItemIndex in queue.indices) jump(mediaItemIndex)
        else if (positionMs != C.TIME_UNSET) seekTo(positionMs / 1000.0)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        onMpv { it.command(arrayOf("stop")) }
        sound.release()
        queue = emptyList()
        tracks.value = emptyList()
        paused.value = true
        wantPlay = false
        playback = Player.STATE_IDLE
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        sound.release()
        mpvQueue.execute {
            mpv?.let { m -> runCatching { m.removeObserver(observer) }; runCatching { m.destroy() } }
            mpv = null
        }
        mpvQueue.shutdown()
        return Futures.immediateVoidFuture()
    }
}

/** The app's one music player, shared by the screens and the media session. */
object Music {
    private var instance: MpvAudioPlayer? = null
    val player: MpvAudioPlayer
        get() = instance ?: MpvAudioPlayer(SiphonApp.instance).also { instance = it }
    val active = MutableStateFlow(false)

    fun play(list: List<MusicTrack>, start: Int = 0, shuffle: Boolean = false) {
        player.play(list, start, shuffle)
        active.value = list.isNotEmpty()
    }

    fun stop() {
        instance?.stop()
        active.value = false
    }
}

/** Keeps music playing with the screen off and puts its controls on the lock screen and in the notification. */
class MusicService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, Music.player).setId("siphon-music").build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Music.player.playWhenReady) { Music.stop(); stopSelf() }
    }

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            runCatching { context.startService(Intent(context, MusicService::class.java)) }
                .onFailure { AppLog.info("Music: couldn't start the media service: ${it.message}") }
        }
    }
}

/** Downloads music as it is on the server (every format plays in mpv) and keeps the lyrics for offline. */
object MusicDownloads {
    suspend fun add(tracks: List<PlexMetadata>): Int {
        val app = SiphonApp.instance
        val state = app.session.state.value
        val server = state.server ?: return 0
        val client = state.client ?: return 0
        val todo = tracks.filter { it.isTrack && app.downloads.record(server.id, it.ratingKey) == null }
        if (todo.isEmpty()) return 0
        // The full metadata has the streams (codecs, lyrics) that lists leave out; asked for 50 at a time.
        val full = todo.chunked(50).flatMap { chunk ->
            val got = runCatching { client.metadata(chunk.map { it.ratingKey }) }.getOrDefault(emptyList())
            chunk.map { t -> got.firstOrNull { it.ratingKey == t.ratingKey } ?: t }
        }
        val caps = com.au12.siphon.DeviceInfo.profile(app)
        var added = 0
        for (t in full) {
            val source = t.sourceMedia(0) ?: continue
            val plan = com.au12.siphon.core.Planner.plan(source, "original", caps, state.serverCaps, app.prefs.policy) ?: continue
            if (app.downloads.add(t, "original", plan, source, 0, server) != null) added++
            t.lyricsKey?.let { key -> runCatching { client.lyrics(key) }.getOrNull()?.let { LyricsCache.save("${server.id}-${t.ratingKey}", it) } }
        }
        AppLog.info("Music: $added of ${tracks.size} tracks added to downloads")
        return added
    }
}
