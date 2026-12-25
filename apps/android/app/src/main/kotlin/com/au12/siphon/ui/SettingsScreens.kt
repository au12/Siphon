package com.au12.siphon.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.core.content.FileProvider
import coil3.SingletonImageLoader
import com.au12.siphon.AppLog
import com.au12.siphon.BuildConfig
import com.au12.siphon.DeviceMarks
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.ConnectionPicker
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.Spec
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.trackers.TrackerSync
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class SettingsPageId { ACCOUNT, SERVER, STREAMING, PLAYER, DOWNLOADS, STORAGE, LOOK, HELP, ABOUT }

/** Settings: one short list where every row says how things stand, and a page behind each. */
@Composable
fun SettingsScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val prefs = app.prefs
    val state by app.session.state.collectAsState()
    val trackers by TrackerSync.tokens.collectAsState()
    val home by prefs.streamQualityHome.collectAsState()
    val away by prefs.streamQualityAway.collectAsState()
    val engine by prefs.engine.collectAsState()
    val subtitles by prefs.subtitleStyle.collectAsState()
    val preset by prefs.defaultPreset.collectAsState()
    val cellular by prefs.allowCellular.collectAsState()
    val limit by prefs.storageLimitGB.collectAsState()
    val posters by prefs.posterSize.collectAsState()
    val debug by prefs.debugLog.collectAsState()
    fun quality(id: String) = Spec.streaming.firstOrNull { it.id == id }?.name ?: id
    fun open(p: SettingsPageId) = nav.push(Screen.SettingsPage(p))
    val name = state.server?.name ?: "No server"

    Column(Modifier.fillMaxSize()) {
        TopBar("Settings", onBack = if (nav.canPop) ({ nav.pop() }) else null)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = margin()).padding(bottom = 30.dp)) {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                StatusNotices(nav)
                Group("Connections") {
                    SettingsRow(Icons.Filled.AccountCircle, "Plex account", if (state.needsSignIn) "Sign in again"
                        else "${state.account?.title ?: state.account?.username ?: "Signed in"}${if (state.account?.hasPlexPass == true) ", Plex Pass" else ""}", if (state.needsSignIn) t.danger else t.success) { open(SettingsPageId.ACCOUNT) }
                    SettingsRow(SiphonIcons.Storage, "Server", when (state.link) {
                        Session.Link.Online -> "Connected to $name"
                        is Session.Link.Offline -> "$name is out of reach"
                        else -> "Connecting to $name…"
                    }, if (state.isOnline) t.success else t.text3) { open(SettingsPageId.SERVER) }
                    SettingsRow(Icons.Filled.CheckCircle, "Trackers", trackers.keys.joinToString { it.title }.ifEmpty { "None connected" }) { nav.push(Screen.Trackers) }
                }
                Group("Watching") {
                    SettingsRow(SiphonIcons.Tv, "Streaming quality", "${quality(home)} at home, ${quality(away)} away") { open(SettingsPageId.STREAMING) }
                    SettingsRow(Icons.Filled.PlayArrow, "Player", when (engine) { "mpv" -> "Always mpv"; "native" -> "Always the built-in player"; else -> "Picks the best player for each file" }) { open(SettingsPageId.PLAYER) }
                    SettingsRow(SiphonIcons.Subtitles, "Subtitles", "${subtitles.clampedSize} % size") { nav.push(Screen.SubtitleStyle) }
                }
                Group("This device") {
                    SettingsRow(SiphonIcons.Download, "Downloads", "${Spec.presets.firstOrNull { it.id == preset }?.name ?: "Original"} quality, ${if (cellular) "any network" else "Wi-Fi only"}") { open(SettingsPageId.DOWNLOADS) }
                    SettingsRow(SiphonIcons.Storage, "Storage", remember(limit) { "${Format.bytes(app.downloads.usedBytes)} used${if (limit > 0) " of $limit GB" else ""}, ${Format.bytes(app.downloads.freeBytes())} free" }) { open(SettingsPageId.STORAGE) }
                    SettingsRow(SiphonIcons.Palette, "Look", "${t.name} theme, $posters posters") { open(SettingsPageId.LOOK) }
                }
                Group("Help") {
                    SettingsRow(Icons.Filled.Build, "Help and support", if (debug) "Debug mode is on" else "Check everything, or make a report", if (debug) t.accent else null) { open(SettingsPageId.HELP) }
                    SettingsRow(Icons.Filled.Info, "About", "Version ${BuildConfig.VERSION_NAME}") { open(SettingsPageId.ABOUT) }
                }
                Text("Siphon ${BuildConfig.VERSION_NAME} · free and open source", color = t.text3, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Group(title: String, rows: @Composable () -> Unit) {
    val t = LocalSiphon.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp, modifier = Modifier.padding(start = 6.dp).semantics { heading() })
        Column(Modifier.fillMaxWidth().card(t, 0.dp)) { rows() }
    }
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, status: String, dot: Color? = null, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(t.surface3), contentAlignment = Alignment.Center) { Icon(icon, null, tint = t.accent, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dot != null) { Box(Modifier.size(7.dp).clip(CircleShape).background(dot)); Spacer(Modifier.width(6.dp)) }
                Text(status, color = t.text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = t.text3)
    }
}

