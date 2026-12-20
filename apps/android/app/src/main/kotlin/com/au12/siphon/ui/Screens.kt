package com.au12.siphon.ui

import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.focusRequester
import com.au12.siphon.core.PlexCache
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.au12.siphon.AppLog
import com.au12.siphon.DeviceInfo
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadPlan
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.LibraryStore
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.Planner
import com.au12.siphon.core.Preset
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.Spec
import com.au12.siphon.player.PlayerActivity
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

// MARK: - Shared pieces

/** The poster width for grids and rows, from Settings › Poster size. */
@Composable
fun posterWidth(): androidx.compose.ui.unit.Dp {
    val size by SiphonApp.instance.prefs.posterSize.collectAsState()
    val tablet = DeviceInfo.isTablet(LocalContext.current)
    return when (size) {
        "small" -> if (tablet) 116.dp else 88.dp
        "large" -> if (tablet) 172.dp else 128.dp
        else -> if (tablet) 140.dp else 104.dp
    }
}

/** The server's Continue Watching / On Deck row, which Settings can hide. */
fun PlexHub.isContinue(): Boolean = (hubIdentifier ?: "").let { it.contains("continue") || it.contains("onDeck") || it.contains("ondeck") }

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = t.text) } else Spacer(Modifier.width(12.dp))
        Text(title, style = displayStyle(22), color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun PosterCell(item: PlexMetadata, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val session = SiphonApp.instance.session
    val state by session.state.collectAsState()
    val records by SiphonApp.instance.downloads.records.collectAsState()
    val record = state.server?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s.id, item.ratingKey) } }
    val poster = when (item.type) { "episode" -> item.grandparentThumb ?: item.thumb; "playlist" -> item.composite ?: item.thumb; else -> item.thumb }
    val nav = LocalNav.current
    var menu by remember { mutableStateOf(false) }
    val menuable = nav != null && item.type in setOf("movie", "episode", "show", "season", "clip")
    Column(if (menuable) Modifier.tapOrHold(onClick) { menu = true } else Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box {
            Poster(session.imageUrl(poster, 300, 450), title = item.title)
            if (menuable && nav != null) ItemMenu(nav, item, menu, { menu = false })
            if (record != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { Badge(record) }
            val offset = item.viewOffset
            val d = item.duration
            if (offset != null && d != null && d > 0 && offset > 0) {
                Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth((offset.toFloat() / d).coerceIn(0f, 1f) * 0.9f)
                    .height(3.dp).clip(RoundedCornerShape(50)).background(t.accent))
            }
        }
        Text(if (item.type == "episode") item.grandparentTitle ?: item.title else item.title, color = t.text, fontSize = 13.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (item.type == "episode") item.episodeLabel ?: "" else item.year?.toString() ?: "", color = t.text3, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
fun Badge(r: DownloadRecord) {
    val t = LocalSiphon.current
    Box(Modifier.size(24.dp).clip(CircleShape).background(t.bg.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
        when (r.state) {
            DownloadState.READY -> Icon(Icons.Filled.Check, "Downloaded", tint = t.accent, modifier = Modifier.size(15.dp))
            DownloadState.FAILED -> Text("!", color = t.danger, fontWeight = FontWeight.Bold)
            else -> CircularProgressIndicator(progress = {
                if (r.state == DownloadState.CONVERTING) ((r.serverProgress ?: 0.0) / 100).toFloat() else SiphonApp.instance.downloads.fraction(r).toFloat()
            }, modifier = Modifier.size(16.dp), strokeWidth = 2.5.dp, color = t.accent, trackColor = t.surface3)
        }
    }
}

// MARK: - Home

@Composable
fun HomeScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val records by app.downloads.records.collectAsState()
    var hubs by remember { mutableStateOf<List<PlexHub>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val showContinue by app.prefs.showContinueWatching.collectAsState()
    val cardWidth = posterWidth() + 14.dp
    var playlists by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    val version by ScreenMemory.version.collectAsState()
    LaunchedEffect(state.client?.base, version) {
        val c = state.client ?: return@LaunchedEffect
        try { cacheFirst(c, { hubs() }) { hubs = it; error = null } } catch (e: Exception) { error = "Couldn't load your server's home screen: ${e.message}" }
        runCatching { cacheFirst(c, { playlists("video") }) { playlists = it } }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(34.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Siphon", style = displayStyle(26), color = t.text)
                    val (color, text) = when (val l = state.link) {
                        Session.Link.Online -> t.success to "Connected to ${state.server?.name ?: "Plex"}"
                        Session.Link.Connecting -> t.accentLight to "Connecting to ${state.server?.name ?: "Plex"}…"
                        Session.Link.Idle -> t.accentLight to "Starting…"
                        is Session.Link.Offline -> t.danger to "Offline"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(6.dp))
                        Text(text, color = t.text2, fontSize = 12.sp)
                    }
                }
                var joining by remember { mutableStateOf(false) }
                IconButton(onClick = { joining = true }) { Icon(SiphonIcons.People, "Watch together", tint = t.text2) }
                if (joining) WatchTogetherDialog { joining = false }
                if (state.servers.size > 1) {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        SecondaryButton(state.server?.name ?: "Server") { open = true }
                        DropdownMenu(open, { open = false }) {
                            state.servers.forEach { s -> DropdownMenuItem(text = { Text(s.name) }, onClick = { open = false; scope.launch { app.session.select(s.id) } }) }
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                (state.link as? Session.Link.Offline)?.let { Banner(it.why + if (records.any { r -> r.state == DownloadState.READY }) " Everything in Downloads plays without a connection." else "", "warning") }
                if (!state.canConvert && state.account != null) Banner("Converting downloads to smaller sizes needs Plex Pass. You can still download originals.")
                error?.let { Banner(it, "error") }
            }
        }
        val resuming = records.filter { it.state == DownloadState.READY && it.viewOffsetMs > 0 && !it.watched }.sortedByDescending { it.lastPlayedAt ?: 0 }
        if (resuming.isNotEmpty()) {
            item { SectionTitle("Keep watching offline", Modifier.padding(start = 20.dp, top = 22.dp, bottom = 10.dp)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(resuming, key = { it.id }) { r -> OfflineCard(r) }
                }
            }
        }
        if (state.isOnline) {
            for (hub in hubs.filter { it.metadata.isNotEmpty() && (showContinue || !it.isContinue()) }) {
                item(key = "hub-${hub.title}") { SectionTitle(hub.title, Modifier.padding(start = 20.dp, top = 22.dp, bottom = 10.dp)) }
                item(key = "row-${hub.title}") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(hub.metadata, key = { it.ratingKey }) { m -> Box(Modifier.width(cardWidth)) { PosterCell(m) { nav.push(route(m)) } } }
                    }
                }
            }
            if (playlists.isNotEmpty()) {
                item(key = "hub-playlists") { SectionTitle("Playlists", Modifier.padding(start = 20.dp, top = 22.dp, bottom = 10.dp)) }
                item(key = "row-playlists") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(playlists, key = { it.ratingKey }) { m -> Box(Modifier.width(cardWidth)) { PosterCell(m) { nav.push(route(m)) } } }
                    }
                }
            }
            if (state.sections.isNotEmpty()) {
                item { SectionTitle("Libraries", Modifier.padding(start = 20.dp, top = 22.dp, bottom = 10.dp)) }
                items(state.sections, key = { "lib-${it.key}" }) { s ->
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 5.dp).fillMaxWidth().card(t, 14.dp).clickable { nav.push(Screen.Library(s)) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(s.title, color = t.text, modifier = Modifier.weight(1f))
                        Text("›", color = t.text3, fontSize = 20.sp)
                    }
                }
            }
        } else if (records.none { it.state == DownloadState.READY } && state.link !is Session.Link.Connecting) {
            item { EmptyState("Nothing downloaded yet", "Connect to your Plex server to pick movies and shows to take with you.") }
        }
    }
}

