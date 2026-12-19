package com.au12.siphon.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.IBinder
import android.view.Surface
import androidx.core.app.NotificationCompat
import com.au12.siphon.AppLog
import com.au12.siphon.R
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.ContainerSignature
import com.au12.siphon.core.DownloadPlan
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.VerifyResult
import com.au12.siphon.ui.MainActivity
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Decides whether a finished download really plays. Nothing is marked Ready any other way. */
object Verifier {
    suspend fun verify(context: Context, r: DownloadRecord, files: List<File>): VerifyResult = withContext(Dispatchers.IO) {
        val container = if (r.plan.kind == DownloadPlan.Kind.ORIGINAL) r.source.container else r.plan.container ?: r.source.container
        for ((part, f) in r.parts.zip(files)) {
            if (!f.exists()) return@withContext VerifyResult(false, r.engine, "The file is missing.")
            if (part.total != null && f.length() != part.total) {
                return@withContext VerifyResult(false, r.engine, "The file is ${Format.bytes(f.length())} but should be ${Format.bytes(part.total!!)}.")
            }
            val head = f.inputStream().use { s -> ByteArray(512).let { b -> val n = s.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) } }
            if (!ContainerSignature.matches(head, container)) {
                return@withContext VerifyResult(false, r.engine, "The file isn't a valid ${container.uppercase()} file (the server may have sent an error page).")
            }
        }
        val expectVideo = r.source.video != null
        val expectAudio = r.source.audio.isNotEmpty()
        if (r.engine == "native" && files.size == 1) native(r, files[0], expectVideo, expectAudio) else mpv(context, r, files, expectVideo, expectAudio)
    }

    private fun truncated(r: DownloadRecord, seconds: Double): String? {
        val expected = r.source.durationMs / 1000.0
        if (expected <= 60 || seconds >= expected * 0.97) return null
        return "The file is ${Format.duration((seconds * 1000).toLong())} long but should be ${Format.duration(r.source.durationMs)}."
    }

    /** MediaExtractor + MediaCodec: decode a frame near 2 %, 50 % and 95 % with the decoder ExoPlayer will use. */
    private fun native(r: DownloadRecord, f: File, expectVideo: Boolean, expectAudio: Boolean): VerifyResult {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            ex.setDataSource(f.path)
            var video = -1
            var audio = -1
            var durationUs = 0L
            for (i in 0 until ex.trackCount) {
                val fmt = ex.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                if (mime.startsWith("video/") && video < 0) video = i
                if (mime.startsWith("audio/") && audio < 0) audio = i
            }
            if (expectVideo && video < 0) return VerifyResult(false, "native", "No video track.")
            if (expectAudio && audio < 0) return VerifyResult(false, "native", "No audio track.")
            if (durationUs <= 0) return VerifyResult(false, "native", "The file reports no length.")
            truncated(r, durationUs / 1_000_000.0)?.let { return VerifyResult(false, "native", it) }
            if (video >= 0) {
                val fmt = ex.getTrackFormat(video)
                codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
                codec.configure(fmt, surface, null, 0)
                codec.start()
                ex.selectTrack(video)
                for (fraction in listOf(0.02, 0.5, 0.95)) {
                    ex.seekTo((durationUs * fraction).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    codec.flush()
                    if (!decodeOne(ex, codec)) return VerifyResult(false, "native", "No picture decoded at ${(fraction * 100).toInt()} %.")
                }
            }
            return VerifyResult(true, "native", "Decoded at 2 %, 50 % and 95 % with the device's decoder")
        } catch (e: Exception) {
            return VerifyResult(false, "native", "The built-in player couldn't decode it: ${e.message}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { ex.release() }
            surface.release()
            texture.release()
        }
    }

    private fun decodeOne(ex: MediaExtractor, codec: MediaCodec): Boolean {
        val info = MediaCodec.BufferInfo()
        val deadline = System.currentTimeMillis() + 6000
        var fed = 0
        var inputDone = false
        while (System.currentTimeMillis() < deadline) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val buf = codec.getInputBuffer(inIndex)!!
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0 || fed > 240) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, ex.sampleTime, 0)
                        ex.advance()
                        fed++
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 10_000)
            if (outIndex >= 0) {
                codec.releaseOutputBuffer(outIndex, false)
                if (info.size > 0 || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) return true
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return false
            }
        }
        return false
    }

    /** A headless mpv opens the file and plays a moment at 2 %, 50 % and 95 %. */
    private suspend fun mpv(context: Context, r: DownloadRecord, files: List<File>, expectVideo: Boolean, expectAudio: Boolean): VerifyResult {
        val events = Channel<Int>(Channel.UNLIMITED)
        var loaded = false
        var endError: Int? = null
        val mpv = runCatching { MPVLib.create(context) }.getOrNull() ?: return VerifyResult(false, "mpv", "mpv couldn't start")
        try {
            for ((k, v) in listOf("vo" to "null", "ao" to "null", "hwdec" to "no", "config" to "no", "terminal" to "no",
                "load-scripts" to "no", "sub-auto" to "no", "keep-open" to "yes", "pause" to "yes", "idle" to "yes", "cache" to "no")) {
                mpv.setOptionString(k, v)
            }
            mpv.init()
            mpv.addObserver(object : MPVLib.EventObserver {
                override fun event(eventId: Int) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) loaded = true
                    // With keep-open, the file only ends early on an error.
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_END_FILE) endError = -1
                    events.trySend(eventId)
                }
                override fun eventProperty(property: String) {}
                override fun eventProperty(property: String, value: Long) {}
                override fun eventProperty(property: String, value: Double) {}
                override fun eventProperty(property: String, value: Boolean) {}
                override fun eventProperty(property: String, value: String) {}
            })
            val target = if (files.size == 1) files[0].path else "edl://" + files.joinToString(";") { "%${it.path.toByteArray().size}%${it.path}" }
            mpv.command(arrayOf("loadfile", target, "replace"))
            suspend fun waitFor(wanted: Int, ms: Long): Boolean = withTimeoutOrNull(ms) {
                while (true) {
                    val e = events.receive()
                    if (e == wanted) return@withTimeoutOrNull true
                    if (e == MPVLib.MpvEvent.MPV_EVENT_END_FILE && endError != null) return@withTimeoutOrNull false
                    if (e == MPVLib.MpvEvent.MPV_EVENT_SHUTDOWN) return@withTimeoutOrNull false
                }
                @Suppress("UNREACHABLE_CODE") false
            } ?: false
            if (!waitFor(MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED, 20_000)) return VerifyResult(false, "mpv", "mpv couldn't open the file.")
            val duration = mpv.getPropertyDouble("duration") ?: 0.0
            val count = mpv.getPropertyInt("track-list/count") ?: 0
            val types = (0 until count).mapNotNull { mpv.getPropertyString("track-list/$it/type") }
            if (expectVideo && "video" !in types) return VerifyResult(false, "mpv", "No video track.")
            if (expectAudio && "audio" !in types) return VerifyResult(false, "mpv", "No audio track.")
            if (duration <= 0) return VerifyResult(false, "mpv", "The file reports no length.")
            truncated(r, duration)?.let { return VerifyResult(false, "mpv", it) }
            for (fraction in listOf(0.02, 0.5, 0.95)) {
                mpv.command(arrayOf("seek", "%.2f".format(java.util.Locale.US, fraction * 100), "absolute-percent"))
                if (!waitFor(MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART, 15_000)) return VerifyResult(false, "mpv", "Seeking to ${(fraction * 100).toInt()} % failed.")
                val start = mpv.getPropertyDouble("time-pos") ?: 0.0
                mpv.setPropertyBoolean("pause", false)
                var advanced = false
                val deadline = System.currentTimeMillis() + 8000
                while (System.currentTimeMillis() < deadline) {
                    delay(100)
                    if ((mpv.getPropertyDouble("time-pos") ?: 0.0) > start + 0.25 || mpv.getPropertyBoolean("eof-reached") == true) { advanced = true; break }
                }
                mpv.setPropertyBoolean("pause", true)
                if (!advanced) return VerifyResult(false, "mpv", "Playback stalled at ${(fraction * 100).toInt()} %.")
                if (expectVideo && (mpv.getPropertyInt("video-params/w") ?: 0) <= 0) return VerifyResult(false, "mpv", "No picture decoded at ${(fraction * 100).toInt()} %.")
            }
            return VerifyResult(true, "mpv", "Decoded at 2 %, 50 % and 95 % in mpv")
        } catch (e: Exception) {
            return VerifyResult(false, "mpv", "mpv couldn't play it: ${e.message}")
        } finally {
            runCatching { mpv.destroy() }
        }
    }
}