// MARK: - Pages

/** One settings page: what it's for in a sentence, then its controls. Everything saves as it changes. */
@Composable
fun SettingsPageScreen(nav: Nav, page: SettingsPageId) {
    val (title, about) = when (page) {
        SettingsPageId.ACCOUNT -> "Plex account" to "Siphon signs in to Plex as you, straight from this device. Only Plex's sign-in token is kept, encrypted."
        SettingsPageId.SERVER -> "Server" to "The Plex server Siphon shows. At home it connects over your own network; away, the way Plex sets up."
        SettingsPageId.STREAMING -> "Streaming quality" to "Used when something isn't downloaded. Original plays the file as it is; anything lower asks your server to convert it as you watch. You can change it in the player at any time."
        SettingsPageId.PLAYER -> "Player" to "Siphon has two players. The built-in one uses the least battery; mpv plays every format. Automatic uses the built-in player whenever it can play the file."
        SettingsPageId.DOWNLOADS -> "Downloads" to "How new downloads are made. Smaller qualities are converted by your server first, which needs Plex Pass."
        SettingsPageId.STORAGE -> "Storage" to "How much room Siphon may use. Downloads you made yourself are never removed on their own."
        SettingsPageId.LOOK -> "Look" to "Colours and poster sizes. Every theme is free, and you can make your own."
        SettingsPageId.HELP -> "Help and support" to "If something isn't working, check everything first. If that doesn't settle it, a report shows what happened."
        SettingsPageId.ABOUT -> "About" to "Your Plex library on Android, iPhone, iPad and Mac, online and off."
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(title, onBack = { nav.pop() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = margin()).padding(bottom = 30.dp)) {
            Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(about, color = LocalSiphon.current.text2, fontSize = 14.sp, lineHeight = 20.sp)
                when (page) {
                    SettingsPageId.ACCOUNT -> AccountSettings(nav)
                    SettingsPageId.SERVER -> ServerSettings()
                    SettingsPageId.STREAMING -> StreamingSettings()
                    SettingsPageId.PLAYER -> PlayerSettings()
                    SettingsPageId.DOWNLOADS -> DownloadSettings()
                    SettingsPageId.STORAGE -> StorageSettings()
                    SettingsPageId.LOOK -> LookSettings(nav)
                    SettingsPageId.HELP -> HelpSettings(nav)
                    SettingsPageId.ABOUT -> AboutSettings()
                }
            }
        }
    }
}

/** Controls that belong together, with a line under them when they need explaining. */
@Composable
private fun Block(footer: String? = null, content: @Composable () -> Unit) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().card(t, 0.dp)) { content() }
    if (footer != null) Text(footer, color = t.text3, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 6.dp))
}

@Composable
private fun Line(label: String, value: String? = null, tint: Color? = null, onClick: (() -> Unit)? = null) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = tint ?: if (onClick != null && value == null) t.accent else t.text, modifier = Modifier.weight(1f), fontWeight = if (onClick != null && value == null) FontWeight.SemiBold else FontWeight.Normal)
        value?.let { Text(it, color = t.text2) }
    }
}

/** How something stands now, with a light, a bold line and a plain one. */
@Composable
private fun StateLine(color: Color, title: String, text: String) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
        Box(Modifier.padding(top = 6.dp).size(11.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(12.dp))
        Column { Text(title, color = t.text, fontWeight = FontWeight.SemiBold); Text(text, color = t.text2, fontSize = 13.sp, lineHeight = 18.sp) }
    }
}

