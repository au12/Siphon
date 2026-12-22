package com.au12.siphon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.Demo
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The kinds of search results Siphon can open. */
private fun openable(m: PlexMetadata): Boolean = when (m.type) {
    "movie", "show", "season", "episode", "collection" -> true
    "playlist" -> Features.music || m.playlistType != "audio"
    "artist", "album", "track" -> Features.music
    else -> false
}

/**
 * Search everything: titles saved on this device answer as you type, with or without a connection, and the server adds
 * episodes, collections and music.
 */
@Composable
fun SearchScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    var query by rememberSaveable { mutableStateOf(Demo.search ?: "") }
    var recent by remember { mutableStateOf((app.prefs.string("recentSearches") ?: "").split("\n").filter { it.isNotBlank() }) }
    var local by remember { mutableStateOf<List<Pair<PlexDirectory, List<PlexMetadata>>>>(emptyList()) }
    var hubs by remember { mutableStateOf<List<PlexHub>>(emptyList()) }
    // The query the shown results are for, so "Nothing called" only shows after a search has answered.
    var answered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val words = query.trim()
    fun save(list: List<String>) { recent = list; app.prefs.set("recentSearches", list.joinToString("\n")) }
    fun remember(q: String) { if (q.isNotEmpty()) save((listOf(q) + recent.filterNot { it.equals(q, ignoreCase = true) }).take(8)) }

    LaunchedEffect(Unit) { app.library.open(600_000) }
    LaunchedEffect(words, library.lists) { local = if (words.isEmpty()) emptyList() else app.library.search(words) }
    LaunchedEffect(words, state.readKey) {
        error = null
        if (words.isEmpty()) { hubs = emptyList(); answered = ""; return@LaunchedEffect }
        val client = state.client ?: run { hubs = emptyList(); return@LaunchedEffect }
        // Wait for a pause in typing.
        delay(300)
        try {
            hubs = withContext(Dispatchers.Default) { client.searchHubs(words).mapNotNull { h -> h.copy(metadata = h.metadata.filter(::openable)).takeIf { it.metadata.isNotEmpty() } } }
            answered = words
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            app.session.readFailed(e)
            error = "Couldn't search ${state.server?.name ?: "your server"}: ${e.message}"
        }
    }
    // The server's rows, without the movies and shows already found here.
    val mine = local.flatMapTo(HashSet()) { (_, items) -> items.map { it.ratingKey } }
    val more = hubs.mapNotNull { h -> h.copy(metadata = h.metadata.filter { it.ratingKey !in mine }).takeIf { it.metadata.isNotEmpty() } }

    Column(Modifier.fillMaxSize()) {
        TopBar("Search", onBack = if (nav.canPop) ({ nav.pop() }) else null) { ProfileButton(nav) }
        SearchField(query, { query = it }, if (Features.music) "Movies, shows, episodes, music" else "Movies, shows, episodes", Modifier.padding(horizontal = margin()).widthIn(max = 720.dp)) { remember(words) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (words.isEmpty()) {
                if (recent.isEmpty()) item { EmptyState("Find something to watch", "Search every library at once. Your saved movies and shows can be searched offline too.", icon = Icons.Filled.Search) }
                else item {
                    Column(Modifier.padding(horizontal = margin()).widthIn(max = 720.dp)) {
                        SectionTitle("Recent", link = "Clear") { save(emptyList()) }
                        recent.forEach { r -> Text(r, color = t.text, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { query = r }.padding(vertical = 13.dp)) }
                    }
                }
                return@LazyColumn
            }
            local.forEach { (section, items) ->
                item(key = "l-${section.key}") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { SectionTitle(section.title, Modifier.padding(horizontal = margin())); PosterStrip(nav, items) }
                }
            }
            more.forEachIndexed { i, hub -> item(key = "s-$i-${hub.title}") { ServerRow(nav, hub) { remember(words) } } }
            when {
                error != null -> item(key = "error") { Banner(error ?: "", "error", Modifier.padding(horizontal = margin())) }
                state.isOnline && answered != words -> item(key = "asking") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = t.accent)
                        Spacer(Modifier.width(10.dp))
                        Text("Asking ${state.server?.name ?: "your server"}…", color = t.text3, fontSize = 13.sp)
                    }
                }
                local.isEmpty() && more.isEmpty() -> item(key = "none") {
                    EmptyState("Nothing called \u201C$words\u201D", if (state.isOnline) "Check the spelling, or try part of the title." else "Offline, search covers the movies and shows saved on this device.", icon = Icons.Filled.Search)
                }
            }
        }
    }
}

/** One of the server's groups of results, laid out for its kind. */
@Composable
private fun ServerRow(nav: Nav, hub: PlexHub, opened: () -> Unit) {
    val t = LocalSiphon.current
    fun open(m: PlexMetadata) { opened(); nav.push(route(m)) }
    val square = hub.type == "artist" || hub.type == "album" || hub.type == "track" || hub.type == "playlist"
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(hub.title, Modifier.padding(horizontal = margin()))
        if (hub.type == "episode") Column(Modifier.padding(horizontal = margin()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            hub.metadata.distinctBy { it.ratingKey }.take(12).forEach { ep ->
                val near = LocalReach.current.near(ep)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open(ep) }, verticalAlignment = Alignment.CenterVertically) {
                    Poster(SiphonApp.instance.session.still(ep.thumb), title = "", ratio = 16f / 9f, modifier = Modifier.width(104.dp), corner = 8.dp, near = near)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ep.title, color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(ep.grandparentTitle, ep.episodeLabel).joinToString(" · "), color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DeviceBadge(ep.ratingKey)
                }
            }
        } else if (square) LazyRow(contentPadding = PaddingValues(horizontal = margin()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(hub.metadata.distinctBy { it.ratingKey }, key = { it.ratingKey }) { m -> Box(Modifier.width(if (isWide()) 150.dp else 122.dp)) { SquareCell(m) { open(m) } } }
        } else PosterStrip(nav, hub.metadata.distinctBy { it.ratingKey })
    }
}
