package com.au12.siphon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DeviceLibrary
import com.au12.siphon.core.LibraryQuery
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.QueueItem
import com.au12.siphon.player.PlayQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Library tab on phones: every library, collections and playlists, switched along the top. */
@Composable
fun LibraryHomeScreen(nav: Nav) {
    val prefs = SiphonApp.instance.prefs
    val state by SiphonApp.instance.session.state.collectAsState()
    var chosen by rememberSaveable { mutableStateOf(prefs.string("libraryTab") ?: "") }
    val section = state.sections.firstOrNull { it.key == chosen } ?: if (chosen == "collections" || chosen == "playlists") null else state.sections.firstOrNull()
    fun choose(key: String) { chosen = key; prefs.set("libraryTab", key) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Library") { ProfileButton(nav) }
        if (state.sections.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = margin()).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.sections.forEach { s -> Chip(s.title, on = section?.key == s.key, icon = s.icon) { choose(s.key) } }
            Chip("Collections", on = section == null && chosen == "collections", icon = SiphonIcons.Collections) { choose("collections") }
            Chip("Playlists", on = section == null && chosen == "playlists", icon = SiphonIcons.Queue) { choose("playlists") }
        }
        when {
            section != null -> key(section.key) { LibraryBody(nav, section) }
            chosen == "collections" && state.sections.isNotEmpty() -> CollectionsBody(nav)
            chosen == "playlists" && state.sections.isNotEmpty() -> PlaylistsBody(nav)
            state.link is Session.Link.Offline -> Column(Modifier.padding(margin())) {
                StatusNotices(nav)
                EmptyState("No library saved yet", "Open Siphon once with a connection to your server and your whole library stays on this device.", icon = SiphonIcons.Library)
            }
            else -> Loading("Finding your libraries…")
        }
    }
}

/** A library as a page of its own, from Home's tiles or the tablet's sidebar. */
@Composable
fun LibraryScreen(nav: Nav, section: PlexDirectory) {
    Column(Modifier.fillMaxSize()) {
        TopBar(section.title, onBack = if (nav.canPop) ({ nav.pop() }) else null)
        LibraryBody(nav, section)
    }
}

@Composable
private fun LibraryBody(nav: Nav, section: PlexDirectory) {
    if (section.type == "artist") MusicLibrary(nav, section) else VideoLibrary(nav, section)
}

private val sorts = listOf("titleSort" to "Title", "addedAt:desc" to "Recently added", "originallyAvailableAt:desc" to "Release date", "rating:desc" to "Rating",
    "lastViewedAt:desc" to "Recently watched")

/** What a library shows after sorting and filtering, and where each letter starts in it. */
private data class Arranged(val items: List<PlexMetadata>, val letters: List<Pair<String, Int>>, val genres: List<String>)

