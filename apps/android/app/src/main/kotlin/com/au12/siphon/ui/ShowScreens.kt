package com.au12.siphon.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.DeviceMarks
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DeviceLibrary
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.KeepRule
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexRole
import com.au12.siphon.core.ShowPack
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.Spec
import com.au12.siphon.player.PlayQueue
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A page with a picture across its top, fading into it, with the title over its foot. The way back floats over the
 * picture, and becomes an ordinary bar once the picture has scrolled away.
 */
@Composable
fun HeroPage(nav: Nav, title: String, art: String?, meta: List<String>, file: File? = null, poster: String? = null, content: LazyListScope.() -> Unit) {
    val t = LocalSiphon.current
    val list = rememberLazyListState()
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(key = "hero") {
                Box(Modifier.fillMaxWidth().height(if (isWide()) 380.dp else 300.dp).background(t.surface)) {
                    // The poster stands in where the wide picture was never saved: every poster is kept for offline.
                    if (file == null && poster != null && poster != art) Picture(SiphonApp.instance.session.poster(poster), null, Modifier.fillMaxSize())
                    Picture(SiphonApp.instance.session.backdrop(art), file, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to t.bg.copy(alpha = 0.35f), 0.3f to t.bg.copy(alpha = 0f), 0.72f to t.bg.copy(alpha = 0.75f), 1f to t.bg)))
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = margin()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(title, style = displayStyle(if (isWide()) 42 else 31), lineHeight = if (isWide()) 46.sp else 35.sp, color = t.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() })
                        if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = t.text2, fontSize = 14.sp)
                    }
                }
            }
            content()
        }
        if (away) TopBar(title, onBack = { nav.pop() })
        else IconButton(onClick = { nav.pop() }, Modifier.statusBarsPadding().padding(6.dp).clip(CircleShape).background(t.bg.copy(alpha = 0.6f))) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = t.text)
        }
    }
}

/**
 * A show, whole: every season and episode the server has. What's on this device has a green check; offline, the rest
 * is greyed out but still there.
 */
