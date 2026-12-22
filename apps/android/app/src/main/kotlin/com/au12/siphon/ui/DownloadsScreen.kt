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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DeviceLibrary
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.KeepRule
import com.au12.siphon.core.LibraryQuery
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.TransferGate
import com.au12.siphon.player.PlayQueue
import com.au12.siphon.player.PlayerActivity
import java.io.File
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The downloaded episodes of one show, together. */
private data class DownloadedShow(val serverId: String, val key: String?, val title: String, val episodes: List<DownloadRecord>) {
    val id: String get() = "$serverId/${key ?: title}"
    val bytes: Long get() = episodes.sumOf { it.bytesDone }

    companion object {
        fun group(records: List<DownloadRecord>): List<DownloadedShow> = records.groupBy { "${it.serverId}/${it.showRatingKey ?: it.showTitle ?: it.id}" }.values.map { eps ->
            val sorted = eps.sortedWith(compareBy({ it.seasonIndex ?: 0 }, { it.episodeIndex ?: 0 }))
            DownloadedShow(sorted[0].serverId, sorted[0].showRatingKey, sorted[0].showTitle ?: sorted[0].title, sorted)
        }.sortedBy { LibraryQuery.titleKey(it.title, null) }
    }
}

/** Everything on this device and on its way: what needs attention, what's downloading, what's ready. */
@Composable
fun DownloadsScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val engine = app.downloads
    val records by engine.records.collectAsState()
    val live by engine.live.collectAsState()
    val rules by app.rules.rules.collectAsState()
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var keepRule by remember { mutableStateOf<KeepRule?>(null) }
    var trip by remember { mutableStateOf<List<Pair<DownloadRecord, String>>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<DownloadedShow?>(null) }
    var open by rememberSaveable { mutableStateOf("") }
    val working = records.filter { it.state in setOf(DownloadState.DOWNLOADING, DownloadState.CONVERTING, DownloadState.WAITING_FOR_SERVER, DownloadState.VERIFYING) }
    val waiting = records.filter { it.state == DownloadState.QUEUED || it.state == DownloadState.PAUSED }.sortedBy { it.order }
    val failed = records.filter { it.state == DownloadState.FAILED }
    val ready = records.filter { it.state == DownloadState.READY && !it.isTrack }
    val shows = remember(ready) { DownloadedShow.group(ready.filter { it.isEpisode }) }
    val movies = remember(ready) { ready.filter { !it.isEpisode }.sortedByDescending { it.completedAt ?: it.addedAt } }
    val albums = offlineAlbums(records)
    fun page(r: DownloadRecord) = nav.push(Screen.DownloadDetail(r.id))

    Column(Modifier.fillMaxSize()) {
        TopBar("Downloads", onBack = if (nav.canPop) ({ nav.pop() }) else null) { ProfileButton(nav) }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = margin(), end = margin(), bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fun head(title: String, note: String = "", action: (() -> Unit)? = null) = item(key = "h-$title") {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = displayStyle(19), color = t.text, modifier = Modifier.weight(1f).semantics { heading() })
                    if (action != null) SeeAll(note, action) else Text(note, color = t.text3, fontSize = 13.sp)
                }
            }
            item(key = "storage") { StorageMeter(Modifier.fillMaxWidth().card(t, 14.dp)) }
            if (ready.isNotEmpty()) item(key = "trip") {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(t.radius)).clickable(enabled = !checking) {
                    checking = true
                    scope.launch { trip = engine.preflight(); checking = false }
                }.card(t, 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(SiphonIcons.Plane, null, tint = t.accent)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Going somewhere?", color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (checking) "Checking your downloads…" else "Check that every download is complete and will play.", color = t.text2, fontSize = 13.sp)
                    }
                    if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = t.accent) else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = t.text3)
                }
            }
            if (records.isEmpty()) item(key = "empty") {
                EmptyState("Take something with you", "Choose Download on any movie or episode. Siphon checks that every file really plays before it calls it ready.", icon = SiphonIcons.Download,
                    button = "Browse your library") { nav.select("library") }
            }
            if (failed.isNotEmpty()) { head("Needs attention", "${failed.size}"); items(failed, key = { it.id }) { r -> DownloadRow(nav, r, 0) { page(r) } } }
            if (working.isNotEmpty()) { head("Downloading", "${working.size}"); items(working, key = { it.id }) { r -> DownloadRow(nav, r, live[r.id] ?: 0) { page(r) } } }
            if (waiting.isNotEmpty()) {
                head("Waiting", if (waiting.size > 1) "Drag to reorder" else "")
                item(key = "waiting") {
                    ReorderableRows(waiting, { it.id }, 88.dp, list, { a, b -> engine.move(waiting, a, b) }) { r, lifted, handle ->
                        Box(Modifier.fillMaxHeight().padding(bottom = 8.dp)) { DownloadRow(nav, r, live[r.id] ?: 0, lifted, if (waiting.size > 1) handle else null) { page(r) } }
                    }
                }
            }
            if (rules.isNotEmpty()) {
                head("Kept downloaded", "Check now") { app.scope.launch { app.rules.refresh(force = true, reason = "checked by hand") }; toast("Checking for new episodes") }
                items(rules, key = { "rule-${it.id}" }) { rule -> KeepRow(rule) { keepRule = rule } }
            }
            if (shows.isNotEmpty()) {
                head("TV shows", "${shows.size}")
                shows.forEach { show ->
                    val on = open == show.id
                    item(key = "show-${show.id}") { ShowRow(nav, show, on, { open = if (on) "" else show.id }) { removing = show } }
                    if (on) items(show.episodes, key = { it.id }) { r -> Box(Modifier.padding(start = 14.dp)) { DownloadRow(nav, r, 0) { page(r) } } }
                }
            }
            if (movies.isNotEmpty()) { head("Movies", "${movies.size}"); items(movies, key = { it.id }) { r -> DownloadRow(nav, r, 0) { page(r) } } }
            if (albums.isNotEmpty()) {
                head("Music", if (albums.size == 1) "1 album" else "${albums.size} albums")
                items(albums, key = { "album-${it.key}" }) { a -> OfflineAlbumRow(a) { scope.launch { a.tracks.forEach { engine.remove(it.id) } } } }
            }
        }
    }
    keepRule?.let { rule -> KeepSheet(rule.ratingKey, rule.title, rule.thumb, rule.serverId) { keepRule = null } }
    removing?.let { show ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove ${show.episodes.size} episodes?") },
            text = { Text("${Format.bytes(show.bytes)} will be freed. ${show.title} stays on your server.") },
            confirmButton = { TextButton(onClick = { removing = null; scope.launch { show.episodes.forEach { engine.remove(it.id) } } }) { Text("Remove", color = t.danger) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } })
    }
    trip?.let { problems ->
        AlertDialog(onDismissRequest = { trip = null },
            title = { Text(if (problems.isEmpty()) "Ready for takeoff" else "${problems.size} need${if (problems.size == 1) "s" else ""} attention", style = displayStyle(22)) },
            text = { Text(if (problems.isEmpty()) "All ${ready.size} downloads are complete and were checked to play. ${Format.bytes(ready.sumOf { it.bytesTotal })} on this device."
                          else problems.joinToString("\n") { "${it.first.displayTitle}: ${it.second}" }) },
            confirmButton = { TextButton(onClick = { trip = null }) { Text("Done", color = t.accent) } })
    }
}

