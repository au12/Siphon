package com.au12.siphon.ui

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Languages
import com.au12.siphon.core.LocalSubtitle
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexException
import com.au12.siphon.core.PlexHomeUser
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.PlexStream
import com.au12.siphon.player.PlayerActivity
import com.au12.siphon.player.PlayerModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon

/** Parts that are built but not switched on yet. Music arrives with the music player. */
object Features {
    const val music = true
}

/** The kinds of search results Siphon can open. */
private fun openable(m: PlexMetadata): Boolean = when (m.type) {
    "movie", "show", "season", "episode", "collection" -> true
    "playlist" -> Features.music || m.playlistType != "audio"
    "artist", "album", "track" -> Features.music
    else -> false
}

// MARK: - Search

@Composable
fun SearchScreen(nav: Nav) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    var query by remember { mutableStateOf(com.au12.siphon.Demo.search ?: "") }
    var hubs by remember { mutableStateOf<List<PlexHub>>(emptyList()) }
    var answered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val cardWidth = posterWidth() + 14.dp
    LaunchedEffect(query, state.client?.base) {
        val q = query.trim()
        if (q.isEmpty()) { hubs = emptyList(); error = null; answered = ""; return@LaunchedEffect }
        delay(300)
        val c = state.client ?: return@LaunchedEffect
        try {
            hubs = c.searchHubs(q).mapNotNull { h -> h.copy(metadata = h.metadata.filter(::openable)).takeIf { it.metadata.isNotEmpty() } }
            answered = q
            error = null
        } catch (e: Exception) {
            error = "Search failed: ${e.message}"
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Search")
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            placeholder = { Text("Movies and shows") },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = t.accent, unfocusedBorderColor = t.line, focusedTextColor = t.text, unfocusedTextColor = t.text, cursorColor = t.accent))
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(16.dp)) {
                    when {
                        !state.isOnline -> Banner("Search needs a connection to your server.", "warning")
                        query.isBlank() -> EmptyState("Search ${state.server?.name ?: "Plex"}", "Movies, shows, episodes, collections and playlists.")
                        hubs.isEmpty() && error == null && answered != query.trim() ->
                            Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = t.accent) }
                        hubs.isEmpty() && error == null -> EmptyState("No results", "Nothing on ${state.server?.name ?: "the server"} matches \u201C$query\u201D.")
                    }
                    error?.let { Banner(it, "error") }
                }
            }
            for (hub in hubs) {
                item(key = "h-${hub.title}") { SectionTitle(hub.title, Modifier.padding(start = 20.dp, top = 14.dp, bottom = 10.dp)) }
                item(key = "r-${hub.title}") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(hub.metadata, key = { it.ratingKey }) { m -> Box(Modifier.width(cardWidth)) { PosterCell(m) { nav.push(route(m)) } } }
                    }
                }
            }
        }
    }
}

// MARK: - Library views

/** A library's own rows from the server (Recommended). */
@Composable
fun SectionHubs(nav: Nav, section: PlexDirectory) {
    val state by SiphonApp.instance.session.state.collectAsState()
    var hubs by remember { mutableStateOf<List<PlexHub>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val cardWidth = posterWidth() + 14.dp
    LaunchedEffect(section.key, state.client?.base) {
        val c = state.client ?: return@LaunchedEffect
        try { hubs = c.sectionHubs(section.key).filter { it.metadata.isNotEmpty() } } catch (e: Exception) { error = "Couldn't load ${section.title}: ${e.message}" }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        error?.let { e -> item { Banner(e, "error", Modifier.padding(20.dp)) } }
        for (hub in hubs) {
            item(key = "h-${hub.title}") { SectionTitle(hub.title, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 10.dp)) }
            item(key = "r-${hub.title}") {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(hub.metadata, key = { it.ratingKey }) { m -> Box(Modifier.width(cardWidth)) { PosterCell(m) { nav.push(route(m)) } } }
                }
            }
        }
    }
}

