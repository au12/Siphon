package com.au12.siphon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Offline browsing: downloads and the saved library shown as one. The same checks as SiphonCore's DeviceLibraryTests. */
class DeviceLibraryTest {
    private fun episode(key: String, s: Int, e: Int, show: String = "show") = PlexMetadata(ratingKey = key, type = "episode", title = "Chapter $e",
        parentIndex = s, index = e, grandparentRatingKey = show, grandparentTitle = "Harbor Lights")

    private fun record(m: PlexMetadata) = DownloadRecord(id = "s-${m.ratingKey}", serverId = "s", serverName = "S", ratingKey = m.ratingKey, type = m.type,
        title = m.title, showTitle = m.grandparentTitle, showRatingKey = m.grandparentRatingKey, seasonIndex = m.parentIndex, episodeIndex = m.index,
        presetId = "original", plan = DownloadPlan(DownloadPlan.Kind.ORIGINAL, bytes = 1, exact = true, engine = "mpv", reasons = emptyList(), warning = false),
        source = SourceMedia(container = "mkv", durationMs = 1000), mediaIndex = 0, engine = "mpv", parts = emptyList(), order = 0.0, state = DownloadState.READY)

    @Test
    fun showKeepsEverySeasonWithOnlySomeDownloaded() {
        val seasons = listOf(0, 1, 2).map { PlexMetadata(ratingKey = "s$it", type = "season", title = if (it == 0) "Specials" else "Season $it", index = it) }
        val episodes = listOf(episode("e1", 1, 1), episode("e2", 1, 2), episode("e3", 2, 1), episode("sp", 0, 1))
        val saved = ShowPack(PlexMetadata(ratingKey = "show", type = "show", title = "Harbor Lights"), seasons, episodes)
        val pack = assertNotNull(DeviceLibrary.pack(saved, "show", listOf(record(episodes[1]))))
        assertEquals(listOf("Season 1", "Season 2", "Specials"), pack.seasons.map { it.title })
        assertEquals(4, pack.episodes.size)
        assertEquals("e1", pack.nextUp()?.ratingKey)
        // Offline only what's here can play.
        assertEquals("e2", pack.nextUp(setOf("e2"))?.ratingKey)
        assertNull(pack.nextUp(emptySet()))
    }

    @Test
    fun showNeverSavedIsBuiltFromItsDownloads() {
        val records = listOf(record(episode("e9", 3, 9)), record(episode("x", 1, 1, "another")))
        val pack = assertNotNull(DeviceLibrary.pack(null, "show", records))
        assertEquals("Harbor Lights", pack.show.title)
        assertEquals(listOf<Int?>(3), pack.seasons.map { it.index })
        assertEquals(listOf("e9"), pack.episodesIn(3).map { it.ratingKey })
        assertNull(DeviceLibrary.pack(null, "nothing", records))
    }

    @Test
    fun downloadsMissingFromTheSavedLibraryStillShow() {
        val movie = record(PlexMetadata(ratingKey = "m2", type = "movie", title = "Low Tide Radio"))
        val eps = listOf(record(episode("e1", 1, 1)).copy(watched = true), record(episode("e2", 1, 2)))
        val movies = DeviceLibrary.merge(listOf(PlexMetadata(ratingKey = "m1", type = "movie", title = "Northbound")), "movie", eps + movie)
        assertEquals(listOf("m1", "m2"), movies.map { it.ratingKey })
        val show = DeviceLibrary.merge(emptyList(), "show", eps + movie).single()
        assertEquals("Harbor Lights", show.title)
        assertEquals(2, show.leafCount)
        assertEquals(1, show.viewedLeafCount)
    }

    @Test
    fun watchingOfflineShowsAtOnce() {
        val e = episode("e1", 1, 1)
        assertTrue(DeviceLibrary.withWatchState(e, record(e).copy(watched = true, watchDirty = true)).isWatched)
        // Once synced, the server's copy is the truth again.
        assertFalse(DeviceLibrary.withWatchState(e, record(e).copy(watched = true)).isWatched)
    }

    @Test
    fun availability() {
        assertTrue(Availability(0, 5).isNone)
        assertFalse(Availability(4, 5).isAll)
        assertTrue(Availability(6, 5).isAll)
    }
}
