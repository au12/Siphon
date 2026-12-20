package com.au12.siphon.core

import kotlinx.serialization.Serializable

/** One thing waiting in the playback queue: a movie or an episode, from a download or the server. */
@Serializable
data class QueueItem(
    val serverId: String, val ratingKey: String, val type: String, val title: String,
    /** The show for an episode. */
    val showTitle: String? = null,
    val episodeLabel: String? = null,
    val thumb: String? = null,
    val durationMs: Long? = null,
) {
    /** Unique within the queue: the same episode can't be queued twice. */
    val id: String get() = "$serverId/$ratingKey"
    val displayTitle: String get() = if (type == "episode" && showTitle != null) "$showTitle · ${episodeLabel ?: title}" else title

    companion object {
        fun of(m: PlexMetadata, serverId: String) = QueueItem(serverId, m.ratingKey, m.type, m.title,
            showTitle = if (m.type == "episode") m.grandparentTitle else null, episodeLabel = if (m.type == "episode") m.episodeLabel else null,
            thumb = if (m.type == "episode") (m.thumb ?: m.grandparentThumb) else m.thumb, durationMs = m.duration)
    }
}

/** The rules of the playback queue, the same as SiphonCore's `PlaybackQueue`. */
object PlaybackQueue {
    /** Puts [adding] at the end (Add to Queue) or the front (Play Next); anything already queued moves rather than doubling. */
    fun add(adding: List<QueueItem>, queue: List<QueueItem>, next: Boolean): List<QueueItem> {
        val seen = HashSet<String>()
        val fresh = adding.filter { seen.add(it.id) }
        val rest = queue.filter { it.id !in seen }
        return if (next) fresh + rest else rest + fresh
    }

    /** Episodes by season then episode number; specials (season 0) only when asked. */
    fun episodesInOrder(items: List<PlexMetadata>, includeSpecials: Boolean): List<PlexMetadata> =
        items.filter { it.type == "episode" && (includeSpecials || (it.parentIndex ?: 1) != 0) }
            .withIndex()
            .sortedWith(compareBy({ it.value.parentIndex ?: 0 }, { it.value.index ?: Int.MAX_VALUE }, { it.index }))
            .map { it.value }

    /** The same order for the same seed on every platform (Fisher–Yates with SplitMix64). */
    fun <T> shuffled(items: List<T>, seed: Long): List<T> {
        val out = items.toMutableList()
        var state = seed
        fun next(): Long {
            state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
            return z xor (z ushr 31)
        }
        for (i in out.size - 1 downTo 1) {
            val j = java.lang.Long.remainderUnsigned(next(), (i + 1).toLong()).toInt()
            val t = out[i]; out[i] = out[j]; out[j] = t
        }
        return out
    }

    /** Moves the item at [from] to index [to] in the result (as a reorderable list reports a drop). */
    fun move(queue: List<QueueItem>, from: Int, to: Int): List<QueueItem> {
        if (from !in queue.indices) return queue
        val out = queue.toMutableList()
        val item = out.removeAt(from)
        out.add(to.coerceIn(0, out.size), item)
        return out
    }
}