@Composable
fun ShowScreen(nav: Nav, item: PlexMetadata, seasonKey: String?, seasonIndex: Int?) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val changes by app.library.changes.collectAsState()
    val rules by app.rules.rules.collectAsState()
    val reach = LocalReach.current
    val scope = rememberCoroutineScope()
    val showKey = if (item.type == "season") item.parentRatingKey ?: item.ratingKey else item.ratingKey
    val memory = "show|${state.scope}|$showKey"
    var pack by remember(memory) { mutableStateOf(ScreenMemory.get<ShowPack>(memory)) }
    var season by rememberSaveable(showKey) { mutableStateOf<Int?>(null) }
    var looked by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var keeping by remember { mutableStateOf(false) }
    var whole by rememberSaveable { mutableStateOf(false) }

    /** The copy on this device, which already has the downloads in it. */
    suspend fun read() {
        val p = app.library.show(showKey)
        looked = true
        if (p == null) return
        pack = p
        ScreenMemory.put(memory, p)
        if (season == null || p.seasons.none { it.index == season }) {
            val near = if (state.isOnline) null else p.episodes.filter { app.library.marks.value.of(state.server?.id, it.ratingKey) == DeviceMarks.Mark.READY }.mapTo(HashSet()) { it.ratingKey }
            season = seasonIndex ?: (if (item.type == "season") item.index else null) ?: seasonKey?.let { k -> p.seasons.firstOrNull { it.ratingKey == k }?.index }
                ?: p.nextUp(near)?.parentIndex ?: p.seasons.firstOrNull()?.index
        }
    }
    suspend fun refresh() {
        read()
        if (!state.isOnline) return
        try { app.library.syncShow(showKey); error = null; read() } catch (e: CancellationException) { throw e } catch (e: Exception) { if (pack == null) error = e.message ?: "The server didn't answer." }
    }
    LaunchedEffect(state.readKey, changes) { refresh() }
    LaunchedEffect(reach.marks) { read() }

    // The show itself: from the saved copy, or what the list that led here knew.
    val info = pack?.show ?: if (item.type == "season") PlexMetadata(ratingKey = showKey, type = "show", title = item.parentTitle ?: item.title, thumb = item.parentThumb, art = item.art) else item
    val ready = remember(pack, reach) { pack?.episodes?.filter { reach.isReady(it) }?.mapTo(HashSet()) { it.ratingKey } ?: HashSet() }
    val episodes = remember(pack, season) { pack?.episodesIn(season) ?: emptyList() }
    val seasons = pack?.seasons?.count { (it.index ?: 1) != 0 } ?: info.childCount ?: 0
    val total = pack?.episodes?.size ?: info.leafCount ?: 0
    val rule = rules.firstOrNull { it.serverId == state.server?.id && it.ratingKey == showKey }

    HeroPage(nav, info.title, info.art ?: info.thumb, listOfNotNull(info.year?.toString(), if (seasons > 0) "$seasons season${if (seasons == 1) "" else "s"}" else null,
        if (total > 0) "$total episode${if (total == 1) "" else "s"}" else null, info.contentRating), Act.saved(info) { it.backdropFile }, info.thumb) {
        val p = pack
        item(key = "about") {
            Column(Modifier.padding(horizontal = margin()).widthIn(max = 1000.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!state.isOnline) Notice(if (state.link is Session.Link.Offline) "Offline" else "Connecting",
                    if (ready.isEmpty()) "No episodes are on this device." else "${ready.size} of $total episodes ${if (ready.size == 1) "is" else "are"} on this device.")
                p?.nextUp(if (state.isOnline) null else ready)?.let { next -> ShowActions(p, info, season, episodes, next, rule, { keeping = true }) }
                info.summary?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = t.text2, fontSize = 14.sp, lineHeight = 21.sp, maxLines = if (whole) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { whole = !whole }.animateContentSize())
                }
            }
        }
        if (p != null) {
            if (p.seasons.size > 1) item(key = "seasons") { SeasonCards(p, season, ready) { season = it } }
            items(episodes, key = { it.ratingKey }) { ep -> EpisodeRow(nav, ep) }
        } else item(key = "none") {
            when {
                looked && state.link is Session.Link.Offline -> EmptyState("Episodes aren't saved yet", "Open this show once with a connection and its whole list stays on this device.", icon = SiphonIcons.Tv)
                error != null -> EmptyState("Couldn't load the episodes", error ?: "", icon = Icons.Filled.Warning, button = "Try again") { scope.launch { refresh() } }
                else -> Loading()
            }
        }
    }
    if (keeping) KeepSheet(showKey, info.title, info.thumb) { keeping = false }
}