fun route(m: PlexMetadata): Screen = when (m.type) {
    "show" -> Screen.Show(m)
    "collection" -> Screen.Collection(m)
    "playlist" -> if (m.playlistType == "audio") Screen.TrackList(m) else Screen.Playlist(m)
    "artist" -> Screen.Artist(m)
    "album" -> Screen.TrackList(m)
    "track" -> Screen.TrackList(PlexMetadata(ratingKey = m.parentRatingKey ?: m.ratingKey, type = "album", title = m.parentTitle ?: m.title,
        parentTitle = m.grandparentTitle, thumb = m.parentThumb ?: m.thumb))
    "season" -> Screen.Show(m, m.ratingKey)
    else -> Screen.Detail(m)
}

@Composable
fun OfflineCard(r: DownloadRecord) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    Column(Modifier.width(260.dp).clickable { PlayerActivity.start(context, r.id) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            Poster(null, r.backdropFile?.let { File(engine.dir(r), it) }, r.title, 16f / 9f)
            Icon(Icons.Filled.PlayArrow, "Play", tint = t.accentLight, modifier = Modifier.align(Alignment.Center).size(44.dp))
            Box(Modifier.align(Alignment.BottomStart).padding(8.dp).fillMaxWidth(r.resumeFraction.toFloat() * 0.95f).height(3.dp).background(t.accent))
        }
        Text(r.displayTitle, color = t.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// MARK: - Library and shows

@Composable
fun LibraryScreen(nav: Nav, section: PlexDirectory) {
    if (section.type == "artist") MusicLibraryScreen(nav, section) else VideoLibraryScreen(nav, section)
}

@Composable
fun VideoLibraryScreen(nav: Nav, section: PlexDirectory) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val version by ScreenMemory.version.collectAsState()
    val memKey = "${state.server?.id ?: ""}.${section.key}"
    var mode by rememberSaveable { mutableStateOf(LibraryMemory.mode(memKey)) }
    var sort by rememberSaveable { mutableStateOf(LibraryMemory.sort(memKey)) }
    var unwatched by rememberSaveable { mutableStateOf(LibraryMemory.unwatched(memKey)) }
    var query by rememberSaveable { mutableStateOf("") }
    var applied by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(query) { if (query != applied) { kotlinx.coroutines.delay(300); applied = query.trim() } }
    // The list for this server, library, sort, filter and search, kept in memory so coming back is instant.
    val listKey = "lib|${state.server?.id}|${section.key}|$sort|$unwatched|$applied"
    val saved = remember(listKey) { ScreenMemory.get<Pair<List<PlexMetadata>, Int>>(listKey) }
    var items by remember(listKey) { mutableStateOf(saved?.first ?: emptyList()) }
    var total by remember(listKey) { mutableIntStateOf(saved?.second ?: 0) }
    var loading by remember { mutableStateOf(false) }
    var loaded by remember(listKey) { mutableStateOf(saved != null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    suspend fun more() {
        val c = state.client ?: return
        if (loading || (items.isNotEmpty() && items.size >= total)) return
        loading = true
        try {
            val (page, tot) = c.items(section.key, items.size, 60, sort, unwatched, applied.ifEmpty { null })
            val seen = items.map { it.ratingKey }.toSet()
            items = items + page.filter { it.ratingKey !in seen }
            total = tot
            error = null
            ScreenMemory.put(listKey, items to total)
        } catch (e: Exception) { if (items.isEmpty()) error = "Couldn't load ${section.title}: ${e.message}" }
        loading = false
        loaded = true
    }
    LaunchedEffect(listKey, state.client?.base, version) {
        val c = state.client ?: return@LaunchedEffect
        if (items.isEmpty()) {
            // The first page from the device first, then the server's.
            runCatching { withContext(PlexCache.CacheOnly) { c.items(section.key, 0, 60, sort, unwatched, applied.ifEmpty { null }) } }
                .onSuccess { (page, tot) -> if (items.isEmpty()) { items = page; total = tot; loaded = true } }
        }
        // Refresh what's showing quietly (watch state, new titles) without losing the scroll position.
        try {
            val (page, tot) = c.items(section.key, 0, maxOf(60, minOf(items.size, 300)), sort, unwatched, applied.ifEmpty { null })
            items = page
            total = tot
            error = null
            ScreenMemory.put(listKey, items to total)
        } catch (e: Exception) { if (items.isEmpty()) error = "Couldn't load ${section.title}: ${e.message}" }
        loaded = true
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(section.title, onBack = { nav.pop() }) {
            if (mode == "library") IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                Icon(Icons.Filled.Search, "Search ${section.title}", tint = if (searching) t.accent else t.text)
            }
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }) { Icon(Icons.Filled.Menu, "Sort and filter", tint = if (unwatched) t.accent else t.text) }
                DropdownMenu(open, { open = false }) {
                    listOf("titleSort" to "Title", "addedAt:desc" to "Recently added", "originallyAvailableAt:desc" to "Release date",
                        "year:desc" to "Year", "rating:desc" to "Rating", "lastViewedAt:desc" to "Recently watched").forEach { (k, v) ->
                        DropdownMenuItem(text = { Text(if (k == sort) "✓ $v" else v) }, onClick = { open = false; sort = k; LibraryMemory.setSort(memKey, k) })
                    }
                    HorizontalDivider(color = t.line)
                    DropdownMenuItem(text = { Text(if (unwatched) "✓ Unwatched only" else "Unwatched only") },
                        onClick = { open = false; unwatched = !unwatched; LibraryMemory.setUnwatched(memKey, unwatched) })
                }
            }
        }
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("recommended" to "Recommended", "library" to "Library", "collections" to "Collections").forEach { (k, v) ->
                Text(v, color = if (mode == k) t.onAccent else t.text2, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(if (mode == k) t.accent else t.surface2)
                        .clickable { mode = k; LibraryMemory.setMode(memKey, k) }.padding(horizontal = 14.dp, vertical = 7.dp))
            }
        }
        when (mode) {
            "recommended" -> SectionHubs(nav, section)
            "collections" -> SectionCollections(nav, section)
            else -> {
                if (searching) {
                    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp).focusRequester(focus),
                        singleLine = true, placeholder = { Text("Search ${section.title}", color = t.text3) },
                        leadingIcon = { Icon(Icons.Filled.Search, null, tint = t.text3) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear", tint = t.text3) } },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = t.accent, unfocusedBorderColor = t.line, focusedTextColor = t.text,
                            unfocusedTextColor = t.text, cursorColor = t.accent, focusedContainerColor = t.surface, unfocusedContainerColor = t.surface))
                }
                error?.let { Banner(it, "error", Modifier.padding(20.dp)) }
                if (loaded && items.isEmpty() && error == null) {
                    Text(when {
                        applied.isNotEmpty() -> "Nothing in ${section.title} matches “$applied”."
                        unwatched -> "You've watched everything in ${section.title}."
                        else -> "${section.title} is empty."
                    }, color = t.text2, modifier = Modifier.padding(28.dp))
                }
                LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), state = grid,
                    contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(items, key = { it.ratingKey }) { m ->
                        PosterCell(m) { nav.push(route(m)) }
                        if (m.ratingKey == items.lastOrNull()?.ratingKey) LaunchedEffect(m.ratingKey) { scope.launch { more() } }
                    }
                }
            }
        }
    }
}

