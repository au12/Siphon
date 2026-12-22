package com.au12.siphon.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.au12.siphon.AppLog
import com.au12.siphon.Demo
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.core.TrackerKind
import com.au12.siphon.core.TrackerToken
import com.au12.siphon.music.Music
import com.au12.siphon.music.MusicDownloads
import com.au12.siphon.music.MusicTrack
import com.au12.siphon.player.PlayQueue
import com.au12.siphon.player.PlayerActivity
import com.au12.siphon.trackers.TrackerSync
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val nav: Nav by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = SiphonApp.instance
        if (Demo.fromIntent(intent, app.prefs)) {
            app.prefs.set("debugLog", true)
            if (Demo.signInForm) app.signOut()
            app.scope.launch {
                app.session.ensureDemoSignIn()
                if (Demo.trackers) {
                    val sync = TrackerSync
                    for (kind in listOf(TrackerKind.TRAKT, TrackerKind.SIMKL)) {
                        runCatching { sync.waitForApproval(kind, sync.client.startDevice(kind)) }
                    }
                    sync.save(com.au12.siphon.core.TrackerToken("anilist-token"), TrackerKind.ANILIST)
                    runCatching { sync.save(sync.client.malExchange("mock-code", "demo"), TrackerKind.MAL) }
                    AppLog.info("Demo: trackers connected: ${TrackerKind.entries.filter { sync.connected(it) }.joinToString { it.title }}")
                }
                if (Demo.queue) Demo.queueSamples(app)
                if (Demo.rule) Demo.keepShow(app)
                if (Demo.music && app.waitForConnection()) {
                    val st = app.session.state.value
                    val c = st.client
                    val album = runCatching { c?.music("3", 9, 0, 5)?.first?.firstOrNull() }.getOrNull()
                    val tracks = album?.let { a -> runCatching { c?.children(a.ratingKey) }.getOrNull() } ?: emptyList()
                    if (tracks.isEmpty() || st.server == null) AppLog.error("Demo: no music to play")
                    else {
                        val added = com.au12.siphon.music.MusicDownloads.add(tracks)
                        AppLog.info("Demo: playing ${album?.title} ($added tracks queued for download)")
                        com.au12.siphon.music.Music.play(tracks.mapNotNull { com.au12.siphon.music.MusicTrack.make(it, st.server!!.id, c) })
                    }
                }
                if (Demo.playQueue && app.waitForConnection()) {
                    // End-to-end runs: queue two movies, one more to play next and a shuffled season; then play it.
                    val st = app.session.state.value
                    val c = st.client
                    val movies = runCatching { c?.items("1", 0, 5)?.first }.getOrNull() ?: emptyList()
                    val show = runCatching { c?.items("2", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == "Kitchen Physics" }
                    val season = show?.let { sh -> runCatching { c?.children(sh.ratingKey) }.getOrNull()?.firstOrNull { it.type == "season" } }
                    if (movies.size < 3 || season == null) AppLog.error("Demo: nothing to queue")
                    else {
                        val q = PlayQueue
                        q.clear()
                        movies.take(2).forEach { q.add(it, PlayQueue.Scope.ITEMS) }
                        val n = q.add(season, PlayQueue.Scope.SEASON, shuffle = true)
                        q.add(movies[2], PlayQueue.Scope.ITEMS, next = true)
                        AppLog.info("Demo: queue has ${q.items.value.size} ($n shuffled episodes): ${q.items.value.joinToString(" | ") { it.displayTitle }}")
                        kotlinx.coroutines.delay(8000)
                        q.playAll(this@MainActivity)
                        AppLog.info("Demo: playing the queue, ${q.items.value.size} left")
                    }
                }
                Demo.stream?.let { title ->
                    if (app.waitForConnection()) {
                        val st = app.session.state.value
                        val movie = runCatching { st.client?.items("1", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == title }
                        if (movie != null && st.server != null) PlayerActivity.stream(this@MainActivity, st.server!!.id, movie.ratingKey, quality = Demo.streamQuality)
                        else AppLog.error("Demo: nothing to stream")
                    }
                }
                Demo.play?.let { which ->
                    // End-to-end runs: open a ready download in the player ("native", "mpv", "any", or "episode": one
                    // with a downloaded next episode).
                    fun pick(r: DownloadRecord) = r.state == DownloadState.READY && when (which) {
                        "any" -> true
                        "episode" -> app.downloads.nextEpisode(r) != null
                        else -> r.engine == which
                    }
                    repeat(60) { if (app.downloads.records.value.none(::pick)) kotlinx.coroutines.delay(500) }
                    app.downloads.records.value.filter(::pick).minByOrNull { (it.seasonIndex ?: 0) * 10_000 + (it.episodeIndex ?: 0) }
                        ?.let { PlayerActivity.start(this@MainActivity, it.id) }
                }
            }
        }
        Links.take(intent)
        setContent { SiphonTheme { Root(nav) } }
    }

    /** Ask once for notifications so the download progress shows (Android 13+). */
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Links.take(intent)
    }
}

