package com.au12.siphon

import coil3.SingletonImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.au12.siphon.core.DeviceLibrary
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.LibraryIndex
import com.au12.siphon.core.LibraryQuery
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexHub
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.ShowPack
import com.au12.siphon.ui.Features
import com.au12.siphon.ui.cacheFirst
import com.au12.siphon.ui.isContinue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What each download is up to, without its progress, so posters don't redraw as bytes arrive. */
data class DeviceMarks(
    val items: Map<String, Mark> = emptyMap(),
    /** Ready episodes per show, by "server/show". */
    val shows: Map<String, Int> = emptyMap(),
    /** Ready episodes per season, by "server/show/season number". */
    val seasons: Map<String, Int> = emptyMap(),
    /** Rating keys of movies, and of shows with an episode, that are ready, per server. */
    val available: Map<String, Set<String>> = emptyMap(),
    val workingCount: Int = 0,
    val failedCount: Int = 0,
) {
    enum class Mark { READY, WORKING, PAUSED, FAILED }

    fun of(serverId: String?, ratingKey: String): Mark? = serverId?.let { items[DownloadRecord.makeId(it, ratingKey)] }
    fun ready(serverId: String?, showKey: String): Int = shows["$serverId/$showKey"] ?: 0

    companion object {
        fun from(records: List<DownloadRecord>): DeviceMarks {
            val ready = records.filter { it.state == DownloadState.READY && !it.isTrack }
            return DeviceMarks(
                records.associate {
                    it.id to when (it.state) {
                        DownloadState.READY -> Mark.READY
                        DownloadState.FAILED -> Mark.FAILED
                        DownloadState.PAUSED -> Mark.PAUSED
                        else -> Mark.WORKING
                    }
                },
                ready.filter { it.isEpisode && it.showRatingKey != null }.groupingBy { "${it.serverId}/${it.showRatingKey}" }.eachCount(),
                ready.filter { it.isEpisode && it.showRatingKey != null }.groupingBy { "${it.serverId}/${it.showRatingKey}/${it.seasonIndex}" }.eachCount(),
                ready.groupBy { it.serverId }.mapValues { (_, list) -> list.mapTo(HashSet()) { if (it.isEpisode) it.showRatingKey ?: it.ratingKey else it.ratingKey } },
                records.count { it.state.isActive }, records.count { it.state == DownloadState.FAILED },
            )
        }
    }
}

/**
 * The library as screens see it: every movie and show of the chosen server from the copy on this device, brought up to
 * date from the server behind the scenes, with whatever is downloaded always in it.
 */
