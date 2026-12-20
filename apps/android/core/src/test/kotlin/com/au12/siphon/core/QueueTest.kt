package com.au12.siphon.core

import kotlin.test.Test
import kotlin.test.assertEquals

class QueueTest {
    private fun item(k: String) = QueueItem("s", k, "movie", k)

    @Test
    fun addAndPlayNext() {
        val q = PlaybackQueue.add(listOf(item("a"), item("b")), emptyList(), next = false)
        assertEquals(listOf("a", "b"), q.map { it.ratingKey })
        assertEquals(listOf("c", "a", "b"), PlaybackQueue.add(listOf(item("c")), q, next = true).map { it.ratingKey })
        assertEquals(listOf("b", "a"), PlaybackQueue.add(listOf(item("a"), item("a")), q, next = false).map { it.ratingKey })
        assertEquals(listOf("b", "a"), PlaybackQueue.add(listOf(item("b")), q, next = true).map { it.ratingKey })
    }

    @Test
    fun shuffleMatchesSwift() {
        assertEquals(listOf(0, 9, 5, 8, 6, 4, 7, 2, 1, 3), PlaybackQueue.shuffled((0 until 10).toList(), 42))
        assertEquals(listOf(4, 1, 3, 0, 2), PlaybackQueue.shuffled((0 until 5).toList(), 7))
        assertEquals(emptyList(), PlaybackQueue.shuffled(emptyList<Int>(), 1))
    }

    @Test
    fun moveAndEpisodeOrder() {
        val q = listOf("a", "b", "c", "d").map(::item)
        assertEquals(listOf("b", "c", "a", "d"), PlaybackQueue.move(q, 0, 2).map { it.ratingKey })
        assertEquals(listOf("d", "a", "b", "c"), PlaybackQueue.move(q, 3, 0).map { it.ratingKey })
        val eps = listOf(
            PlexMetadata(ratingKey = "3", type = "episode", title = "S2E1", parentIndex = 2, index = 1),
            PlexMetadata(ratingKey = "1", type = "episode", title = "S1E2", parentIndex = 1, index = 2),
            PlexMetadata(ratingKey = "0", type = "episode", title = "Special", parentIndex = 0, index = 1),
            PlexMetadata(ratingKey = "2", type = "episode", title = "S1E1", parentIndex = 1, index = 1),
        )
        assertEquals(listOf("2", "1", "3"), PlaybackQueue.episodesInOrder(eps, false).map { it.ratingKey })
        assertEquals(listOf("0", "2", "1", "3"), PlaybackQueue.episodesInOrder(eps, true).map { it.ratingKey })
    }
}
