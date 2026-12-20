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

    fun popFirst(): QueueItem? {
        val list = _items.value
        if (list.isEmpty()) return null
        set(list.drop(1))
        return list.first()
    }

    enum class Scope { ITEMS, SEASON, SHOW }

    /** Adds a movie or episode, a season's episodes or a whole show's (in order or shuffled); returns how many. */
    suspend fun add(m: PlexMetadata, scope: Scope, shuffle: Boolean = false, next: Boolean = false): Int {
        val state = SiphonApp.instance.session.state.value
        val server = state.server ?: return 0
        val episodes = when (scope) {
            Scope.ITEMS -> listOf(m)
            Scope.SEASON -> PlaybackQueue.episodesInOrder(runCatching { state.client?.children(m.ratingKey) }.getOrNull() ?: return 0, true)
            Scope.SHOW -> {
                val key = if (m.type == "season") m.parentRatingKey ?: m.ratingKey else m.ratingKey
                PlaybackQueue.episodesInOrder(runCatching { state.client?.allLeaves(key) }.getOrNull() ?: return 0, false)
            }
        }
        var queued = episodes.filter { it.type == "movie" || it.type == "episode" }.map { QueueItem.of(it, server.id) }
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
        val state = SiphonApp.instance.session.state.value
        if (!state.isOnline || state.server?.id != item.serverId) return false
        PlayerActivity.stream(context, item.serverId, item.ratingKey)
        return true
    }

    /** Starts the queue from its first playable item. */
    fun playAll(context: Context) {
        while (true) {
            val next = popFirst() ?: return
            if (play(context, next)) return
            android.widget.Toast.makeText(context, "${next.displayTitle} isn't downloaded, and the server is out of reach.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
