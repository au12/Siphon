package com.au12.siphon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.DeviceMarks
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.Format
import com.au12.siphon.core.QueueItem
import com.au12.siphon.player.PlayQueue
import java.io.File
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What a queued title says under its name: its length, or which episode it is. */
private val QueueItem.detail: String
    get() = listOfNotNull(episodeLabel, if (type == "episode") title else null, durationMs?.takeIf { it > 0 }?.let { Format.duration(it) }).joinToString(" · ")

@Composable
private fun QueueThumb(item: QueueItem, near: Boolean, modifier: Modifier) {
    val app = SiphonApp.instance
    val record = app.downloads.record(item.serverId, item.ratingKey)
    val file = record?.let { r -> (r.backdropFile ?: r.posterFile)?.let { File(app.downloads.dir(r), it) } }
    Poster(app.session.still(item.thumb), file, "", 16f / 9f, modifier, 8.dp, near)
}

/** Whether a queued title can play now. Follows the connection and what's on the device. */
@Composable
private fun near(item: QueueItem): Boolean {
    val reach = LocalReach.current
    return reach.marks.of(item.serverId, item.ratingKey) == DeviceMarks.Mark.READY || (reach.online && reach.serverId == item.serverId)
}

/** One queued title in a short list, such as Home's. */
@Composable
fun QueueLine(item: QueueItem, modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    val near = near(item)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        QueueThumb(item, near, Modifier.width(72.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.showTitle ?: item.title, color = if (near) t.text else t.text3, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.detail, color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (LocalReach.current.marks.of(item.serverId, item.ratingKey) == DeviceMarks.Mark.READY) DeviceBadge(item.ratingKey)
        else if (!near) Text("Not here", color = t.text3, fontSize = 12.sp)
    }
}

/**
 * The queue, a place of its own: what plays next, in order. The same list offline, where the titles that aren't on this
 * device are greyed out and keep their places.
 */
@Composable
fun QueueScreen(nav: Nav) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val items by PlayQueue.items.collectAsState()
    val reach = LocalReach.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var clearing by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Queue", onBack = if (nav.canPop) ({ nav.pop() }) else null) { ProfileButton(nav) }
        if (items.isEmpty()) {
            EmptyState("Line up what to watch", "Choose Queue on any movie, episode, season or show. It all plays in order here, and downloaded titles play without a connection.",
                icon = SiphonIcons.Queue, button = "Browse your library") { nav.select("library") }
            return@Column
        }
        val here = items.count { reach.marks.of(it.serverId, it.ratingKey) == DeviceMarks.Mark.READY }
        val missing = items.filter { reach.marks.of(it.serverId, it.ratingKey) == null && it.serverId == reach.serverId }
        val time = items.sumOf { it.durationMs ?: 0 }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = margin(), end = margin(), bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "head") {
                Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(listOfNotNull("${items.size} title${if (items.size == 1) "" else "s"}", if (time > 0) Format.duration(time) else null,
                        if (here == items.size) "all on this device" else "$here on this device").joinToString(" · "), color = t.text2, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Play", Modifier.weight(1f), enabled = items.any { PlayQueue.canPlay(it) }, icon = Icons.Filled.PlayArrow) { PlayQueue.playAll(context) }
                        SecondaryButton("Shuffle", enabled = items.size > 1, icon = SiphonIcons.Shuffle) { PlayQueue.shuffle() }
                        SecondaryButton("Clear") { clearing = true }
                    }
                    if (clearing) Row(Modifier.fillMaxWidth().card(t, 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Take everything out of the queue? Downloads stay.", color = t.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { clearing = false }) { Text("Keep", color = t.text2) }
                        TextButton(onClick = { clearing = false; PlayQueue.clear() }) { Text("Clear", color = t.danger, fontWeight = FontWeight.SemiBold) }
                    }
                    if (state.isOnline && state.downloadsAllowed && missing.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(t.radius)).clickable(enabled = !fetching) {
                            fetching = true
                            scope.launch {
                                runCatching { state.client?.metadata(missing.map { it.ratingKey }) }.onSuccess { if (!it.isNullOrEmpty()) DownloadSheet.open(it) }
                                    .onFailure { toast(it.message ?: "Couldn't reach the server") }
                                fetching = false
                            }
                        }.card(t, 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(SiphonIcons.Download, null, tint = t.accent)
                            Spacer(Modifier.width(10.dp))
                            Text("Download ${if (missing.size == 1) "the 1 title that isn't" else "the ${missing.size} titles that aren't"} on this device", color = t.text, fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = t.text3)
                        }
                    }
                    Text("Up next · drag the handle to reorder", color = t.text3, fontSize = 13.sp)
                }
            }
            item(key = "rows") {
                Box(Modifier.widthIn(max = 820.dp)) {
                    ReorderableRows(items, { it.id }, 86.dp, list, { a, b -> PlayQueue.move(a, b) }) { item, lifted, handle -> QueueRow(item, lifted, handle) }
                }
            }
        }
    }
}

@Composable
private fun QueueRow(item: QueueItem, lifted: Boolean, handle: @Composable () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val near = near(item)
    val mark = LocalReach.current.marks.of(item.serverId, item.ratingKey)
    var menu by remember { mutableStateOf(false) }
    fun play() { if (near) { PlayQueue.remove(item); PlayQueue.play(context, item) } else toast("This one isn't on this device, and your server is out of reach.") }
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).fillMaxHeight().clip(RoundedCornerShape(t.radius)).background(if (lifted) t.surface3 else t.surface)
        .tapOrHold(::play) { menu = true }.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            QueueThumb(item, near, Modifier.width(96.dp))
            if (near) Box(Modifier.size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(19.dp))
            }
            Menu(menu, { menu = false }) {
                MenuItem("Play now", Icons.Filled.PlayArrow, enabled = near) { menu = false; play() }
                MenuItem("Play next", SiphonIcons.QueueAdd) { menu = false; PlayQueue.add(listOf(item), next = true) }
                MenuItem("Remove from queue", Icons.Filled.Close, danger = true) { menu = false; PlayQueue.remove(item) }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.showTitle ?: item.title, color = if (near) t.text else t.text3, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.detail, color = if (near) t.text2 else t.text3, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (mark) {
                DeviceMarks.Mark.READY -> "On this device"
                DeviceMarks.Mark.WORKING -> if (near) "Downloading · streams until then" else "Downloading"
                DeviceMarks.Mark.PAUSED -> if (near) "Download paused · streams" else "Download paused"
                else -> if (near) "Streams from your server" else "Not on this device"
            }, color = if (mark == DeviceMarks.Mark.READY) t.success else t.text3, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1)
        }
        IconButton(onClick = { PlayQueue.remove(item) }) { Icon(Icons.Filled.Close, "Remove ${item.displayTitle} from the queue", tint = t.text3, modifier = Modifier.size(19.dp)) }
        handle()
    }
}