/** What Siphon's downloads take, and what's left. */
@Composable
fun StorageMeter(modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val records by app.downloads.records.collectAsState()
    val limitGB by app.prefs.storageLimitGB.collectAsState()
    // Asking the system for free space is too slow to do for every redraw.
    val used = remember(records.size, records.count { it.state == DownloadState.READY }) { app.downloads.usedBytes }
    val free = remember(records.size, records.count { it.state == DownloadState.READY }) { app.downloads.freeBytes() }
    val whole = if (limitGB > 0) limitGB * 1_000_000_000L else used + free
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text(if (used == 0L) "No downloads yet" else "${Format.bytes(used)} downloaded", color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(if (limitGB > 0) "of $limitGB GB" else "${Format.bytes(free)} free", color = t.text3, fontSize = 13.sp)
        }
        ThinBar(if (whole > 0) (used.toDouble() / whole).toFloat() else 0f, height = 6.dp)
    }
}

@Composable
private fun ShowRow(nav: Nav, show: DownloadedShow, open: Boolean, toggle: () -> Unit, remove: () -> Unit) {
    val t = LocalSiphon.current
    val engine = SiphonApp.instance.downloads
    val scope = rememberCoroutineScope()
    val left = show.episodes.count { !it.watched }
    val watched = show.episodes.filter { it.watched }
    val art = show.episodes.firstOrNull { it.posterFile != null }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(t.radius)).background(t.surface).tapOrHold(toggle) { menu = true }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Poster(null, art?.posterFile?.let { File(engine.dir(art), it) }, show.title, modifier = Modifier.width(46.dp), corner = 7.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(show.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${show.episodes.size} episode${if (show.episodes.size == 1) "" else "s"} · ${Format.bytes(show.bytes)}", color = t.text2, fontSize = 12.sp)
            Text(if (left == 0) "All watched" else "$left to watch", color = t.text3, fontSize = 12.sp)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More for ${show.title}", tint = t.text2) }
            Menu(menu, { menu = false }) {
                if (show.serverId == LocalReach.current.serverId && show.key != null) MenuItem("Open ${show.title}", SiphonIcons.Tv) { menu = false; nav.push(showRoute(show.key, show.title)) }
                if (left > 0) MenuItem("Add unwatched to queue", SiphonIcons.QueueAdd) { menu = false; show.episodes.filter { !it.watched }.forEach { PlayQueue.add(it) }; toast("Added to your queue") }
                if (watched.isNotEmpty()) MenuItem("Remove ${watched.size} watched", SiphonIcons.Eye, danger = true) { menu = false; scope.launch { watched.forEach { engine.remove(it.id) } } }
                MenuItem("Remove all episodes", Icons.Filled.Delete, danger = true) { menu = false; remove() }
            }
        }
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Hide episodes" else "Show episodes", tint = t.text3)
    }
}

