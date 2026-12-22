package com.au12.siphon.core

import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// The library as this device knows it, the same as SiphonCore's LibraryIndex.swift. Whole libraries and whole shows are
// kept on the device, so every screen opens from here at once, with or without a server, and is brought up to date
// behind the scenes.

/** What lists and show pages need. Files, cast, markers and chapters stay out: they come with an item's own page. */
fun PlexMetadata.forList(): PlexMetadata =
    copy(media = emptyList(), markers = emptyList(), chapters = emptyList(), roles = emptyList(), directors = emptyList(), externalIds = emptyMap(), tagline = null)

/** Watched to the end: every episode for a show or season. */
val PlexMetadata.isFullyWatched: Boolean
    get() = if (type == "show" || type == "season") (leafCount ?: 0) > 0 && (viewedLeafCount ?: 0) >= (leafCount ?: 0) else isWatched

/**
 * What a library screen is showing. Applied to the saved library, so a change of sort or filter is instant and works
 * offline. The same rules are in spec/reference.py (`browse`) and the Swift core.
 */
@Serializable
data class LibraryQuery(
    val sort: String = "titleSort", val unwatched: Boolean = false, val downloaded: Boolean = false,
    val genre: String? = null, val text: String = "",
) {
    /** The matching items in order. [available] holds the rating keys of movies (and shows with an episode) on this device. */
    fun apply(items: List<PlexMetadata>, available: Set<String> = emptySet()): List<PlexMetadata> {
        val words = fold(text).split(' ').filter { it.isNotEmpty() }
        val picked = items.filter { item ->
            !(unwatched && item.isFullyWatched) && !(downloaded && item.ratingKey !in available) &&
                (genre == null || genre in item.genres) &&
                (words.isEmpty() || fold(item.title).let { t -> words.all { it in t } })
        }.map { it to titleKey(it.title, it.titleSort) }.sortedWith(compareBy({ it.second }, { it.first.ratingKey })).map { it.first }
        fun <V : Comparable<V>> newest(value: (PlexMetadata) -> V?): List<PlexMetadata> {
            val (known, unknown) = picked.partition { value(it) != null }
            return known.sortedByDescending { value(it)!! } + unknown // stable, so equal values stay in title order
        }
        return when (sort) {
            "addedAt:desc" -> newest { it.addedAt }
            "originallyAvailableAt:desc" -> newest { it.originallyAvailableAt }
            "year:desc" -> newest { it.year }
            "rating:desc" -> newest { it.audienceRating ?: it.rating }
            "lastViewedAt:desc" -> newest { it.lastViewedAt }
            else -> picked
        }
    }

    companion object {
        val SORTS = listOf("titleSort", "addedAt:desc", "originallyAvailableAt:desc", "year:desc", "rating:desc", "lastViewedAt:desc")
        private val marks = Regex("\\p{Mn}+")

        /** Lower case without accents, for sorting and matching. */
        fun fold(s: String): String = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKD), "").lowercase()

        /** What a title sorts by: Plex's own sort title, else the title without a leading "The", "A" or "An". */
        fun titleKey(title: String, titleSort: String?): String {
            if (!titleSort.isNullOrEmpty()) return fold(titleSort)
            val f = fold(title)
            for (article in listOf("the ", "a ", "an ")) if (f.startsWith(article) && f.length > article.length) return f.substring(article.length)
            return f
        }

        /** The heading an item falls under when sorted by title: "A" to "Z", or "#" for anything else. */
        fun letter(key: String): String = key.firstOrNull()?.takeIf { it in 'a'..'z' }?.uppercase() ?: "#"

        /** Where each letter starts in a list sorted by title, for the A to Z strip. */
        fun letters(items: List<PlexMetadata>): List<Pair<String, Int>> =
            items.withIndex().map { (i, item) -> letter(titleKey(item.title, item.titleSort)) to i }.distinctBy { it.first }
    }
}

/** How much of a movie, season or show is on this device. */
data class Availability(val ready: Int, private val of: Int) {
    val total: Int get() = maxOf(of, ready)
    val isNone: Boolean get() = ready == 0
    val isAll: Boolean get() = ready > 0 && ready >= total
}

/** A show with everything the server has: each season and episode, on this device or not. */
@Serializable
data class ShowPack(val show: PlexMetadata, val seasons: List<PlexMetadata>, val episodes: List<PlexMetadata>, val savedAt: Long = System.currentTimeMillis()) {
    fun episodesIn(season: Int?): List<PlexMetadata> = episodes.filter { it.parentIndex == season }.sortedBy { it.index ?: Int.MAX_VALUE }

    /**
     * The episode to carry on with: one that's started, else the first unwatched (specials last), else the first.
     * [among] limits it to what can play now (the downloaded ones, offline).
     */
    fun nextUp(among: Set<String>? = null): PlexMetadata? {
        val order = episodes.filter { among == null || it.ratingKey in among }
            .sortedWith(compareBy({ (it.parentIndex ?: 1).let { s -> if (s == 0) Int.MAX_VALUE else s } }, { it.index ?: Int.MAX_VALUE }))
        return order.filter { (it.viewOffset ?: 0) > 20_000 && !it.isWatched }.maxByOrNull { it.lastViewedAt ?: 0 }
            ?: order.firstOrNull { !it.isWatched } ?: order.firstOrNull()
    }
}