@Composable
fun ShowScreen(nav: Nav, show: PlexMetadata, initialSeason: String?) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val records by SiphonApp.instance.downloads.records.collectAsState()
    var seasons by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var season by remember { mutableStateOf(initialSeason) }
    var episodes by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var sheet by remember { mutableStateOf<List<PlexMetadata>?>(null) }
    var keep by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val showKey = if (show.type == "season") show.parentRatingKey ?: show.ratingKey else show.ratingKey
    val showTitle = if (show.type == "season") show.parentTitle ?: show.title else show.title
    val showThumb = if (show.type == "season") show.parentThumb ?: show.thumb else show.thumb
    val rules by SiphonApp.instance.rules.rules.collectAsState()
    val rule = state.server?.let { s -> rules.firstOrNull { it.serverId == s.id && it.ratingKey == showKey } }
    val session = SiphonApp.instance.session
    val version by ScreenMemory.version.collectAsState()
    // The show itself (a page opened from an episode or a menu starts with just its key and title).
    var full by remember(showKey) { mutableStateOf(ScreenMemory.get<PlexMetadata>("meta|$showKey")) }
    var leaves by remember(showKey) { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    LaunchedEffect(showKey, state.client?.base, version) {
        val c = state.client ?: return@LaunchedEffect
        runCatching { cacheFirst(c, { metadata(showKey) }) { full = it; ScreenMemory.put("meta|$showKey", it) } }
        try {
            cacheFirst(c, { children(showKey).filter { it.type == "season" } }) { list ->
                seasons = list
                if (season == null) season = list.firstOrNull { (it.viewedLeafCount ?: 0) < (it.leafCount ?: 0) }?.ratingKey ?: list.firstOrNull()?.ratingKey
                error = null
            }
        } catch (e: Exception) { if (seasons.isEmpty()) error = "Couldn't load seasons: ${e.message}" }
        runCatching { cacheFirst(c, { allLeaves(showKey) }) { leaves = it } }
    }
    LaunchedEffect(season, state.client?.base, version) {
        val c = state.client ?: return@LaunchedEffect
        val s = season ?: return@LaunchedEffect
        ScreenMemory.get<List<PlexMetadata>>("eps|$s")?.let { episodes = it }
        try { cacheFirst(c, { children(s) }) { episodes = it; ScreenMemory.put("eps|$s", it); error = null } }
        catch (e: Exception) { if (episodes.isEmpty()) error = "Couldn't load episodes: ${e.message}" }
    }
    val context = LocalContext.current
    // The episode to watch now: one in progress, else the first unwatched, else the first.
    val upNext = leaves.firstOrNull { (it.viewOffset ?: 0) > 20_000 && !it.isWatched } ?: leaves.firstOrNull { !it.isWatched }
    fun playEpisode(ep: PlexMetadata) {
        val server = state.server ?: return
        val r = records.firstOrNull { it.id == DownloadRecord.makeId(server.id, ep.ratingKey) }
        if (r?.state == DownloadState.READY) PlayerActivity.start(context, r.id) else if (state.isOnline) PlayerActivity.stream(context, server.id, ep.ratingKey)
    }
    Column(Modifier.fillMaxSize()) {
        val h = full ?: show
        TopBar(if (show.type == "season") show.parentTitle ?: show.title else h.title, onBack = { nav.pop() })
        LazyColumn(state = rememberLazyListState(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Hero(h.art ?: show.art, showThumb ?: h.thumb, if (show.type == "season") show.parentTitle ?: show.title else h.title,
                listOfNotNull(h.year?.toString(), h.contentRating, (h.childCount ?: seasons.size.takeIf { it > 0 })?.let { "$it season${if (it == 1) "" else "s"}" }), h.summary) }
            upNext?.let { ep ->
                item {
                    val resume = (ep.viewOffset ?: 0) > 20_000
                    PrimaryButton("${if (resume) "Resume" else if (leaves.none { it.isWatched }) "Play" else "Play next"} · ${ep.episodeLabel ?: ep.title}") { playEpisode(ep) }
                }
            }
            if (seasons.size > 1) item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    seasons.forEach { s ->
                        val selected = s.ratingKey == season
                        Text(s.title, color = if (selected) t.onAccent else t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) t.brass else Brush.linearGradient(listOf(t.surface3, t.surface3)))
                                .clickable { season = s.ratingKey }.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                }
            }
            item {
                // Keep downloaded: the next episodes stay on the device as you watch.
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.surface).border(1.dp, if (rule != null) t.accent.copy(alpha = 0.6f) else t.line, RoundedCornerShape(14.dp))
                    .clickable(enabled = state.downloadsAllowed) { keep = true }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    DropFill(if (rule != null) 1f else 0.35f, Modifier.size(width = 26.dp, height = 33.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (rule != null) "Kept downloaded" else "Keep downloaded", color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(if (rule != null) (if (rule.limit == 0) "All unwatched episodes" else "The next ${rule.limit} unwatched episodes") + " stay on this device"
                             else "Always have the next episodes ready, without thinking about it", color = t.text2, fontSize = 12.sp)
                    }
                    Text("›", color = t.text3, fontSize = 20.sp)
                }
            }
            if (episodes.isNotEmpty()) item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Download season") { sheet = episodes }
                    SeasonQueueButton(seasons.firstOrNull { it.ratingKey == season }, show)
                    val unwatched = episodes.filter { !it.isWatched }
                    if (unwatched.isNotEmpty()) SecondaryButton("Next ${minOf(3, unwatched.size)} unwatched") { sheet = unwatched.take(3) }
                }
            }
            items(episodes, key = { it.ratingKey }) { ep ->
                val record = state.server?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s.id, ep.ratingKey) } }
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.surface).tapOrHold({ nav.push(Screen.Detail(ep)) }) { menu = true }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ItemMenu(nav, ep, menu, { menu = false }, showNavigation = false)
                    Box(Modifier.width(128.dp)) {
                        Poster(session.imageUrl(ep.thumb, 320, 180), title = ep.title, ratio = 16f / 9f, corner = 8.dp)
                        if (record != null) Box(Modifier.align(Alignment.TopEnd).padding(5.dp)) { Badge(record) }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${ep.index?.let { "$it. " } ?: ""}${ep.title}", color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2)
                        Text(listOfNotNull(ep.duration?.let { Format.duration(it) }, if (ep.isWatched) "Watched" else null).joinToString(" · "), color = t.text3, fontSize = 12.sp)
                        val off = ep.viewOffset; val d = ep.duration
                        if (off != null && d != null && d > 0 && off > 0 && !ep.isWatched) {
                            Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(50)).background(t.surface3)) {
                                Box(Modifier.fillMaxWidth((off.toFloat() / d).coerceIn(0f, 1f)).height(3.dp).background(t.accent))
                            }
                        }
                    }
                    if (record?.state == DownloadState.READY || state.isOnline) {
                        IconButton(onClick = { playEpisode(ep) }) { Icon(Icons.Filled.PlayArrow, "Play ${ep.title}", tint = t.accent) }
                    }
                }
            }
            error?.let { item { Banner(it, "error") } }
        }
    }
    sheet?.let { QualitySheet(it) { sheet = null } }
    if (keep) KeepSheet(showKey, showTitle, showThumb) { keep = false }
}

