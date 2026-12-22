package com.au12.siphon.player

import android.content.Context
import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.PlaybackQueue
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.QueueItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.random.Random

/**
 * The playback queue: movies and episodes to play one after another, from downloads when they're there and from the
 * server otherwise. Kept in play-queue.json so it survives a restart. The rules are the core's [PlaybackQueue].
 */
object PlayQueue {
    private val _items = MutableStateFlow<List<QueueItem>>(emptyList())
    val items: StateFlow<List<QueueItem>> = _items.asStateFlow()
    private var file: File? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(QueueItem.serializer())

    fun init(context: Context) {
        val f = File(context.filesDir, "play-queue.json")
        file = f
        _items.value = runCatching { json.decodeFromString(serializer, f.readText()) }.getOrDefault(emptyList())
    }

    private fun set(list: List<QueueItem>) {
        _items.value = list
        val f = file ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, list))
            tmp.renameTo(f)
        }
    }

    fun add(adding: List<QueueItem>, next: Boolean = false) {
        if (adding.isEmpty()) return
        set(PlaybackQueue.add(adding, _items.value, next))
        AppLog.info("Queue: ${if (next) "playing next" else "added"} ${adding.size}, ${_items.value.size} waiting")
    }

    fun shuffle() = set(PlaybackQueue.shuffled(_items.value, Random.nextLong()))
    fun move(from: Int, to: Int) = set(PlaybackQueue.move(_items.value, from, to))
    fun remove(item: QueueItem) = set(_items.value.filter { it.id != item.id })
    fun clear() = set(emptyList())

    /** Downloaded here, or its server answers. */
    fun canPlay(item: QueueItem): Boolean = download(item) != null || SiphonApp.instance.session.state.value.let { it.isOnline && it.server?.id == item.serverId }

    /**
     * The first item that can play now. Without a connection that's the first downloaded one; the others keep their
     * places for when the server is back.
     */
    fun next(): QueueItem? = _items.value.firstOrNull(::canPlay)

    /** Takes that item out of the queue. */
    fun take(): QueueItem? = next()?.also(::remove)

    enum class Scope { ITEMS, SEASON, SHOW }

    /**
     * Adds a movie or episode, a season's episodes or a whole show's (in order or shuffled); returns how many. Seasons and
     * shows come from the copy on this device, so it works offline too; there, only episodes that are here.
     */
    suspend fun add(m: PlexMetadata, scope: Scope, shuffle: Boolean = false, next: Boolean = false): Int {
        val app = SiphonApp.instance
        val state = app.session.state.value
        val server = state.server ?: return 0
        var episodes = listOf(m)
        if (scope != Scope.ITEMS) {
            val key = when (m.type) { "show" -> m.ratingKey; "season" -> m.parentRatingKey; else -> m.grandparentRatingKey } ?: return 0
            var pack = app.library.show(key)
            if (state.isOnline && (pack == null || pack.savedAt == 0L || pack.episodes.isEmpty())) {
                runCatching { app.library.syncShow(key) }
                pack = app.library.show(key)
            }
            episodes = (pack ?: return 0).episodes
            if (scope == Scope.SEASON) episodes = episodes.filter { it.parentRatingKey == m.ratingKey || it.parentIndex == m.index }
            if (!state.isOnline) episodes = episodes.filter { app.downloads.record(server.id, it.ratingKey)?.state == DownloadState.READY }
            episodes = PlaybackQueue.episodesInOrder(episodes, scope == Scope.SEASON)
        }
        var queued = episodes.filter { it.isPlayable }.map { QueueItem.of(it, server.id) }
        if (shuffle) queued = PlaybackQueue.shuffled(queued, Random.nextLong())
        add(queued, next)
        return queued.size
    }

    /** A download added to the queue (works offline). */
    fun add(r: DownloadRecord, next: Boolean = false) =
        add(listOf(QueueItem(r.serverId, r.ratingKey, r.type, r.title, r.showTitle, r.episodeLabel, null, r.source.durationMs)), next)

    /** The ready download for a queued item, if there is one. */
    fun download(item: QueueItem): DownloadRecord? =
        SiphonApp.instance.downloads.record(item.serverId, item.ratingKey)?.takeIf { it.state == DownloadState.READY }

    /** Plays a queued item from the app: its download, or a stream. False when it can't play now. */
    fun play(context: Context, item: QueueItem): Boolean {
        download(item)?.let { PlayerActivity.start(context, it.id); return true }
        if (!canPlay(item)) return false
        PlayerActivity.stream(context, item.serverId, item.ratingKey)
        return true
    }

    /** Starts the queue from its first item that can play now. */
    fun playAll(context: Context) {
        val next = take()
        if (next != null) play(context, next)
        else if (_items.value.isNotEmpty()) com.au12.siphon.ui.toast("Nothing in your queue is on this device, and your server is out of reach.")
    }
}