/** Asks in place before doing something that can't be undone. */
@Composable
private fun Careful(label: String, consequence: String, action: String, keep: String = "Keep", run: () -> Unit) {
    val t = LocalSiphon.current
    var asking by remember { mutableStateOf(false) }
    if (!asking) { Line(label, tint = t.danger) { asking = true }; return }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(consequence, color = t.text2, fontSize = 14.sp, lineHeight = 20.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { SecondaryButton(action, tint = t.danger) { asking = false; run() }; SecondaryButton(keep) { asking = false } }
    }
}

@Composable
private fun AccountSettings(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val marks by app.library.marks.collectAsState()
    var switching by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (state.homeUsers.isEmpty()) app.session.loadHomeUsers() }
    Block {
        if (state.needsSignIn) {
            StateLine(t.danger, "Plex wants you to sign in again", "Downloads and your saved library keep working until you do.")
            Line("Sign in again") { nav.push(Screen.SignInAgain) }
        } else StateLine(t.success, "Signed in as ${state.account?.username ?: "you"}", if (state.account?.hasPlexPass == true) "Plex Pass is active, so downloads can be converted to smaller sizes."
            else "No Plex Pass. Downloads are the original files; converting to smaller sizes needs Plex Pass.")
    }
    if (state.homeUsers.isNotEmpty()) Block("Everyone in your Plex Home has their own watch history. Downloads stay on this device for everyone.") {
        Line("Who's watching", state.account?.title ?: state.account?.username ?: "") { switching = true }
    }
    Block { Careful("Sign out", "Signing out clears the saved library and the queue. Your ${marks.items.count { it.value == DeviceMarks.Mark.READY }} downloads stay and can be watched after signing in again.", "Sign out", "Stay signed in") { app.signOut() } }
    if (switching) ProfileSwitcher { switching = false }
}

@Composable
private fun ServerSettings() {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    Block {
        when (val link = state.link) {
            Session.Link.Online -> StateLine(t.success, "Connected", if (state.client?.let { ConnectionPicker.isLocal(it.base) } == true) "Over your home network." else "Over the internet.")
            is Session.Link.Offline -> StateLine(t.text3, "Out of reach", "${link.why} Siphon keeps trying while it's open.")
            else -> StateLine(t.accent, "Connecting…", "Trying every address Plex has for this server.")
        }
        Line("Check the connection") { app.session.retry() }
    }
    if (state.servers.size > 1) Block {
        state.servers.forEach { s ->
            Row(Modifier.fillMaxWidth().clickable { app.scope.launch { app.session.select(s.id); app.library.open(); app.library.loadHome() } }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(s.name, color = t.text); Text(if (s.owned) "Yours" else "Shared with you", color = t.text3, fontSize = 13.sp) }
                if (s.id == state.server?.id) Icon(Icons.Filled.Check, "In use", tint = t.accent)
            }
        }
    }
    if (state.isOnline) Block {
        Line("Downloads", if (state.downloadsAllowed) "Allowed" else "Not allowed by the owner")
        if (state.server?.owned == true) Line("HEVC when converting", state.hevcEncoding?.let { if (it) "On" else "Off" } ?: "Unknown")
    }
}

@Composable
private fun StreamingSettings() {
    val prefs = SiphonApp.instance.prefs
    val home by prefs.streamQualityHome.collectAsState()
    val away by prefs.streamQualityAway.collectAsState()
    val cellular by prefs.streamQualityCellular.collectAsState()
    val choices = Spec.streaming.map { it.id to it.name }
    Block {
        PickRow("At home", home, choices) { prefs.set("streamQualityHome", it) }
        PickRow("Away from home", away, choices) { prefs.set("streamQualityAway", it) }
        PickRow("On mobile data", cellular, choices) { prefs.set("streamQualityCellular", it) }
    }
}