@Composable
fun Hero(art: String?, poster: String?, title: String, meta: List<String>, summary: String?, backdropFile: File? = null, posterFile: File? = null) {
    val t = LocalSiphon.current
    val session = SiphonApp.instance.session
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box {
            Poster(session.imageUrl(art, 1280, 720), backdropFile, "", 16f / 9f, corner = 16.dp)
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(Color.Transparent, t.bg.copy(alpha = 0.85f)))))
            Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.width(84.dp)) { Poster(session.imageUrl(poster, 300, 450), posterFile, title) }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(title, style = displayStyle(24), color = t.text, maxLines = 3)
                    Text(meta.joinToString(" · "), color = t.text2, fontSize = 12.sp)
                }
            }
        }
        if (!summary.isNullOrBlank()) Text(summary, color = t.text2, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

// MARK: - Detail

@Composable
fun DetailScreen(nav: Nav, item: PlexMetadata) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val records by SiphonApp.instance.downloads.records.collectAsState()
    var full by remember { mutableStateOf<PlexMetadata?>(null) }
    var showSheet by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val version by ScreenMemory.version.collectAsState()
    LaunchedEffect(item.ratingKey, state.client?.base, version) {
        val c = state.client ?: return@LaunchedEffect
        try { cacheFirst(c, { metadata(item.ratingKey) }) { full = it; error = null } } catch (e: Exception) { if (full == null) error = "Couldn't load details: ${e.message}" }
    }
    val m = full ?: item
    val record = state.server?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s.id, item.ratingKey) } }
    Column(Modifier.fillMaxSize()) {
        TopBar(if (m.type == "episode") m.grandparentTitle ?: m.title else m.title, onBack = { nav.pop() })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (m.type == "episode") ShowBreadcrumb(nav, m)
            Hero(if (m.type == "episode") m.thumb ?: m.grandparentArt else m.art, if (m.type == "episode") m.grandparentThumb ?: m.parentThumb else m.thumb,
                m.title, listOfNotNull(m.episodeLabel, if (m.type != "episode") m.year?.toString() else null, m.contentRating,
                    m.duration?.let { Format.duration(it) }, if (m.isWatched) "Watched" else null), m.summary)
            if (full != null) RatingRow(m)
            val context = LocalContext.current
            if (record != null && record.state == DownloadState.READY) {
                StatusCard(record) { nav.pop() }
            } else {
                val server = state.server
                if (state.isOnline && server != null && m.isPlayable) {
                    PrimaryButton(if ((m.viewOffset ?: 0) > 20_000) "Resume" else "Play") { PlayerActivity.stream(context, server.id, m.ratingKey) }
                }
                if (record != null) StatusCard(record) { nav.pop() }
                else SecondaryButton("Download", Modifier.fillMaxWidth()) { if (full != null && state.downloadsAllowed) showSheet = true }
                if (!state.downloadsAllowed) Banner("The owner of ${state.server?.name ?: "this server"} hasn't allowed downloads for your account.", "error")
            }
            if (m.isPlayable && (state.isOnline || record?.state == DownloadState.READY)) QueueButtons(m)
            full?.let { f -> f.sourceMedia(f.bestMediaIndex)?.let { TechCard(it) } }
            error?.let { Banner(it, "error") }
        }
    }
    if (showSheet) QualitySheet(listOf(full ?: item)) { showSheet = false }
}

@Composable
fun TechCard(source: SourceMedia) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().card(t, 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("On the server", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            source.video?.let { v -> Pill(v.resolutionLabel); Format.hdr(v.hdr)?.let { Pill(it, t.accent) }; Pill(Format.codec(v.codec)) }
            source.defaultAudio?.let { a -> Pill("${Format.codec(a.codec)} ${Format.channels(a.channels ?: 2)}") }
            Pill(source.container.uppercase())
            source.sizeBytes?.let { Pill(Format.bytes(it)) }
        }
    }
}