/** A library's collections, as a poster grid. */
@Composable
fun SectionCollections(nav: Nav, section: PlexDirectory) {
    val state by SiphonApp.instance.session.state.collectAsState()
    var items by remember { mutableStateOf<List<PlexMetadata>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(section.key, state.client?.base) {
        val c = state.client ?: return@LaunchedEffect
        try { items = c.collections(section.key) } catch (e: Exception) { error = "Couldn't load collections: ${e.message}" }
    }
    Column {
        error?.let { Banner(it, "error", Modifier.padding(20.dp)) }
        if (items?.isEmpty() == true) EmptyState("No collections", "${section.title} has no collections yet.")
        LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(items ?: emptyList(), key = { it.ratingKey }) { m -> PosterCell(m) { nav.push(route(m)) } }
        }
    }
}

// MARK: - Collections and playlists

@Composable
fun CollectionScreen(nav: Nav, collection: PlexMetadata) {
    ListOfTitles(nav, collection, isPlaylist = false)
}

@Composable
fun PlaylistScreen(nav: Nav, playlist: PlexMetadata) {
    ListOfTitles(nav, playlist, isPlaylist = true)
}

@Composable
private fun ListOfTitles(nav: Nav, parent: PlexMetadata, isPlaylist: Boolean) {
    val t = LocalSiphon.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val state by SiphonApp.instance.session.state.collectAsState()
    var items by remember { mutableStateOf<List<PlexMetadata>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf<List<PlexMetadata>?>(null) }
    LaunchedEffect(parent.ratingKey, state.client?.base) {
        val c = state.client ?: return@LaunchedEffect
        try { items = if (isPlaylist) c.playlistItems(parent.ratingKey) else c.collectionItems(parent.ratingKey) }
        catch (e: Exception) { error = "Couldn't load ${parent.title}: ${e.message}" }
    }
    val playable = items.filter { it.isPlayable }
    Column(Modifier.fillMaxSize()) {
        TopBar(parent.title, onBack = { nav.pop() })
        LazyVerticalGrid(GridCells.Adaptive(posterWidth()), Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    parent.summary?.takeIf { it.isNotBlank() }?.let { Text(it, color = t.text2, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    Text("${items.size} ${if (items.size == 1) "title" else "titles"}", color = t.text3, fontSize = 12.sp)
                    if (playable.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val server = state.server
                        if (state.isOnline && server != null) {
                            PrimaryButton("Play all", Modifier.weight(1f)) {
                                PlayerActivity.stream(context, server.id, playable[0].ratingKey, playable.drop(1).map { it.ratingKey })
                            }
                        }
                        SecondaryButton("Download all") { if (state.downloadsAllowed) sheet = playable }
                    }
                    error?.let { Banner(it, "error") }
                }
            }
            items(items, key = { it.ratingKey }) { m -> PosterCell(m) { nav.push(route(m)) } }
        }
    }
    sheet?.let { list -> QualitySheet(list) { sheet = null } }
}

// MARK: - Subtitle search

