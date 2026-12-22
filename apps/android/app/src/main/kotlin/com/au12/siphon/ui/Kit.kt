package com.au12.siphon.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.au12.siphon.DeviceMarks
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.player.PlayQueue
import com.au12.siphon.player.PlayerActivity
import java.io.File
import kotlinx.coroutines.launch

/** A short message at the foot of the screen. */
fun toast(text: String) = Toast.makeText(SiphonApp.instance, text, Toast.LENGTH_SHORT).show()

// MARK: - What's here and what's within reach

/** Whether the server answers, and what each title is on this device. Every screen greys out by the same rule. */
data class Reach(val online: Boolean, val serverId: String?, val marks: DeviceMarks) {
    fun mark(m: PlexMetadata): DeviceMarks.Mark? = marks.of(serverId, m.ratingKey)
    fun isReady(m: PlexMetadata) = mark(m) == DeviceMarks.Mark.READY

    /** Whether anything of it can play right now: always with a connection, otherwise only what's on the device. */
    fun near(m: PlexMetadata): Boolean = online || when (m.type) {
        "show" -> marks.ready(serverId, m.ratingKey) > 0
        "season" -> (marks.seasons["$serverId/${m.parentRatingKey}/${m.index}"] ?: 0) > 0
        "movie", "episode", "track", "clip" -> isReady(m)
        else -> true
    }
}

val LocalReach = staticCompositionLocalOf { Reach(false, null, DeviceMarks()) }

/** What a tap can do with a title, the same wherever the title appears. */
object Act {
    private val app get() = SiphonApp.instance

    fun title(m: PlexMetadata) = if (m.type == "episode") listOfNotNull(m.grandparentTitle, m.episodeLabel ?: m.title).joinToString(" · ") else m.title

    fun record(m: PlexMetadata): DownloadRecord? = app.session.state.value.server?.let { app.downloads.record(it.id, m.ratingKey) }

    /** Plays a movie or episode: the download when it's ready here, otherwise from the server. */
    fun play(context: Context, m: PlexMetadata) {
        val r = record(m)
        if (r?.state == DownloadState.READY) { PlayerActivity.start(context, r.id); return }
        val s = app.session.state.value
        val server = s.server
        if (!s.isOnline || server == null) { toast("${title(m)} isn't on this device, and your server is out of reach."); return }
        PlayerActivity.stream(context, server.id, m.ratingKey)
    }

    /** Plays a list from its first title: straight from the server, or without a connection, the ones that are here. */
    fun playAll(context: Context, items: List<PlexMetadata>) {
        val s = app.session.state.value
        val server = s.server ?: return
        val playable = items.filter { it.isPlayable }
        if (playable.isEmpty()) return
        if (s.isOnline) { PlayerActivity.stream(context, server.id, playable[0].ratingKey, playable.drop(1).map { it.ratingKey }); return }
        val here = playable.filter { record(it)?.state == DownloadState.READY }
        if (here.isEmpty()) { toast("None of these are on this device"); return }
        PlayQueue.add(here.map { com.au12.siphon.core.QueueItem.of(it, server.id) }, next = true)
        PlayQueue.playAll(context)
    }

    fun queue(m: PlexMetadata, scope: PlayQueue.Scope = PlayQueue.Scope.ITEMS, shuffle: Boolean = false, next: Boolean = false) {
        app.scope.launch {
            val n = PlayQueue.add(m, scope, shuffle, next)
            toast(when {
                n == 0 -> "Couldn't find any episodes to add"
                scope == PlayQueue.Scope.ITEMS -> if (next) "Plays next" else "Added to your queue"
                else -> "${if (shuffle) "Shuffled" else "Added"} $n episode${if (n == 1) "" else "s"}${if (next) " to play next" else " in your queue"}"
            })
        }
    }

    /** Plays a show in a new order straight away, from what can play now. */
    fun shuffle(context: Context, show: PlexMetadata, scope: PlayQueue.Scope = PlayQueue.Scope.SHOW) {
        app.scope.launch { if (PlayQueue.add(show, scope, shuffle = true, next = true) > 0) PlayQueue.playAll(context) else toast("Nothing here can play right now") }
    }