/** Keeps the app alive while downloads run, with a notification that shows how they're going. */
class DownloadService : Service() {
    companion object {
        @Volatile var running = false
        private const val CHANNEL = "downloads"
        private const val ID = 7
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of downloads and conversions"
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification("Preparing downloads", null)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        if (job == null) {
            job = scope.launch {
                val engine = SiphonApp.instance.downloads
                var idleSince = 0L
                while (isActive) {
                    val active = engine.records.value.filter { it.state.isActive }
                    if (active.isEmpty()) {
                        if (idleSince == 0L) idleSince = System.currentTimeMillis()
                        if (System.currentTimeMillis() - idleSince > 5000) break
                    } else {
                        idleSince = 0L
                        getSystemService(NotificationManager::class.java).notify(ID, summary(active))
                    }
                    delay(1500)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun summary(active: List<DownloadRecord>): Notification {
        val engine = SiphonApp.instance.downloads
        val downloading = active.filter { it.state == DownloadState.DOWNLOADING }
        val converting = active.firstOrNull { it.state == DownloadState.CONVERTING }
        return when {
            downloading.isNotEmpty() -> {
                val done = downloading.sumOf { engine.bytesDone(it) }
                val total = downloading.sumOf { it.bytesTotal }.coerceAtLeast(1)
                notification(if (downloading.size == 1) downloading[0].displayTitle else "Downloading ${downloading.size}",
                    "${Format.bytes(done)} of ${Format.bytes(total)}", (done * 100 / total).toInt())
            }
            converting != null -> notification(converting.displayTitle, "Converting on ${converting.serverName}", converting.serverProgress?.toInt())
            active.any { it.state == DownloadState.VERIFYING } -> notification("Checking downloads play", null)
            else -> notification("Waiting to download", "${active.size} in line")
        }
    }

    private fun notification(title: String, text: String?, progress: Int? = null): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setProgress(100, progress ?: 0, progress == null)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits background data transfers; downloads pick up again when the app is opened.
        AppLog.info("The system ended the download service's time; downloads continue when Siphon is opened")
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}

private fun CoroutineScope.cancel() = this.coroutineContext[Job]?.cancel()