@Composable
fun StatusCard(r: DownloadRecord, onRemoved: () -> Unit = {}) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val live by engine.live.collectAsState()
    val holds by engine.holds.collectAsState()
    val held = holds[r.id]?.takeIf { r.state == DownloadState.QUEUED || r.state == DownloadState.DOWNLOADING }
    val fraction = if (r.bytesTotal > 0) minOf(1.0, (r.bytesDone + (live[r.id] ?: 0)).toDouble() / r.bytesTotal) else 0.0
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().card(t).animateContentSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row { Text(if (r.state == DownloadState.READY) "Downloaded" else "Download", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(Spec.presets.firstOrNull { it.id == r.presetId }?.name ?: r.presetId, color = t.text3, fontSize = 12.sp) }
        RecordProgress(r, fraction.toFloat(), 8.dp)
        Text(if (held != null) engine.status(r) else statusLine(r, fraction, minOf(r.bytesTotal, r.bytesDone + (live[r.id] ?: 0))),
            color = if (r.state == DownloadState.FAILED) t.danger else t.text2, fontSize = 13.sp)
        if (r.ruleId != null) Text("Kept downloaded by a show you follow", color = t.text3, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                when {
                    held != null -> PrimaryButton("Download now") { engine.downloadNow(r.id) }
                    else -> when (r.state) {
                    DownloadState.READY -> PrimaryButton(if (r.viewOffsetMs > 0) "Resume" else "Play") { PlayerActivity.start(context, r.id) }
                    DownloadState.FAILED -> PrimaryButton("Retry") { engine.retry(r.id) }
                    DownloadState.PAUSED -> PrimaryButton("Resume") { engine.resume(r.id) }
                    else -> SecondaryButton("Pause", Modifier.fillMaxWidth()) { engine.pause(r.id) }
                    }
                }
            }
            if (r.state == DownloadState.READY) IconButton(onClick = { openElsewhere(context, r) }) { Icon(Icons.Filled.Share, "Open in another app", tint = t.text2) }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Filled.Delete, "Remove download", tint = t.text2) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Remove this download?") },
        text = { Text("${Format.bytes(r.bytesDone)} will be freed. It stays on ${r.serverName}.") },
        confirmButton = { TextButton(onClick = { confirm = false; scope.launch { engine.remove(r.id); onRemoved() } }) { Text("Remove", color = t.danger) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

// MARK: - Quality sheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualitySheet(items: List<PlexMetadata>, onDismiss: () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    var full by remember { mutableStateOf<List<PlexMetadata>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var mediaIndex by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pastLimit by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val caps = remember { DeviceInfo.profile(context) }
    LaunchedEffect(Unit) {
        val c = state.client ?: run { error = "Not connected to your server."; return@LaunchedEffect }
        try {
            val need = items.filter { it.media.firstOrNull()?.parts?.firstOrNull()?.streams.isNullOrEmpty() }
            val byKey = items.associateBy { it.ratingKey }.toMutableMap()
            if (need.isNotEmpty()) c.metadata(need.map { it.ratingKey }).forEach { byKey[it.ratingKey] = it }
            full = items.mapNotNull { byKey[it.ratingKey] }.filter { it.isPlayable }
            if (full.isNullOrEmpty()) error = "Nothing here can be downloaded."
        } catch (e: Exception) { error = "Couldn't read the file details from Plex: ${e.message}" }
    }
    data class Option(val preset: Preset, val plans: List<Triple<PlexMetadata, Int, Pair<SourceMedia, DownloadPlan>>>) {
        val bytes get() = plans.sumOf { it.third.second.bytes }
        val exact get() = plans.all { it.third.second.exact }
        val unavailable get() = plans.any { it.third.second.kind == DownloadPlan.Kind.UNAVAILABLE }
    }
    val options = full?.let { list ->
        Spec.presets.map { p ->
            Option(p, list.mapNotNull { m ->
                val index = if (items.size == 1) mediaIndex ?: m.bestMediaIndex else m.bestMediaIndex
                val source = m.sourceMedia(index) ?: return@mapNotNull null
                Triple(m, index, source to Planner.plan(source, p, caps, state.serverCaps, app.prefs.policy))
            })
        }
    } ?: emptyList()
    val recommended = options.firstOrNull { it.preset.id == "original" && it.plans.all { p -> "plays-as-is" in p.third.second.reasons } }?.preset?.id
        ?: options.firstOrNull { it.preset.id != "original" && !it.unavailable }?.preset?.id ?: "original"
    if (selected == null && options.isNotEmpty()) {
        val pref = app.prefs.defaultPreset.value
        selected = options.firstOrNull { it.preset.id == pref && !it.unavailable }?.preset?.id ?: recommended
    }
    val choice = options.firstOrNull { it.preset.id == selected }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = t.bg) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val first = items.first()
            Text(if (items.size == 1) (if (first.type == "episode") "${first.grandparentTitle ?: ""} · ${first.episodeLabel ?: ""}" else first.title) else "${items.size} episodes",
                style = displayStyle(22), color = t.text)
            if (!state.canConvert) Banner("Converting downloads uses Plex's Downloads feature, which needs Plex Pass on your Plex account. Without it, Siphon downloads the original file, which plays here as long as this device supports it.", "warning")
            error?.let { Banner(it, "error") }
            if (full == null && error == null) CircularProgressIndicator(color = t.accent, modifier = Modifier.align(Alignment.CenterHorizontally))
            val single = full?.singleOrNull()
            if (items.size == 1 && single != null && single.media.size > 1) {
                Text("Version", color = t.text3, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    single.media.forEachIndexed { i, media ->
                        val on = (mediaIndex ?: single.bestMediaIndex) == i
                        Text(listOfNotNull(media.videoResolution, media.videoCodec?.uppercase(), media.parts.firstOrNull()?.size?.let { Format.bytes(it) }).joinToString(" · "),
                            color = if (on) t.onAccent else t.text, fontSize = 13.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) t.accent else t.surface3).clickable { mediaIndex = i }.padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                }
            }
            for (o in options) {
                val on = o.preset.id == selected
                val plan = o.plans.firstOrNull()?.third
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) t.surface3 else t.surface)
                    .border(1.dp, if (on) t.accent.copy(alpha = 0.7f) else t.line, RoundedCornerShape(14.dp))
                    .clickable(enabled = !o.unavailable) { selected = o.preset.id }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (on) t.accent else t.text3, CircleShape), contentAlignment = Alignment.Center) {
                        if (on) Box(Modifier.size(10.dp).clip(CircleShape).background(t.accent))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(o.preset.name, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            if (o.preset.id == recommended) Pill("Recommended", t.accent)
                            if (plan?.second?.kind == DownloadPlan.Kind.REMUX) Pill("Repackaged")
                            if (plan?.second?.warning == true && !o.unavailable) Pill("May stutter", t.danger)
                        }
                        if (plan != null) Text(if (o.unavailable) "Needs Plex Pass" else Format.detail(plan.second, plan.first), color = t.text2, fontSize = 12.sp, maxLines = 2)
                    }
                    Text(if (o.unavailable) "—" else (if (o.exact) "" else "≈") + Format.bytes(o.bytes), color = if (o.unavailable) t.text3 else t.text, fontWeight = FontWeight.SemiBold)
                }
            }
            choice?.plans?.firstOrNull()?.third?.second?.let { plan ->
                Text(Format.explanation(plan, state.server?.name ?: "your server", null), color = t.text2, fontSize = 13.sp)
            }
            val storage = choice?.let { o -> app.downloads.storagePlan(o.plans.map { com.au12.siphon.core.StorageAdd(it.first.ratingKey, it.third.second.bytes, pastLimit) }, app.rules.playingId) }
            if (choice != null && storage != null) {
                val free = app.downloads.freeBytes()
                val blocked = storage.blocked
                when {
                    blocked != null && blocked.reason == "limit" -> {
                        Text("This goes past your storage limit by ${Format.bytes(blocked.shortBytes)}.", color = t.danger, fontSize = 12.sp)
                        SecondaryButton("Download anyway") { pastLimit = true }
                    }
                    blocked != null -> Text("Needs ${Format.bytes(blocked.shortBytes)} more free space on this device (${Format.bytes(free)} free, ${app.prefs.keepFreeGB.value} GB kept free).",
                        color = t.danger, fontSize = 12.sp)
                    storage.evict.isNotEmpty() -> Text("Makes room by removing ${storage.evict.size} watched episode${if (storage.evict.size == 1) "" else "s"} that Siphon kept downloaded.",
                        color = t.text2, fontSize = 12.sp)
                    else -> Text("${Format.bytes(free)} free on this device.", color = t.text3, fontSize = 12.sp)
                }
            }
            val label = choice?.let { o -> (if (items.size == 1) "Download" else "Download ${o.plans.size}") + if (o.unavailable) "" else " · ${if (o.exact) "" else "≈"}${Format.bytes(o.bytes)}" } ?: "Download"
            PrimaryButton(if (adding) "Adding…" else label, enabled = choice != null && !choice.unavailable && !adding && state.downloadsAllowed && storage?.blocked == null) {
                val o = choice ?: return@PrimaryButton
                val server = state.server ?: return@PrimaryButton
                val plan = storage ?: return@PrimaryButton
                if (plan.blocked != null) return@PrimaryButton
                adding = true
                (context as? MainActivity)?.askForNotifications()
                scope.launch {
                    for (id in plan.evict) {
                        app.downloads.record(id)?.let { AppLog.info("Making room: removing watched ${it.displayTitle}") }
                        app.downloads.remove(id)
                    }
                    for ((m, index, sp) in o.plans) app.downloads.add(m, o.preset.id, sp.second, sp.first, index, server)
                    adding = false
                    onDismiss()
                }
            }
        }
    }
}

// MARK: - Downloads