@Composable
fun Root(nav: Nav) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    LaunchedEffect(state.phase) { if (state.phase == Session.Phase.SIGNED_OUT) nav.reset() }
    Box(Modifier.fillMaxSize().background(t.bg)) {
        AnimatedContent(state.phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") { phase ->
            when (phase) {
                Session.Phase.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BrandMark(72.dp) }
                Session.Phase.SIGNED_OUT -> SignInScreen()
                Session.Phase.SIGNED_IN -> MainScreen(nav)
            }
        }
    }
}

/** The app's frame: five tabs along the foot of a phone, a sidebar that's always there on a tablet. */
@Composable
fun MainScreen(nav: Nav) {
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val marks by app.library.marks.collectAsState()
    val sheet by DownloadSheet.items.collectAsState()
    val saved = rememberSaveableStateHolder()
    nav.onForget = { saved.removeState(it) }
    var demoKeep by remember { mutableStateOf<PlexMetadata?>(null) }
    val linkTab by Links.tab.collectAsState()
    LaunchedEffect(linkTab) { linkTab?.let { nav.select(it); Links.tab.value = null } }
    val linkTheme by Links.theme.collectAsState()
    LaunchedEffect(linkTheme) { linkTheme?.let { nav.push(Screen.ThemeImport(it)); Links.theme.value = null } }
    LaunchedEffect(Unit) { openDemoScreen(nav) { demoKeep = it } }
    BackHandler(enabled = nav.canPop || nav.tab != "home") { nav.pop() }

    val reach = remember(state.isOnline, state.server?.id, marks) { Reach(state.isOnline, state.server?.id, marks) }
    CompositionLocalProvider(LocalNav provides nav, LocalReach provides reach) {
        val pages: @Composable () -> Unit = {
            AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { entry ->
                saved.SaveableStateProvider(entry.id) { Page(nav, entry.screen) }
            }
        }
        if (isWide()) Row(Modifier.fillMaxSize()) {
            Sidebar(nav)
            Column(Modifier.weight(1f).navigationBarsPadding()) { Box(Modifier.weight(1f)) { pages() }; NowPlayingBar() }
        } else Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { pages() }
            NowPlayingBar()
            TabBar(nav)
        }
        sheet?.let { QualitySheet(it) { DownloadSheet.items.value = null } }
        demoKeep?.let { show -> KeepSheet(show.ratingKey, show.title, show.thumb) { demoKeep = null } }
    }
}

@Composable
private fun Page(nav: Nav, screen: Screen) {
    when (screen) {
        Screen.Home -> HomeScreen(nav)
        Screen.LibraryHome -> LibraryHomeScreen(nav)
        Screen.Search -> SearchScreen(nav)
        Screen.Downloads -> DownloadsScreen(nav)
        Screen.Queue -> QueueScreen(nav)
        Screen.Settings -> SettingsScreen(nav)
        is Screen.SettingsPage -> SettingsPageScreen(nav, screen.page)
        Screen.SignInAgain -> SignInScreen { nav.pop() }
        is Screen.Library -> LibraryScreen(nav, screen.section)
        Screen.Collections -> CollectionsScreen(nav)
        Screen.Playlists -> PlaylistsScreen(nav)
        Screen.OnDevice -> OnDeviceScreen(nav)
        is Screen.Hub -> HubScreen(nav, screen.hub)
        is Screen.Collection -> TitlesScreen(nav, screen.item)
        is Screen.Playlist -> TitlesScreen(nav, screen.item)
        is Screen.Artist -> ArtistScreen(nav, screen.item)
        is Screen.TrackList -> TrackListScreen(nav, screen.item)
        is Screen.Show -> ShowScreen(nav, screen.show, screen.season, screen.seasonIndex)
        is Screen.Detail -> DetailScreen(nav, screen.item)
        is Screen.DownloadDetail -> DownloadDetailScreen(nav, screen.id)
        Screen.ThemeEditor -> ThemeEditorScreen(nav)
        is Screen.ThemeImport -> ThemeImportScreen(nav, screen.text)
        Screen.SubtitleStyle -> SubtitleStyleScreen(nav)
        Screen.Trackers -> TrackersScreen(nav)
    }
}