/** Plex's subtitle search for what's playing; a subtitle added is saved on the server and next to a download. */
@Composable
fun SubtitleSearchDialog(model: PlayerModel, onDone: () -> Unit) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val scope = rememberCoroutineScope()
    val languages = remember {
        val device = androidx.core.os.LocaleListCompat.getAdjustedDefault().let { l -> (0 until l.size()).mapNotNull { l[it]?.language } }
        (device + listOf("en", "es", "fr", "de", "it", "pt", "nl", "sv", "ja", "ko", "zh")).mapNotNull { Languages.key(it) }.distinct()
    }
    var language by remember { mutableStateOf(languages.firstOrNull() ?: "eng") }
    var results by remember { mutableStateOf<List<PlexStream>?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun client(): PlexServerClient? = model.item.stream?.client ?: app.session.client(model.item.serverId)
    LaunchedEffect(language) {
        results = null
        error = null
        try { results = client()?.searchSubtitles(model.item.ratingKey, language) ?: run { error = "Your server isn't reachable."; emptyList() } }
        catch (e: Exception) { error = "Search failed: ${e.message}"; results = emptyList() }
    }
    fun add(r: PlexStream) {
        val key = r.key ?: return
        adding = key
        scope.launch {
            try {
                val c = client() ?: throw PlexException.Unreachable("the server isn't reachable.")
                val before = model.item.source.subtitles.map { it.id }.toSet()
                c.addSubtitle(model.item.ratingKey, key)
                // The server now lists the new file with the title's streams; fetch it like any subtitle file.
                val meta = c.metadata(model.item.ratingKey)
                val subs = meta.sourceMedia(meta.bestMediaIndex)?.subtitles ?: emptyList()
                val added = subs.lastOrNull { it.id !in before && it.external && it.isText && it.key != null }
                    ?: subs.lastOrNull { it.external && it.isText && it.key != null } ?: throw PlexException.BadResponse
                val bytes = c.http.send("GET", c.absolute(added.key!!), c.token, timeoutSeconds = 30).first
                val ext = if (added.codec == "webvtt") "vtt" else added.codec
                val sub = LocalSubtitle(added.id, "sub-${added.id}.$ext", added.codec, added.language ?: language, added.title ?: r.displayTitle, added.forced)
                val file = model.record?.let { app.downloads.addSubtitle(it.id, sub, bytes) }
                    ?: File(app.cacheDir, "stream-subtitles/${model.item.ratingKey}").apply { mkdirs() }.let { d -> File(d, sub.fileName).also { it.writeBytes(bytes) } }
                model.addSubtitleFile(sub, file)
                AppLog.info("Added a subtitle from ${r.providerTitle ?: "Plex"} to ${model.item.displayTitle}")
                onDone()
            } catch (e: Exception) {
                error = "Couldn't add it: ${e.message}"
            } finally {
                adding = null
            }
        }
    }
    AlertDialog(onDismissRequest = onDone, title = { Text("Find subtitles") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            var open by remember { mutableStateOf(false) }
            Box {
                SecondaryButton(java.util.Locale(language).displayLanguage.ifEmpty { language }) { open = true }
                DropdownMenu(open, { open = false }) {
                    languages.forEach { l -> DropdownMenuItem(text = { Text(java.util.Locale(l).displayLanguage.ifEmpty { l }) }, onClick = { open = false; language = l }) }
                }
            }
            error?.let { Text(it, color = t.danger, fontSize = 13.sp) }
            val list = results
            when {
                list == null -> Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = t.accent) }
                list.isEmpty() && error == null -> Text("Nothing found in this language.", color = t.text3)
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list, key = { it.key ?: it.id.toString() }) { r ->
                        Row(Modifier.fillMaxWidth().clickable(enabled = adding == null) { add(r) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.displayTitle ?: r.extendedDisplayTitle ?: "Subtitles", color = t.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(r.providerTitle, if (r.hearingImpaired == true) "Hearing impaired" else null).joinToString(" · "), color = t.text3, fontSize = 12.sp)
                            }
                            if (adding == r.key) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = t.accent)
                            else r.score?.let { Text("${it.toInt()}", color = t.text2, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDone) { Text("Done", color = t.accent) } })
}

// MARK: - Plex Home profiles

@Composable
fun ProfileSwitcher(onDone: () -> Unit) {
    val t = LocalSiphon.current
    val session = SiphonApp.instance.session
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var pinFor by remember { mutableStateOf<PlexHomeUser?>(null) }
    var pin by remember { mutableStateOf("") }
    var working by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { session.loadHomeUsers() }
    fun switch(user: PlexHomeUser, code: String?) {
        working = user.id
        error = null
        scope.launch {
            try { session.switchUser(user, code); onDone() }
            catch (e: PlexException.WrongPin) { error = "That PIN isn't right." }
            catch (e: Exception) { error = "Couldn't switch to ${user.title}: ${e.message}" }
            finally { working = null }
        }
    }
    AlertDialog(onDismissRequest = onDone, title = { Text("Who's watching?") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.homeUsers.isEmpty()) CircularProgressIndicator(color = t.accent)
            state.homeUsers.forEach { u ->
                val current = state.account?.id == u.id
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = working == null) {
                    if (current) onDone() else if (u.protected) { pinFor = u; pin = "" } else switch(u, null)
                }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(if (current) t.accent else t.surface3), contentAlignment = Alignment.Center) {
                        Text(u.title.take(1).uppercase(), color = if (current) t.onAccent else t.text, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(u.title + if (u.protected) " 🔒" else "", color = if (current) t.accent else t.text, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                        if (u.restricted) Text("Managed", color = t.text3, fontSize = 12.sp)
                    }
                    if (working == u.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = t.accent)
                }
            }
            pinFor?.let { u ->
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8) }, label = { Text("PIN for ${u.title}") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                PrimaryButton("Switch", enabled = pin.length >= 4 && working == null) { switch(u, pin) }
            }
            error?.let { Text(it, color = t.danger, fontSize = 13.sp) }
            Text("Downloads stay for everyone; each keeps the watch state of the profile that downloaded it.", color = t.text3, fontSize = 12.sp)
        }
    }, confirmButton = { TextButton(onClick = onDone) { Text("Close", color = t.accent) } })
}