@Composable
private fun ShowActions(pack: ShowPack, info: PlexMetadata, season: Int?, episodes: List<PlexMetadata>, next: PlexMetadata, rule: KeepRule?, keep: () -> Unit) {
    val context = LocalContext.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val reach = LocalReach.current
    var queue by remember { mutableStateOf(false) }
    var download by remember { mutableStateOf(false) }
    val current = pack.seasons.firstOrNull { it.index == season }?.takeIf { pack.seasons.size > 1 }
    val label = "S${next.parentIndex ?: 1} E${next.index ?: 1}"
    val play = when {
        next.progress != null && !next.isWatched -> "Resume $label"
        pack.episodes.all { it.isWatched } -> "Play again"
        else -> "Play $label"
    }
    val missing = episodes.filter { reach.mark(it) == null }
    val unwatched = pack.episodes.filter { !it.isWatched && (it.parentIndex ?: 1) != 0 && reach.mark(it) == null }
    val done = (if (current == null) pack.episodes else episodes).let { l -> l.isNotEmpty() && l.all { it.isWatched } }

    val main: @Composable (Modifier) -> Unit = { m -> PrimaryButton(play, m, icon = Icons.Filled.PlayArrow, wide = !isWide()) { Act.play(context, next) } }
    val queueButton: @Composable () -> Unit = {
        Box {
            SecondaryButton("Queue", icon = SiphonIcons.QueueAdd) { queue = true }
            Menu(queue, { queue = false }) {
                fun add(m: PlexMetadata, s: PlayQueue.Scope, shuffle: Boolean = false, next: Boolean = false) { queue = false; Act.queue(m, s, shuffle, next) }
                if (current != null) {
                    MenuTitle(current.title)
                    MenuItem("Add season to queue", SiphonIcons.QueueAdd) { add(current, PlayQueue.Scope.SEASON) }
                    MenuItem("Play season next", SiphonIcons.Queue) { add(current, PlayQueue.Scope.SEASON, next = true) }
                    MenuItem("Shuffle season into queue", SiphonIcons.Shuffle) { add(current, PlayQueue.Scope.SEASON, shuffle = true) }
                    HorizontalDivider(color = LocalSiphon.current.line)
                }
                MenuTitle(info.title)
                MenuItem("Add show to queue", SiphonIcons.QueueAdd) { add(info, PlayQueue.Scope.SHOW) }
                MenuItem("Shuffle show into queue", SiphonIcons.Shuffle) { add(info, PlayQueue.Scope.SHOW, shuffle = true) }
            }
        }
    }
    val shuffle: @Composable (String) -> Unit = { text -> SecondaryButton(text, icon = SiphonIcons.Shuffle) { Act.shuffle(context, info) } }
    val rest: @Composable () -> Unit = {
        Box {
            val all = missing.isEmpty() && episodes.isNotEmpty()
            SecondaryButton(if (all) "Season downloaded" else "Download", enabled = state.isOnline && state.downloadsAllowed && (missing.isNotEmpty() || unwatched.isNotEmpty()),
                icon = if (all) Icons.Filled.Check else SiphonIcons.Download) { download = true }
            Menu(download, { download = false }) {
                fun get(list: List<PlexMetadata>) { download = false; DownloadSheet.open(list) }
                if (missing.isNotEmpty()) MenuItem("This season (${missing.size} episode${if (missing.size == 1) "" else "s"})", SiphonIcons.Collections) { get(missing) }
                if (unwatched.size > 1) MenuItem("Next ${minOf(5, unwatched.size)} unwatched", SiphonIcons.SkipNext) { get(unwatched.take(5)) }
                if (unwatched.size > 5) MenuItem("All ${unwatched.size} unwatched", SiphonIcons.Download) { get(unwatched) }
            }
        }
        SecondaryButton(rule?.let { if (it.limit == 0) "Keeping all unwatched" else "Keeping next ${it.limit}" } ?: "Keep downloaded",
            enabled = rule != null || (state.isOnline && state.downloadsAllowed), icon = SiphonIcons.Drop) { keep() }
        SecondaryButton(if (done) "Mark unwatched" else "Mark watched", enabled = state.isOnline, icon = SiphonIcons.Eye) { Act.setWatched(current ?: info, !done) }
    }
    if (isWide()) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { main(Modifier); queueButton(); shuffle("Shuffle"); rest() }
    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { main(Modifier.weight(1f)); queueButton(); shuffle("") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { rest() }
    }
}

