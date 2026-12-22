package com.au12.siphon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.player.PlayQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

val PlexDirectory.icon get() = when (type) { "show" -> SiphonIcons.Tv; "artist" -> SiphonIcons.Music; else -> SiphonIcons.Movie }

/** Pull down to read from the server again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Refreshable(onRefresh: suspend CoroutineScope.() -> Unit, content: @Composable () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PullToRefreshBox(busy, { scope.launch { busy = true; try { onRefresh() } finally { busy = false } } }, Modifier.fillMaxSize()) { content() }
}

/** What needs saying at the top of a screen: no connection, a sign-in that ran out, downloads that failed. */
@Composable
fun StatusNotices(nav: Nav, modifier: Modifier = Modifier) {
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val marks by app.library.marks.collectAsState()
    val offline = state.link as? Session.Link.Offline
    if (!state.needsSignIn && offline == null && marks.failedCount == 0) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.needsSignIn) Notice("Sign in to Plex again", "Plex no longer accepts this sign-in. Downloads and your saved library still work.",
            icon = Icons.Filled.AccountCircle, error = true, button = "Sign in") { nav.push(Screen.SignInAgain) }
        if (offline != null) Notice("Offline", if (state.servers.isEmpty()) offline.why else "Showing your saved library. Greyed-out titles need your server.",
            button = "Try again") { app.session.retry() }
        if (marks.failedCount > 0) Notice(if (marks.failedCount == 1) "A download needs attention" else "${marks.failedCount} downloads need attention",
            "Open Downloads to see why and try again.", icon = Icons.Filled.Warning, error = true, button = "Open") { nav.select("downloads") }
    }
}

/**
 * What to watch now: carry on, what's queued, what's coming down, what's new, and what's on this device. The same screen
 * with or without a connection; without one, titles that aren't here are greyed out.
 */
@Composable
fun HomeScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    val marks by app.library.marks.collectAsState()
    val records by app.downloads.records.collectAsState()
    val changes by app.library.changes.collectAsState()
    val showContinue by app.prefs.showContinueWatching.collectAsState()
    val queue by PlayQueue.items.collectAsState()
    val m = margin()
    val wide = isWide()
    LaunchedEffect(state.readKey, changes) { app.library.loadHome() }
    val carryOn = remember(library.hubs, records, state.isOnline, showContinue) { if (showContinue) app.library.continueWatching(library.hubs, records) else emptyList() }
    val here = remember(library.lists, marks) { app.library.onDevice(library.lists) }
    val rows = library.hubs.filter { it.metadata.isNotEmpty() && !it.isContinue() }
    var joining by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    // Rows arrive one by one, and the list would hold on to the first that came; until someone scrolls, it stays at the top.
    var moved by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) moved = true } }
    LaunchedEffect(state.link, state.needsSignIn, marks.failedCount > 0, state.sections.isEmpty(), carryOn.isEmpty(), queue.isEmpty(), marks.workingCount > 0, rows.size) {
        if (!moved) list.scrollToItem(0)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = m, end = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isWide()) Text("Home", style = displayStyle(28), color = t.text) else { BrandMark(28.dp); Spacer(Modifier.width(8.dp)); Text("Siphon", style = displayStyle(24), color = t.text) }
            Spacer(Modifier.weight(1f))
            // The sidebar has it on a tablet.
            if (!wide) IconButton(onClick = { joining = true }) { Icon(SiphonIcons.People, "Watch Together", tint = t.text) }
            ProfileButton(nav)
        }
        Refreshable({ app.session.refresh(force = true); app.library.loadHome(); app.library.open(maxAgeMs = 0) }) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {
                if (state.needsSignIn || state.link is Session.Link.Offline || marks.failedCount > 0) item(key = "notices") { StatusNotices(nav, Modifier.padding(horizontal = m)) }
                if (!wide && state.sections.isNotEmpty()) item(key = "tiles") { LibraryTiles(nav, state.sections, Modifier.padding(horizontal = m)) }
                if (carryOn.isNotEmpty()) item(key = "continue") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("Continue watching", Modifier.padding(horizontal = m))
                        LazyRow(contentPadding = PaddingValues(horizontal = m), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(carryOn, key = { it.ratingKey }) { WatchCard(nav, it) }
                        }
                    }
                }
                if (queue.isNotEmpty() || marks.workingCount > 0) item(key = "panels") {
                    if (isWide()) Row(Modifier.padding(horizontal = m), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (queue.isNotEmpty()) QueuePanel(nav, Modifier.weight(1f))
                        if (marks.workingCount > 0) DownloadingPanel(nav, Modifier.weight(1f))
                    } else Column(Modifier.padding(horizontal = m), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (queue.isNotEmpty()) QueuePanel(nav)
                        if (marks.workingCount > 0) DownloadingPanel(nav)
                    }
                }
                rows.firstOrNull()?.let { item(key = "row-0") { HubRow(nav, it) } }
                if (here.isNotEmpty()) item(key = "here") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("On this device", Modifier.padding(horizontal = m)) { nav.push(Screen.OnDevice) }
                        PosterStrip(nav, here.take(24))
                    }
                }
                rows.drop(1).forEachIndexed { i, hub -> item(key = "row-${i + 1}") { HubRow(nav, hub) } }
                if (library.playlists.isNotEmpty()) item(key = "playlists") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("Playlists", Modifier.padding(horizontal = m)) { nav.push(Screen.Playlists) }
                        LazyRow(contentPadding = PaddingValues(horizontal = m), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(library.playlists.take(16), key = { it.ratingKey }) { p -> Box(Modifier.width(if (isWide()) 150.dp else 122.dp)) { SquareCell(p) { nav.push(route(p)) } } }
                        }
                    }
                }
                if (rows.isEmpty() && carryOn.isEmpty() && here.isEmpty()) item(key = "empty") { NothingYet() }
            }
        }
    }
    if (joining) WatchTogetherDialog { joining = false }
}

