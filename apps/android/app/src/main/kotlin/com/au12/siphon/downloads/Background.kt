package com.au12.siphon.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.au12.siphon.AppLog
import com.au12.siphon.R
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.TransferGate
import com.au12.siphon.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** The download notifications: ongoing progress, and "ready" or "needs attention" when something finishes. */
object DownloadNotifications {
    const val PROGRESS_CHANNEL = "downloads"
    const val DONE_CHANNEL = "ready"
    const val PROGRESS_ID = 7

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(PROGRESS_CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of downloads and conversions"
        })
        nm.createNotificationChannel(NotificationChannel(DONE_CHANNEL, "Ready to watch", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When a download is ready, or needs attention"
        })
    }

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Where the downloads stand, for the ongoing notification; null when nothing is active. */
    fun summary(engine: DownloadEngine): Triple<String, String?, Int?>? {
        val active = engine.records.value.filter { it.state.isActive }
        if (active.isEmpty()) return null
        val downloading = active.filter { it.state == DownloadState.DOWNLOADING }
        val converting = active.firstOrNull { it.state == DownloadState.CONVERTING }
        val holds = engine.holds.value
        return when {
            downloading.isNotEmpty() && downloading.all { it.id in holds } -> {
                val reason = holds.getValue(downloading[0].id)
                Triple(if (downloading.size == 1) downloading[0].displayTitle else "${downloading.size} downloads", TransferGate.message(reason), null)
            }
            downloading.isNotEmpty() -> {
                val done = downloading.sumOf { engine.bytesDone(it) }
                val total = downloading.sumOf { it.bytesTotal }.coerceAtLeast(1)
                Triple(if (downloading.size == 1) downloading[0].displayTitle else "Downloading ${downloading.size}",
                    "${Format.bytes(done)} of ${Format.bytes(total)}", (done * 100 / total).toInt())
            }
            converting != null -> Triple(converting.displayTitle, "Converting on ${converting.serverName}", converting.serverProgress?.toInt())
            active.any { it.state == DownloadState.VERIFYING } -> Triple("Checking downloads play", null, null)
            else -> Triple("Waiting to download", "${active.size} in line", null)
        }
    }

    /** The ongoing notification; on Android 16 a progress-centric one. */
    fun progress(context: Context, title: String, text: String?, progress: Int?): Notification {
        if (Build.VERSION.SDK_INT >= 36) {
            val style = Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100).setColor(0xFFC9A35B.toInt())))
                .setProgress(progress ?: 0)
                .setProgressIndeterminate(progress == null)
            return Notification.Builder(context, PROGRESS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open(context))
                .setStyle(style)
                .build()
        }
        return NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open(context))
            .setProgress(100, progress ?: 0, progress == null)
            .build()
    }

    fun current(context: Context, engine: DownloadEngine): Notification {
        val s = summary(engine) ?: Triple("Preparing downloads", null, null)
        return progress(context, s.first, s.second, s.third)
    }

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun finished(context: Context, event: DownloadEvent, visible: Boolean, enabled: Boolean) {
        if (!enabled || visible || !allowed(context)) return
        val (title, text, r) = when (event) {
            is DownloadEvent.Ready -> Triple("Ready to watch", "${event.record.displayTitle} is downloaded and checked to play.", event.record)
            is DownloadEvent.Failed -> Triple("A download needs attention", "${event.record.displayTitle}: ${event.record.error ?: "it stopped."}", event.record)
            is DownloadEvent.Watched -> return
        }
        val n = NotificationCompat.Builder(context, DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setGroup("siphon.downloads")
            .setAutoCancel(true)
            .setContentIntent(open(context))
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(r.id.hashCode(), n) }
    }
}

/**
 * Keeps downloads moving outside the app. On Android 14 and newer that is a user-initiated data transfer job, which
 * has no daily time limit and waits for Wi-Fi or a charger itself; before that, the foreground service. When Siphon
 * isn't on screen (a keep-downloaded rule added something), an ordinary job does the work in the background.
 */
object TransferJobs {
    const val TRANSFER = 7001
    const val BACKGROUND = 7002
    const val REFRESH = 7003
    private var scheduled: Pair<Boolean, Boolean>? = null