@Composable
private fun PlayerSettings() {
    val prefs = SiphonApp.instance.prefs
    val engine by prefs.engine.collectAsState()
    val scaling by prefs.videoScaling.collectAsState()
    val next by prefs.autoplayNext.collectAsState()
    val skip by prefs.showSkipButtons.collectAsState()
    val intro by prefs.autoSkipIntro.collectAsState()
    val credits by prefs.autoSkipCredits.collectAsState()
    val tracks by prefs.rememberTracks.collectAsState()
    val native by prefs.preferNativeContainer.collectAsState()
    val software by prefs.avoidSoftwareDecode.collectAsState()
    Block {
        PickRow("Player", engine, listOf("auto" to "Automatic", "mpv" to "mpv", "native" to "Built-in")) { prefs.set("engine", it) }
        PickRow("Picture", scaling, listOf("fit" to "Fit", "fill" to "Fill", "stretch" to "Stretch")) { prefs.set("videoScaling", it) }
    }
    Block("Siphon remembers the languages you pick for each show and movie.") {
        SwitchRow("Play the next episode", next) { prefs.set("autoplayNext", it) }
        SwitchRow("Show skip intro and credits", skip) { prefs.set("showSkipButtons", it) }
        SwitchRow("Skip intros by itself", intro) { prefs.set("autoSkipIntro", it) }
        SwitchRow("Skip credits by itself", credits) { prefs.set("autoSkipCredits", it) }
        SwitchRow("Remember audio and subtitles", tracks) { prefs.set("rememberTracks", it) }
    }
    Block("Preferring the built-in player asks Plex to repackage MKV downloads as MP4, without re-encoding. Avoiding software decoding converts formats this device's chip can't play itself, which saves battery.") {
        SwitchRow("Prefer the built-in player", native) { prefs.set("preferNativeContainer", it) }
        SwitchRow("Avoid software decoding", software) { prefs.set("avoidSoftwareDecode", it) }
    }
}

@Composable
private fun DownloadSettings() {
    val prefs = SiphonApp.instance.prefs
    val context = LocalContext.current
    val preset by prefs.defaultPreset.collectAsState()
    val atOnce by prefs.simultaneous.collectAsState()
    val cellular by prefs.allowCellular.collectAsState()
    val charging by prefs.chargingOnly.collectAsState()
    val notify by prefs.notify.collectAsState()
    Block {
        PickRow("Quality to start with", preset, Spec.presets.map { it.id to it.name }) { prefs.set("defaultPreset", it) }
        PickRow("Downloads at once", "$atOnce", (1..4).map { "$it" to "$it" }) { prefs.set("simultaneous", it.toInt()) }
    }
    Block("Without mobile data, downloads wait for Wi-Fi. Data Saver and metered Wi-Fi count as mobile data. \"Now\" on a waiting download skips these for that one.") {
        SwitchRow("Use mobile data", cellular) { prefs.set("allowCellular", it) }
        SwitchRow("Only while charging", charging) { prefs.set("chargingOnly", it) }
    }
    Block { SwitchRow("Tell me when downloads are ready", notify) { on -> prefs.set("notify", on); if (on) (context as? MainActivity)?.askForNotifications() } }
}

@Composable
private fun StorageSettings() {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val prefs = app.prefs
    val records by app.downloads.records.collectAsState()
    val limit by prefs.storageLimitGB.collectAsState()
    val keep by prefs.keepFreeGB.collectAsState()
    val room by prefs.makeRoom.collectAsState()
    val artwork by prefs.saveArtwork.collectAsState()
    val scope = rememberCoroutineScope()
    val watched = records.filter { it.state == DownloadState.READY && it.watched }
    StorageMeter(Modifier.fillMaxWidth().card(t, 14.dp))
    Block("Only episodes Siphon downloaded to keep a show topped up are removed, oldest first.") {
        PickRow("Most downloads may use", "$limit", listOf("0" to "No limit") + listOf(8, 16, 32, 64, 128, 256, 512).map { "$it" to "$it GB" }) { prefs.set("storageLimitGB", it.toInt()) }
        PickRow("Always keep free", "$keep", listOf(1, 2, 5, 10, 20).map { "$it" to "$it GB" }) { prefs.set("keepFreeGB", it.toInt()) }
        SwitchRow("Remove watched episodes to make room", room) { prefs.set("makeRoom", it) }
    }
    Block("Saves the posters of your whole library on Wi-Fi, so it looks complete without a connection.") {
        SwitchRow("Save posters for offline", artwork) { prefs.set("saveArtwork", it); if (it) app.library.saveArtwork() }
        Line("Saved artwork", remember { Format.bytes(coil3.SingletonImageLoader.get(app).diskCache?.size ?: 0) })
    }
    if (watched.isNotEmpty()) Block {
        Careful("Remove watched downloads", "${Format.bytes(watched.sumOf { it.bytesDone })} will be freed. The titles stay on your server.", "Remove ${watched.size} downloads") { scope.launch { watched.forEach { app.downloads.remove(it.id) } } }
    }
}