/** One download: how it stands, and the button that fits. Press and hold for everything else. */
@Composable
fun DownloadRow(nav: Nav, r: DownloadRecord, liveBytes: Long, lifted: Boolean = false, handle: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val done = minOf(r.bytesTotal, r.bytesDone + liveBytes)
    val fraction = if (r.bytesTotal > 0) done.toDouble() / r.bytesTotal else 0.0
    val holds by engine.holds.collectAsState()
    val held = holds[r.id]?.takeIf { r.state == DownloadState.QUEUED || r.state == DownloadState.DOWNLOADING }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(t.radius)).background(if (lifted) t.surface3 else t.surface).tapOrHold(onClick) { menu = true }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box {
            Poster(null, r.posterFile?.let { File(engine.dir(r), it) }, r.title, modifier = Modifier.width(40.dp), corner = 7.dp)
            RecordMenu(nav, r, menu) { menu = false }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (r.isEpisode) r.showTitle ?: r.title else r.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.isEpisode) Text(listOfNotNull(r.episodeLabel, r.title).joinToString(" · "), color = t.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.state != DownloadState.READY && r.state != DownloadState.FAILED) RecordProgress(r, fraction.toFloat(), 5.dp)
            Text(if (held != null) engine.status(r) else statusLine(r, fraction, done), color = if (r.state == DownloadState.FAILED) t.danger else t.text3, fontSize = 12.sp, lineHeight = 15.sp,
                maxLines = if (handle == null) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (held != null && held != TransferGate.Reason.OFFLINE) Chip("Now") { engine.downloadNow(r.id) }
        else when (r.state) {
            DownloadState.READY -> RoundButton(Icons.Filled.PlayArrow, "Play ${r.displayTitle}", prominent = true, size = 38.dp) { PlayerActivity.start(context, r.id) }
            DownloadState.FAILED -> RoundButton(Icons.Filled.Refresh, "Try again", size = 38.dp) { engine.retry(r.id) }
            DownloadState.PAUSED -> RoundButton(Icons.Filled.PlayArrow, "Resume", size = 38.dp) { engine.resume(r.id) }
            DownloadState.VERIFYING -> {}
            else -> RoundButton(SiphonIcons.Pause, "Pause", size = 38.dp) { engine.pause(r.id) }
        }
        handle?.invoke()
    }
}