    /** Marks a title watched or not. A download remembers it offline and tells the server later. */
    fun setWatched(m: PlexMetadata, watched: Boolean) {
        val r = record(m)
        r?.let { app.downloads.setWatched(it.id, watched) }
        val client = app.session.state.value.client
        if (client == null && r == null) { toast("Your server is out of reach"); return }
        app.library.change(m.ratingKey) {
            if (it.type == "show" || it.type == "season") it.copy(viewedLeafCount = if (watched) it.leafCount else 0)
            else it.copy(viewCount = if (watched) maxOf(1, it.viewCount ?: 0) else 0, viewOffset = null)
        }
        if (client == null) return
        app.scope.launch {
            runCatching {
                if (watched) client.scrobble(m.ratingKey) else client.unscrobble(m.ratingKey)
                val show = when (m.type) { "show" -> m.ratingKey; "season" -> m.parentRatingKey; "episode" -> m.grandparentRatingKey; else -> null }
                if (show != null) runCatching { app.library.syncShow(show) }
            }.onSuccess { toast(if (watched) "Marked as watched" else "Marked as unwatched") }.onFailure { toast(it.message ?: "Couldn't reach the server") }
            app.library.changes.value += 1
        }
    }

    /** Artwork saved with a download, for a title whose own picture isn't here. */
    fun saved(m: PlexMetadata, file: (DownloadRecord) -> String?): File? {
        val s = app.session.state.value
        if (s.isOnline && m.thumb != null) return null
        val server = s.server ?: return null
        val r = if (m.type == "show") app.downloads.records.value.firstOrNull { it.serverId == server.id && it.showRatingKey == m.ratingKey && file(it) != null } else record(m)
        return r?.let { file(it) }?.let { File(app.downloads.dir(r), it) }
    }
}

/** How far someone got, 0 to 1, or null when it isn't started. */
val PlexMetadata.progress: Float?
    get() {
        val at = viewOffset ?: return null
        val of = duration ?: return null
        return if (of > 0 && at > 20_000) (at.toFloat() / of).coerceIn(0f, 1f) else null
    }

/** "21 min left" while it's started, otherwise its length. */
val PlexMetadata.timeLabel: String?
    get() {
        val of = duration?.takeIf { it > 0 } ?: return null
        return if (progress != null && !isWatched) "${Format.duration(maxOf(60_000, of - (viewOffset ?: 0)))} left" else Format.duration(of)
    }

// MARK: - Layout

@Composable
fun isWide(): Boolean = LocalConfiguration.current.screenWidthDp >= 720

@Composable
fun margin(): Dp = if (isWide()) 24.dp else 16.dp

/** The bar over a screen: a way back, its title, and what it offers. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().background(t.bg).statusBarsPadding().padding(horizontal = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = t.text) } else Spacer(Modifier.width(margin() - 4.dp))
        Text(title, style = displayStyle(if (onBack == null) 26 else 21), color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

/** The signed-in person's initial; on phones it opens Settings from every tab. */
@Composable
fun Avatar(size: Dp, modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val name = state.account?.title ?: state.account?.username ?: "?"
    Box(modifier) {
        Box(Modifier.size(size).clip(CircleShape).background(t.accent), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = t.onAccent, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.44f).sp)
        }
        if (state.needsSignIn) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(CircleShape).background(t.danger))
    }
}

@Composable
fun ProfileButton(nav: Nav) {
    if (isWide()) return
    IconButton(onClick = { nav.push(Screen.Settings) }, modifier = Modifier.semantics { contentDescription = "Settings and profile" }) { Avatar(30.dp) }
}

