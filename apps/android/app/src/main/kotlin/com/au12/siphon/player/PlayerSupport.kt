package com.au12.siphon.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.au12.siphon.AppLog
import com.au12.siphon.core.Bif
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.TrackMemory
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * What goes from one player to the next when a stream restarts (a seek in a conversion, another quality, another audio
 * track) or the other player takes over, so nothing the person chose is lost.
 */
data class PlayerCarry(
    val speed: Double = 1.0,
    val subtitleDelayMs: Int = 0,
    val audioDelayMs: Int = 0,
    val paused: Boolean = false,
    /** The languages in use, picked again with the same rules as a remembered choice. */
    val tracks: TrackMemory? = null,
    /** The subtitle file that was showing. */
    val subtitleFile: Int? = null,
)

/** Tracks picked on the server for a conversion, which carries one audio track and no subtitles of its own. */
data class ServerTracks(
    val audio: Int? = null,
    /** A subtitle track inside the file, drawn into the picture by the server. */
    val burn: Int? = null,
)

/**
 * The phone's sound, shared with calls and other apps, and headphones pulled out. ExoPlayer handles these for itself;
 * mpv knows nothing about them.
 */
class SoundFocus(private val context: Context, movie: Boolean, private val pause: () -> Unit, private val resume: () -> Unit) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var held = false
    /** Paused for something short (a call), so playing goes on when it's over. */
    private var interrupted = false
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(if (movie) AudioAttributes.CONTENT_TYPE_MOVIE else AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> { release(); pause() }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { pause(); interrupted = true }
                AudioManager.AUDIOFOCUS_GAIN -> if (interrupted) { interrupted = false; resume() }
            }
        }, main)
        .build()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause() }
    }

    /** Before playing. False when the system says no (a call is on). */
    fun take(): Boolean {
        interrupted = false
        if (held) return true
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        held = true
        ContextCompat.registerReceiver(context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        return true
    }

    /** The person paused: nothing brings it back but them. */
    fun forgetInterruption() { interrupted = false }

    fun release() {
        interrupted = false
        if (!held) return
        held = false
        manager.abandonAudioFocusRequest(request)
        runCatching { context.unregisterReceiver(unplugged) }
    }
}

/**
 * Stops playing after a while, or when this title ends. It carries on across episodes and quality changes, so it belongs
 * to the app rather than to one player.
 */
object SleepTimer {
    sealed class Mode { data object Off : Mode(); data class Minutes(val n: Int) : Mode(); data object EndOfTitle : Mode() }
    val choices = listOf(15, 30, 45, 60, 90)

    var mode by mutableStateOf<Mode>(Mode.Off); private set
    /** The time it stops, for showing. */
    var endsAt by mutableStateOf<Long?>(null); private set
    /** Pauses what's playing (set by the player on screen). */
    var pause: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private val check = object : Runnable {
        override fun run() {
            // Checked against a clock that also runs while the device sleeps, which posted delays don't.
            val left = deadline - SystemClock.elapsedRealtime()
            if (left > 0) { main.postDelayed(this, minOf(left, 15_000)); return }
            AppLog.info("Sleep timer: time's up")
            set(Mode.Off)
            pause?.invoke()
        }
    }

    fun set(m: Mode) {
        main.removeCallbacks(check)
        mode = m
        endsAt = null
        if (m !is Mode.Minutes) return
        deadline = SystemClock.elapsedRealtime() + m.n * 60_000L
        endsAt = System.currentTimeMillis() + m.n * 60_000L
        main.postDelayed(check, 1000)
    }

    /** At the end of a title: true when the timer was waiting for it, so nothing plays after it. */
    fun titleEnded(): Boolean {
        if (mode != Mode.EndOfTitle) return false
        set(Mode.Off)
        return true
    }
}

/** The small picture shown while dragging the timeline: from the file saved with a download, or from the server. */
class PreviewPictures(private val file: File?, private val client: PlexServerClient?, private val partId: Int?) {
    private var bif: Bif? = null
    private var opened = false
    private val cache = LruCache<Long, Bitmap>(60)

    private fun open(): Bif? {
        // The file may still arrive while the title plays.
        if (!opened && file?.exists() == true) {
            opened = true
            bif = runCatching {
                RandomAccessFile(file, "r").use { f -> Bif.open(f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())) }
            }.getOrNull()
        }
        return bif
    }

    /** The picture at [ms], or null when there's none. */
    suspend fun picture(ms: Long): Bitmap? {
        // Plex makes one picture every couple of seconds.
        val slot = ms / 2000
        cache.get(slot)?.let { return it }
        val image = withContext(Dispatchers.IO) {
            val data = open()?.picture(ms) ?: if (client != null && partId != null) {
                // A fast drag passes over most places without asking for them.
                delay(60)
                runCatching { client.http.send("GET", client.previewUrl(partId, slot * 2000), client.token, timeoutSeconds = 8).first }.getOrNull()
            } else null
            data?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        } ?: return null
        cache.put(slot, image)
        return image
    }
}

/** The video for a media session: headset, Bluetooth and watch buttons, and other apps that show what's playing. */
class VideoRemote(private val model: PlayerModel) : SimpleBasePlayer(Looper.getMainLooper()) {
    /** The next title, when there is one. */
    var onNext: (() -> Unit)? = null
        set(value) { val changed = (field == null) != (value == null); field = value; if (changed) invalidateState() }

    /** The model plays, pauses, seeks or ends. */
    fun changed() = invalidateState()

    override fun getState(): State {
        val commands = Player.Commands.Builder().addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_RELEASE)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, onNext != null)
            .build()
        val item = model.item
        val meta = MediaMetadata.Builder().setTitle(if (item.isEpisode) listOfNotNull(item.episodeLabel, item.title).joinToString(" · ") else item.title)
            .setArtist(item.showTitle).setArtworkUri(item.artwork?.let(Uri::fromFile)).build()
        val data = MediaItemData.Builder(item.key).setMediaItem(MediaItem.Builder().setMediaId(item.key).setMediaMetadata(meta).build())
            .setIsSeekable(true).setDurationUs(if (model.duration > 0) (model.duration * 1_000_000).toLong() else C.TIME_UNSET).build()
        return State.Builder().setAvailableCommands(commands)
            .setPlayWhenReady(!model.paused, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (model.ended) Player.STATE_ENDED else Player.STATE_READY)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setPlaylist(listOf(data)).setCurrentMediaItemIndex(0)
            .setContentPositionMs { (model.now * 1000).toLong() }.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) model.play() else model.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT -> onNext?.invoke()
            Player.COMMAND_SEEK_BACK -> model.skip(-10.0)
            Player.COMMAND_SEEK_FORWARD -> model.skip(10.0)
            else -> model.seek(if (positionMs == C.TIME_UNSET) 0.0 else positionMs / 1000.0)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
