package com.au12.siphon.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.PlexCache
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.player.PlayQueue
import com.au12.siphon.player.PlayerActivity
import kotlinx.coroutines.CancellationException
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

    /** Bumped when watch state changes, so screens reload what they show. */
    val version = MutableStateFlow(0)
}

/**
 * Shows what the device has saved for [load] straight away, then the server's answer. Throws only when neither came
 * (so a screen can show its error); a failed refresh after a saved answer is quiet.
 */
suspend fun <T> cacheFirst(client: PlexServerClient, load: suspend PlexServerClient.() -> T, apply: (T) -> Unit) {
    var shown = false
    try {
        apply(withContext(PlexCache.CacheOnly) { client.load() }); shown = true
    } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    try {
        apply(client.load())
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        if (!shown) throw e
    }
}

/** Each library remembers its tab (Recommended, Library, Collections), sort and unwatched filter. */
object LibraryMemory {
    private val prefs get() = SiphonApp.instance.prefs
    private fun k(section: String, what: String) = "lib.$section.$what"
    fun mode(section: String) = prefs.string(k(section, "mode")) ?: "library"
    fun sort(section: String) = prefs.string(k(section, "sort")) ?: "titleSort"
    fun unwatched(section: String) = prefs.string(k(section, "unwatched")) == "1"
    fun setMode(section: String, v: String) = prefs.set(k(section, "mode"), v)
    fun setSort(section: String, v: String) = prefs.set(k(section, "sort"), v)
    fun setUnwatched(section: String, v: Boolean) = prefs.set(k(section, "unwatched"), if (v) "1" else "0")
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
 * The long-press menu for a movie, episode, season or show: play, queue, download, mark watched, and go to the
 * episode's season or show.
 */
@Composable
fun ItemMenu(nav: Nav, item: PlexMetadata, expanded: Boolean, onDismiss: () -> Unit, showNavigation: Boolean = true) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val records by app.downloads.records.collectAsState()
    val scope = rememberCoroutineScope()
    val server = state.server
    val record = server?.let { s -> records.firstOrNull { it.id == DownloadRecord.makeId(s.id, item.ratingKey) } }
    val playable = item.type == "movie" || item.type == "episode" || item.type == "clip"
    fun toast(s: String) = Toast.makeText(context, s, Toast.LENGTH_SHORT).show()
    fun run(block: () -> Unit) { onDismiss(); block() }
    DropdownMenu(expanded, onDismiss, shape = RoundedCornerShape(14.dp), containerColor = t.surface2) {
        Text(item.title, color = t.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (playable) {
            if (record?.state == DownloadState.READY) {
                DropdownMenuItem(text = { Text("Play download") }, onClick = { run { PlayerActivity.start(context, record.id) } })
            }
            if (state.isOnline && server != null) {
                val resume = (item.viewOffset ?: 0) > 20_000
                DropdownMenuItem(text = { Text(if (record?.state == DownloadState.READY) "Stream" else if (resume) "Resume" else "Play") },
                    onClick = { run { PlayerActivity.stream(context, server.id, item.ratingKey) } })
            }
            DropdownMenuItem(text = { Text("Play next") }, onClick = { run { scope.launch { if (PlayQueue.add(item, PlayQueue.Scope.ITEMS, next = true) > 0) toast("Plays next") } } })
            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { run { scope.launch { if (PlayQueue.add(item, PlayQueue.Scope.ITEMS) > 0) toast("Added to the queue") } } })
        }
        if (item.type == "season" || item.type == "show") {
            val scopeKind = if (item.type == "season") PlayQueue.Scope.SEASON else PlayQueue.Scope.SHOW
            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { run { scope.launch { toast(queued(PlayQueue.add(item, scopeKind))) } } })
            DropdownMenuItem(text = { Text("Shuffle") }, onClick = { run { scope.launch { toast(queued(PlayQueue.add(item, scopeKind, shuffle = true))) } } })
        }
        if (playable && record == null && state.isOnline && state.downloadsAllowed) {
            DropdownMenuItem(text = { Text("Download…") }, onClick = { run { DownloadSheet.open(listOf(item)) } })
        }
        if (record != null) {
            DropdownMenuItem(text = { Text("Show download") }, onClick = { run { nav.push(Screen.DownloadDetail(record.id)) } })
        }
        if (state.isOnline && (playable || item.type == "season" || item.type == "show")) {
            val watched = if (playable) item.isWatched else (item.leafCount ?: 0) > 0 && (item.viewedLeafCount ?: 0) >= (item.leafCount ?: 0)
            DropdownMenuItem(text = { Text(if (watched) "Mark unwatched" else "Mark watched") }, onClick = {
                run {
                    scope.launch {
                        val c = state.client ?: return@launch
                        runCatching { if (watched) c.unscrobble(item.ratingKey) else c.scrobble(item.ratingKey) }
                            .onSuccess { ScreenMemory.version.value += 1; toast(if (watched) "Marked unwatched" else "Marked watched") }
                            .onFailure { toast("Couldn't reach the server") }
                    }
                }
            })
        }
        if (showNavigation) {
            val showKey = when (item.type) { "episode" -> item.grandparentRatingKey; "season" -> item.parentRatingKey; else -> null }
            val showTitle = when (item.type) { "episode" -> item.grandparentTitle; "season" -> item.parentTitle; else -> null }
            if (showKey != null) {
                HorizontalDivider(color = t.line)
                if (item.type == "episode" && item.parentRatingKey != null) {
                    DropdownMenuItem(text = { Text(item.parentIndex?.let { "Go to season $it" } ?: "Go to season") },
                        onClick = { run { nav.push(showRoute(showKey, showTitle ?: "", item.parentRatingKey)) } })
                }
                DropdownMenuItem(text = { Text("Go to ${showTitle ?: "show"}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { run { nav.push(showRoute(showKey, showTitle ?: "", if (item.type == "season") item.ratingKey else null)) } })
            }
        }
    }
}

private fun queued(n: Int) = if (n == 0) "Couldn't load the episodes" else "Added $n episode${if (n == 1) "" else "s"} to the queue"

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