/** Everything that can be done with a download. */
@Composable
private fun RecordMenu(nav: Nav, r: DownloadRecord, open: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val scope = rememberCoroutineScope()
    fun run(block: () -> Unit) { dismiss(); block() }
    Menu(open, dismiss) {
        MenuTitle(r.displayTitle)
        if (r.state == DownloadState.READY) {
            MenuItem("Play", Icons.Filled.PlayArrow) { run { PlayerActivity.start(context, r.id) } }
            MenuItem("Play next", SiphonIcons.Queue) { run { PlayQueue.add(r, next = true); toast("Plays next") } }
            MenuItem("Add to queue", SiphonIcons.QueueAdd) { run { PlayQueue.add(r); toast("Added to your queue") } }
            MenuItem(if (r.watched) "Mark unwatched" else "Mark watched", SiphonIcons.Eye) { run { engine.setWatched(r.id, !r.watched) } }
            MenuItem("Open in another app", Icons.Filled.Share) { run { openElsewhere(context, r) } }
        }
        val show = r.showRatingKey
        // Works offline too, from the saved library.
        if (r.isEpisode && show != null && r.serverId == LocalReach.current.serverId)
            MenuItem("Go to ${r.showTitle ?: "the show"}", SiphonIcons.Tv) { run { nav.push(Screen.Show(PlexMetadata(ratingKey = show, type = "show", title = r.showTitle ?: ""), seasonIndex = r.seasonIndex)) } }
        MenuItem("Remove download", Icons.Filled.Delete, danger = true) { run { scope.launch { engine.remove(r.id); toast("Removed. It stays on ${r.serverName}.") } } }
    }
}

/**
 * A download's own page, which works offline: the same page the title has in the library, or for a title from another
 * server, what the download itself knows.
 */
@Composable
fun DownloadDetailScreen(nav: Nav, id: String) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val records by engine.records.collectAsState()
    val r = records.firstOrNull { it.id == id }
    if (r == null) {
        Column(Modifier.fillMaxSize()) { TopBar("Removed", onBack = { nav.pop() }); EmptyState("Removed", "This download is gone.", icon = Icons.Filled.Delete) }
        return
    }
    if (r.serverId == LocalReach.current.serverId && !r.isTrack) { DetailScreen(nav, remember(id) { DeviceLibrary.item(r) }); return }
    HeroPage(nav, r.title, null, listOfNotNull(r.showTitle, r.episodeLabel, r.year?.toString(), r.contentRating, Format.duration(r.source.durationMs)),
        r.backdropFile?.let { File(engine.dir(r), it) }) {
        item(key = "body") {
            Column(Modifier.padding(horizontal = margin()).widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (r.state == DownloadState.READY) PrimaryButton(if (r.viewOffsetMs > 0) "Resume" else "Play", icon = Icons.Filled.PlayArrow, wide = !isWide()) { PlayerActivity.start(context, r.id) }
                StatusCard(r) { nav.pop() }
                Text("From ${r.serverName}", color = t.text3, fontSize = 13.sp)
                r.summary?.let { Text(it, color = t.text2, fontSize = 15.sp, lineHeight = 23.sp) }
                FileCard(r)
            }
        }
    }
}