// MARK: - Another player

/** Hands a downloaded file to another app (VLC, MX Player, a file manager). Streams can't: their address carries the sign-in. */
fun openElsewhere(context: Context, r: DownloadRecord) {
    val app = SiphonApp.instance
    val file = app.downloads.file(r, 0)
    val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", file) }.getOrNull() ?: return
    val mime = when (file.extension.lowercase()) { "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; else -> "video/*" }
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(view, "Open ${r.displayTitle} in").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// MARK: - Ratings

/** Your stars for a title (saved to the server), with the critics' and audience scores Plex has. */
@Composable
fun RatingRow(item: PlexMetadata) {
    val t = LocalSiphon.current
    val state by SiphonApp.instance.session.state.collectAsState()
    val scope = rememberCoroutineScope()
    // 0 to 10 in Plex's terms; five stars are 10.
    var mine by remember(item.ratingKey) { mutableStateOf(item.userRating) }
    var failed by remember { mutableStateOf(false) }
    fun set(value: Double?) {
        val before = mine
        mine = value
        failed = false
        scope.launch {
            val c = state.client ?: return@launch
            runCatching { c.rate(item.ratingKey, value) }.onFailure { mine = before; failed = true }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row {
            for (star in 1..5) {
                val value = star * 2.0
                val v = mine ?: 0.0
                Text(if (v >= value - 1) "★" else "☆", color = t.accent, fontSize = 22.sp,
                    modifier = Modifier.clip(CircleShape).clickable(enabled = state.isOnline) { set(if (mine == value) null else value) }.padding(3.dp))
            }
        }
        item.rating?.let { Pill("Critics ${"%.1f".format(java.util.Locale.US, it)}") }
        item.audienceRating?.let { Pill("Audience ${"%.1f".format(java.util.Locale.US, it)}") }
        if (failed) Text("Couldn't save", color = t.danger, fontSize = 12.sp)
    }
}

// MARK: - Trackers

/** Settings › Trackers: connect Trakt, Simkl, AniList and MyAnimeList. */
@Composable
fun TrackersScreen(nav: Nav) {
    val t = LocalSiphon.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val sync = com.au12.siphon.trackers.TrackerSync
    val tokens by sync.tokens.collectAsState()
    val status by sync.status.collectAsState()
    val scope = rememberCoroutineScope()
    var device by remember { mutableStateOf<Pair<com.au12.siphon.core.TrackerKind, com.au12.siphon.core.DeviceCode>?>(null) }
    var waiting by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pasting by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun open(url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    fun connect(kind: com.au12.siphon.core.TrackerKind) {
        error = null
        when (kind) {
            com.au12.siphon.core.TrackerKind.TRAKT, com.au12.siphon.core.TrackerKind.SIMKL -> scope.launch {
                try {
                    val code = sync.client.startDevice(kind)
                    device = kind to code
                    waiting = scope.launch {
                        try { sync.waitForApproval(kind, code) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message }
                        device = null
                    }
                } catch (e: Exception) { error = e.message }
            }
            com.au12.siphon.core.TrackerKind.ANILIST -> sync.client.anilistAuthorizeUrl()?.let { open(it); pasting = true }
            com.au12.siphon.core.TrackerKind.MAL -> sync.malSignInUrl()?.let { open(it) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Trackers", onBack = { nav.pop() })
        Column(Modifier.padding(horizontal = 16.dp).widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            com.au12.siphon.core.TrackerKind.entries.forEach { kind ->
                Row(Modifier.fillMaxWidth().card(t, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(kind.title, color = t.text)
                        status[kind]?.let { Text(it, color = t.text3, fontSize = 12.sp) }
                    }
                    when {
                        !sync.available(kind) -> Text("Not set up in this build", color = t.text3, fontSize = 12.sp)
                        tokens.containsKey(kind) -> TextButton(onClick = { sync.disconnect(kind) }) { Text("Disconnect", color = t.danger) }
                        else -> TextButton(onClick = { connect(kind) }) { Text("Connect", color = t.accent) }
                    }
                }
            }
            error?.let { Banner(it, "error") }
            Text("Siphon sends what you finish in Siphon, downloads and streams alike; watches made offline go once you're back online. Trakt and Simkl match by IMDb, TMDB and TVDB IDs; AniList and MyAnimeList by title, so only anime they list is updated.",
                color = t.text3, fontSize = 12.sp)
        }
    }
    device?.let { (kind, code) ->
        AlertDialog(onDismissRequest = { waiting?.cancel(); device = null }, title = { Text("Connect ${kind.title}") }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text("On any device, go to", color = t.text2)
                Text(code.verificationUrl.removePrefix("https://"), color = t.accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { open(code.verificationUrl) })
                Text(code.userCode, color = t.text, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = t.accent)
            }
        }, confirmButton = { TextButton(onClick = { waiting?.cancel(); device = null }) { Text("Cancel") } })
    }
    if (pasting) AlertDialog(onDismissRequest = { pasting = false }, title = { Text("Paste the AniList token") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AniList shows a token after you approve Siphon. Copy it and paste it here.", color = t.text2, fontSize = 13.sp)
            OutlinedTextField(pasted, { pasted = it.trim() }, singleLine = true, label = { Text("Token") })
        }
    }, confirmButton = {
        TextButton(onClick = { if (pasted.isNotEmpty()) sync.save(com.au12.siphon.core.TrackerToken(pasted), com.au12.siphon.core.TrackerKind.ANILIST); pasted = ""; pasting = false }) { Text("Connect", color = t.accent) }
    }, dismissButton = { TextButton(onClick = { pasting = false }) { Text("Cancel") } })
}


/**
 * Join someone's Watch Together session: found nearby (NSD), or by address (a tailnet, where NSD doesn't reach).
 * To host, start playing something and pick Watch together in the player.
 */
@Composable
fun WatchTogetherDialog(onDismiss: () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val together = com.au12.siphon.player.WatchTogether.get(context)
    var address by remember { mutableStateOf("") }
    DisposableEffect(Unit) {
        together.browse(context)
        onDispose { together.stopBrowsing() }
    }
    LaunchedEffect(together.hostItem) { if (together.hostItem != null) onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Watch Together") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Nearby", color = t.text2, fontSize = 12.sp)
                if (together.nearby.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = t.accent)
                        Spacer(Modifier.width(10.dp))
                        Text("Looking for people watching nearby…", color = t.text2)
                    }
                }
                together.nearby.forEach { peer ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { together.join(peer) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(SiphonIcons.People, null, tint = t.accent)
                        Spacer(Modifier.width(10.dp))
                        Text(peer.name, color = t.text, modifier = Modifier.weight(1f))
                        Text("Join", color = t.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text("To host, start playing something and pick Watch together in the player. Everyone plays their own copy, so each person needs the title downloaded or their Plex server in reach.",
                    color = t.text3, fontSize = 12.sp)
                HorizontalDivider()
                Text("By address (Tailscale and other networks)", color = t.text2, fontSize = 12.sp)
                OutlinedTextField(address, { address = it }, singleLine = true, placeholder = { Text("100.101.102.103") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                SecondaryButton("Join by address") { if (address.isNotBlank()) together.join(address) }
                together.status?.let { Text(it, color = t.text2, fontSize = 13.sp) }
            }
        })
}
