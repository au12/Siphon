package com.au12.siphon.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.ui.PlayerScreen
import com.au12.siphon.ui.SiphonTheme
import com.au12.siphon.ui.StreamControls
import com.au12.siphon.ui.StreamLoading
import com.au12.siphon.ui.UpNext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** The full-screen player: opens downloads and streams, goes on to the next title, and shrinks to picture in picture. */
class PlayerActivity : ComponentActivity() {
    companion object {
        private const val PIP_BUTTON = "com.au12.siphon.PIP_BUTTON"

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
    private var streamNext by mutableStateOf<UpNext?>(null)
    private var streamNextKey: String? = null
    private var request: StreamRequest? = null
    private var preparing: kotlinx.coroutines.Job? = null
    private val scope = kotlinx.coroutines.MainScope()
    private var showing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The volume keys are for the video even before it plays.
        volumeControlStream = AudioManager.STREAM_MUSIC
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ContextCompat.registerReceiver(this, pipButtons, IntentFilter(PIP_BUTTON), ContextCompat.RECEIVER_NOT_EXPORTED)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val serverId = intent.getStringExtra("serverId")
        val ratingKey = intent.getStringExtra("ratingKey")
        if (serverId != null && ratingKey != null) {
            request = StreamRequest(serverId, ratingKey, intent.getStringArrayExtra("queue")?.toList() ?: emptyList())
            startStream(intent.getStringExtra("quality"), null)
        } else if (!openDownload(intent.getStringExtra("id"))) { finish(); return }
        if (com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.together) {
            com.au12.siphon.Demo.together = false
            scope.launch { demoTogether() }
        }
        if (com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.next) {
            Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) { AppLog.info("Demo: going on to the next episode"); playNext() } }, 6000)
        }
        setContent {
            SiphonTheme {
                val m = model
                KeepScreenOn(if (m == null) failure == null else !m.paused && m.error == null)
                LaunchedEffect(m, m?.paused, m?.videoAspect) { updatePip() }
                // Keyed by the model: the next episode gets a fresh surface and controls (the old ones belonged to the
                // released player, so the picture stayed black and taps went nowhere).
                if (m != null) {
                    key(m) {
                        val stream = m.item.stream
                        val queued by PlayQueue.items.collectAsState()
                        val fromQueue = queued.firstOrNull(PlayQueue::canPlay)?.takeIf { m.record != null || request?.queue.isNullOrEmpty() }
                        PlayerScreen(m,
                            next = fromQueue?.let { UpNext(if (it.type == "episode") it.showTitle ?: it.title else it.title, it.episodeLabel) }
                                ?: m.record?.let { r -> SiphonApp.instance.downloads.nextEpisode(r)?.let { UpNext.of(it) } } ?: streamNext,
                            stream = stream?.let { s -> StreamControls(s.quality, if (s.isTranscode) "Converting on the server" else "Playing the original from the server") { q -> restartStream(quality = q) } },
                            onClose = { finish() }, onNext = { playNext() }, onPip = { enterPip() }, onReopen = ::reopen)
                    }
                } else {
                    StreamLoading(stage, failure, onClose = { finish() }, onRetry = { lastStart?.invoke() })
                }
            }
        }
    }

    /**
     * The screen stays on while a video plays or gets ready. It may sleep again a few seconds after a pause; the wait
     * covers the gap between two episodes.
     */
    @Composable
    private fun KeepScreenOn(on: Boolean) {
        LaunchedEffect(on) {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else { delay(10_000); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
    }

    /** False until the first title has been opened, which happens before the activity shows. */
    private val created: Boolean get() = lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)

    /** The player is single-task: a new title while it's open (the queue, a Watch Together guest) replaces this one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // It's on its way to the screen, whichever comes first.
        showing = true
        val serverId = intent.getStringExtra("serverId")
        val ratingKey = intent.getStringExtra("ratingKey")
        if (serverId != null && ratingKey != null) {
            preparing?.cancel()
            model?.release(); model = null
            streamNext = null; streamNextKey = null
            request = StreamRequest(serverId, ratingKey, intent.getStringArrayExtra("queue")?.toList() ?: emptyList())
            startStream(intent.getStringExtra("quality"), null)
        } else {
            intent.getStringExtra("id")?.let { preparing?.cancel(); openDownload(it) }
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

    /** Plays a download: from its resume point, or from [startAt] when the other player takes over. */
    private fun openDownload(id: String?, engine: String? = null, startAt: Double? = null, carry: PlayerCarry? = null): Boolean {
        val downloads = SiphonApp.instance.downloads
        // Closing the player before saves its position, so the record is read after that.
        if (id == null || downloads.record(id) == null) return false
        model?.release()
        val r = downloads.record(id) ?: return false
        val prefs = SiphonApp.instance.prefs
        val choice = engine ?: if (prefs.engine.value == "auto") r.engine else if (r.parts.size > 1) "mpv" else prefs.engine.value
        val files = r.parts.indices.map { downloads.file(r, it) }
        val subs = r.subtitles.map { it to File(downloads.dir(r), it.fileName) }
        val m = PlayerModel(this, PlaybackItem.of(r, files, subs, downloads.dir(r)), choice, prefs.subtitleStyle.value,
            preferSubtitles = com.au12.siphon.Demo.server != null && com.au12.siphon.Demo.subs, startAt = startAt, carried = settled(carry))
        m.onFallback = {
            AppLog.info("The built-in player gave up, so mpv takes over")
            openDownload(id, "mpv", m.now, m.carry())
        }
        request = null
        stage = null
        failure = null
        SiphonApp.instance.rules.playingId = r.id
        model = m
        m.start()
        AppLog.info("Playing ${r.displayTitle} in $choice")
        scope.launch { downloads.savePreviews(r) }
        return true
    }

    /** A player that gets ready while nobody can see it waits, instead of playing behind another app or a dark screen. */
    private fun settled(carry: PlayerCarry?): PlayerCarry? =
        if (showing || isInPictureInPictureMode || !created) carry else (carry ?: PlayerCarry()).copy(paused = true)

    /** The same title again in either player, from where it is: a second try, or a change of player. */
    private fun reopen(engine: String) {
        val m = model ?: return
        val r = m.record
        if (r != null) openDownload(r.id, engine, m.now, m.carry()) else restartStream(engine = engine)
    }

    private fun playNext() {
        val current = model ?: return
        val r = current.record
        // The playback queue comes first, unless a stream is playing its own list (a playlist or collection).
        if (r != null || request?.queue.isNullOrEmpty()) {
            val q = PlayQueue.take()
            if (q != null) {
                val d = PlayQueue.download(q)
                if (d != null) { openDownload(d.id); return }
                request = StreamRequest(q.serverId, q.ratingKey)
                model?.release(); model = null
                streamNext = null; streamNextKey = null
                startStream(null, 0)
                return
            }
        }
        if (r != null) {
            val next = SiphonApp.instance.downloads.nextEpisode(r) ?: return
            openDownload(next.id)
            return
        }
        val key = streamNextKey ?: return
        val req = request ?: return
        request = req.copy(ratingKey = key, queue = req.queue.dropWhile { it != key }.drop(1))
        val quality = current.item.stream?.quality.takeIf { it != null && request?.queue?.isNotEmpty() == true }
        current.release()
        model = null
        streamNext = null; streamNextKey = null
        startStream(quality, 0)
    }

    /** Runs the last start again, for Try again. */
    private var lastStart: (() -> Unit)? = null

    /** The same title from where the person was: another quality, player or audio track, or a seek in a conversion. */
    private fun restartStream(quality: String? = null, at: Double? = null, engine: String? = null, tracks: ServerTracks? = null, carry: PlayerCarry? = null) {
        val m = model ?: return
        val s = m.item.stream ?: return
        val keep = carry ?: m.carry()
        val ms = ((at ?: m.now) * 1000).toLong()
        m.release()
        model = null
        startStream(quality ?: s.quality, ms, engine ?: if (quality == null) m.engine else null, tracks ?: if (s.isTranscode) s.tracks else null, keep)
    }

    /** Prepares a stream (the original, or a conversion by the server) and plays it. */
    private fun startStream(quality: String?, offsetMs: Long?, engine: String? = null, tracks: ServerTracks? = null, carry: PlayerCarry? = null) {
        val req = request ?: return
        preparing?.cancel()
        failure = null
        stage = "Starting…"
        lastStart = { startStream(quality, offsetMs, engine, tracks, carry) }
        preparing = scope.launch {
            try {
                val p = StreamPreparer.prepare(req, quality, offsetMs, tracks) { stage = it }
                val context = p.item.stream
                if (!isActive) {
                    // Closed while the server was getting ready: it mustn't go on converting for nobody.
                    context?.let { StreamReporter(it).stop(offsetMs ?: 0, p.item.source.durationMs) }
                    return@launch
                }
                model?.release()
                val m = PlayerModel(this@PlayerActivity, p.item, engine ?: p.engine, SiphonApp.instance.prefs.subtitleStyle.value, carried = settled(carry))
                m.onTranscodeSeek = { t -> restartStream(at = t) }
                m.onServerTracks = { t, c -> restartStream(tracks = t, carry = c) }
                m.onFallback = {
                    AppLog.info("The built-in player gave up on the stream, so mpv takes over")
                    restartStream(engine = "mpv")
                }
                SiphonApp.instance.rules.playingId = null
                model = m
                m.start()
                stage = null
                if (streamNextKey == null) findNext(req, p)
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
        streamNext = UpNext(meta.title, meta.episodeLabel)
    }

    // Picture in picture

    private val pipButtons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val m = model ?: return
            when (intent.getIntExtra("what", 0)) { 1 -> m.skip(-10.0); 2 -> m.togglePause(); 3 -> m.skip(10.0) }
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val m = model
        // Android allows shapes from 1:2.39 to 2.39:1.
        val shape = (m?.videoAspect ?: (16f / 9f)).coerceIn(1 / 2.38f, 2.38f)
        fun button(what: Int, icon: Int, title: String) = RemoteAction(Icon.createWithResource(this, icon), title, title,
            PendingIntent.getBroadcast(this, what, Intent(PIP_BUTTON).setPackage(packageName).putExtra("what", what), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        val playing = m != null && !m.paused
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational((shape * 1000).toInt(), 1000))
            .setActions(listOf(button(1, android.R.drawable.ic_media_rew, "Back 10 seconds"),
                if (playing) button(2, android.R.drawable.ic_media_pause, "Pause") else button(2, android.R.drawable.ic_media_play, "Play"),
                button(3, android.R.drawable.ic_media_ff, "Forward 10 seconds")))
        // Going home shrinks a playing video by itself; a paused one just stays behind.
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true)
        return b.build()
    }

    private fun updatePip() { runCatching { setPictureInPictureParams(pipParams()) } }

    private fun enterPip() { runCatching { enterPictureInPictureMode(pipParams()) } }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && model?.paused == false) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        model?.inPip = isInPictureInPictureMode
        // Leaving it without coming back to the screen means the person closed the little window.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finish()
    }

    /** Keyboards and remotes. Media buttons arrive through the player's media session. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val m = model ?: return super.onKeyDown(keyCode, event)
        val far = event.isShiftPressed
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K -> if (event.repeatCount == 0) m.togglePause()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_J -> m.skip(if (far) -60.0 else -10.0)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_L -> m.skip(if (far) 60.0 else 10.0)
            KeyEvent.KEYCODE_C -> m.cycleSubtitles()
            KeyEvent.KEYCODE_LEFT_BRACKET -> m.previousChapter()
            KeyEvent.KEYCODE_RIGHT_BRACKET -> m.nextChapter()
            KeyEvent.KEYCODE_N -> if (event.repeatCount == 0) playNext()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> m.seek(m.duration * (keyCode - KeyEvent.KEYCODE_0) / 10)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onStart() {
        super.onStart()
        showing = true
    }

    override fun onPause() {
        super.onPause()
        model?.saveProgress(force = true)
    }

    override fun onStop() {
        super.onStop()
        showing = false
        if (!isInPictureInPictureMode) model?.pause()
    }

    override fun onDestroy() {
        // Leaving the player leaves Watch Together, unless a guest is only switching to the host's next title.
        if (isFinishing) WatchTogether.get(this).stop()
        preparing?.cancel()
        scope.cancel()
        unregisterReceiver(pipButtons)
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