@Composable
private fun SeasonCards(pack: ShowPack, season: Int?, ready: Set<String>, pick: (Int?) -> Unit) {
    val t = LocalSiphon.current
    val online = LocalReach.current.online
    val row = rememberLazyListState()
    LaunchedEffect(season != null) { pack.seasons.indexOfFirst { it.index == season }.takeIf { it > 0 }?.let { row.scrollToItem(maxOf(0, it - 1)) } }
    LazyRow(state = row, contentPadding = PaddingValues(horizontal = margin()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(pack.seasons, key = { it.ratingKey }) { s ->
            val eps = pack.episodesIn(s.index)
            val here = eps.count { it.ratingKey in ready }
            val left = eps.count { !it.isWatched }
            val on = s.index == season
            val shape = RoundedCornerShape(t.radius)
            Column(Modifier.widthIn(min = 110.dp).clip(shape).background(if (on) t.surface2 else t.surface).border(if (on) 2.dp else 1.dp, if (on) t.accent else t.line, shape)
                .clickable(role = Role.Tab) { pick(s.index) }.semantics { selected = on }.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.title, color = if (!online && here == 0) t.text3 else t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(if (here > 0) "$here of ${eps.size} here" else if (!online) "None here" else if (left == 0) "Watched" else "$left to watch",
                    color = if (here > 0) t.success else t.text3, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

/** One episode: its picture and length, whether it's here, and buttons to play or download it. The row opens its page. */
@Composable
private fun EpisodeRow(nav: Nav, ep: PlexMetadata) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val reach = LocalReach.current
    val mark = reach.mark(ep)
    val near = reach.near(ep)
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().tapOrHold({ nav.push(Screen.Detail(ep)) }) { menu = true }.padding(horizontal = margin()), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(if (isWide()) 168.dp else 116.dp)) {
            Poster(app.session.still(ep.thumb), Act.saved(ep) { it.backdropFile }, ep.episodeLabel ?: "", 16f / 9f, corner = 8.dp, near = near)
            ep.progress?.takeIf { !ep.isWatched }?.let { ThinBar(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
            ItemMenu(nav, ep, menu, { menu = false }, showNavigation = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${ep.index?.let { "$it. " } ?: ""}${ep.title}", color = if (near) t.text else t.text3, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(ep.timeLabel, if (ep.isWatched) "Watched" else null, when (mark) {
                DeviceMarks.Mark.WORKING -> "Downloading"
                DeviceMarks.Mark.PAUSED -> "Paused"
                DeviceMarks.Mark.FAILED -> "Download failed"
                DeviceMarks.Mark.READY -> null
                null -> if (reach.online) null else "Not downloaded"
            }).joinToString(" · "), color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (isWide()) ep.summary?.takeIf { it.isNotBlank() }?.let { Text(it, color = if (near) t.text2 else t.text3, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.width(8.dp))
        if (mark != null) DeviceBadge(ep.ratingKey)
        else if (reach.online && state.downloadsAllowed) RoundButton(SiphonIcons.Download, "Download ${ep.title}", size = 38.dp) { DownloadSheet.open(listOf(ep)) }
        if (near) { Spacer(Modifier.width(8.dp)); RoundButton(Icons.Filled.PlayArrow, "${if (ep.progress == null) "Play" else "Resume"} ${ep.title}", size = 38.dp) { Act.play(context, ep) } }
    }
}

// MARK: - A movie or an episode

/** Play it, download it, queue it, and everything Plex knows about it. */
@Composable
fun DetailScreen(nav: Nav, item: PlexMetadata) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val changes by app.library.changes.collectAsState()
    val records by app.downloads.records.collectAsState()
    val queue by PlayQueue.items.collectAsState()
    val memory = "detail|${state.scope}|${item.ratingKey}"
    var full by remember(memory) { mutableStateOf(ScreenMemory.get<PlexMetadata>(memory)) }
    LaunchedEffect(state.readKey, changes) {
        val library = state.library ?: return@LaunchedEffect
        try { cacheFirst(library, { metadata(item.ratingKey) }) { full = it; ScreenMemory.put(memory, it) } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { app.session.readFailed(e) }
    }
    val record = state.server?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s.id, item.ratingKey) } }
    val ready = record?.state == DownloadState.READY
    val m = DeviceLibrary.withWatchState(full ?: item, record)
    val episode = m.type == "episode"
    val queued = queue.any { it.serverId == state.server?.id && it.ratingKey == m.ratingKey }
    var menu by remember { mutableStateOf(false) }

    HeroPage(nav, m.title, if (episode) m.thumb ?: m.grandparentArt else m.art ?: m.thumb, listOfNotNull(if (episode) m.episodeLabel else m.year?.toString(), m.contentRating,
        m.duration?.let { Format.duration(it) }, if (m.isWatched) "Watched" else null), Act.saved(m) { it.backdropFile }, if (episode) m.grandparentThumb else m.thumb) {
        item(key = "body") {
            Column(Modifier.padding(horizontal = margin()).widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (episode) ShowBreadcrumb(nav, m)
                if (state.link is Session.Link.Offline && !ready) Notice("Not on this device", "It can play again when your server is in reach.")
                val more: @Composable () -> Unit = {
                    Box {
                        SecondaryButton(if (queued) "In your queue" else "Queue", icon = if (queued) Icons.Filled.Check else SiphonIcons.QueueAdd) { menu = true }
                        Menu(menu, { menu = false }) {
                            MenuItem("Play next", SiphonIcons.Queue) { menu = false; Act.queue(m, next = true) }
                            MenuItem("Add to queue", SiphonIcons.QueueAdd) { menu = false; Act.queue(m) }
                        }
                    }
                    SecondaryButton(if (m.isWatched) "Mark unwatched" else "Mark watched", enabled = state.isOnline || record != null, icon = SiphonIcons.Eye) { Act.setWatched(m, !m.isWatched) }
                }
                val play: @Composable (Modifier) -> Unit = { mod ->
                    PrimaryButton(if (m.progress != null && !m.isWatched) "Resume" else "Play", mod, enabled = ready || state.isOnline, icon = Icons.Filled.PlayArrow, wide = !isWide()) { Act.play(context, m) }
                    if (record == null) SecondaryButton("Download", enabled = state.isOnline && state.downloadsAllowed, icon = SiphonIcons.Download) { DownloadSheet.open(listOf(full ?: item)) }
                }
                if (isWide()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { play(Modifier); more() }
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { play(Modifier.weight(1f)) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { more() }
                }
                m.progress?.takeIf { !m.isWatched }?.let { p ->
                    Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { ThinBar(p); m.timeLabel?.let { Text(it, color = t.text3, fontSize = 12.sp) } }
                }
                if (record != null) StatusCard(record)
                if (state.isOnline && !state.downloadsAllowed && record == null) Banner("The owner of ${state.server?.name ?: "this server"} hasn't allowed downloads for your account.", "error")
                m.summary?.takeIf { it.isNotBlank() }?.let { Text(it, color = t.text2, fontSize = 15.sp, lineHeight = 23.sp) }
                if (full != null) RatingRow(m)
                Facts(m)
                full?.let { f -> f.sourceMedia(f.bestMediaIndex)?.let { TechCard(it, f.media.size) } }
                if (record != null && ready) FileCard(record)
            }
        }
        if (m.roles.isNotEmpty()) item(key = "cast") { Cast(m.roles) }
    }
}

@Composable
private fun Facts(m: PlexMetadata) {
    val t = LocalSiphon.current
    val rows = listOf("Genre" to m.genres.take(4).joinToString(", "), "Directed by" to m.directors.take(3).joinToString(", "), "Studio" to (m.studio ?: "")).filter { it.second.isNotEmpty() }
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        rows.forEach { (k, v) -> Row { Text(k, color = t.text3, fontSize = 14.sp, modifier = Modifier.width(100.dp)); Text(v, color = t.text, fontSize = 14.sp) } }
    }
}

@Composable
private fun Cast(roles: List<PlexRole>) {
    val t = LocalSiphon.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Cast", Modifier.padding(horizontal = margin()))
        LazyRow(contentPadding = PaddingValues(horizontal = margin()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(roles.take(20)) { _, r ->
                Column(Modifier.width(92.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Poster(SiphonApp.instance.session.cover(r.thumb), title = (r.tag ?: "?").take(1), ratio = 1f, modifier = Modifier.width(76.dp), corner = 40.dp)
                    Text(r.tag ?: "", color = t.text, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center)
                    Text(r.role ?: "", color = t.text3, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
fun TechCard(source: SourceMedia, versions: Int = 1) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().card(t, 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (versions > 1) "On the server · $versions versions, pick one when downloading" else "On the server", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            source.video?.let { v -> Pill(v.resolutionLabel); Format.hdr(v.hdr)?.let { Pill(it, t.accent) }; Pill(Format.codec(v.codec)) }
            source.defaultAudio?.let { a -> Pill("${Format.codec(a.codec)} ${Format.channels(a.channels ?: 2)}") }
            Pill(source.container.uppercase())
            source.sizeBytes?.let { Pill(Format.bytes(it)) }
        }
    }
}

/** Where a download stands, with the actions that fit: pause, retry, open elsewhere, remove. */
@Composable
fun StatusCard(r: DownloadRecord, onRemoved: () -> Unit = {}) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val engine = SiphonApp.instance.downloads
    val live by engine.live.collectAsState()
    val holds by engine.holds.collectAsState()
    val held = holds[r.id]?.takeIf { r.state == DownloadState.QUEUED || r.state == DownloadState.DOWNLOADING }
    val done = minOf(r.bytesTotal, r.bytesDone + (live[r.id] ?: 0))
    val fraction = if (r.bytesTotal > 0) done.toDouble() / r.bytesTotal else 0.0
    val ready = r.state == DownloadState.READY
    val failed = r.state == DownloadState.FAILED
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().card(t, 14.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ready) Icons.Filled.CheckCircle else if (failed) Icons.Filled.Warning else SiphonIcons.Download, null, tint = if (ready) t.success else if (failed) t.danger else t.accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (ready) "On this device" else if (failed) "Download failed" else "Downloading", color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(if (ready) "${Spec.presets.firstOrNull { it.id == r.presetId }?.name ?: r.presetId} · ${Format.bytes(r.bytesTotal)} · checked to play"
                    else if (held != null) engine.status(r) else statusLine(r, fraction, done), color = if (failed) t.danger else t.text2, fontSize = 13.sp, lineHeight = 18.sp)
            }
            if (ready) IconButton(onClick = { openElsewhere(context, r) }) { Icon(Icons.Filled.Share, "Open in another app", tint = t.text2) }
        }
        if (!ready) RecordProgress(r, fraction.toFloat(), 7.dp)
        if (r.ruleId != null) Text("Kept downloaded by a show you follow", color = t.text3, fontSize = 12.sp)
        if (confirm) {
            Text("${Format.bytes(r.bytesDone)} will be freed. It stays on ${r.serverName}.", color = t.text2, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("Remove download", tint = t.danger) { confirm = false; scope.launch { engine.remove(r.id); onRemoved() } }
                SecondaryButton("Keep") { confirm = false }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                held != null -> SecondaryButton("Download now") { engine.downloadNow(r.id) }
                failed -> SecondaryButton("Try again", icon = Icons.Filled.Refresh) { engine.retry(r.id) }
                r.state == DownloadState.PAUSED -> SecondaryButton("Resume", icon = Icons.Filled.PlayArrow) { engine.resume(r.id) }
                r.state.isActive && r.state != DownloadState.VERIFYING -> SecondaryButton("Pause", icon = SiphonIcons.Pause) { engine.pause(r.id) }
            }
            SecondaryButton("Remove", icon = Icons.Filled.Delete) { confirm = true }
        }
    }
}

/** What a download is made of: the file, the player it's for and how its check went. */
@Composable
fun FileCard(r: DownloadRecord) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().card(t, 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Downloaded file", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(Format.detail(r.plan, r.source), color = t.text2, fontSize = 13.sp)
        Text("Plays in ${if (r.engine == "native") "the built-in player" else "mpv"}", color = t.text2, fontSize = 13.sp)
        r.verify?.let { Text(it.detail, color = if (it.ok) t.success else t.danger, fontSize = 13.sp) }
    }
}
