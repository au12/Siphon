package com.au12.siphon.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.au12.siphon.R
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.ui.MainActivity
import java.io.File

/** Home screen widget: the download to watch next (in progress first, then the newest), and download progress. */
class KeepWatchingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context, manager, ids)

    companion object {
        private var last: String? = null

        /** Redraws every placed widget when what it shows has changed. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, KeepWatchingWidget::class.java))
            if (ids.isEmpty()) return
            render(context, manager, ids, onlyIfChanged = true)
        }

        private fun pick(records: List<DownloadRecord>): DownloadRecord? {
            val videos = records.filter { it.state == DownloadState.READY && !it.isTrack && !it.watched }
            return videos.filter { it.viewOffsetMs > 0 }.maxByOrNull { it.lastPlayedAt ?: 0 }
                ?: videos.maxByOrNull { it.completedAt ?: it.addedAt }
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, onlyIfChanged: Boolean = false) {
            val app = SiphonApp.instance
            val engine = app.downloads
            val records = engine.records.value
            val next = pick(records)
            val ready = records.count { it.state == DownloadState.READY && !it.isTrack && !it.watched }
            val active = records.filter { it.state.isActive && !it.isTrack }
            val total = active.sumOf { it.bytesTotal }
            val done = active.sumOf { it.bytesDone }
            val pct = if (total > 0) (done * 100 / total).toInt() / 5 * 5 else null
            val status = buildString {
                append(if (ready == 1) "1 ready to watch" else "$ready ready to watch")
                if (active.isNotEmpty()) append(" · ${active.size} downloading${pct?.let { " $it %" } ?: ""}")
            }
            val progress = next?.let { r -> val d = r.source.durationMs; if (d > 0) (r.viewOffsetMs * 1000 / d).toInt().coerceIn(0, 1000) else 0 } ?: 0
            val signature = "${next?.id}|${progress / 50}|$status"
            if (onlyIfChanged && signature == last) return
            last = signature

            val views = RemoteViews(context.packageName, R.layout.widget_keep_watching)
            if (next != null) {
                views.setTextViewText(R.id.widget_title, if (next.isEpisode) next.showTitle ?: next.title else next.title)
                views.setTextViewText(R.id.widget_subtitle, if (next.isEpisode) listOfNotNull(next.episodeLabel, next.title).joinToString(" · ") else next.year?.toString() ?: "")
                views.setViewVisibility(R.id.widget_progress, if (progress > 0) View.VISIBLE else View.GONE)
                views.setProgressBar(R.id.widget_progress, 1000, progress, false)
                poster(next.posterFile?.let { File(engine.dir(next), it) })?.let { views.setImageViewBitmap(R.id.widget_poster, it) }
                    ?: views.setImageViewResource(R.id.widget_poster, R.drawable.ic_shortcut_play)
            } else {
                views.setTextViewText(R.id.widget_title, "Nothing to watch offline yet")
                views.setTextViewText(R.id.widget_subtitle, "Download something in Siphon.")
                views.setViewVisibility(R.id.widget_progress, View.GONE)
                views.setImageViewResource(R.id.widget_poster, R.drawable.ic_shortcut_play)
            }
            views.setTextViewText(R.id.widget_status, status)
            val link = if (next != null) "siphon://play/${Uri.encode(next.id)}" else "siphon://downloads"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link), context, MainActivity::class.java)
            views.setOnClickPendingIntent(R.id.widget_root,
                PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            manager.updateAppWidget(ids, views)
        }

        /** A small poster: widgets are drawn by the launcher and get little memory. */
        private fun poster(file: File?): Bitmap? {
            if (file == null || !file.exists()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (bounds.outHeight / (sample * 2) >= 240) sample *= 2
            return runCatching { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull()
        }
    }
}