// MARK: - Buttons

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, wide: Boolean = true, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row((if (wide) modifier.fillMaxWidth() else modifier).clip(RoundedCornerShape(t.radius - 2.dp)).background(if (enabled) t.accent else t.surface3)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).defaultMinSize(minHeight = 48.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val c = if (enabled) t.onAccent else t.text3
        if (icon != null) { Icon(icon, null, tint = c, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = c, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, tint: Color? = null, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row(modifier.alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(t.radius - 2.dp)).background(t.surface2).border(1.dp, t.line, RoundedCornerShape(t.radius - 2.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).defaultMinSize(minHeight = 48.dp).padding(horizontal = 15.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, if (text.isEmpty()) "Shuffle" else null, tint = tint ?: t.text, modifier = Modifier.size(19.dp))
        if (icon != null && text.isNotEmpty()) Spacer(Modifier.width(7.dp))
        if (text.isNotEmpty()) Text(text, color = tint ?: t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
    }
}

/** A round button for one clear action, such as play. */
@Composable
fun RoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, prominent: Boolean = false, size: Dp = 40.dp, enabled: Boolean = true, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Box(modifier.size(size).alpha(if (enabled) 1f else 0.45f).clip(CircleShape).background(if (prominent) t.accent else t.surface3)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = if (prominent) t.onAccent else t.accent, modifier = Modifier.size(size * 0.52f))
    }
}

/** A choice in a row of choices, or a filter that's on or off. */
@Composable
fun Chip(text: String, on: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.clip(RoundedCornerShape(50)).background(if (on) t.accent else t.surface2).border(1.dp, if (on) t.accent else t.line, RoundedCornerShape(50))
        .clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.defaultMinSize(minHeight = 38.dp).padding(horizontal = 15.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val c = if (on) t.onAccent else t.text
        if (icon != null) { Icon(icon, null, tint = c, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = c, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun Pill(text: String, tint: Color? = null) {
    val t = LocalSiphon.current
    Text(text, color = tint ?: t.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(t.surface3).padding(horizontal = 8.dp, vertical = 4.dp))
}

// MARK: - Words

/** A heading, with a way to everything behind it when there's more. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, link: String? = null, onClick: (() -> Unit)? = null) {
    val t = LocalSiphon.current
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = displayStyle(20), color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
        if (onClick != null) SeeAll(link ?: "See all", onClick)
    }
}

@Composable
fun SeeAll(text: String, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = t.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = t.accent, modifier = Modifier.size(20.dp))
    }
}

/**
 * A panel that rises from the bottom, open to its full height. When what's in it grows while it opens (a list that was
 * still loading), Material leaves it where it was first headed, with its buttons below the screen; [settle] is whatever
 * changes its height, and each change moves it to where it belongs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, vararg settle: Any?, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val t = LocalSiphon.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = t.bg) {
        // The panel is a window of its own, so the system's buttons need telling about the theme here too.
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) SideEffect {
            window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = t.isLight
        }
        LaunchedEffect(*settle) {
            repeat(3) { withFrameNanos { } }
            sheet.expand()
        }
        content()
    }
}

/** One line for a screen that needs its room: no connection, and what the grey means. A tap tries again. */
@Composable
fun OfflineLine(modifier: Modifier = Modifier, onRetry: () -> Unit) {
    val t = LocalSiphon.current
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(50)).clickable(onClickLabel = "Try again", role = Role.Button, onClick = onRetry).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(SiphonIcons.Offline, null, tint = t.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(9.dp))
        Text("Offline. Greyed-out titles need your server.", color = t.text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Something worth knowing at the top of a screen, with what to do about it. */
@Composable
fun Notice(title: String, text: String, modifier: Modifier = Modifier, icon: ImageVector = SiphonIcons.Offline, error: Boolean = false, button: String? = null, onClick: () -> Unit = {}) {
    val t = LocalSiphon.current
    Row(modifier.fillMaxWidth().card(t, 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (error) t.danger else t.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(text, color = t.text2, fontSize = 13.sp, lineHeight = 18.sp)
        }
        if (button != null) {
            Spacer(Modifier.width(8.dp))
            Text(button, color = t.accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp))
        }
    }
}

@Composable
fun Banner(text: String, kind: String = "info", modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    Row(modifier.fillMaxWidth().card(t, 12.dp)) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(if (kind == "error") t.danger else t.accent))
        Spacer(Modifier.width(10.dp))
        Text(text, color = if (kind == "error") t.text else t.text2, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

/** Nothing to show: why, and what to do about it. */
@Composable
fun EmptyState(title: String, message: String, modifier: Modifier = Modifier, icon: ImageVector = SiphonIcons.Movie, button: String? = null, onClick: () -> Unit = {}) {
    val t = LocalSiphon.current
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(t.surface2), contentAlignment = Alignment.Center) { Icon(icon, null, tint = t.accent, modifier = Modifier.size(30.dp)) }
        Text(title, style = displayStyle(21), color = t.text, textAlign = TextAlign.Center)
        Text(message, color = t.text2, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp))
        if (button != null) PrimaryButton(button, Modifier.padding(top = 6.dp), wide = false, onClick = onClick)
    }
}

@Composable
fun Loading(text: String? = null) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().padding(50.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        CircularProgressIndicator(color = t.accent)
        if (text != null) Text(text, color = t.text2, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

/** A thin bar for how far someone got, or how full something is. */
@Composable
fun ThinBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val t = LocalSiphon.current
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(t.surface3)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(height).clip(RoundedCornerShape(50)).background(t.accent))
    }
}

// MARK: - On this device

/** A green check when it's here, a ring while it's coming down, or what's wrong. Nothing when it isn't downloaded. */
@Composable
fun DeviceBadge(ratingKey: String, modifier: Modifier = Modifier) {
    val reach = LocalReach.current
    val mark = reach.marks.of(reach.serverId, ratingKey) ?: return
    val t = LocalSiphon.current
    Box(modifier.size(24.dp).clip(CircleShape).background(if (mark == DeviceMarks.Mark.READY) t.success else t.bg.copy(alpha = 0.88f)), contentAlignment = Alignment.Center) {
        when (mark) {
            DeviceMarks.Mark.READY -> Icon(Icons.Filled.Check, "On this device", tint = t.bg, modifier = Modifier.size(16.dp))
            DeviceMarks.Mark.FAILED -> Icon(Icons.Filled.Warning, "Download failed", tint = t.danger, modifier = Modifier.size(15.dp))
            DeviceMarks.Mark.PAUSED -> Icon(SiphonIcons.Pause, "Paused", tint = t.accent, modifier = Modifier.size(14.dp))
            DeviceMarks.Mark.WORKING -> reach.serverId?.let { DownloadRing(DownloadRecord.makeId(it, ratingKey)) }
        }
    }
}

/** Only this follows the bytes, so a poster redraws its ring and nothing else. */
@Composable
private fun DownloadRing(id: String) {
    val t = LocalSiphon.current
    val engine = SiphonApp.instance.downloads
    val live by engine.live.collectAsState()
    val records by engine.records.collectAsState()
    val r = records.firstOrNull { it.id == id } ?: return
    val fraction = if (r.state == DownloadState.CONVERTING) ((r.serverProgress ?: 0.0) / 100).toFloat()
        else if (r.bytesTotal > 0) (minOf(r.bytesTotal, r.bytesDone + (live[id] ?: 0)).toFloat() / r.bytesTotal) else 0f
    CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(16.dp), strokeWidth = 2.5.dp, color = t.accent, trackColor = t.surface3)
}

/** On a show's poster: a check when it's all here, "4 of 26" when some of it is. */
@Composable
fun ShowBadge(show: PlexMetadata, modifier: Modifier = Modifier) {
    val reach = LocalReach.current
    val ready = reach.marks.ready(reach.serverId, show.ratingKey)
    if (ready == 0) return
    val t = LocalSiphon.current
    val total = maxOf(show.leafCount ?: 0, ready)
    Row(modifier.clip(RoundedCornerShape(50)).background(t.success).padding(horizontal = if (ready >= total) 4.dp else 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ready >= total) Icon(Icons.Filled.Check, "All episodes are on this device", tint = t.bg, modifier = Modifier.size(16.dp))
        else Text("$ready of $total", color = t.bg, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

// MARK: - Menus and fields

/** A drop-down list of choices in the app's own look. */
@Composable
fun Menu(open: Boolean, onDismiss: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val t = LocalSiphon.current
    androidx.compose.material3.DropdownMenu(open, onDismiss, shape = RoundedCornerShape(t.radius), containerColor = t.surface2, content = content)
}

@Composable
fun MenuTitle(text: String) {
    Text(text, color = LocalSiphon.current.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 260.dp).padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
fun MenuItem(text: String, icon: ImageVector? = null, enabled: Boolean = true, danger: Boolean = false, checked: Boolean = false, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val tint = if (danger) t.danger else t.text
    androidx.compose.material3.DropdownMenuItem(text = { Text(text, color = tint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = onClick, enabled = enabled,
        leadingIcon = icon?.let { { Icon(it, null, tint = if (danger) t.danger else t.text2, modifier = Modifier.size(20.dp)) } },
        trailingIcon = if (checked) ({ Icon(Icons.Filled.Check, "Chosen", tint = t.accent, modifier = Modifier.size(20.dp)) }) else null)
}

/** A search box that filters as you type. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onDone: () -> Unit = {}) {
    val t = LocalSiphon.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    androidx.compose.material3.OutlinedTextField(value, onChange, modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(50),
        placeholder = { Text(hint, color = t.text3, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Filled.Search, null, tint = t.text3) },
        trailingIcon = if (value.isEmpty()) null else ({ IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, "Clear", tint = t.text3) } }),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keyboard?.hide(); onDone() }),
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedBorderColor = t.accent, unfocusedBorderColor = t.line, focusedContainerColor = t.surface,
            unfocusedContainerColor = t.surface, focusedTextColor = t.text, unfocusedTextColor = t.text, cursorColor = t.accent))
}