/** A movie or TV library, from the copy on this device: sorting, filtering and searching are instant and work offline. */
@Composable
private fun VideoLibrary(nav: Nav, section: PlexDirectory) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    val changes by app.library.changes.collectAsState()
    val reach = LocalReach.current
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    // Remembered per library across launches: the tab, the sort and the filters.
    var mode by remember { mutableStateOf(LibraryMemory.mode(section.key)) }
    var query by remember { mutableStateOf(LibraryMemory.query(section.key)) }
    var text by rememberSaveable { mutableStateOf("") }
    val memory = "lib|${state.scope}|${section.key}"
    var shown by remember(memory) { mutableStateOf(ScreenMemory.get<Arranged>(memory)) }
    val searching = text.isNotBlank()
    val filtered = query.unwatched || query.downloaded || query.genre != null
    val list = library.lists[section.key]
    fun change(q: LibraryQuery) { query = q; LibraryMemory.set(section.key, q) }

    LaunchedEffect(state.readKey, changes) { app.library.open(section, if (changes > 0) 20_000 else 60_000) }
    // Sorts and filters off the main thread. A big library takes a few milliseconds.
    LaunchedEffect(list, query, text, reach) {
        val base = list ?: if (state.link is Session.Link.Offline) emptyList() else return@LaunchedEffect
        val records = app.library.records(section)
        val available = reach.serverId?.let { reach.marks.available[it] } ?: emptySet()
        // A search looks through the whole library, whatever the filters say.
        val q = if (searching) LibraryQuery(sort = query.sort, text = text) else query
        val fresh = withContext(Dispatchers.Default) {
            val all = DeviceLibrary.merge(base, section.type ?: "movie", records)
            val items = q.apply(all, available)
            Arranged(items, if (q.sort == "titleSort") LibraryQuery.letters(items) else emptyList(), all.flatMap { it.genres }.distinct().sorted())
        }
        shown = fresh
        if (!searching) ScreenMemory.put(memory, fresh)
    }

    val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    val strip = !searching && mode == "library" && (shown?.letters?.size ?: 0) > 4 && (shown?.items?.size ?: 0) > 30
    Refreshable({ app.session.refresh(force = true); app.library.sync(section, 0) }) {
        Box(Modifier.fillMaxSize()) {
            if (mode != "library" && !searching) Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(horizontal = margin())) { Modes(mode) { mode = it; LibraryMemory.setMode(section.key, it) } }
                if (mode == "recommended") SectionHubs(nav, section) else SectionCollections(nav, section)
            } else LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(start = margin(), end = margin() + if (strip) 14.dp else 0.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                item(key = "head", span = full) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.link is Session.Link.Offline) OfflineLine { app.session.retry() }
                        if (!searching) Modes(mode) { mode = it; LibraryMemory.setMode(section.key, it) }
                        SearchField(text, { text = it }, "Find in ${section.title}")
                        if (!searching) Filters(query, filtered, shown?.genres ?: emptyList(), ::change)
                        shown?.items?.takeIf { it.isNotEmpty() }?.let { items ->
                            val kind = if (section.type == "show") "show" else "movie"
                            Text("${"%,d".format(items.size)} $kind${if (items.size == 1) "" else "s"}", color = t.text3, fontSize = 13.sp)
                        }
                    }
                }
                val now = shown
                when {
                    now != null && now.items.isNotEmpty() -> items(now.items, key = { it.ratingKey }, contentType = { "poster" }) { m -> PosterCell(m) { nav.push(route(m)) } }
                    now != null -> item(key = "empty", span = full) {
                        when {
                            searching -> EmptyState("Nothing called \u201C${text.trim()}\u201D", "Nothing in ${section.title} matches.", icon = Icons.Filled.Search, button = "Search everything") { nav.select("search") }
                            filtered -> EmptyState("Nothing matches", "No title in ${section.title} fits these filters.", icon = SiphonIcons.Sort, button = "Clear filters") { change(LibraryQuery(sort = query.sort)) }
                            else -> EmptyState("Nothing here yet", if (state.isOnline) "Titles added to ${section.title} show up here."
                                else "${section.title} hasn't been saved on this device yet. Open it once with a connection.", icon = section.icon)
                        }
                    }
                    library.problems[section.key] != null -> item(key = "problem", span = full) {
                        EmptyState("Couldn't load ${section.title}", library.problems[section.key] ?: "", icon = Icons.Filled.Warning, button = "Try again") { scope.launch { app.library.sync(section, 0) } }
                    }
                    else -> item(key = "loading", span = full) { Loading("Reading ${section.title} for the first time. After this it opens at once.") }
                }
            }
            if (strip) LetterStrip(shown?.letters?.map { it.first } ?: emptyList(), Modifier.align(Alignment.CenterEnd)) { i ->
                shown?.letters?.getOrNull(i)?.let { (_, at) -> scope.launch { grid.scrollToItem(at + 1) } }
            }
        }
    }
}

@Composable
private fun Modes(mode: String, pick: (String) -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().widthIn(max = 520.dp).clip(RoundedCornerShape(12.dp)).background(t.surface2).padding(3.dp)) {
        listOf("library" to "All", "recommended" to "Recommended", "collections" to "Collections").forEach { (k, v) ->
            val on = mode == k
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) t.surface3 else Color.Transparent).clickable(role = Role.Tab) { pick(k) }
                .semantics { selected = on }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(v, color = if (on) t.text else t.text2, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Filters(query: LibraryQuery, filtered: Boolean, genres: List<String>, change: (LibraryQuery) -> Unit) {
    var sorting by remember { mutableStateOf(false) }
    var genre by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            Chip(sorts.firstOrNull { it.first == query.sort }?.second ?: "Title", icon = SiphonIcons.Sort) { sorting = true }
            Menu(sorting, { sorting = false }) {
                MenuTitle("Sort by")
                sorts.forEach { (k, v) -> MenuItem(v, checked = query.sort == k) { sorting = false; change(query.copy(sort = k)) } }
            }
        }
        Chip("Unwatched", on = query.unwatched) { change(query.copy(unwatched = !query.unwatched)) }
        Chip("Downloaded", on = query.downloaded) { change(query.copy(downloaded = !query.downloaded)) }
        if (genres.isNotEmpty()) Box {
            Chip(query.genre ?: "Genre", on = query.genre != null) { genre = true }
            Menu(genre, { genre = false }) {
                MenuItem("All genres", checked = query.genre == null) { genre = false; change(query.copy(genre = null)) }
                genres.forEach { g -> MenuItem(g, checked = query.genre == g) { genre = false; change(query.copy(genre = g)) } }
            }
        }
        if (filtered) Chip("Clear", icon = Icons.Filled.Close) { change(LibraryQuery(sort = query.sort)) }
    }
}

