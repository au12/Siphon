package com.au12.siphon.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.au12.siphon.SiphonApp
import com.au12.siphon.Session
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = SiphonApp.instance
        if (com.au12.siphon.Demo.fromIntent(intent, app.prefs)) {
            app.prefs.set("debugLog", true)
            app.scope.launch {
                app.session.ensureDemoSignIn()
                if (com.au12.siphon.Demo.trackers) {
                    val sync = com.au12.siphon.trackers.TrackerSync
                    for (kind in listOf(com.au12.siphon.core.TrackerKind.TRAKT, com.au12.siphon.core.TrackerKind.SIMKL)) {
                        runCatching { sync.waitForApproval(kind, sync.client.startDevice(kind)) }
                    }
                    sync.save(com.au12.siphon.core.TrackerToken("anilist-token"), com.au12.siphon.core.TrackerKind.ANILIST)
                    runCatching { sync.save(sync.client.malExchange("mock-code", "demo"), com.au12.siphon.core.TrackerKind.MAL) }
                    com.au12.siphon.AppLog.info("Demo: trackers connected: ${com.au12.siphon.core.TrackerKind.entries.filter { sync.connected(it) }.joinToString { it.title }}")
                }
                if (com.au12.siphon.Demo.queue) com.au12.siphon.Demo.queueSamples(app)
                if (com.au12.siphon.Demo.rule) com.au12.siphon.Demo.keepShow(app)
                if (com.au12.siphon.Demo.music && app.waitForConnection()) {
                    val st = app.session.state.value
                    val c = st.client
                    val album = runCatching { c?.music("3", 9, 0, 5)?.first?.firstOrNull() }.getOrNull()
                    val tracks = album?.let { a -> runCatching { c?.children(a.ratingKey) }.getOrNull() } ?: emptyList()
                    if (tracks.isEmpty() || st.server == null) com.au12.siphon.AppLog.error("Demo: no music to play")
                    else {
                        val added = com.au12.siphon.music.MusicDownloads.add(tracks)
                        com.au12.siphon.AppLog.info("Demo: playing ${album?.title} ($added tracks queued for download)")
                        com.au12.siphon.music.Music.play(tracks.mapNotNull { com.au12.siphon.music.MusicTrack.make(it, st.server!!.id, c) })
                    }
                }
                if (com.au12.siphon.Demo.playQueue && app.waitForConnection()) {
                    // End-to-end runs: queue two movies, one more to play next and a shuffled season; then play it.
                    val st = app.session.state.value
                    val c = st.client
                    val movies = runCatching { c?.items("1", 0, 5)?.first }.getOrNull() ?: emptyList()
                    val show = runCatching { c?.items("2", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == "Kitchen Physics" }
                    val season = show?.let { sh -> runCatching { c?.children(sh.ratingKey) }.getOrNull()?.firstOrNull { it.type == "season" } }
                    if (movies.size < 3 || season == null) com.au12.siphon.AppLog.error("Demo: nothing to queue")
                    else {
                        val q = com.au12.siphon.player.PlayQueue
                        q.clear()
                        movies.take(2).forEach { q.add(it, com.au12.siphon.player.PlayQueue.Scope.ITEMS) }
                        val n = q.add(season, com.au12.siphon.player.PlayQueue.Scope.SEASON, shuffle = true)
                        q.add(movies[2], com.au12.siphon.player.PlayQueue.Scope.ITEMS, next = true)
                        com.au12.siphon.AppLog.info("Demo: queue has ${q.items.value.size} ($n shuffled episodes): ${q.items.value.joinToString(" | ") { it.displayTitle }}")
                        kotlinx.coroutines.delay(8000)
                        q.playAll(this@MainActivity)
                        com.au12.siphon.AppLog.info("Demo: playing the queue, ${q.items.value.size} left")
                    }
                }
                com.au12.siphon.Demo.stream?.let { title ->
                    if (app.waitForConnection()) {
                        val st = app.session.state.value
                        val movie = runCatching { st.client?.items("1", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == title }
                        if (movie != null && st.server != null) com.au12.siphon.player.PlayerActivity.stream(this@MainActivity, st.server!!.id, movie.ratingKey, quality = com.au12.siphon.Demo.streamQuality)
                        else com.au12.siphon.AppLog.error("Demo: nothing to stream")
                    }
                }
                com.au12.siphon.Demo.play?.let { which ->
                    // End-to-end runs: open a ready download in the player ("native", "mpv", "any", or "episode": one
                    // with a downloaded next episode).
                    fun pick(r: DownloadRecord) = r.state == com.au12.siphon.core.DownloadState.READY && when (which) {
                        "any" -> true
                        "episode" -> app.downloads.nextEpisode(r) != null
                        else -> r.engine == which
                    }
                    repeat(60) { if (app.downloads.records.value.none(::pick)) kotlinx.coroutines.delay(500) }
                    app.downloads.records.value.filter(::pick).minByOrNull { (it.seasonIndex ?: 0) * 10_000 + (it.episodeIndex ?: 0) }
                        ?.let { com.au12.siphon.player.PlayerActivity.start(this@MainActivity, it.id) }
                }
            }
        }
        ThemeLinks.take(intent)
        setContent { SiphonTheme { Root() } }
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
        ThemeLinks.take(intent)
    }
}

