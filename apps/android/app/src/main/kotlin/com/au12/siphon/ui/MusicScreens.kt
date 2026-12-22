package com.au12.siphon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.LyricsParser
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.music.Music
import com.au12.siphon.music.MusicDownloads
import com.au12.siphon.music.MusicTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.offset

private fun playAll(items: List<PlexMetadata>, start: Int = 0, shuffle: Boolean = false) {
    val state = SiphonApp.instance.session.state.value
    val server = state.server ?: return
    // Tracks that can't be made (no file, or offline without a download) are skipped; keep the tapped one's place.
    val tracks = items.mapIndexedNotNull { i, m -> MusicTrack.make(m, server.id, state.client)?.let { i to it } }
    val at = tracks.indexOfFirst { it.first >= start }.coerceAtLeast(0)
    Music.play(tracks.map { it.second }, at, shuffle)
}

// MARK: - Music library

@Composable
fun MusicLibrary(nav: Nav, section: PlexDirectory) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    var mode by remember { mutableStateOf("artists") }
    var items by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(section.key, mode, state.readKey) {
        val library = state.library ?: return@LaunchedEffect
        items = emptyList()
        error = null
        try {
            cacheFirst(library, {
                when (mode) {
                    "albums" -> music(section.key, 9, 0, 1000).first
                    "playlists" -> playlists("audio")
                    else -> items(section.key, 0, 1000).first
                }
            }) { items = it }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            error = if (state.isOnline) "Couldn't load ${section.title}: ${e.message}" else "This list isn't saved on this device yet. Albums you've downloaded are under Downloads."
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = margin()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("artists" to "Artists", "albums" to "Albums", "playlists" to "Playlists").forEach { (k, v) -> Chip(v, on = mode == k) { mode = k } }
        }
        error?.let { Banner(it, "error", Modifier.padding(margin())) }
        LazyVerticalGrid(GridCells.Adaptive(posterWidth() + 16.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(margin()),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(items, key = { it.ratingKey }) { m -> SquareCell(m) { nav.push(route(m)) } }
        }
    }
}