@Composable
fun DownloadsScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val engine = app.downloads
    val records by engine.records.collectAsState()
    val live by engine.live.collectAsState()
    val rules by app.rules.rules.collectAsState()
    val limitGB by app.prefs.storageLimitGB.collectAsState()
    var keepRule by remember { mutableStateOf<com.au12.siphon.core.KeepRule?>(null) }
    var preflight by remember { mutableStateOf<List<Pair<DownloadRecord, String>>?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val inProgress = records.filter { it.state in setOf(DownloadState.DOWNLOADING, DownloadState.CONVERTING, DownloadState.WAITING_FOR_SERVER, DownloadState.VERIFYING) }
    val queue = records.filter { it.state == DownloadState.QUEUED || it.state == DownloadState.PAUSED }.sortedBy { it.order }
    val failed = records.filter { it.state == DownloadState.FAILED }
    val ready = records.filter { it.state == DownloadState.READY && !it.isTrack }
    val albums = offlineAlbums(records)
    Column(Modifier.fillMaxSize()) {
        TopBar("Downloads")
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(Modifier.fillMaxWidth().card(t, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(Format.bytes(engine.usedBytes), style = displayStyle(22), color = t.text)
                        Text("used${if (limitGB > 0) " of $limitGB GB" else ""} · ${Format.bytes(engine.freeBytes())} free", color = t.text3, fontSize = 12.sp)
                        if (limitGB > 0) {
                            val share = (engine.usedBytes.toDouble() / (limitGB * 1_000_000_000.0)).coerceIn(0.0, 1.0).toFloat()
                            Box(Modifier.padding(top = 6.dp).width(150.dp).height(4.dp).clip(RoundedCornerShape(50)).background(t.surface3)) {
                                Box(Modifier.fillMaxWidth(share).height(4.dp).background(if (share > 0.95f) t.danger else t.accent))
                            }
                        }
                    }
                    SecondaryButton(if (checking) "Checking…" else "Preflight") {
                        if (ready.isEmpty() || checking) return@SecondaryButton
                        checking = true
                        scope.launch { preflight = engine.preflight(); checking = false }
                    }
                }
            }
            item(key = "play-queue") { QueueCard(nav) }
            if (records.isEmpty() && rules.isEmpty()) item { EmptyState("No downloads yet", "Pick a movie or episode and choose Download. Siphon checks every file plays before calling it ready.") }
            if (rules.isNotEmpty()) {
                item(key = "h-kept") {
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Kept downloaded", color = t.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("Check now", color = t.accent, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(50))
                            .clickable { app.scope.launch { app.rules.refresh(force = true, reason = "checked by hand") } }.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
                items(rules, key = { "rule-${it.id}" }) { rule -> KeepRow(rule) { keepRule = rule } }
            }
            fun header(text: String) = item(key = "h-$text") { Text(text, color = t.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, start = 4.dp)) }
            if (failed.isNotEmpty()) { header("Needs attention"); items(failed, key = { it.id }) { DownloadRow(it, live[it.id] ?: 0) { nav.push(Screen.DownloadDetail(it.id)) } } }
            if (inProgress.isNotEmpty()) { header("In progress"); items(inProgress, key = { it.id }) { DownloadRow(it, live[it.id] ?: 0) { nav.push(Screen.DownloadDetail(it.id)) } } }
            if (queue.isNotEmpty()) {
                header("Waiting to download · long-press and drag to reorder")
                item(key = "queue") { ReorderableQueue(queue) { nav.push(Screen.DownloadDetail(it.id)) } }
            }
            if (ready.isNotEmpty()) { header("Ready to watch · ${ready.size}"); items(ready, key = { it.id }) { DownloadRow(it, 0) { nav.push(Screen.DownloadDetail(it.id)) } } }
            if (albums.isNotEmpty()) {
                header("Music · ${albums.size} ${if (albums.size == 1) "album" else "albums"}")
                items(albums, key = { "album-${it.key}" }) { a -> OfflineAlbumRow(a) { scope.launch { a.tracks.forEach { engine.remove(it.id) } } } }
            }
        }
    }
    keepRule?.let { rule -> KeepSheet(rule.ratingKey, rule.title, rule.thumb, rule.serverId) { keepRule = null } }
    preflight?.let { problems ->
        AlertDialog(onDismissRequest = { preflight = null },
            title = { Text(if (problems.isEmpty()) "Ready for takeoff" else "${problems.size} need${if (problems.size == 1) "s" else ""} attention", style = displayStyle(22)) },
            text = { Text(if (problems.isEmpty()) "All ${ready.size} downloads are complete and were checked to play. ${Format.bytes(ready.sumOf { it.bytesTotal })} on this device."
                          else problems.joinToString("\n") { "${it.first.displayTitle}: ${it.second}" }) },
            confirmButton = { TextButton(onClick = { preflight = null }) { Text("Done", color = t.accent) } })
    }
}

/** Long-press a row and drag it to reorder; one move is saved on release. Rows have a fixed height. */
@Composable
fun ReorderableQueue(queue: List<DownloadRecord>, onOpen: (DownloadRecord) -> Unit) {
    val rowHeight = 80.dp
    val px = with(LocalDensity.current) { rowHeight.toPx() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val engine = SiphonApp.instance.downloads
    val live by engine.live.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        queue.forEachIndexed { index, r ->
            val isDragging = dragging == r.id
            val from = queue.indexOfFirst { it.id == dragging }
            val target = if (from >= 0) (from + (offset / px).roundToInt()).coerceIn(0, queue.lastIndex) else -1
            val shift = when {
                from < 0 || isDragging -> 0f
                index in (from + 1)..target -> -px
                index in target until from -> px
                else -> 0f
            }
            Box(Modifier.height(rowHeight).fillMaxWidth().offset { IntOffset(0, (if (isDragging) offset else shift).roundToInt()) }
                .pointerInput(r.id, queue.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragging = r.id; offset = 0f },
                        onDragEnd = {
                            val f = queue.indexOfFirst { it.id == dragging }
                            val to = (f + (offset / px).roundToInt()).coerceIn(0, queue.lastIndex)
                            if (f >= 0 && to != f) engine.move(queue, f, to)
                            dragging = null; offset = 0f
                        },
                        onDragCancel = { dragging = null; offset = 0f },
                        onDrag = { change, amount -> change.consume(); offset += amount.y })
                }) {
                DownloadRow(r, live[r.id] ?: 0, elevated = isDragging) { onOpen(r) }
            }
        }
    }
}

@Composable
fun DownloadRow(r: DownloadRecord, liveBytes: Long, elevated: Boolean = false, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val done = minOf(r.bytesTotal, r.bytesDone + liveBytes)
    val fraction = if (r.bytesTotal > 0) done.toDouble() / r.bytesTotal else 0.0
    val holds by engine.holds.collectAsState()
    val held = holds[r.id]?.takeIf { r.state == DownloadState.QUEUED || r.state == DownloadState.DOWNLOADING }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (elevated) t.surface3 else t.surface).clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(44.dp)) { Poster(null, r.posterFile?.let { File(engine.dir(r), it) }, r.title) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (r.isEpisode) r.showTitle ?: r.title else r.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.isEpisode) Text(listOfNotNull(r.episodeLabel, r.title).joinToString(" · "), color = t.text2, fontSize = 12.sp, maxLines = 1)
            RecordProgress(r, fraction.toFloat(), 5.dp)
            Text(if (held != null) engine.status(r) else statusLine(r, fraction, done), color = if (r.state == DownloadState.FAILED) t.danger else t.text3, fontSize = 11.sp, maxLines = 2)
        }
        Spacer(Modifier.width(8.dp))
        if (held != null) {
            Text("Now", color = t.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(t.surface3).clickable { engine.downloadNow(r.id) }.padding(horizontal = 12.dp, vertical = 7.dp))
        } else when (r.state) {
            DownloadState.READY -> Box(Modifier.size(36.dp).clip(CircleShape).background(t.brass).clickable { PlayerActivity.start(context, r.id) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, "Play", tint = t.onAccent)
            }
            DownloadState.FAILED -> IconButton(onClick = { engine.retry(r.id) }) { Icon(Icons.Filled.Refresh, "Retry", tint = t.accent) }
            DownloadState.PAUSED -> IconButton(onClick = { engine.resume(r.id) }) { Icon(Icons.Filled.PlayArrow, "Resume", tint = t.accent) }
            else -> if (r.state != DownloadState.VERIFYING) IconButton(onClick = { engine.pause(r.id) }) { Icon(SiphonIcons.Pause, "Pause", tint = t.text2) }
        }
    }
}

