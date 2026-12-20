package com.au12.siphon.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.Format
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.QueueItem
import com.au12.siphon.player.PlayQueue
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/** Play Next and Add to Queue for a movie or episode. */
@Composable
fun QueueButtons(item: PlexMetadata) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton("Play next") { scope.launch { if (PlayQueue.add(item, PlayQueue.Scope.ITEMS, next = true) > 0) toast(context, "Plays next") } }
        SecondaryButton("Add to queue") { scope.launch { if (PlayQueue.add(item, PlayQueue.Scope.ITEMS) > 0) toast(context, "Added to the queue") } }
    }
}

/** Queue a season or a whole show, in order or shuffled. */
@Composable
fun SeasonQueueButton(season: PlexMetadata?, show: PlexMetadata) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    fun run(m: PlexMetadata, s: PlayQueue.Scope, shuffle: Boolean = false, next: Boolean = false) {
        open = false
        scope.launch {
            val n = PlayQueue.add(m, s, shuffle, next)
            toast(context, if (n == 0) "Couldn't load the episodes" else "${if (shuffle) "Shuffled" else "Added"} $n episode${if (n == 1) "" else "s"}${if (next) " to play next" else ""}")
        }
    }
    Box {
        SecondaryButton("Queue") { open = true }
        DropdownMenu(open, { open = false }) {
            if (season != null) {
                DropdownMenuItem(text = { Text("Add season to queue") }, onClick = { run(season, PlayQueue.Scope.SEASON) })
                DropdownMenuItem(text = { Text("Play season next") }, onClick = { run(season, PlayQueue.Scope.SEASON, next = true) })
                DropdownMenuItem(text = { Text("Shuffle season") }, onClick = { run(season, PlayQueue.Scope.SEASON, shuffle = true) })
            }
            DropdownMenuItem(text = { Text("Add show to queue") }, onClick = { run(show, PlayQueue.Scope.SHOW) })
            DropdownMenuItem(text = { Text("Shuffle show") }, onClick = { run(show, PlayQueue.Scope.SHOW, shuffle = true) })
        }
    }
}

private fun toast(context: android.content.Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/** A link to the queue at the top of Downloads, when anything is waiting. */
@Composable
fun QueueCard(nav: Nav) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val items by PlayQueue.items.collectAsState()
    if (items.isEmpty()) return
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.surface).clickable { nav.push(Screen.Queue) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Queue", color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("${items.size} waiting · next: ${items.first().displayTitle}", color = t.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { PlayQueue.playAll(context) }) { Icon(Icons.Filled.PlayArrow, "Play the queue", tint = t.accent) }
    }
}

/** What plays next, in order: long-press and drag to reorder, × to remove, shuffle or clear. */
@Composable
fun QueueScreen(nav: Nav) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val items by PlayQueue.items.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Queue", onBack = { nav.pop() }) {
            if (items.isNotEmpty()) {
                TextButton(onClick = { PlayQueue.playAll(context) }) { Text("Play", color = t.accent) }
                if (items.size > 1) TextButton(onClick = { PlayQueue.shuffle() }) { Text("Shuffle", color = t.accent) }
                TextButton(onClick = { confirmClear = true }) { Text("Clear", color = t.danger) }
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (items.isEmpty()) {
                EmptyState("Nothing in the queue", "Use Add to queue or Play next on a movie or episode, or Queue on a season or show.")
            } else {
                Text("Long-press and drag to reorder", color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
                ReorderableQueueItems(items)
            }
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        confirmButton = { TextButton(onClick = { PlayQueue.clear(); confirmClear = false }) { Text("Clear ${items.size} items", color = t.danger) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        title = { Text("Clear the queue?") })
}

@Composable
private fun ReorderableQueueItems(items: List<QueueItem>) {
    val rowHeight = 96.dp
    val px = with(LocalDensity.current) { rowHeight.toPx() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    Column {
        items.forEachIndexed { index, item ->
            val isDragging = dragging == item.id
            val from = items.indexOfFirst { it.id == dragging }
            val target = if (from >= 0) (from + (offset / px).roundToInt()).coerceIn(0, items.lastIndex) else -1
            val shift = when {
                from < 0 || isDragging -> 0f
                index in (from + 1)..target -> -px
                index in target until from -> px
                else -> 0f
            }
            Box(Modifier.height(rowHeight).fillMaxWidth().offset { IntOffset(0, (if (isDragging) offset else shift).roundToInt()) }
                .pointerInput(item.id, items.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragging = item.id; offset = 0f },
                        onDragEnd = {
                            val f = items.indexOfFirst { it.id == dragging }
                            val to = (f + (offset / px).roundToInt()).coerceIn(0, items.lastIndex)
                            if (f >= 0 && to != f) PlayQueue.move(f, to)
                            dragging = null; offset = 0f
                        },
                        onDragCancel = { dragging = null; offset = 0f },
                        onDrag = { change, amount -> change.consume(); offset += amount.y })
                }) {
                QueueRow(item, isDragging)
            }
        }
    }
}

@Composable
private fun QueueRow(item: QueueItem, elevated: Boolean) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val record = PlayQueue.download(item)
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(14.dp)).background(if (elevated) t.surface3 else t.surface)
        .clickable { PlayQueue.remove(item); PlayQueue.play(context, item) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("≡", color = t.text3, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 6.dp))
        Box(Modifier.width(86.dp)) {
            Poster(if (record == null) SiphonApp.instance.session.imageUrl(item.thumb, 240, 136) else null,
                record?.posterFile?.let { File(engine.dir(record), it) }, item.title, 16f / 9f, corner = 6.dp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(if (item.type == "episode") item.showTitle ?: item.title else item.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(item.episodeLabel, if (item.type == "episode") item.title else null, item.durationMs?.let { Format.duration(it) }).joinToString(" · "),
                color = t.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (record != null) "Downloaded" else "Streams from the server", color = if (record != null) t.accent else t.text3, fontSize = 11.sp)
        }
        IconButton(onClick = { PlayQueue.remove(item) }) { Icon(Icons.Filled.Close, "Remove from the queue", tint = t.text3) }
    }
}