/** A to Z down the side: tap or slide to jump. */
@Composable
private fun LetterStrip(letters: List<String>, modifier: Modifier = Modifier, jump: (Int) -> Unit) {
    val t = LocalSiphon.current
    val haptics = LocalHapticFeedback.current
    var at by remember { mutableStateOf(-1) }
    val now by rememberUpdatedState(letters)
    val go by rememberUpdatedState(jump)
    BoxWithConstraints(modifier.fillMaxHeight().padding(vertical = 20.dp).width(26.dp), contentAlignment = Alignment.Center) {
        val tall = minOf(maxHeight, 19.dp * letters.size)
        Column(Modifier.height(tall).width(26.dp).semantics { contentDescription = "Jump to a letter" }.pointerInput(Unit) {
            fun touch(y: Float) {
                val i = (y / size.height * now.size).toInt().coerceIn(0, now.lastIndex)
                if (i != at) { at = i; haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); go(i) }
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                touch(down.position.y)
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull() ?: break
                    if (!change.pressed) break
                    change.consume()
                    touch(change.position.y)
                }
                at = -1
            }
        }, horizontalAlignment = Alignment.CenterHorizontally) {
            letters.forEachIndexed { i, l ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(l, color = if (at == i) t.accent else t.text2, fontSize = 11.sp, lineHeight = 11.sp, fontWeight = if (at == i) FontWeight.Bold else FontWeight.SemiBold)
                }
            }
        }
    }
}

// MARK: - The server's own rows and collections