@Composable
fun DownloadDetailScreen(nav: Nav, id: String) {
    val t = LocalSiphon.current
    val engine = SiphonApp.instance.downloads
    val records by engine.records.collectAsState()
    val r = records.firstOrNull { it.id == id }
    Column(Modifier.fillMaxSize()) {
        TopBar(r?.let { if (it.isEpisode) it.showTitle ?: it.title else it.title } ?: "Removed", onBack = { nav.pop() })
        if (r == null) { EmptyState("Removed", "This download is gone."); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            // Online, the library's own entry: a way to the show and season, and to the full page.
            val state by SiphonApp.instance.session.state.collectAsState()
            var meta by remember(r.ratingKey) { mutableStateOf<PlexMetadata?>(null) }
            LaunchedEffect(r.ratingKey, state.client?.base) {
                val c = state.client ?: return@LaunchedEffect
                if (state.server?.id != r.serverId) return@LaunchedEffect
                runCatching { cacheFirst(c, { metadata(r.ratingKey) }) { meta = it } }
            }
            meta?.let { if (it.type == "episode") ShowBreadcrumb(nav, it) }
            Hero(null, null, r.title, listOfNotNull(r.showTitle, r.episodeLabel, r.year?.toString(), r.contentRating, Format.duration(r.source.durationMs)), r.summary,
                r.backdropFile?.let { File(engine.dir(r), it) }, r.posterFile?.let { File(engine.dir(r), it) })
            StatusCard(r) { nav.pop() }
            meta?.let { m -> TextButton(onClick = { nav.push(Screen.Detail(m)) }) { Text("Open in library", color = t.accent, fontWeight = FontWeight.SemiBold) } }
            Column(Modifier.fillMaxWidth().card(t), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("File", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(Format.detail(r.plan, r.source), color = t.text2, fontSize = 13.sp)
                Text("Plays in ${if (r.engine == "native") "the built-in player" else "mpv"}", color = t.text2, fontSize = 13.sp)
                r.verify?.let { Text((if (it.ok) "✓ " else "✗ ") + it.detail, color = if (it.ok) t.accent else t.danger, fontSize = 13.sp) }
            }
            if (r.state == DownloadState.READY) {
                SecondaryButton(if (r.watched) "Mark unwatched" else "Mark watched") { engine.setWatched(r.id, !r.watched) }
            }
        }
    }
}

// MARK: - Settings

@Composable
fun SettingsScreen(nav: Nav) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val prefs = app.prefs
    val state by app.session.state.collectAsState()
    val records by app.downloads.records.collectAsState()
    val scope = rememberCoroutineScope()
    var confirmSignOut by remember { mutableStateOf(false) }
    val preset by prefs.defaultPreset.collectAsState()
    val cellular by prefs.allowCellular.collectAsState()
    val charging by prefs.chargingOnly.collectAsState()
    val notify by prefs.notify.collectAsState()
    val limitGB by prefs.storageLimitGB.collectAsState()
    val keepFree by prefs.keepFreeGB.collectAsState()
    val makeRoom by prefs.makeRoom.collectAsState()
    val posterSize by prefs.posterSize.collectAsState()
    val showContinue by prefs.showContinueWatching.collectAsState()
    val custom by prefs.customTheme.collectAsState()
    val simultaneous by prefs.simultaneous.collectAsState()
    val engineChoice by prefs.engine.collectAsState()
    val preferNative by prefs.preferNativeContainer.collectAsState()
    val avoidSoftware by prefs.avoidSoftwareDecode.collectAsState()
    val autoplay by prefs.autoplayNext.collectAsState()
    val skipButtons by prefs.showSkipButtons.collectAsState()
    val subStyle by prefs.subtitleStyle.collectAsState()
    var confirmRemoveWatched by remember { mutableStateOf(false) }
    val themeId by prefs.themeId.collectAsState()
    val debug by prefs.debugLog.collectAsState()
    val streamHome by prefs.streamQualityHome.collectAsState()
    val streamAway by prefs.streamQualityAway.collectAsState()
    val streamCell by prefs.streamQualityCellular.collectAsState()
    val rememberTracks by prefs.rememberTracks.collectAsState()
    var switching by remember { mutableStateOf(false) }
    LaunchedEffect(state.isOnline) { if (state.isOnline && state.homeUsers.isEmpty()) app.session.loadHomeUsers() }

    @Composable fun section(title: String, footer: String? = null, content: @Composable () -> Unit) {
        Text(title, color = t.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp))
        Column(Modifier.fillMaxWidth().card(t, 0.dp)) { content() }
        footer?.let { Text(it, color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 6.dp)) }
    }
    @Composable fun row(label: String, value: String? = null, onClick: (() -> Unit)? = null) {
        Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = t.text, modifier = Modifier.weight(1f))
            value?.let { Text(it, color = t.text2) }
        }
    }
    @Composable fun toggle(label: String, value: Boolean, key: String) {
        Row(Modifier.fillMaxWidth().clickable { prefs.set(key, !value) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = t.text, modifier = Modifier.weight(1f))
            Switch(value, { prefs.set(key, it) }, colors = SwitchDefaults.colors(checkedTrackColor = t.accent, checkedThumbColor = t.onAccent))
        }
    }
    @Composable fun choice(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
        var open by remember { mutableStateOf(false) }
        Box {
            row(label, options.firstOrNull { it.first == current }?.second ?: current) { open = true }
            DropdownMenu(open, { open = false }) { options.forEach { (k, v) -> DropdownMenuItem(text = { Text(v) }, onClick = { open = false; onPick(k) }) } }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Settings")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 30.dp).widthIn(max = 720.dp)) {
            section("Plex") {
                row("Account", state.account?.username ?: "—")
                row("Plex Pass", if (state.account?.hasPlexPass == true) "Yes" else "No")
                if (state.servers.size > 1) choice("Server", state.server?.id ?: "", state.servers.map { it.id to it.name }) { id -> scope.launch { app.session.select(id) } }
                else row("Server", state.server?.name ?: "—")
                if (state.homeUsers.isNotEmpty()) row("Profile", state.account?.title ?: state.account?.username ?: "—") { switching = true }
                row("Connection", when (state.link) { Session.Link.Online -> state.client?.base?.substringAfter("://")?.substringBefore("/") ?: "Online"; Session.Link.Connecting -> "Connecting…"; Session.Link.Idle -> "—"; is Session.Link.Offline -> "Offline" })
                if (state.isOnline) row("Downloads allowed", if (state.downloadsAllowed) "Yes" else "No")
                if (state.isOnline && state.server?.owned == true) row("HEVC encoding", state.hevcEncoding?.let { if (it) "On" else "Off" } ?: "Unknown")
                row("Sign out") { confirmSignOut = true }
            }
            section("Downloads", "Without mobile data, downloads wait for Wi-Fi (Data Saver and metered Wi-Fi count as mobile data). \"Download now\" on a waiting download skips these conditions for it. Converting needs Plex Pass on your Plex account; Plex converts one download at a time, on the server's hardware encoder when it has one.") {
                choice("Default quality", preset, Spec.presets.map { it.id to it.name }) { prefs.set("defaultPreset", it) }
                toggle("Download over mobile data", cellular, "allowCellular")
                toggle("Only while charging", charging, "chargingOnly")
                Row(Modifier.fillMaxWidth().clickable { prefs.set("notify", !notify); if (!notify) (context as? MainActivity)?.askForNotifications() }
                    .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tell me when downloads are ready", color = t.text, modifier = Modifier.weight(1f))
                    Switch(notify, { on -> prefs.set("notify", on); if (on) (context as? MainActivity)?.askForNotifications() },
                        colors = SwitchDefaults.colors(checkedTrackColor = t.accent, checkedThumbColor = t.onAccent))
                }
                choice("At once", "$simultaneous", (1..4).map { "$it" to "$it" }) { prefs.set("simultaneous", it.toInt()) }
            }
            section("Storage", "When a new download needs room, Siphon can remove watched episodes that it downloaded to keep a show up to date, oldest first. Downloads you made yourself are never removed automatically.") {
                choice("Storage limit", "$limitGB", listOf("0" to "No limit") + listOf(8, 16, 32, 64, 128, 256).map { "$it" to "$it GB" }) { prefs.set("storageLimitGB", it.toInt()) }
                choice("Keep free on this device", "$keepFree", listOf(1, 2, 5, 10, 20).map { "$it" to "$it GB" }) { prefs.set("keepFreeGB", it.toInt()) }
                toggle("Remove watched to make room", makeRoom, "makeRoom")
                row("Used", Format.bytes(app.downloads.usedBytes))
                if (records.any { it.state == DownloadState.READY && it.watched }) row("Remove watched downloads") { confirmRemoveWatched = true }
            }
            section("Streaming", "Original plays the file as it is. A lower quality asks your server to convert it as you watch; you can change it in the player. Siphon remembers the audio and subtitle languages you pick for each show and movie.") {
                val qualities = com.au12.siphon.core.Spec.streaming.map { it.id to it.name }
                choice("At home", streamHome, qualities) { prefs.set("streamQualityHome", it) }
                choice("Away from home", streamAway, qualities) { prefs.set("streamQualityAway", it) }
                choice("On mobile data", streamCell, qualities) { prefs.set("streamQualityCellular", it) }
                toggle("Remember audio and subtitles", rememberTracks, "rememberTracks")
                val trackerTokens by com.au12.siphon.trackers.TrackerSync.tokens.collectAsState()
                row("Trackers", trackerTokens.keys.joinToString { it.title }.ifEmpty { "None" } + " ›") { nav.push(Screen.Trackers) }
            }
            section("Playback", "Automatic uses the built-in player when it can play a file with hardware decoding, and mpv for everything else.") {
                choice("Player", engineChoice, listOf("auto" to "Automatic", "mpv" to "mpv", "native" to "Built-in")) { prefs.set("engine", it) }
                toggle("Prefer the built-in player", preferNative, "preferNativeContainer")
                toggle("Avoid software decoding", avoidSoftware, "avoidSoftwareDecode")
                val scalingPref by prefs.videoScaling.collectAsState()
                choice("Picture", scalingPref, listOf("fit" to "Fit", "fill" to "Fill", "stretch" to "Stretch")) { prefs.set("videoScaling", it) }
                toggle("Play the next episode", autoplay, "autoplayNext")
                toggle("Skip intro and credits buttons", skipButtons, "showSkipButtons")
                row("Subtitles", "${subStyle.clampedSize} % ›") { nav.push(Screen.SubtitleStyle) }
            }
            section("Appearance") {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    (SiphonColors.all + listOfNotNull(custom?.let { SiphonColors.fromPalette(it) })).forEach { c ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { prefs.set("themeId", c.id) }) {
                            Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(c.bg)
                                .border(if (themeId == c.id) 2.dp else 1.dp, if (themeId == c.id) t.accent else t.line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                androidx.compose.foundation.Canvas(Modifier.size(40.dp)) { drawPath(dropPath(size), c.brass) }
                            }
                            Text(c.name, color = t.text2, fontSize = 12.sp)
                        }
                    }
                }
                if (themeId != "custom") Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("", "#C9A35B", "#D08A5A", "#5FB3C9", "#8FC79A", "#B49CFF", "#E8735F", "#E0C040").forEach { hex ->
                        Box(Modifier.size(32.dp).clip(CircleShape).background(parseHex(hex) ?: SiphonColors.named(themeId).accent)
                            .border(2.dp, if (prefs.accentHex.value == hex) t.text else Color.Transparent, CircleShape).clickable { prefs.set("accentHex", hex) })
                    }
                }
                row(if (custom == null) "Make your own theme" else "Edit your theme", "›") { nav.push(Screen.ThemeEditor) }
                row("Add a shared theme", "›") { nav.push(Screen.ThemeImport()) }
                choice("Poster size", posterSize, listOf("small" to "Small", "medium" to "Medium", "large" to "Large")) { prefs.set("posterSize", it) }
                toggle("Show Continue Watching", showContinue, "showContinueWatching")
            }
            section("Help", "The log stays on this device unless you share it. It never contains your Plex sign-in.") {
                toggle("Keep a debug log", debug, "debugLog")
                row("Share the log") {
                    val f = AppLog.export(context)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the Siphon log"))
                }
                row("Clear the log") { AppLog.clear() }
            }
            section("About") {
                row("Version", com.au12.siphon.BuildConfig.VERSION_NAME)
                Text("Siphon is free and open source (MIT). It plays with mpv (libmpv, GPL-3.0) and Media3 ExoPlayer. Type: Fraunces and Radio Canada (SIL Open Font License). Not affiliated with Plex, Inc.",
                    color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(16.dp))
            }
        }
    }
    if (confirmRemoveWatched) {
        val watched = records.filter { it.state == DownloadState.READY && it.watched }
        AlertDialog(onDismissRequest = { confirmRemoveWatched = false }, title = { Text("Remove ${watched.size} watched download${if (watched.size == 1) "" else "s"}?") },
            text = { Text("${Format.bytes(watched.sumOf { it.bytesDone })} will be freed. They stay on your server.") },
            confirmButton = { TextButton(onClick = { confirmRemoveWatched = false; scope.launch { watched.forEach { app.downloads.remove(it.id) } } }) { Text("Remove", color = t.danger) } },
            dismissButton = { TextButton(onClick = { confirmRemoveWatched = false }) { Text("Cancel") } })
    }
    if (switching) ProfileSwitcher { switching = false }
    if (confirmSignOut) AlertDialog(onDismissRequest = { confirmSignOut = false }, title = { Text("Sign out of Plex?") },
        text = { Text("Your downloads stay on this device and keep playing.") },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; app.session.signOut() }) { Text("Sign out", color = t.danger) } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } })
}