/** Screenshots and end-to-end runs open a screen by name. */
private suspend fun openDemoScreen(nav: Nav, keep: (PlexMetadata) -> Unit) {
    val app = SiphonApp.instance
    suspend fun show() = if (app.waitForConnection()) runCatching { app.session.state.value.client?.items("2", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == "Kitchen Physics" } else null
    when (val screen = Demo.screen) {
        "library", "queue", "search", "downloads" -> nav.select(screen)
        "settings" -> nav.push(Screen.Settings)
        "help" -> nav.push(Screen.SettingsPage(SettingsPageId.HELP))
        "look" -> nav.push(Screen.SettingsPage(SettingsPageId.LOOK))
        "theme" -> nav.push(Screen.ThemeEditor)
        "subtitles" -> nav.push(Screen.SubtitleStyle)
        "show" -> show()?.let { nav.push(Screen.Show(it)) }
        "keep" -> show()?.let(keep)
    }
}

/** How many wait in the queue and how many downloads are under way, for the tabs and the sidebar. */
@Composable
private fun badge(tab: String): Int {
    val queue by PlayQueue.items.collectAsState()
    val marks = LocalReach.current.marks
    return when (tab) { "queue" -> queue.size; "downloads" -> marks.workingCount + marks.failedCount; else -> 0 }
}

@Composable
private fun TabBar(nav: Nav) {
    val t = LocalSiphon.current
    val tabs = listOf(Triple("home", "Home", Icons.Filled.Home), Triple("library", "Library", SiphonIcons.Library), Triple("search", "Search", Icons.Filled.Search),
        Triple("downloads", "Downloads", SiphonIcons.Download), Triple("queue", "Queue", SiphonIcons.Queue))
    // A library opened from the sidebar belongs under Library once the window is narrow.
    val current = when { nav.tab.startsWith("lib:") || nav.tab == "collections" || nav.tab == "playlists" -> "library"; else -> nav.tab }
    Column {
        HorizontalDivider(color = t.line)
        NavigationBar(containerColor = t.surface) {
            tabs.forEach { (key, label, icon) ->
                val n = badge(key)
                NavigationBarItem(selected = current == key, onClick = { nav.select(key) },
                    icon = { BadgedBox(badge = { if (n > 0) Badge(containerColor = t.accent, contentColor = t.onAccent) { Text("$n") } }) { Icon(icon, null) } },
                    label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = t.accent, indicatorColor = t.surface3, selectedTextColor = t.text, unselectedIconColor = t.text2, unselectedTextColor = t.text2))
            }
        }
    }
}

@Composable
private fun Sidebar(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val library by app.library.state.collectAsState()
    var joining by remember { mutableStateOf(false) }
    @Composable fun head(text: String) = Text(text.uppercase(), color = t.text3, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp).semantics { heading() })
    Row {
        Column(Modifier.width(248.dp).fillMaxHeight().background(t.surface).statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                Row(Modifier.padding(start = 10.dp, top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(26.dp); Spacer(Modifier.width(9.dp)); Text("Siphon", style = displayStyle(23), color = t.text)
                }
                SideRow("Home", Icons.Filled.Home, nav.tab == "home") { nav.select("home") }
                SideRow("Search", Icons.Filled.Search, nav.tab == "search") { nav.select("search") }
                head("Library")
                state.sections.forEach { s -> SideRow(s.title, s.icon, nav.tab == "lib:${s.key}" || (nav.tab == "library" && s == state.sections.first()), library.lists[s.key]?.size ?: 0) { nav.select("lib:${s.key}", Screen.Library(s)) } }
                SideRow("Collections", SiphonIcons.Collections, nav.tab == "collections") { nav.select("collections") }
                SideRow("Playlists", SiphonIcons.Queue, nav.tab == "playlists") { nav.select("playlists") }
                head("Watch")
                SideRow("Queue", SiphonIcons.Queue, nav.tab == "queue", badge("queue"), true) { nav.select("queue") }
                SideRow("Downloads", SiphonIcons.Download, nav.tab == "downloads", badge("downloads"), true) { nav.select("downloads") }
                SideRow("Watch Together", SiphonIcons.People, false) { joining = true }
                Spacer(Modifier.height(8.dp))
            }
            // Below the scrolling part, so it's in reach however many libraries there are.
            HorizontalDivider(color = t.line)
            Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) { SideRow("Settings", Icons.Filled.Settings, nav.tab == "settings") { nav.select("settings") } }
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StorageMeter()
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { nav.select("settings") }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(34.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(state.account?.title ?: state.account?.username ?: "", color = t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(if (state.isOnline) t.success else t.text3))
                            Spacer(Modifier.width(6.dp))
                            Text(when (state.link) { Session.Link.Online -> state.server?.name ?: ""; is Session.Link.Offline -> "Offline"; else -> "Connecting…" }, color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        VerticalDivider(color = t.line)
    }
    if (joining) WatchTogetherDialog { joining = false }
}

@Composable
private fun SideRow(label: String, icon: ImageVector, on: Boolean, count: Int = 0, strong: Boolean = false, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) t.surface3 else Color.Transparent).clickable(role = Role.Tab, onClick = onClick)
        .semantics { selected = on }.heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (on) t.accent else t.text2, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, color = if (on) t.text else t.text2, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (count > 0) {
            if (strong) Text("$count", color = t.onAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(t.accent).padding(horizontal = 8.dp, vertical = 2.dp))
            else Text("%,d".format(count), color = t.text3, fontSize = 12.sp)
        }
    }
}