class LibraryModel(private val app: SiphonApp, private val scope: CoroutineScope) {
    data class State(
        /** Everything in each library, by library key, for the current server and profile. */
        val lists: Map<String, List<PlexMetadata>> = emptyMap(),
        /** Why a library couldn't be read, when there's no saved copy to show instead. */
        val problems: Map<String, String> = emptyMap(),
        val hubs: List<PlexHub> = emptyList(),
        val playlists: List<PlexMetadata> = emptyList(),
        val homeLoaded: Boolean = false,
        val homeProblem: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val marks: StateFlow<DeviceMarks> = app.downloads.records.map { DeviceMarks.from(it) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, DeviceMarks())
    /** Goes up when something was watched, rated or changed profile here, so open screens read again. */
    val changes = MutableStateFlow(0)

    private val index = LibraryIndex(File(app.filesDir, "library"))
    private val session get() = app.session
    private var current = ""
    private val syncedAt = HashMap<String, Long>()
    private val syncing = HashSet<String>()
    private var artwork: Job? = null
    private var savingShows = false

    private val videoSections: List<PlexDirectory> get() = session.state.value.sections.filter { it.type == "movie" || it.type == "show" }

    /** Forgets the lists of another server or profile (they stay saved) and starts on this one's. */
    private fun enter() {
        val now = session.state.value.scope
        if (current == now) return
        current = now
        syncedAt.clear(); syncing.clear()
        artwork?.cancel()
        _state.value = State()
    }

    // Whole libraries

    /** Every library's saved copy, then the server's where the copy is older than [maxAgeMs]. */
    suspend fun open(maxAgeMs: Long = 120_000) {
        enter()
        val sections = videoSections
        for (s in sections) loadSaved(s)
        for (s in sections) sync(s, maxAgeMs)
    }

    /** One library, as a screen opens on it. */
    suspend fun open(section: PlexDirectory, maxAgeMs: Long = 60_000) {
        enter()
        loadSaved(section)
        sync(section, maxAgeMs)
    }

    private suspend fun loadSaved(section: PlexDirectory) {
        val mine = current
        if (section.key in _state.value.lists) return
        val saved = index.library(mine, section.key) ?: return
        if (current != mine) return
        syncedAt[section.key] = saved.syncedAt
        _state.value = _state.value.let { it.copy(lists = it.lists + (section.key to saved.items)) }
    }

    suspend fun sync(section: PlexDirectory, maxAgeMs: Long) {
        enter()
        val client = session.state.value.client ?: return
        val key = section.key
        val mine = current
        if (key in syncing || System.currentTimeMillis() - (syncedAt[key] ?: 0) < maxAgeMs) return
        syncing += key
        try {
            val fresh = index.sync(client, mine, key) { soFar ->
                // The first time a large library is read, show it as it arrives.
                scope.launch {
                    if (current == mine && key !in syncedAt && soFar.size > (_state.value.lists[key]?.size ?: 0))
                        _state.value = _state.value.let { it.copy(lists = it.lists + (key to soFar)) }
                }
            }
            if (current != mine) return
            syncedAt[key] = fresh.syncedAt
            _state.value = _state.value.let { it.copy(lists = it.lists + (key to fresh.items), problems = it.problems - key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current != mine) return
            session.readFailed(e)
            if (key !in _state.value.lists) _state.value = _state.value.let { it.copy(problems = it.problems + (key to (e.message ?: "The server didn't answer."))) }
        } finally {
            syncing -= key
        }
    }

    /** Titles matching some text across every library, straight from the device. */
    suspend fun search(text: String): List<Pair<PlexDirectory, List<PlexMetadata>>> {
        val lists = _state.value.lists
        val sections = videoSections.map { Triple(it, lists[it.key] ?: emptyList(), records(it)) }
        return withContext(Dispatchers.Default) {
            sections.map { (s, items, records) -> s to LibraryQuery(text = text).apply(DeviceLibrary.merge(items, s.type ?: "movie", records)).take(60) }
                .filter { it.second.isNotEmpty() }
        }
    }

    private fun readyHere(): List<DownloadRecord> {
        val id = session.state.value.server?.id ?: return emptyList()
        return app.downloads.records.value.filter { it.serverId == id && it.state == DownloadState.READY && !it.isTrack }
    }

    /** Downloads belonging in a library. One from a library this device can't place goes in the first of its kind. */
    fun records(section: PlexDirectory): List<DownloadRecord> {
        val shows = section.type == "show"
        fun key(r: DownloadRecord) = if (shows) r.showRatingKey ?: r.ratingKey else r.ratingKey
        val mine = readyHere().filter { it.isEpisode == shows }
        val lists = _state.value.lists
        val same = videoSections.filter { it.type == section.type }
        if (same.firstOrNull()?.key == section.key) {
            val elsewhere = same.drop(1).flatMapTo(HashSet()) { s -> (lists[s.key] ?: emptyList()).map { it.ratingKey } }
            return mine.filter { key(it) !in elsewhere }
        }
        val known = (lists[section.key] ?: emptyList()).mapTo(HashSet()) { it.ratingKey }
        return mine.filter { key(it) in known }
    }

    // Home

    suspend fun loadHome() {
        enter()
        val mine = current
        val library = session.state.value.library ?: return
        try {
            cacheFirst(library, { hubs() }) { fresh -> if (current == mine) _state.value = _state.value.copy(hubs = fresh, homeLoaded = true, homeProblem = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current != mine) return
            session.readFailed(e)
            if (!_state.value.homeLoaded && session.state.value.isOnline) _state.value = _state.value.copy(homeProblem = e.message)
        }
        try {
            cacheFirst(library, { playlists() }) { fresh ->
                if (current == mine) _state.value = _state.value.copy(playlists = fresh.filter { Features.music || it.playlistType != "audio" })
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    /**
     * What's being watched, from the server's own list and from downloads watched here, newest first. Without a
     * connection, what can play comes first.
     */
    fun continueWatching(hubs: List<PlexHub>, records: List<DownloadRecord>): List<PlexMetadata> {
        val s = session.state.value
        val id = s.server?.id ?: return emptyList()
        val mine = records.filter { it.serverId == id && !it.isTrack }.associateBy { it.ratingKey }
        val seen = HashSet<String>()
        val out = hubs.filter { it.isContinue() }.flatMap { it.metadata }.filter { it.isPlayable && seen.add(it.ratingKey) }
            // Finished here, and the server hasn't heard yet.
            .filterNot { m -> mine[m.ratingKey]?.let { it.watchDirty && it.watched } == true }
            .map { DeviceLibrary.withWatchState(it, mine[it.ratingKey]) }
        val started = mine.values.filter { it.state == DownloadState.READY && it.viewOffsetMs > 20_000 && !it.watched && it.ratingKey !in seen }
            .sortedByDescending { it.lastPlayedAt ?: 0 }.map { DeviceLibrary.item(it) }
        val all = started + out
        return (if (s.isOnline) all else all.sortedBy { if (mine[it.ratingKey]?.state == DownloadState.READY) 0 else 1 }).take(30)
    }

    /** Movies and shows with something ready on this device, as the library shows them, newest download first. */
    fun onDevice(lists: Map<String, List<PlexMetadata>>): List<PlexMetadata> {
        val mine = readyHere()
        if (mine.isEmpty()) return emptyList()
        val newest = HashMap<String, Long>()
        for (r in mine) {
            val key = if (r.isEpisode) r.showRatingKey ?: r.ratingKey else r.ratingKey
            newest[key] = maxOf(newest[key] ?: 0, r.completedAt ?: r.addedAt)
        }
        val known = lists.values.flatten().filter { it.ratingKey in newest }.distinctBy { it.ratingKey }
        return DeviceLibrary.merge(DeviceLibrary.merge(known, "movie", mine), "show", mine).sortedByDescending { newest[it.ratingKey] ?: 0 }
    }

    // Shows

    /** A show with every season and episode, from this device: the saved copy plus anything downloaded. */
    suspend fun show(key: String): ShowPack? {
        enter()
        return DeviceLibrary.pack(index.show(current, key), key, readyHere())
    }

    suspend fun syncShow(key: String) {
        enter()
        val client = session.state.value.client ?: return
        try {
            withContext(Dispatchers.Default) { index.syncShow(client, current, key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.readFailed(e)
            throw e
        }
    }

    /** Shows with something downloaded are kept whole on the device, artwork included, so they look the same offline. */
    suspend fun keepShows() {
        enter()
        val mine = current
        val server = session.state.value.server ?: return
        for (key in app.downloads.records.value.filter { it.serverId == server.id && it.isEpisode }.mapNotNull { it.showRatingKey }.distinct()) {
            val client = session.state.value.client ?: return
            if (current != mine) return
            if (System.currentTimeMillis() - (index.show(mine, key)?.savedAt ?: 0) < 600_000) continue
            val pack = runCatching { withContext(Dispatchers.Default) { index.syncShow(client, mine, key) } }.getOrNull() ?: continue
            (listOf(session.poster(pack.show.thumb), session.backdrop(pack.show.art)) + pack.episodes.map { session.still(it.thumb) }).filterNotNull().forEach { fetch(it) }
        }
        changes.value += 1
    }

    private fun maySave() = session.state.value.isOnline && app.conditions.current.value.let { !it.metered && !it.constrained }

    /** Every other show too, on Wi-Fi: the whole library opens with no connection, not only what was looked at. */
    suspend fun saveShows() {
        enter()
        val client = session.state.value.client ?: return
        if (savingShows) return
        savingShows = true
        val mine = current
        try {
            for (section in videoSections.filter { it.type == "show" }) {
                val n = withContext(Dispatchers.Default) { index.saveShows(client, mine, section.key, _state.value.lists[section.key] ?: emptyList()) { current == mine && maySave() } }
                if (n > 0) AppLog.info("Library: saved the episodes of $n shows")
            }
        } finally { savingShows = false }
    }

    /** Posters for the whole library, one at a time and only on Wi-Fi, so browsing never waits for one and offline has them all. */
    fun saveArtwork() {
        if (!app.prefs.saveArtwork.value || artwork?.isActive == true || !maySave()) return
        val urls = videoSections.flatMap { _state.value.lists[it.key] ?: emptyList() }.take(4000).mapNotNull { session.poster(it.thumb) }
        artwork = scope.launch(Dispatchers.IO) { for (u in urls) { if (!maySave()) break; fetch(u) } }
    }

    /** Puts a picture in the saved artwork, unless it's there. */
    private suspend fun fetch(url: String) {
        val loader = SingletonImageLoader.get(app)
        val key = artworkKey(session.state.value.server?.id, url)
        if (loader.diskCache?.openSnapshot(key)?.use { true } == true) return
        loader.execute(ImageRequest.Builder(app).data(url).diskCacheKey(key).memoryCachePolicy(CachePolicy.DISABLED).size(64)
            .httpHeaders(NetworkHeaders.Builder().set("X-Plex-Token", session.imageToken ?: "").build()).build())
    }

    // Changes made here

    /** Shows a change (watched, rated) everywhere at once; the server's copy confirms it at the next sync. */
    fun change(ratingKey: String, edit: (PlexMetadata) -> PlexMetadata) {
        fun List<PlexMetadata>.edited() = if (none { it.ratingKey == ratingKey }) this else map { if (it.ratingKey == ratingKey) edit(it) else it }
        _state.value = _state.value.let { s -> s.copy(lists = s.lists.mapValues { it.value.edited() }, hubs = s.hubs.map { it.copy(metadata = it.metadata.edited()) }) }
        index.update(current, ratingKey, edit)
        changes.value += 1
    }

    fun signedOut() {
        artwork?.cancel()
        current = ""
        syncedAt.clear(); syncing.clear()
        _state.value = State()
        scope.launch(Dispatchers.IO) { index.removeAll() }
    }

    companion object {
        /** Artwork is saved by server and path, not address, so it stays saved between home and away connections. */
        fun artworkKey(serverId: String?, url: String): String {
            val path = url.substringAfter("://").substringAfter('/').replace(Regex("X-Plex-Token=[^&]*&?"), "")
            return "${serverId ?: ""}|$path"
        }
    }
}
