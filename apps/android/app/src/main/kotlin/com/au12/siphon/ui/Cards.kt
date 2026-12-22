package com.au12.siphon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.DeviceInfo
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata

/** The poster width for grids, from Settings › Look. */
@Composable
fun posterWidth(): Dp {
    val size by SiphonApp.instance.prefs.posterSize.collectAsState()
    val tablet = DeviceInfo.isTablet(LocalContext.current)
    return when (size) {
        "small" -> if (tablet) 116.dp else 88.dp
        "large" -> if (tablet) 172.dp else 140.dp
        else -> if (tablet) 140.dp else 104.dp
    }
}

/** The server's Continue Watching / On Deck row, which Settings can hide. */
fun PlexHub.isContinue(): Boolean = (hubIdentifier ?: "").let { it.contains("continue") || it.contains("onDeck") || it.contains("ondeck") }

/** The page a title opens. */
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

/** A poster with its title: movies, shows, seasons, episodes, collections and playlists. Press and hold for its menu. */
@Composable
fun PosterCell(item: PlexMetadata, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val session = SiphonApp.instance.session
    val reach = LocalReach.current
    val nav = LocalNav.current
    val near = reach.near(item)
    var menu by remember { mutableStateOf(false) }
    val menuable = nav != null && item.type in setOf("movie", "episode", "show", "season", "clip")
    val poster = when (item.type) {
        "episode" -> item.grandparentThumb ?: item.parentThumb ?: item.thumb
        "season" -> item.thumb ?: item.parentThumb
        "playlist" -> item.composite ?: item.thumb
        else -> item.thumb
    }
    val title = when (item.type) { "episode" -> item.grandparentTitle ?: item.title; "season" -> item.parentTitle ?: item.title; else -> item.title }
    val left = (item.leafCount ?: 0) - (item.viewedLeafCount ?: 0)
    val subtitle = when (item.type) {
        "episode" -> item.episodeLabel ?: item.title
        "season" -> item.title
        "collection", "playlist" -> (item.leafCount ?: item.childCount)?.let { "$it titles" } ?: ""
        "show" -> listOfNotNull(item.year?.toString(), if ((item.leafCount ?: 0) == 0) null else if (left > 0) "$left to watch" else "Watched").joinToString(" · ")
        else -> listOfNotNull(item.year?.toString(), if (item.isWatched) "Watched" else null).joinToString(" · ")
    }
    Column(if (menuable) Modifier.tapOrHold(onClick) { menu = true } else Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.padding(bottom = 4.dp)) {
            Poster(session.poster(poster), Act.saved(item) { it.posterFile }, title, near = near)
            if (menuable && nav != null) ItemMenu(nav, item, menu, { menu = false })
            if (item.type == "show") ShowBadge(item, Modifier.align(Alignment.TopEnd).padding(7.dp)) else DeviceBadge(item.ratingKey, Modifier.align(Alignment.TopEnd).padding(7.dp))
            item.progress?.takeIf { !item.isWatched }?.let { ThinBar(it, Modifier.align(Alignment.BottomCenter).padding(8.dp)) }
        }
        Text(title, color = if (near) t.text else t.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A wide card for something being watched: the button plays it, the rest opens its page. */
@Composable
fun WatchCard(nav: Nav, item: PlexMetadata) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val session = SiphonApp.instance.session
    val near = LocalReach.current.near(item)
    var menu by remember { mutableStateOf(false) }
    val episode = item.type == "episode"
    Column(Modifier.width(if (isWide()) 270.dp else 226.dp).tapOrHold({ nav.push(route(item)) }) { menu = true }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(Modifier.padding(bottom = 5.dp)) {
            Poster(session.still(if (episode) item.thumb ?: item.grandparentArt else item.art ?: item.thumb), Act.saved(item) { it.backdropFile },
                if (episode) item.grandparentTitle ?: item.title else item.title, 16f / 9f, corner = t.radius - 2.dp, near = near)
            ItemMenu(nav, item, menu, { menu = false })
            DeviceBadge(item.ratingKey, Modifier.align(Alignment.TopEnd).padding(8.dp))
            if (near) RoundButton(Icons.Filled.PlayArrow, "${if (item.progress == null) "Play" else "Resume"} ${Act.title(item)}",
                Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 18.dp), prominent = true, size = 42.dp) { Act.play(context, item) }
            item.progress?.let { ThinBar(it, Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp)) }
        }
        Text(if (episode) item.grandparentTitle ?: item.title else item.title, color = if (near) t.text else t.text3, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(if (episode) item.episodeLabel else null, if (near) item.timeLabel else "Not on this device").joinToString(" · "), color = t.text3, fontSize = 12.sp, maxLines = 1)
    }
}

/** A sideways row of posters that runs to the screen's edges. */
@Composable
fun PosterStrip(nav: Nav, items: List<PlexMetadata>) {
    LazyRow(contentPadding = PaddingValues(horizontal = margin()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items, key = { it.ratingKey }) { m -> Box(Modifier.width(if (isWide()) 150.dp else 122.dp)) { PosterCell(m) { nav.push(route(m)) } } }
    }
}

/** One of the server's rows: its first titles, and all of them behind "See all". */
@Composable
fun HubRow(nav: Nav, hub: PlexHub) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(hub.title, Modifier.padding(horizontal = margin()), onClick = if (hub.more || hub.metadata.size > 6) ({ nav.push(Screen.Hub(hub)) }) else null)
        PosterStrip(nav, hub.metadata.distinctBy { it.ratingKey })
    }
}

/** A plain grid of posters. */
@Composable
fun PosterGrid(nav: Nav, items: List<PlexMetadata>) {
    LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), state = rememberLazyGridState(), contentPadding = PaddingValues(margin()),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        items(items, key = { it.ratingKey }) { m -> PosterCell(m) { nav.push(route(m)) } }
    }
}

/** Everything in one of the server's rows. */
@Composable
fun HubScreen(nav: Nav, hub: PlexHub) {
    val state by SiphonApp.instance.session.state.collectAsState()
    var items by remember { mutableStateOf(hub.metadata) }
    LaunchedEffect(state.readKey) {
        val library = state.library ?: return@LaunchedEffect
        val key = hub.key?.takeIf { hub.more } ?: return@LaunchedEffect
        runCatching { cacheFirst(library, { hubItems(key) }) { if (it.size >= hub.metadata.size) items = it } }
    }
    Column(Modifier.fillMaxSize()) { TopBar(hub.title, onBack = { nav.pop() }); PosterGrid(nav, items.distinctBy { it.ratingKey }) }
}

/** Everything downloaded, looking the way it does in the library. */
@Composable
fun OnDeviceScreen(nav: Nav) {
    val model = SiphonApp.instance.library
    val library by model.state.collectAsState()
    val marks by model.marks.collectAsState()
    Column(Modifier.fillMaxSize()) { TopBar("On this device", onBack = { nav.pop() }); PosterGrid(nav, remember(library.lists, marks) { model.onDevice(library.lists) }) }
}