/**
 * Puts downloads and the saved library together, so what's on this device always shows, and shows the same way it does
 * when connected.
 */
object DeviceLibrary {
    private fun seasonTitle(index: Int) = if (index == 0) "Specials" else "Season $index"

    /** A library item for a download the saved library doesn't list. */
    fun item(r: DownloadRecord): PlexMetadata {
        val episode = r.type == "episode"
        return PlexMetadata(
            ratingKey = r.ratingKey, type = r.type, title = r.title, year = r.year, summary = r.summary, contentRating = r.contentRating,
            duration = r.source.durationMs, viewOffset = r.viewOffsetMs.takeIf { it > 0 }, viewCount = if (r.watched) 1 else 0,
            grandparentTitle = r.showTitle.takeIf { episode }, grandparentRatingKey = r.showRatingKey.takeIf { episode },
            parentIndex = r.seasonIndex.takeIf { episode }, index = r.episodeIndex.takeIf { episode },
            parentTitle = if (episode) r.seasonIndex?.let(::seasonTitle) else null,
        )
    }

    /** Watching on this device counts at once, before the server hears about it. */
    fun withWatchState(item: PlexMetadata, r: DownloadRecord?): PlexMetadata =
        if (r == null || !r.watchDirty) item
        else item.copy(viewCount = if (r.watched) maxOf(1, item.viewCount ?: 0) else 0, viewOffset = r.viewOffsetMs.takeIf { it > 0 })

    /** A library's items plus any downloaded movie or show it's missing. [type] is "movie" or "show". */
    fun merge(items: List<PlexMetadata>, type: String, records: List<DownloadRecord>): List<PlexMetadata> {
        val known = items.mapTo(HashSet()) { it.ratingKey }
        val extra = ArrayList<PlexMetadata>()
        for (r in records) {
            val showKey = r.showRatingKey
            if (type == "movie" && r.type == "movie" && known.add(r.ratingKey)) {
                extra += item(r)
            } else if (type == "show" && r.type == "episode" && showKey != null && known.add(showKey)) {
                val mine = records.filter { it.type == "episode" && it.showRatingKey == showKey }
                extra += PlexMetadata(ratingKey = showKey, type = "show", title = r.showTitle ?: r.title, leafCount = mine.size,
                    viewedLeafCount = mine.count { it.watched })
            }
        }
        return items + extra
    }

    /** A show's page: the saved copy with any downloaded episode it lacks, or one built from the downloads alone. */
    fun pack(saved: ShowPack?, showKey: String, records: List<DownloadRecord>): ShowPack? {
        val mine = records.filter { it.type == "episode" && it.showRatingKey == showKey }
        val base = saved ?: mine.firstOrNull()?.let { r ->
            ShowPack(PlexMetadata(ratingKey = showKey, type = "show", title = r.showTitle ?: r.title), emptyList(), emptyList(), savedAt = 0)
        } ?: return null
        val byKey = mine.associateBy { it.ratingKey }
        val known = base.episodes.mapTo(HashSet()) { it.ratingKey }
        val episodes = base.episodes.map { withWatchState(it, byKey[it.ratingKey]) } + mine.filter { it.ratingKey !in known }.map(::item)
        val have = base.seasons.mapNotNullTo(HashSet()) { it.index }
        val missing = episodes.map { it.parentIndex ?: 1 }.distinct().filter { it !in have }.map { index ->
            PlexMetadata(ratingKey = "$showKey-season-$index", type = "season", title = seasonTitle(index), index = index,
                parentRatingKey = showKey, parentTitle = base.show.title, leafCount = episodes.count { (it.parentIndex ?: 1) == index })
        }
        // Specials go last, as in Plex's apps.
        return base.copy(seasons = (base.seasons + missing).sortedBy { (it.index ?: 1).let { i -> if (i == 0) Int.MAX_VALUE else i } }, episodes = episodes)
    }
}

@Serializable
data class LibrarySnapshot(val items: List<PlexMetadata>, val syncedAt: Long)

/**
 * Whole libraries and shows in a folder, one JSON file each, written atomically. `scope` is the server and profile. It
 * belongs in the app's files folder, not its cache: the system may empty the cache, and offline browsing depends on this.
 */