@Composable
private fun LookSettings(nav: Nav) {
    val t = LocalSiphon.current
    val prefs = SiphonApp.instance.prefs
    val themeId by prefs.themeId.collectAsState()
    val custom by prefs.customTheme.collectAsState()
    val accent by prefs.accentHex.collectAsState()
    val posters by prefs.posterSize.collectAsState()
    val showContinue by prefs.showContinueWatching.collectAsState()
    Column(Modifier.fillMaxWidth().card(t, 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        (SiphonColors.all + listOfNotNull(custom?.let { SiphonColors.fromPalette(it) })).chunked(if (isWide()) 5 else 3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { c -> ThemeTile(c, themeId == c.id, Modifier.weight(1f)) { prefs.set("themeId", c.id) } }
                repeat((if (isWide()) 5 else 3) - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    Block {
        if (themeId != "custom") {
            ColorRow("Accent colour", accent.ifEmpty { SiphonColors.named(themeId).accent.toHex() }) { prefs.set("accentHex", it) }
            if (accent.isNotEmpty()) Line("Use the theme's own accent") { prefs.set("accentHex", "") }
        }
        Line(if (custom == null) "Make your own theme" else "Edit your theme") { nav.push(Screen.ThemeEditor) }
        Line("Add a shared theme") { nav.push(Screen.ThemeImport()) }
    }
    Block {
        PickRow("Posters", posters, listOf("small" to "Small", "medium" to "Medium", "large" to "Large")) { prefs.set("posterSize", it) }
        SwitchRow("Continue watching on Home", showContinue) { prefs.set("showContinueWatching", it) }
    }
}

/** A theme as a small picture of itself. */
@Composable
private fun ThemeTile(c: SiphonColors, on: Boolean, modifier: Modifier, pick: () -> Unit) {
    val t = LocalSiphon.current
    val shape = RoundedCornerShape(11.dp)
    Column(modifier.clip(shape).clickable(role = Role.RadioButton, onClick = pick).semantics { selected = on }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.fillMaxWidth().clip(shape).background(c.bg).border(if (on) 2.5.dp else 1.dp, if (on) t.accent else t.line, shape).padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(3) { Box(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(3.dp)).background(c.surface3)) } }
            Box(Modifier.width(38.dp).height(9.dp).clip(RoundedCornerShape(3.dp)).background(c.accent))
        }
        Text(c.name, color = if (on) t.text else t.text2, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun HelpSettings(nav: Nav) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val debug by app.prefs.debugLog.collectAsState()
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<List<Checkup.Result>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(false) }
    Block {
        checks.forEach { c ->
            StateLine(if (c.ok) t.success else t.danger, c.title, c.detail)
            c.fix?.let { fix -> Line(fix.label) { fix.run(app, nav); checks = emptyList() } }
        }
        Line(if (checking) "Checking…" else if (checks.isEmpty()) "Check everything" else "Check again") {
            if (!checking) scope.launch {
                checking = true
                checks = emptyList()
                for (step in Checkup.steps) checks = checks + step(app)
                checking = false
            }
        }
    }
    Block("One text file with what Siphon has been doing. Your sign-in, email, server address and people's names are left out. Titles of movies and shows are in it. It goes nowhere unless you share it.") {
        Line(if (making) "Making the report…" else "Make a report") {
            if (!making) scope.launch {
                making = true
                runCatching { Checkup.report(app) }.onSuccess { file ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the Siphon report"))
                }.onFailure { toast("Couldn't make the report: ${it.message}") }
                making = false
            }
        }
    }
    Block("Records in more detail for a week, then turns itself off. Turn it on, make the problem happen, mark the moment, and make a report.") {
        SwitchRow("Debug mode", debug) { app.prefs.set("debugLog", it) }
        if (debug) Line("Mark this moment") { AppLog.info("===== Marked by the person ====="); toast("Marked") }
        Careful("Delete the log", "What Siphon has recorded on this device will be gone.", "Delete") { AppLog.clear(); toast("Deleted") }
    }
}

@Composable
private fun AboutSettings() {
    val t = LocalSiphon.current
    val context = LocalContext.current
    Block {
        Line("Version", BuildConfig.VERSION_NAME)
        Line("Android", Build.VERSION.RELEASE)
        Line("Siphon on GitHub") { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/au12/Siphon"))) } }
    }
    Text("Free and open source under the MIT licence. It plays with mpv (libmpv, GPL-3.0) and Media3 ExoPlayer. Type: Fraunces and Radio Canada (SIL Open Font License). Not affiliated with Plex, Inc.",
        color = t.text3, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 6.dp))
}