/** A library's own rows from the server. */
@Composable
private fun SectionHubs(nav: Nav, section: PlexDirectory) {
    val state by SiphonApp.instance.session.state.collectAsState()
    val memory = "hubs|${state.scope}|${section.key}"
    var hubs by remember(memory) { mutableStateOf(ScreenMemory.get<List<PlexHub>>(memory)) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.readKey, section.key) {
        val library = state.library ?: return@LaunchedEffect
        problem = null
        try { cacheFirst(library, { sectionHubs(section.key) }) { all -> hubs = all.filter { it.metadata.isNotEmpty() }.also { ScreenMemory.put(memory, it) } } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { problem = e.message }
    }
    val rows = hubs
    if (rows.isNullOrEmpty()) {
        if (state.link is Session.Link.Offline) EmptyState("Not saved yet", "Your server makes these rows. They'll be here offline after you open them once.", icon = SiphonIcons.Offline)
        else if (problem != null) EmptyState("Couldn't load these rows", problem ?: "", icon = Icons.Filled.Warning)
        else if (rows != null) EmptyState("Nothing to recommend yet", "Your server hasn't made any rows for ${section.title}.")
        else Loading()
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {
        rows.forEachIndexed { i, hub -> item(key = "$i") { HubRow(nav, hub) } }
    }
}

@Composable
private fun SectionCollections(nav: Nav, section: PlexDirectory) {
    val state by SiphonApp.instance.session.state.collectAsState()
    var items by remember(section.key) { mutableStateOf<List<PlexMetadata>?>(null) }
    LaunchedEffect(state.readKey, section.key) {
        val library = state.library ?: return@LaunchedEffect
        try { cacheFirst(library, { collections(section.key) }) { items = it } } catch (e: CancellationException) { throw e } catch (_: Exception) { if (items == null) items = emptyList() }
    }
    val found = items
    if (found == null) Loading() else if (found.isEmpty()) NoCollections(section.title, state.isOnline) else PosterGrid(nav, found)
}

@Composable
private fun NoCollections(library: String, online: Boolean) = EmptyState("No collections",
    if (online) "Collections you make in Plex for $library show up here." else "Collections show here offline once you've opened them with a connection.", icon = SiphonIcons.Collections)

@Composable
fun CollectionsScreen(nav: Nav) {
    Column(Modifier.fillMaxSize()) { TopBar("Collections", onBack = if (nav.canPop) ({ nav.pop() }) else null); CollectionsBody(nav) }
}

/** Collections from every movie and TV library. */
@Composable
private fun CollectionsBody(nav: Nav) {
    val state by SiphonApp.instance.session.state.collectAsState()
    val memory = "collections|${state.scope}"
    var found by remember(memory) { mutableStateOf(ScreenMemory.get<Map<String, List<PlexMetadata>>>(memory) ?: emptyMap()) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(state.readKey, state.sections) {
        val library = state.library ?: return@LaunchedEffect
        for (s in state.sections.filter { it.type != "artist" }) {
            try { cacheFirst(library, { collections(s.key) }) { found = found + (s.key to it); ScreenMemory.put(memory, found) } } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
        done = true
    }
    val sections = state.sections.filter { !found[it.key].isNullOrEmpty() }
    if (sections.isEmpty()) { if (done) NoCollections("your libraries", state.isOnline) else Loading(); return }
    LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = margin(), end = margin(), top = 6.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        sections.forEach { s ->
            if (sections.size > 1) item(key = "h-${s.key}", span = { GridItemSpan(maxLineSpan) }) { SectionTitle(s.title, Modifier.padding(top = 8.dp)) }
            items(found[s.key] ?: emptyList(), key = { "${s.key}-${it.ratingKey}" }) { m -> PosterCell(m) { nav.push(route(m)) } }
        }
    }
}

@Composable
fun PlaylistsScreen(nav: Nav) {
    Column(Modifier.fillMaxSize()) { TopBar("Playlists", onBack = if (nav.canPop) ({ nav.pop() }) else null); PlaylistsBody(nav) }
}

@Composable
private fun PlaylistsBody(nav: Nav) {
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    LaunchedEffect(state.readKey) { app.library.loadHome() }
    if (library.playlists.isEmpty()) {
        EmptyState("No playlists", if (state.isOnline) "Playlists you make in Plex show up here." else "Playlists show here offline once they've been loaded with a connection.", icon = SiphonIcons.Queue)
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(posterWidth() + 16.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = margin(), end = margin(), top = 6.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        items(library.playlists, key = { it.ratingKey }) { p -> SquareCell(p) { nav.push(route(p)) } }
    }
}

// MARK: - One collection or playlist

/** What's in a collection or a video playlist: play it all, queue it, download it, or pick a title. */
@Composable
fun TitlesScreen(nav: Nav, parent: PlexMetadata) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val playlist = parent.type == "playlist"
    val memory = "titles|${state.scope}|${parent.ratingKey}"
    var items by remember(memory) { mutableStateOf(ScreenMemory.get<List<PlexMetadata>>(memory)) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.readKey, parent.ratingKey) {
        val library = state.library ?: return@LaunchedEffect
        problem = null
        try { cacheFirst(library, { if (playlist) playlistItems(parent.ratingKey) else collectionItems(parent.ratingKey) }) { items = it.also { ScreenMemory.put(memory, it) } } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { problem = e.message }
    }
    val found = items
    val playable = found?.filter { it.isPlayable } ?: emptyList()
    Column(Modifier.fillMaxSize()) {
        TopBar(parent.title, onBack = { nav.pop() })
        LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = margin(), end = margin(), bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    parent.summary?.takeIf { it.isNotBlank() }?.let { Text(it, color = t.text2, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    if (found != null) Text("${found.size} title${if (found.size == 1) "" else "s"}", color = t.text3, fontSize = 13.sp)
                    if (playable.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Play all", icon = Icons.Filled.PlayArrow, wide = false) { Act.playAll(context, playable) }
                        SecondaryButton("Queue", icon = SiphonIcons.QueueAdd) {
                            state.server?.let { s -> PlayQueue.add(playable.map { QueueItem.of(it, s.id) }); toast("Added ${playable.size} to your queue") }
                        }
                        SecondaryButton("Shuffle", icon = SiphonIcons.Shuffle) { Act.playAll(context, playable.shuffled()) }
                        SecondaryButton("Download", enabled = state.isOnline && state.downloadsAllowed, icon = SiphonIcons.Download) { DownloadSheet.open(playable) }
                    }
                    if (found == null) {
                        if (problem != null) EmptyState("Couldn't load ${parent.title}", if (state.isOnline) problem ?: "" else "It will be here offline once you've opened it with a connection.", icon = Icons.Filled.Warning)
                        else Loading()
                    }
                }
            }
            // A playlist can hold the same title twice.
            itemsIndexed(found ?: emptyList(), key = { i, m -> "$i-${m.ratingKey}" }) { _, m -> PosterCell(m) { nav.push(route(m)) } }
        }
    }
}
