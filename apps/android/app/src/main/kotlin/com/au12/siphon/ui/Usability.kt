package com.au12.siphon.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.LibraryQuery
import com.au12.siphon.core.PlexCache
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.isFullyWatched
import com.au12.siphon.player.PlayQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a screen had loaded, kept in memory while the app runs, so going back to a list shows it at once (and at the
 * same scroll position) instead of an empty screen that fills in.
 */
object ScreenMemory {
    private val map = object : LinkedHashMap<String, Any>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?) = size > 120
    }

    @Suppress("UNCHECKED_CAST")
    @Synchronized fun <T> get(key: String): T? = map[key] as T?
    @Synchronized fun put(key: String, value: Any) { map[key] = value }
    @Synchronized fun clear() = map.clear()
}

/**
 * Shows what the device has saved for [load] straight away, then the server's answer. Throws only when neither came
 * (so a screen can show its error); a failed refresh after a saved answer is quiet. Answers are read off the main
 * thread; [apply] runs on the caller's.
 */
suspend fun <T> cacheFirst(client: PlexServerClient, load: suspend PlexServerClient.() -> T, apply: (T) -> Unit) {
    var shown = false
    try {
        apply(withContext(Dispatchers.Default + PlexCache.CacheOnly) { client.load() }); shown = true
    } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    if (shown && client.offline) return
    try {
        apply(withContext(Dispatchers.Default) { client.load() })
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        if (!shown) throw e
    }
}

/** Each library remembers its tab (All, Recommended, Collections), its sort and its filters. */
object LibraryMemory {
    private val prefs get() = SiphonApp.instance.prefs
    private fun k(section: String, what: String) = "lib.$section.$what"
    fun mode(section: String) = prefs.string(k(section, "mode")) ?: "library"
    fun setMode(section: String, v: String) = prefs.set(k(section, "mode"), v)

    fun query(section: String) = LibraryQuery(sort = prefs.string(k(section, "sort"))?.takeIf { it in LibraryQuery.SORTS } ?: "titleSort",
        unwatched = prefs.string(k(section, "unwatched")) == "1", downloaded = prefs.string(k(section, "downloaded")) == "1",
        genre = prefs.string(k(section, "genre"))?.ifEmpty { null })

    fun set(section: String, q: LibraryQuery) {
        prefs.set(k(section, "sort"), q.sort)
        prefs.set(k(section, "unwatched"), if (q.unwatched) "1" else "0")
        prefs.set(k(section, "downloaded"), if (q.downloaded) "1" else "0")
        prefs.set(k(section, "genre"), q.genre ?: "")
    }
}

/** The download sheet, opened from any menu. */
object DownloadSheet {
    val items = MutableStateFlow<List<PlexMetadata>?>(null)
    fun open(list: List<PlexMetadata>) { items.value = list }
}

/** A show (and optionally one of its seasons) to open from an episode or season. */
fun showRoute(showKey: String, showTitle: String, seasonKey: String? = null) =
    Screen.Show(PlexMetadata(ratingKey = showKey, type = "show", title = showTitle), seasonKey)

/** Tap to open, press and hold for the item's menu (with a little haptic tick). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tapOrHold(onTap: () -> Unit, onHold: () -> Unit): Modifier {
    val haptics = LocalHapticFeedback.current
    return this.combinedClickable(onClick = onTap, onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onHold() },
        onLongClickLabel = "More")
}

/**
 * The press-and-hold menu for a movie, episode, season or show: play, queue, download, mark watched, and go to the
 * episode's season or show. The same offline, where only what can't be done is off.
 */
@Composable
fun ItemMenu(nav: Nav, item: PlexMetadata, expanded: Boolean, onDismiss: () -> Unit, showNavigation: Boolean = true) {
    if (!expanded) return
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val reach = LocalReach.current
    val near = reach.near(item)
    val record = Act.record(item)
    fun run(block: () -> Unit) { onDismiss(); block() }
    Menu(true, onDismiss) {
        MenuTitle(Act.title(item))
        if (item.isPlayable) {
            MenuItem(if (item.progress != null && !item.isWatched) "Resume" else "Play", Icons.Filled.PlayArrow, enabled = near) { run { Act.play(context, item) } }
            MenuItem("Play next", SiphonIcons.Queue) { run { Act.queue(item, next = true) } }
            MenuItem("Add to queue", SiphonIcons.QueueAdd) { run { Act.queue(item) } }
            if (record == null) MenuItem("Download", SiphonIcons.Download, enabled = state.isOnline && state.downloadsAllowed) { run { DownloadSheet.open(listOf(item)) } }
        }
        val whole = item.type == "season" || item.type == "show"
        if (whole) {
            val scope = if (item.type == "season") PlayQueue.Scope.SEASON else PlayQueue.Scope.SHOW
            MenuItem("Shuffle", SiphonIcons.Shuffle, enabled = near) { run { Act.shuffle(context, item, scope) } }
            MenuItem("Add to queue", SiphonIcons.QueueAdd) { run { Act.queue(item, scope) } }
        }
        if (item.isPlayable || whole) {
            val watched = if (whole) item.isFullyWatched else item.isWatched
            MenuItem(if (watched) "Mark unwatched" else "Mark watched", SiphonIcons.Eye, enabled = state.isOnline || record != null) { run { Act.setWatched(item, !watched) } }
        }
        if (showNavigation) {
            val showKey = when (item.type) { "episode" -> item.grandparentRatingKey; "season" -> item.parentRatingKey; else -> null }
            val showTitle = when (item.type) { "episode" -> item.grandparentTitle; "season" -> item.parentTitle; else -> null }
            if (showKey != null) {
                HorizontalDivider(color = LocalSiphon.current.line)
                if (item.type == "episode" && item.parentIndex != null) MenuItem("Go to season ${item.parentIndex}", SiphonIcons.Collections) {
                    run { nav.push(Screen.Show(PlexMetadata(ratingKey = showKey, type = "show", title = showTitle ?: ""), item.parentRatingKey, item.parentIndex)) }
                }
                MenuItem("Go to ${showTitle ?: "the show"}", SiphonIcons.Tv) { run { nav.push(showRoute(showKey, showTitle ?: "")) } }
            }
        }
        if (record != null) MenuItem("Remove download", Icons.Filled.Delete, danger = true) {
            run { app.scope.launch { app.downloads.remove(record.id); toast("Removed. It stays on ${record.serverName}.") } }
        }
    }
}

/** "Show › Season 2" above an episode: each part opens that page. */
@Composable
fun ShowBreadcrumb(nav: Nav, item: PlexMetadata) {
    val t = LocalSiphon.current
    val showKey = item.grandparentRatingKey ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(item.grandparentTitle ?: "Show", color = t.accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clip(RoundedCornerShape(6.dp))
                .clickable { nav.push(showRoute(showKey, item.grandparentTitle ?: "")) }.padding(vertical = 4.dp))
        if (item.parentRatingKey != null) {
            Text("›", color = t.text3, fontSize = 14.sp)
            Text(item.parentTitle ?: item.parentIndex?.let { "Season $it" } ?: "Season", color = t.accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                maxLines = 1, modifier = Modifier.clip(RoundedCornerShape(6.dp))
                    .clickable { nav.push(showRoute(showKey, item.grandparentTitle ?: "", item.parentRatingKey)) }.padding(vertical = 4.dp))
        }
    }
}