@Composable
fun SquareCell(item: PlexMetadata, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val session = SiphonApp.instance.session
    Column(Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Poster(session.cover(item.composite ?: item.thumb), title = item.title, ratio = 1f, corner = if (item.type == "artist") 200.dp else 10.dp)
        Text(item.title, color = t.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = when (item.type) {
            "album" -> listOfNotNull(item.parentTitle, item.year?.toString()).joinToString(" · ")
            "playlist" -> item.leafCount?.let { "$it items" } ?: "Playlist"
            else -> item.childCount?.let { "$it albums" } ?: ""
        }
        Text(sub, color = t.text3, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
fun ArtistScreen(nav: Nav, artist: PlexMetadata) {
    val state by SiphonApp.instance.session.state.collectAsState()
    var albums by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(artist.ratingKey, state.readKey) {
        val library = state.library ?: return@LaunchedEffect
        error = null
        try { cacheFirst(library, { children(artist.ratingKey) }) { albums = it } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = "Couldn't load albums: ${e.message}" }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(artist.title, onBack = { nav.pop() })
        error?.let { Banner(it, "error", Modifier.padding(20.dp)) }
        LazyVerticalGrid(GridCells.Adaptive(posterWidth() + 16.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(albums, key = { it.ratingKey }) { m -> SquareCell(m) { nav.push(route(m)) } }
        }
    }
}

/** An album, or an audio playlist: a track list with Play, Shuffle and Download. */
@Composable
fun TrackListScreen(nav: Nav, parent: PlexMetadata) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val records by app.downloads.records.collectAsState()
    val currentIndex by Music.player.current.collectAsState()
    val queue by Music.player.tracks.collectAsState()
    var tracks by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(parent.ratingKey, state.readKey) {
        val library = state.library ?: return@LaunchedEffect
        error = null
        try { cacheFirst(library, { if (parent.type == "playlist") playlistItems(parent.ratingKey) else children(parent.ratingKey) }) { tracks = it } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { error = "Couldn't load tracks: ${e.message}" }
    }
    val playingKey = queue.getOrNull(currentIndex)?.ratingKey
    val serverId = state.server?.id
    val allDownloaded = serverId != null && tracks.isNotEmpty() && tracks.all { m -> records.any { it.id == DownloadRecord.makeId(serverId, m.ratingKey) } }
    Column(Modifier.fillMaxSize()) {
        TopBar(parent.title, onBack = { nav.pop() })
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.Bottom) {
                    Poster(app.session.cover(parent.composite ?: parent.thumb), title = parent.title, ratio = 1f, modifier = Modifier.width(140.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(parent.title, style = displayStyle(22), color = t.text, maxLines = 3)
                        Text(listOfNotNull(parent.parentTitle, parent.year?.toString(), if (tracks.isEmpty()) null else "${tracks.size} tracks").joinToString(" · "),
                            color = t.text2, fontSize = 12.sp)
                    }
                }
                Row(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Play", Modifier.weight(1f), enabled = tracks.isNotEmpty()) { playAll(tracks) }
                    SecondaryButton("Shuffle", icon = SiphonIcons.Shuffle) { if (tracks.isNotEmpty()) playAll(tracks, shuffle = true) }
                    SecondaryButton(if (allDownloaded) "Downloaded" else "Download") {
                        if (!allDownloaded && state.downloadsAllowed && tracks.isNotEmpty()) scope.launch {
                            val n = MusicDownloads.add(tracks)
                            message = if (n == 1) "1 track added to Downloads" else "$n tracks added to Downloads"
                        }
                    }
                }
                message?.let { Text(it, color = t.text2, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                error?.let { Banner(it, "error") }
            }
            itemsIndexed(tracks, key = { _, m -> m.ratingKey }) { i, m ->
                val playing = m.ratingKey == playingKey
                val record = serverId?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s, m.ratingKey) } }
                Row(Modifier.fillMaxWidth().clickable { playAll(tracks, i) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (playing) "♪" else "${m.index ?: (i + 1)}", color = if (playing) t.accent else t.text3, fontSize = 13.sp, modifier = Modifier.width(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.title, color = if (playing) t.accent else t.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (parent.type == "playlist") Text(m.grandparentTitle ?: "", color = t.text3, fontSize = 12.sp, maxLines = 1)
                    }
                    if (record != null) DeviceBadge(m.ratingKey, Modifier.padding(horizontal = 8.dp))
                    Text(Format.clock((m.duration ?: 0) / 1000.0), color = t.text3, fontSize = 12.sp)
                }
            }
        }
    }
}

// MARK: - Now playing

/** The bar above the tabs while music plays. */
@Composable
fun NowPlayingBar() {
    val t = LocalSiphon.current
    val active by Music.active.collectAsState()
    if (!active) return
    val player = Music.player
    val queue by player.tracks.collectAsState()
    val index by player.current.collectAsState()
    val paused by player.paused.collectAsState()
    val position by player.positionSeconds.collectAsState()
    val duration by player.durationSeconds.collectAsState()
    val track = queue.getOrNull(index) ?: return
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(t.surface2).clickable { expanded = true }) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Poster(track.artwork, title = track.album ?: track.title, ratio = 1f, modifier = Modifier.size(42.dp), corner = 6.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist ?: "", color = t.text3, fontSize = 12.sp, maxLines = 1)
            }
            IconButton(onClick = { player.togglePause() }) {
                Icon(if (paused) Icons.Filled.PlayArrow else SiphonIcons.Pause, if (paused) "Play" else "Pause", tint = t.text)
            }
            IconButton(onClick = { player.next() }, enabled = index + 1 < queue.size) { Icon(SiphonIcons.SkipNext, "Next track", tint = t.text2) }
        }
        Box(Modifier.fillMaxWidth(if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f).height(2.dp).background(t.accent))
    }
    if (expanded) NowPlayingSheet { expanded = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingSheet(onDismiss: () -> Unit) {
    val t = LocalSiphon.current
    val player = Music.player
    val queue by player.tracks.collectAsState()
    val index by player.current.collectAsState()
    val paused by player.paused.collectAsState()
    val position by player.positionSeconds.collectAsState()
    val duration by player.durationSeconds.collectAsState()
    val lyrics by player.lyrics.collectAsState()
    var scrub by remember { mutableStateOf<Float?>(null) }
    var tab by remember { mutableStateOf("lyrics") }
    val track = queue.getOrNull(index)
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = t.bg) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (track == null) { EmptyState("Nothing playing", "Pick an album or a playlist to listen to."); return@Column }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Poster(track.artwork, title = track.album ?: track.title, ratio = 1f, modifier = Modifier.size(96.dp), corner = 12.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(track.title, style = displayStyle(20), color = t.text, maxLines = 2)
                    Text(listOfNotNull(track.artist, track.album).joinToString(" · "), color = t.text2, fontSize = 13.sp, maxLines = 2)
                    if (track.offline) Text("Downloaded", color = t.accent, fontSize = 12.sp)
                }
            }
            Slider(value = scrub ?: position.toFloat(), onValueChange = { scrub = it }, onValueChangeFinished = { scrub?.let { player.seekTo(it.toDouble()) }; scrub = null },
                valueRange = 0f..maxOf(1f, duration.toFloat()),
                colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent, inactiveTrackColor = t.surface3))
            Row {
                Text(Format.clock(scrub?.toDouble() ?: position), color = t.text3, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                Text("-" + Format.clock(maxOf(0.0, duration - (scrub?.toDouble() ?: position))), color = t.text3, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { player.previous() }) { Icon(SiphonIcons.SkipPrevious, "Previous track", tint = t.text, modifier = Modifier.size(32.dp)) }
                IconButton(onClick = { player.togglePause() }, modifier = Modifier.size(64.dp)) {
                    Icon(if (paused) Icons.Filled.PlayArrow else SiphonIcons.Pause, if (paused) "Play" else "Pause", tint = t.text, modifier = Modifier.size(52.dp))
                }
                IconButton(onClick = { player.next() }, enabled = index + 1 < queue.size) { Icon(SiphonIcons.SkipNext, "Next track", tint = t.text, modifier = Modifier.size(32.dp)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("lyrics" to "Lyrics", "queue" to "Up next").forEach { (k, v) ->
                    Text(v, color = if (tab == k) t.onAccent else t.text2, fontSize = 13.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (tab == k) t.accent else t.surface2).clickable { tab = k }.padding(horizontal = 14.dp, vertical = 7.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                if (tab == "queue") {
                    MusicQueueList(queue, index, onJump = { player.jump(it) }, onMove = { f, to -> player.move(f, to) })
                } else {
                    val l = lyrics
                    when {
                        l != null && l.synced.isNotEmpty() -> {
                            val now = LyricsParser.index(l.synced, (position * 1000).toLong())
                            val list = rememberLazyListState()
                            LaunchedEffect(now) { if (now > 2) list.animateScrollToItem(now - 2) }
                            LazyColumn(state = list) {
                                itemsIndexed(l.synced) { i, line ->
                                    Text(line.text.ifEmpty { "♪" }, color = if (i == now) t.text else t.text3, fontSize = 18.sp,
                                        fontWeight = if (i == now) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.fillMaxWidth().clickable { player.seekTo(line.ms / 1000.0) }.padding(vertical = 7.dp))
                                }
                            }
                        }
                        l != null && l.plain.isNotEmpty() -> LazyColumn { itemsIndexed(l.plain) { _, line -> Text(line, color = t.text2, modifier = Modifier.padding(vertical = 3.dp)) } }
                        else -> Text("No lyrics for this track.", color = t.text3)
                    }
                }
            }
        }
    }
}

// MARK: - Downloads

/** Downloaded tracks gathered by album, for the Music part of Downloads. */
data class OfflineAlbum(val key: String, val title: String, val artist: String?, val tracks: List<DownloadRecord>)

fun offlineAlbums(records: List<DownloadRecord>): List<OfflineAlbum> =
    records.filter { it.isTrack && it.state == DownloadState.READY }
        .groupBy { it.albumRatingKey ?: it.albumTitle ?: it.showTitle ?: it.id }
        .map { (k, recs) ->
            val sorted = recs.sortedWith(compareBy({ it.seasonIndex ?: 0 }, { it.episodeIndex ?: 0 }, { it.title }))
            OfflineAlbum(k, sorted.first().albumTitle ?: "Unknown album", sorted.first().showTitle, sorted)
        }
        .sortedWith(compareBy({ it.artist ?: "" }, { it.title }))

@Composable
fun OfflineAlbumRow(album: OfflineAlbum, onRemove: () -> Unit) {
    val t = LocalSiphon.current
    val downloads = SiphonApp.instance.downloads
    val cover = album.tracks.firstOrNull { it.posterFile != null }
    Row(Modifier.fillMaxWidth().card(t, 12.dp).clickable { Music.play(album.tracks.map { MusicTrack.make(it) }) }, verticalAlignment = Alignment.CenterVertically) {
        Poster(null, cover?.posterFile?.let { File(downloads.dir(cover), it) }, album.title, 1f, Modifier.size(46.dp), 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(album.title, color = t.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(album.artist, "${album.tracks.size} tracks", Format.bytes(album.tracks.sumOf { it.bytesDone })).joinToString(" · "),
                color = t.text3, fontSize = 12.sp, maxLines = 1)
        }
        Text("Remove", color = t.danger, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onRemove).padding(8.dp))
    }
}


/** Up next: tap to jump, long-press and drag to reorder. */
@androidx.compose.runtime.Composable
private fun MusicQueueList(queue: List<MusicTrack>, index: Int, onJump: (Int) -> Unit, onMove: (Int, Int) -> Unit) {
    val t = LocalSiphon.current
    val rowHeight = 40.dp
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { rowHeight.toPx() }
    var dragging by remember { mutableStateOf(-1) }
    var offset by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Long-press and drag to reorder", color = t.text3, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        queue.forEachIndexed { i, q ->
            val target = if (dragging >= 0) (dragging + (offset / px).roundToInt()).coerceIn(0, queue.lastIndex) else -1
            val shift = when {
                dragging < 0 || i == dragging -> 0f
                i in (dragging + 1)..target -> -px
                i in target until dragging -> px
                else -> 0f
            }
            Row(Modifier.fillMaxWidth().height(rowHeight)
                .offset { androidx.compose.ui.unit.IntOffset(0, (if (i == dragging) offset else shift).roundToInt()) }
                .background(if (i == dragging) t.surface3 else androidx.compose.ui.graphics.Color.Transparent)
                .pointerInput(i, queue.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragging = i; offset = 0f },
                        onDragEnd = {
                            val to = (dragging + (offset / px).roundToInt()).coerceIn(0, queue.lastIndex)
                            if (dragging >= 0 && to != dragging) onMove(dragging, to)
                            dragging = -1; offset = 0f
                        },
                        onDragCancel = { dragging = -1; offset = 0f },
                        onDrag = { change, amount -> change.consume(); offset += amount.y })
                }
                .clickable { onJump(i) }, verticalAlignment = Alignment.CenterVertically) {
                Text("≡", color = t.text3, modifier = Modifier.padding(end = 10.dp))
                Text(q.title, color = if (i == index) t.accent else t.text, maxLines = 1, modifier = Modifier.weight(1f))
                if (q.offline) Text("✓", color = t.accent)
            }
        }
    }
}