/** A shared theme link (siphon://theme/…) waiting to be shown on the Add a theme screen. */
object ThemeLinks {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun take(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (data.startsWith(com.au12.siphon.core.ThemeMath.LINK_PREFIX)) pending.value = data
        // MyAnimeList's sign-in coming back: siphon://mal?code=…
        if (data.startsWith("siphon://mal")) SiphonApp.instance.scope.launch { com.au12.siphon.trackers.TrackerSync.handleCallback(data) }
        // Shortcuts and the widget: siphon://resume, siphon://play/<download>, siphon://downloads, …/search, …/queue.
        val app = SiphonApp.instance
        val uri = android.net.Uri.parse(data)
        when (uri.host) {
            "resume" -> {
                val videos = app.downloads.records.value.filter { it.state == com.au12.siphon.core.DownloadState.READY && !it.isTrack && !it.watched }
                val pick = videos.filter { it.viewOffsetMs > 0 }.maxByOrNull { it.lastPlayedAt ?: 0 } ?: videos.maxByOrNull { it.completedAt ?: it.addedAt }
                if (pick != null) com.au12.siphon.player.PlayerActivity.start(app, pick.id) else pendingTab.value = "downloads"
            }
            "play" -> {
                val id = uri.path?.trimStart('/').orEmpty()
                val r = app.downloads.record(id)
                if (r != null && r.state == com.au12.siphon.core.DownloadState.READY) com.au12.siphon.player.PlayerActivity.start(app, id) else pendingTab.value = "downloads"
            }
            "downloads", "search", "queue", "home" -> pendingTab.value = uri.host
        }
    }

    /** A tab (or the queue) to open, from a shortcut or the widget. */
    val pendingTab = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

sealed class Screen {
    object Home : Screen()
    object Search : Screen()
    data class Collection(val item: PlexMetadata) : Screen()
    data class Playlist(val item: PlexMetadata) : Screen()
    data class Artist(val item: PlexMetadata) : Screen()
    data class TrackList(val item: PlexMetadata) : Screen()
    data class Library(val section: PlexDirectory) : Screen()
    data class Show(val show: PlexMetadata, val season: String? = null) : Screen()
    data class Detail(val item: PlexMetadata) : Screen()
    object Downloads : Screen()
    data class DownloadDetail(val id: String) : Screen()
    object Settings : Screen()
    object ThemeEditor : Screen()
    data class ThemeImport(val text: String = "") : Screen()
    object SubtitleStyle : Screen()
    object Trackers : Screen()
    object Queue : Screen()
}

/** One back stack per tab. */
class Nav {
    var tab by mutableStateOf(0)
    val stacks = listOf(mutableStateListOf<Screen>(Screen.Home), mutableStateListOf<Screen>(Screen.Downloads), mutableStateListOf<Screen>(Screen.Settings),
        mutableStateListOf<Screen>(Screen.Search))
    val current: Screen get() = stacks[tab].last()
    fun push(s: Screen) { stacks[tab].add(s) }
    fun pop(): Boolean = if (stacks[tab].size > 1) { stacks[tab].removeAt(stacks[tab].lastIndex); true } else false
    fun select(i: Int) { if (tab == i) { while (stacks[i].size > 1) stacks[i].removeAt(stacks[i].lastIndex) } else tab = i }
}

@Composable
fun Root() {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    Box(Modifier.fillMaxSize().background(t.bg)) {
        AnimatedContent(state.phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") { phase ->
            when (phase) {
                Session.Phase.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BrandMark(72.dp) }
                Session.Phase.SIGNED_OUT -> SignInScreen()
                Session.Phase.SIGNED_IN -> MainScreen()
            }
        }
    }
}