@Composable
private fun NothingYet() {
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    val problem = library.homeProblem
    when {
        state.link is Session.Link.Offline -> EmptyState("Nothing saved here yet",
            "Open Siphon once with a connection to your server. After that your library stays on this device, and anything you download plays anywhere.",
            icon = SiphonIcons.Offline, button = "Try again") { app.session.retry() }
        state.isOnline && problem != null -> EmptyState("Couldn't load your library", problem, button = "Try again") { app.scope.launch { app.library.loadHome() } }
        state.isOnline && library.homeLoaded -> EmptyState("Your library is empty", "Add movies or shows to ${state.server?.name ?: "your server"} and they'll show up here.")
        else -> Loading(state.server?.let { "Connecting to ${it.name}…" } ?: "Finding your servers…")
    }
}

/** One tap into each library, with how much is in it. */
@Composable
private fun LibraryTiles(nav: Nav, sections: List<PlexDirectory>, modifier: Modifier) {
    val t = LocalSiphon.current
    val library by SiphonApp.instance.library.state.collectAsState()
    val across = if (sections.size == 2 || sections.size == 4) 2 else minOf(3, sections.size)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        sections.chunked(across).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { s ->
                    Column(Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(t.radius)).clickable { nav.push(Screen.Library(s)) }.card(t, 12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(s.icon, null, tint = t.accent, modifier = Modifier.padding(bottom = 3.dp).size(22.dp))
                        Text(s.title, color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(library.lists[s.key]?.let { "${it.size}" } ?: "Open", color = t.text3, fontSize = 12.sp)
                    }
                }
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A card with a heading and a way to all of it. */
@Composable
private fun Panel(title: String, link: String, modifier: Modifier, open: () -> Unit, content: @Composable () -> Unit) {
    val t = LocalSiphon.current
    Column(modifier.fillMaxWidth().card(t, 15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(title, link = link, onClick = open)
        content()
    }
}

@Composable
private fun QueuePanel(nav: Nav, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val queue by PlayQueue.items.collectAsState()
    Panel("Up next", "Open queue", modifier, { nav.select("queue") }) {
        queue.take(3).forEach { item -> QueueLine(item, Modifier.clickable { if (PlayQueue.canPlay(item)) { PlayQueue.remove(item); PlayQueue.play(context, item) } else toast("This one needs your server") }) }
    }
}

@Composable
private fun DownloadingPanel(nav: Nav, modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    val engine = SiphonApp.instance.downloads
    val records by engine.records.collectAsState()
    val live by engine.live.collectAsState()
    val busy = records.filter { it.state.isActive }.sortedWith(compareBy({ if (it.state == DownloadState.QUEUED) 1 else 0 }, { it.order })).take(3)
    Panel("Downloading", "All downloads", modifier, { nav.select("downloads") }) {
        busy.forEach { r ->
            val done = minOf(r.bytesTotal, r.bytesDone + (live[r.id] ?: 0))
            val fraction = if (r.bytesTotal > 0) done.toDouble() / r.bytesTotal else 0.0
            Row(Modifier.fillMaxWidth().clickable { nav.push(Screen.DownloadDetail(r.id)) }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(72.dp)) { Poster(null, r.backdropFile?.let { File(engine.dir(r), it) }, "", 16f / 9f, corner = 7.dp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(r.displayTitle, color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    RecordProgress(r, fraction.toFloat())
                    Text(engine.status(r), color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
