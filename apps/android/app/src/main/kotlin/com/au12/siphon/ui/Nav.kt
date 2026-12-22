package com.au12.siphon.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.path
import androidx.lifecycle.ViewModel
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.ThemeMath
import com.au12.siphon.player.PlayerActivity
import com.au12.siphon.trackers.TrackerSync
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** The pages the app can show. */
sealed class Screen {
    object Home : Screen()
    object LibraryHome : Screen()
    object Search : Screen()
    object Downloads : Screen()
    object Queue : Screen()
    object Settings : Screen()
    data class SettingsPage(val page: SettingsPageId) : Screen()
    object SignInAgain : Screen()
    data class Library(val section: PlexDirectory) : Screen()
    object Collections : Screen()
    object Playlists : Screen()
    object OnDevice : Screen()
    data class Hub(val hub: PlexHub) : Screen()
    data class Collection(val item: PlexMetadata) : Screen()
    data class Playlist(val item: PlexMetadata) : Screen()
    data class Artist(val item: PlexMetadata) : Screen()
    data class TrackList(val item: PlexMetadata) : Screen()
    /** [season] is a season's rating key, [seasonIndex] its number. */
    data class Show(val show: PlexMetadata, val season: String? = null, val seasonIndex: Int? = null) : Screen()
    data class Detail(val item: PlexMetadata) : Screen()
    data class DownloadDetail(val id: String) : Screen()
    object ThemeEditor : Screen()
    data class ThemeImport(val text: String = "") : Screen()
    object SubtitleStyle : Screen()
    object Trackers : Screen()
}

/**
 * Where the person is: one back stack per tab (and per library in the tablet's sidebar). It's a view model, so turning
 * the device keeps every tab where it was. Each entry has its own id, so a screen's saved state (its scroll position)
 * comes back when you return to it and is dropped once the entry leaves the stack.
 */
class Nav : ViewModel() {
    data class Entry(val id: Long, val screen: Screen)

    var tab by mutableStateOf("home")
        private set
    // Saved screen state outlives the process and this doesn't, so ids never repeat between runs.
    private var nextId = System.currentTimeMillis()
    private val stacks = mutableStateMapOf<String, SnapshotStateList<Entry>>()

    /** Called with each entry that leaves a stack, to forget its saved state. */
    var onForget: (Long) -> Unit = {}

    init { stack("home", Screen.Home) }

    val current: Entry get() = stacks.getValue(tab).last()
    val canPop: Boolean get() = stacks.getValue(tab).size > 1

    private fun stack(tab: String, root: Screen) = stacks.getOrPut(tab) { mutableStateListOf(Entry(nextId++, root)) }

    private fun root(tab: String): Screen = when (tab) {
        "library" -> Screen.LibraryHome
        "search" -> Screen.Search
        "downloads" -> Screen.Downloads
        "queue" -> Screen.Queue
        "settings" -> Screen.Settings
        "collections" -> Screen.Collections
        "playlists" -> Screen.Playlists
        else -> Screen.Home
    }

    fun push(s: Screen) {
        val stack = stacks.getValue(tab)
        if (stack.last().screen != s) stack.add(Entry(nextId++, s))
    }

    /** One page back; from the start of a tab, back to Home. False when there's nowhere to go. */
    fun pop(): Boolean {
        val stack = stacks.getValue(tab)
        if (stack.size > 1) { onForget(stack.removeAt(stack.lastIndex).id); return true }
        if (tab == "home") return false
        tab = "home"
        return true
    }

    /** Opens a tab where it was left. Choosing the one that's open goes back to its start. */
    fun select(to: String, root: Screen = root(to)) {
        val stack = stack(to, root)
        if (tab == to) while (stack.size > 1) onForget(stack.removeAt(stack.lastIndex).id)
        tab = to
    }

    fun reset() {
        stacks.values.forEach { s -> s.forEach { onForget(it.id) } }
        stacks.clear()
        stack("home", Screen.Home)
        tab = "home"
    }
}

val LocalNav = staticCompositionLocalOf<Nav?> { null }

/** Links into the app: a shared theme, a tracker's sign-in coming back, launcher shortcuts and the widget. */
object Links {
    /** A shared theme waiting to be shown on the Add a theme screen. */
    val theme = MutableStateFlow<String?>(null)
    /** A tab to open. */
    val tab = MutableStateFlow<String?>(null)

    fun take(intent: Intent?) {
        val data = intent?.dataString ?: return
        val app = SiphonApp.instance
        if (data.startsWith(ThemeMath.LINK_PREFIX)) theme.value = data
        // MyAnimeList's sign-in coming back: siphon://mal?code=…
        if (data.startsWith("siphon://mal")) app.scope.launch { TrackerSync.handleCallback(data) }
        // siphon://resume, siphon://play/<download>, siphon://queue, …/downloads, …/search, …/library, …/home.
        val uri = Uri.parse(data)
        val records = app.downloads.records.value
        when (uri.host) {
            "resume" -> {
                val videos = records.filter { it.state == DownloadState.READY && !it.isTrack && !it.watched }
                val pick = videos.filter { it.viewOffsetMs > 0 }.maxByOrNull { it.lastPlayedAt ?: 0 } ?: videos.maxByOrNull { it.completedAt ?: it.addedAt }
                if (pick != null) PlayerActivity.start(app, pick.id) else tab.value = "downloads"
            }
            "play" -> {
                val id = uri.path?.trimStart('/').orEmpty()
                if (app.downloads.record(id)?.state == DownloadState.READY) PlayerActivity.start(app, id) else tab.value = "downloads"
            }
            "downloads", "search", "queue", "home", "library" -> tab.value = uri.host
        }
    }
}