@Composable
fun MainScreen() {
    val t = LocalSiphon.current
    val nav = remember { Nav() }
    val records by SiphonApp.instance.downloads.records.collectAsState()
    val session by SiphonApp.instance.session.state.collectAsState()
    val wide = LocalConfiguration.current.screenWidthDp >= 720
    var demoKeep by remember { mutableStateOf<PlexMetadata?>(null) }
    val linkTab by ThemeLinks.pendingTab.collectAsState()
    LaunchedEffect(linkTab) {
        when (linkTab ?: return@LaunchedEffect) {
            "downloads" -> nav.tab = 1
            "search" -> nav.tab = 3
            "queue" -> { nav.tab = 1; nav.push(Screen.Queue) }
            else -> nav.tab = 0
        }
        ThemeLinks.pendingTab.value = null
    }
    LaunchedEffect(Unit) {
        if (session.link is Session.Link.Offline && records.any { it.state == com.au12.siphon.core.DownloadState.READY }) nav.tab = 1
        when (com.au12.siphon.Demo.screen) {
            "downloads" -> nav.tab = 1
            "settings" -> nav.tab = 2
            "search" -> nav.tab = 3
            "theme" -> { nav.tab = 2; nav.push(Screen.ThemeEditor) }
            "subtitles" -> { nav.tab = 2; nav.push(Screen.SubtitleStyle) }
            "keep" -> {
                val app = SiphonApp.instance
                if (app.waitForConnection()) {
                    demoKeep = runCatching { app.session.state.value.client?.items("2", 0, 20)?.first }.getOrNull()?.firstOrNull { it.title == "Kitchen Physics" }
                }
            }
        }
    }
    val themeLink by ThemeLinks.pending.collectAsState()
    LaunchedEffect(themeLink) {
        val link = themeLink ?: return@LaunchedEffect
        ThemeLinks.pending.value = null
        nav.tab = 2
        nav.push(Screen.ThemeImport(link))
    }
    BackHandler(enabled = nav.stacks[nav.tab].size > 1) { nav.pop() }
    val active = records.count { it.state.isActive }
    val items = listOf(Triple("Browse", Icons.Filled.Home, 0), Triple("Search", Icons.Filled.Search, 3), Triple("Downloads", SiphonIcons.Download, 1),
        Triple("Settings", Icons.Filled.Settings, 2))
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
                when (screen) {
                    Screen.Home -> HomeScreen(nav)
                    Screen.Search -> SearchScreen(nav)
                    is Screen.Collection -> CollectionScreen(nav, screen.item)
                    is Screen.Playlist -> PlaylistScreen(nav, screen.item)
                    is Screen.Artist -> ArtistScreen(nav, screen.item)
                    is Screen.TrackList -> TrackListScreen(nav, screen.item)
                    is Screen.Library -> LibraryScreen(nav, screen.section)
                    is Screen.Show -> ShowScreen(nav, screen.show, screen.season)
                    is Screen.Detail -> DetailScreen(nav, screen.item)
                    Screen.Downloads -> DownloadsScreen(nav)
                    is Screen.DownloadDetail -> DownloadDetailScreen(nav, screen.id)
                    Screen.Settings -> SettingsScreen(nav)
                    Screen.ThemeEditor -> ThemeEditorScreen(nav)
                    is Screen.ThemeImport -> ThemeImportScreen(nav, screen.text)
                    Screen.SubtitleStyle -> SubtitleStyleScreen(nav)
                    Screen.Trackers -> TrackersScreen(nav)
                    Screen.Queue -> QueueScreen(nav)
                }
            }
        }
    }
    demoKeep?.let { show -> KeepSheet(show.ratingKey, show.title, show.thumb) { demoKeep = null } }
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            NavigationRail(containerColor = t.surface, modifier = Modifier.safeDrawingPadding()) {
                Spacer(Modifier.height(12.dp))
                BrandMark(32.dp)
                Spacer(Modifier.height(20.dp))
                for ((label, icon, i) in items) {
                    NavigationRailItem(selected = nav.tab == i, onClick = { nav.select(i) }, icon = { Icon(icon, label) },
                        label = { Text(if (i == 1 && active > 0) "$label ($active)" else label) },
                        colors = NavigationRailItemDefaults.colors(selectedIconColor = t.onAccent, indicatorColor = t.accent, unselectedIconColor = t.text2, unselectedTextColor = t.text2, selectedTextColor = t.text))
                }
            }
            Column(Modifier.weight(1f)) { Box(Modifier.weight(1f)) { content() }; NowPlayingBar() }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { content() }
            NowPlayingBar()
            NavigationBar(containerColor = t.surface) {
                for ((label, icon, i) in items) {
                    NavigationBarItem(selected = nav.tab == i, onClick = { nav.select(i) }, icon = { Icon(icon, label) },
                        label = { Text(if (i == 1 && active > 0) "$label ($active)" else label) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = t.onAccent, indicatorColor = t.accent, unselectedIconColor = t.text2, unselectedTextColor = t.text2, selectedTextColor = t.text))
                }
            }
        }
    }
}