class LibraryIndex(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val snapshots = ConcurrentHashMap<String, LibrarySnapshot>()
    private val packs = ConcurrentHashMap<String, ShowPack>()
    private val running = HashMap<String, Deferred<LibrarySnapshot>>()
    private var work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Goes up when everything is removed, so a sync that was under way can't write the old account's library back. */
    @Volatile private var generation = 0

    init { root.mkdirs() }

    private fun file(kind: String, scope: String, key: String) = File(root, "$kind-${PlexCache.key(listOf(scope, key))}.json")

    private fun <T> read(serializer: KSerializer<T>, f: File): T? =
        if (!f.exists()) null else runCatching { json.decodeFromString(serializer, f.readText()) }.getOrNull()

    @Synchronized
    private fun <T> write(serializer: KSerializer<T>, value: T, f: File, startedAt: Int) {
        if (generation != startedAt) return
        runCatching {
            val tmp = File(root, f.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, value))
            tmp.renameTo(f)
        }
    }

    suspend fun library(scope: String, section: String): LibrarySnapshot? {
        val id = "$scope/$section"
        snapshots[id]?.let { return it }
        return withContext(Dispatchers.IO) { read(LibrarySnapshot.serializer(), file("library", scope, section)) }?.also { snapshots.putIfAbsent(id, it) }
    }

    /**
     * Reads the whole library from the server and saves it. Two screens asking at once share one read. A library is
     * replaced only once every page has arrived, so a dropped connection never leaves half of one.
     */
    suspend fun sync(client: PlexServerClient, scope: String, section: String, progress: ((List<PlexMetadata>) -> Unit)? = null): LibrarySnapshot {
        val id = "$scope/$section"
        val first = library(scope, section) == null
        val started = generation
        val task = synchronized(running) {
            running[id]?.takeIf { it.isActive } ?: work.async {
                val all = ArrayList<PlexMetadata>()
                val seen = HashSet<String>()
                var start = 0
                while (true) {
                    val (page, total) = client.libraryPage(section, start, 300)
                    page.filterTo(all) { seen.add(it.ratingKey) }
                    start += page.size
                    if (first) progress?.invoke(all.toList())
                    if (page.isEmpty() || start >= total) break
                }
                LibrarySnapshot(all, System.currentTimeMillis()).also {
                    if (generation == started) snapshots[id] = it
                    write(LibrarySnapshot.serializer(), it, file("library", scope, section), started)
                }
            }.also { running[id] = it }
        }
        return task.await()
    }

    suspend fun show(scope: String, key: String): ShowPack? {
        val id = "$scope/$key"
        packs[id]?.let { return it }
        return withContext(Dispatchers.IO) { read(ShowPack.serializer(), file("show", scope, key)) }?.also { packs.putIfAbsent(id, it) }
    }

    /** Reads a show with all its seasons and episodes from the server and saves it. [open] keeps it in memory too, for a show on screen. */
    suspend fun syncShow(client: PlexServerClient, scope: String, key: String, open: Boolean = true): ShowPack = coroutineScope {
        val started = generation
        val show = async { client.metadata(key) }
        val seasons = async { client.children(key) }
        val episodes = async { client.allLeaves(key) }
        val pack = ShowPack(show.await().forList(), seasons.await().filter { it.type == "season" }.map { it.forList() }, episodes.await().map { it.forList() })
        if (generation == started && (open || packs.containsKey("$scope/$key"))) packs["$scope/$key"] = pack
        withContext(Dispatchers.IO) { write(ShowPack.serializer(), pack, file("show", scope, key), started) }
        pack
    }

    /**
     * Saves every show of a library with all its episodes, so any of them opens without a server. Only shows that are new
     * or changed since they were saved are read, one after another; [may] is asked before each. Returns how many were read.
     */
    suspend fun saveShows(client: PlexServerClient, scope: String, section: String, shows: List<PlexMetadata>, may: () -> Boolean): Int {
        val started = generation
        val f = file("saved", scope, section)
        val serializer = MapSerializer(String.serializer(), String.serializer())
        val saved = HashMap(withContext(Dispatchers.IO) { read(serializer, f) } ?: emptyMap())
        var count = 0
        var failures = 0
        try {
            for (show in shows) {
                val state = listOf(show.leafCount, show.viewedLeafCount, show.childCount, show.lastViewedAt).joinToString("/")
                if (saved[show.ratingKey] == state) continue
                if (!may() || generation != started) break
                try {
                    syncShow(client, scope, show.ratingKey, open = false)
                    saved[show.ratingKey] = state
                    failures = 0
                    count++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One show can fail on its own; three in a row means the server has gone.
                    if (++failures == 3) break
                }
                if (count % 50 == 49) withContext(Dispatchers.IO) { write(serializer, saved, f, started) }
            }
        } finally {
            if (count > 0) withContext(NonCancellable + Dispatchers.IO) { write(serializer, saved, f, started) }
        }
        return count
    }

    /** Changes one item everywhere it's held (marked watched, rated), so every screen agrees at once. */
    fun update(scope: String, ratingKey: String, change: (PlexMetadata) -> PlexMetadata) {
        fun List<PlexMetadata>.changed() = map { if (it.ratingKey == ratingKey) change(it) else it }
        for ((id, s) in snapshots) if (id.startsWith("$scope/") && s.items.any { it.ratingKey == ratingKey }) snapshots[id] = s.copy(items = s.items.changed())
        for ((id, p) in packs) if (id.startsWith("$scope/") && p.episodes.any { it.ratingKey == ratingKey }) packs[id] = p.copy(episodes = p.episodes.changed())
    }

    @Synchronized
    fun removeAll() {
        generation++
        work.cancel()
        work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        synchronized(running) { running.clear() }
        snapshots.clear()
        packs.clear()
        root.listFiles()?.forEach { it.delete() }
    }
}