    fun ensure(context: Context, engine: DownloadEngine, visible: Boolean) {
        val active = engine.records.value.filter { it.state.isActive }
        if (active.isEmpty()) return
        val js = context.getSystemService(JobScheduler::class.java)
        val prefs = SiphonApp.instance.prefs
        // A "download now" item may use any network and battery: the engine still holds the others back itself.
        val override = active.any { it.downloadNow }
        val wifi = prefs.conditions.wifiOnly && !override
        val charger = prefs.conditions.chargingOnly && !override
        val remaining = active.sumOf { maxOf(0L, it.bytesTotal - it.bytesDone) }
        if (Build.VERSION.SDK_INT >= 34 && visible) {
            if (js.getPendingJob(TRANSFER) != null && scheduled == (wifi to charger)) return
            val info = JobInfo.Builder(TRANSFER, ComponentName(context, TransferJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network(wifi))
                .setRequiresCharging(charger)
                .setEstimatedNetworkBytes(remaining, 0)
                .build()
            val ok = runCatching { js.schedule(info) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
            if (ok) scheduled = wifi to charger
            AppLog.info("Transfer job ${if (ok) "scheduled" else "refused"} (Wi-Fi only: $wifi, charging only: $charger)")
            return
        }
        if (Build.VERSION.SDK_INT < 34 && visible) {
            if (!DownloadService.running) {
                runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
                    .onFailure { AppLog.info("Couldn't start the download service yet: ${it.message}") }
            }
            return
        }
        if (js.getPendingJob(TRANSFER) != null || js.getPendingJob(BACKGROUND) != null || DownloadService.running) return
        val info = JobInfo.Builder(BACKGROUND, ComponentName(context, TransferJobService::class.java))
            .setRequiredNetworkType(if (wifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setRequiresCharging(charger)
            .build()
        runCatching { js.schedule(info) }
    }

    /** Checks keep-downloaded rules and watch state every few hours, on any network. */
    fun scheduleRefresh(context: Context, on: Boolean) {
        val js = context.getSystemService(JobScheduler::class.java)
        if (!on) { js.cancel(REFRESH); return }
        if (js.getPendingJob(REFRESH) != null) return
        val info = JobInfo.Builder(REFRESH, ComponentName(context, TransferJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6 * 60 * 60 * 1000L)
            .build()
        runCatching { js.schedule(info) }
    }

    private fun network(unmetered: Boolean): NetworkRequest {
        val b = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (unmetered) b.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return b.build()
    }
}

class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = SiphonApp.instance
        val engine = app.downloads
        if (params.jobId == TransferJobs.TRANSFER && Build.VERSION.SDK_INT >= 34) {
            DownloadNotifications.channels(this)
            setNotification(params, DownloadNotifications.PROGRESS_ID, DownloadNotifications.current(this, engine),
                JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        running[params.jobId] = scope.launch {
            if (params.jobId == TransferJobs.REFRESH) {
                app.backgroundWork()
                jobFinished(params, false)
                return@launch
            }
            engine.pump()
            var idleSince = 0L
            val nm = getSystemService(NotificationManager::class.java)
            while (isActive) {
                val summary = DownloadNotifications.summary(engine)
                if (summary == null) {
                    if (idleSince == 0L) idleSince = System.currentTimeMillis()
                    if (System.currentTimeMillis() - idleSince > 5000) break
                } else {
                    idleSince = 0L
                    if (params.jobId == TransferJobs.TRANSFER) {
                        runCatching { nm.notify(DownloadNotifications.PROGRESS_ID, DownloadNotifications.progress(this@TransferJobService, summary.first, summary.second, summary.third)) }
                    }
                }
                delay(1500)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        val more = SiphonApp.instance.downloads.records.value.any { it.state.isActive }
        AppLog.info("Transfer job ${params.jobId} stopped by the system${if (Build.VERSION.SDK_INT >= 31) " (reason ${params.stopReason})" else ""}; ${if (more) "it will resume" else "nothing left"}")
        return more && params.jobId != TransferJobs.REFRESH
    }

    override fun onDestroy() {
        running.values.forEach { it.cancel() }
        super.onDestroy()
    }
}

/** True while one of Siphon's activities is on screen (counted from activity start and stop). */
object AppVisibility {
    @Volatile var visible = false
}