@Composable
fun SignInScreen() {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val session = SiphonApp.instance.session
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun run(strong: Boolean) {
        error = null
        working = true
        job = scope.launch {
            try {
                val pin = session.createPin(strong)
                if (strong) {
                    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(session.authUrl(pin)))
                } else {
                    code = pin.code
                }
                session.complete(session.waitForToken(pin))
            } catch (e: CancellationException) {
            } catch (e: Exception) {
                error = e.message
            } finally {
                working = false
                code = null
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(t.surface3, t.bg), radius = 1400f)).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            BrandMark(96.dp)
            Text("Siphon", style = displayStyle(44), color = t.text)
            Text("Your Plex library, downloaded and checked to play anywhere.", color = t.text2, textAlign = TextAlign.Center, fontSize = 17.sp)
            Spacer(Modifier.height(18.dp))
            val c = code
            if (c != null) {
                Column(Modifier.fillMaxWidth().card(t, 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("On any device, go to", color = t.text2)
                    Text("plex.tv/link", color = t.accent, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    SelectionContainer { Text(c, color = t.text, fontFamily = FontFamily.Monospace, fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = 8.sp) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.height(16.dp).widthIn(max = 16.dp), strokeWidth = 2.dp, color = t.accent)
                        Spacer(Modifier.padding(4.dp)); Text("Waiting for Plex…", color = t.text3, fontSize = 13.sp)
                    }
                }
                SecondaryButton("Cancel") { job?.cancel() }
            } else {
                PrimaryButton(if (working) "Waiting for Plex…" else "Sign in with Plex", enabled = !working) { run(strong = true) }
                if (working) TextButton(onClick = { job?.cancel() }) { Text("Cancel", color = t.accent) }
                else TextButton(onClick = { run(strong = false) }) { Text("Use a code at plex.tv/link instead", color = t.accent) }
            }
            error?.let { Banner(it, "error") }
            Text("Converting downloads to smaller sizes uses Plex's Downloads feature and needs Plex Pass. Siphon is free, with no purchases inside, and talks only to Plex.",
                color = t.text3, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }
}
