package com.au12.siphon.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.assertFailsWith
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class DownloadTest {
    @Test
    fun chunking() {
        assertEquals(32L shl 20, Chunking.chunkSize(500_000_000))
        assertEquals(207L shl 20, Chunking.chunkSize(55_300_000_000))
        assertEquals(256L shl 20, Chunking.chunkSize(400_000_000_000))
        val r = Chunking.ranges(100, 30)
        assertEquals(listOf(0L, 30L, 60L, 90L), r.map { it.start })
        assertEquals(99, r.last().end)
        assertEquals("bytes=30-59", r[1].header)
        val big = Chunking.ranges(55_300_000_000, Chunking.chunkSize(55_300_000_000))
        assertTrue(big.size <= 256)
        assertEquals(55_300_000_000, big.sumOf { it.length })
    }

    @Test
    fun partProgress() {
        var p = DownloadPart(0, "media.mkv").reset(100_000_000)
        assertEquals(listOf(0, 1, 2), p.missing)
        p = p.markDone(2).markDone(0).markDone(0)
        assertEquals(listOf(0, 2), p.done)
        assertEquals(listOf(1), p.missing)
        p = p.markDone(1)
        assertTrue(p.isComplete)
        assertEquals(100_000_000, p.bytesDone)
    }

    @Test
    fun contentRangeAndSignatures() {
        assertEquals(ContentRange(0, 99, 1000), ContentRange.parse("bytes 0-99/1000"))
        assertNull(ContentRange.parse("bytes 10-19/*")?.total)
        assertNull(ContentRange.parse("bytes */1000"))
        assertNull(ContentRange.parse("bytes 9-1/100"))
        assertTrue(ContainerSignature.matches(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1), "mkv"))
        assertFalse(ContainerSignature.matches("<html>nope".toByteArray(), "mkv"))
        assertTrue(ContainerSignature.matches(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray(), "mp4"))
        assertTrue(ContainerSignature.matches(byteArrayOf(0, 0, 0, 0x20) + "ftypM4A ".toByteArray(), "m4a"))
        assertTrue(ContainerSignature.matches("fLaC".toByteArray() + byteArrayOf(0, 0, 0, 0x22), "flac"))
        assertTrue(ContainerSignature.matches("ID3".toByteArray() + byteArrayOf(4, 0, 0), "mp3"))
        assertTrue(ContainerSignature.matches(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64), "mp3"))
        assertFalse(ContainerSignature.matches("<html><body>Not found</body></html>".toByteArray(), "flac"))
        assertFalse(ContainerSignature.matches("<html><body>Not found</body></html>".toByteArray(), "mp3"))
        assertFalse(ContainerSignature.matches("<!DOCTYPE html>".toByteArray(), "ogm"))
        assertEquals(listOf("d", "a", "b", "c"), QueueOrder.move(listOf("a", "b", "c", "d"), 3, 0).map { it.first })
        assertEquals(listOf("b", "c", "a", "d"), QueueOrder.move(listOf("a", "b", "c", "d"), 0, 2).map { it.first })
    }

    @Test
    fun storeRoundTrip() {
        val root = Files.createTempDirectory("siphon-store").toFile()
        try {
            val item = PlexMediaContainer.parse(File(System.getProperty("siphon.spec"), "plex/movie.json").readText()).metadata.first()
            val source = item.sourceMedia(0)!!
            val plan = DownloadPlan(DownloadPlan.Kind.ORIGINAL, bytes = source.sizeBytes ?: 0, exact = true, engine = "mpv", reasons = listOf("plays-as-is"), warning = false)
            var rec = DownloadRecord.create("srv:1", "Unraid", item, "original", plan, source, 0, 3.0)
            assertEquals("srv_1-1234", rec.id)
            assertEquals("/library/parts/9012/1700000000/file.mkv", rec.parts[0].remotePath)
            assertEquals(55_300_000_000, rec.parts[0].total)
            rec = rec.copy(parts = listOf(rec.parts[0].reset(1000).markDone(0)), state = DownloadState.DOWNLOADING)
            val store = LibraryStore(root)
            store.load()
            store.save(rec)
            File(root, "broken").mkdirs(); File(root, "broken/record.json").writeText("{")
            val (records, bad) = LibraryStore(root).load()
            assertEquals(1, records.size)
            assertEquals(listOf("broken"), bad)
            assertEquals(DownloadState.DOWNLOADING, records[0].state)
            assertTrue(records[0].parts[0].isComplete)
            assertEquals(source, records[0].source)
            // Records are stored in the same JSON shape the Apple apps use for their states.
            assertTrue(File(root, "${rec.id}/record.json").readText().contains("\"state\":\"downloading\""))
        } finally {
            root.deleteRecursively()
        }
    }
}

/** The client against mock/server.py. Skipped when python3 isn't available or SIPHON_MOCK=0. */
class MockServerTest {
    companion object {
        private var process: Process? = null
        private var port = 0

        @Synchronized
        fun ensure(): Boolean {
            if (process != null) return true
            if (System.getenv("SIPHON_MOCK") == "0") return false
            val script = File(System.getProperty("siphon.spec")).parentFile.resolve("mock/server.py")
            port = (42000..48000).random()
            val p = try {
                ProcessBuilder("python3", script.path, "--port", "$port", "--host", "127.0.0.1", "--convert-seconds", "1", "--pin-polls", "1")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            } catch (e: Exception) { return false }
            val deadline = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < deadline) {
                try {
                    val c = URL("http://127.0.0.1:$port/identity").openConnection() as HttpURLConnection
                    if (c.responseCode == 200) { process = p; Runtime.getRuntime().addShutdownHook(Thread { p.destroy() }); return true }
                } catch (_: Exception) { }
                Thread.sleep(250)
            }
            p.destroy()
            return false
        }
    }

    private val base get() = "http://127.0.0.1:$port"
    private val http = PlexHttp(ClientInfo("0.1.0", "test-client", "Linux", "1", "Test", "Tests"))

    @Test
    fun signInBrowseAndConvert() = runBlocking {
        if (!ensure()) return@runBlocking
        val tv = PlexTv(http, base, base)
        val pin = tv.createPin(strong = true)
        assertEquals(25, pin.code.length)
        assertTrue("forwardUrl=siphon%3A%2F%2Fauth" in tv.authUrl(pin, "siphon://auth"))
        val token = tv.waitForToken(pin, everyMs = 100, timeoutMs = 10_000)
        assertEquals("mock-token", token)
        assertTrue(tv.account(token).hasPlexPass)
        val servers = tv.servers(token)
        assertEquals(1, servers.size)
        val url = ConnectionPicker.pick(servers[0], http)
        assertNotNull(url)
        val server = PlexServerClient(url, token, http)
        assertEquals(true, server.info().allowSync)
        assertEquals(true, server.hevcEncoding())
        assertEquals(listOf("Movies", "TV Shows", "Music"), server.sections().map { it.title })
        val (page, total) = server.items("1", 2, 3)
        assertEquals(8, total); assertEquals(3, page.size)
        assertEquals("Continue Watching", server.hubs().first().title)
        assertEquals("Paper Comets", server.search("comet").first().title)

        val movies = server.items("1", 0, 50).first
        val meta = server.metadata(movies.first { it.title == "The Quiet Meridian" }.ratingKey)
        assertEquals(2, server.metadata(movies.take(2).map { it.ratingKey }).size)
        val source = meta.sourceMedia(0)!!
        assertEquals(HDRFormat.HDR10, source.video?.hdr)
        val devices = Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, DeviceCaps>>(File(System.getProperty("siphon.spec"), "devices.json").readText())
        val plan = Planner.plan(source, "720", devices.getValue("iphone-11"), ServerCaps(true, true), PlaybackPolicy())!!
        assertEquals(DownloadPlan.Kind.CONVERT, plan.kind)
        val queue = server.createDownloadQueue()
        val item = server.addToQueue(queue, plan, meta.ratingKey, 0, null, "lan", "test-session")
        var status = PlexQueueItem.Status.UNKNOWN
        repeat(60) {
            if (status != PlexQueueItem.Status.AVAILABLE) {
                status = server.queueItems(queue).first { it.id == item }.status
                delay(100)
            }
        }
        assertEquals(PlexQueueItem.Status.AVAILABLE, status)
        val (_, probe) = http.send("GET", server.queueMediaUrl(queue, item), token, mapOf("Range" to "bytes=0-0"))
        assertEquals(206, probe.code)
        val totalBytes = ContentRange.parse(probe.header("Content-Range"))!!.total!!
        val (head, _) = http.send("GET", server.queueMediaUrl(queue, item), token, mapOf("Range" to "bytes=0-399"))
        assertTrue(ContainerSignature.matches(head, plan.container ?: "mkv"))
        assertTrue(totalBytes > 400)
        server.removeQueueItem(queue, item)
        assertFalse(server.queueItems(queue).any { it.id == item })

        server.setProgress(meta.ratingKey, 12_000)
        server.scrobble(meta.ratingKey)
        assertTrue(server.metadata(meta.ratingKey).isWatched)
        try {
            PlexServerClient(base, "wrong", http).sections()
            fail("expected unauthorized")
        } catch (e: PlexException.Unauthorized) { }
    }

    /** v0.4: tracker sign-in (device codes, MyAnimeList's exchange) and history updates to all four services. */
    @Test
    fun trackers() = runBlocking {
        if (!ensure()) return@runBlocking
        val creds = TrackerCredentials("id", "secret", "id", "id", "id")
        val trackers = TrackerClient(creds, TrackerEndpoints.mock(base))
        val code = trackers.startDevice(TrackerKind.TRAKT)
        assertEquals("MOCK1234", code.userCode)
        assertTrue(runCatching { trackers.pollDevice(TrackerKind.TRAKT, code) }.exceptionOrNull() is TrackerException.Pending)
        val trakt = trackers.pollDevice(TrackerKind.TRAKT, code)
        val pin = trackers.startDevice(TrackerKind.SIMKL)
        assertTrue(runCatching { trackers.pollDevice(TrackerKind.SIMKL, pin) }.exceptionOrNull() is TrackerException.Pending)
        val simkl = trackers.pollDevice(TrackerKind.SIMKL, pin)
        val mal = trackers.malExchange("mock-code", "verifier")
        val client = PlexServerClient(base, "mock-token", http)
        val show = client.items("2", 0, 5).first[0]
        val episode = client.metadata(client.allLeaves(show.ratingKey)[2].ratingKey)
        assertNotNull(episode.externalIds["tvdb"])
        val w = WatchedItem.of(episode, client.metadata(show.ratingKey), 1_800_000_000)
        trackers.send(w, TrackerKind.TRAKT, trakt)
        trackers.send(w, TrackerKind.SIMKL, simkl)
        trackers.send(w, TrackerKind.ANILIST, TrackerToken("anilist-token"))
        trackers.send(w, TrackerKind.MAL, mal)
        val log = Json.parseToJsonElement(URL("$base/mock/trackers").readText()).jsonArray
        assertEquals(listOf("trakt", "simkl", "anilist", "mal"), log.map { it.jsonObject["tracker"]!!.jsonPrimitive.content })
        val ids = log[0].jsonObject["body"]!!.jsonObject["episodes"]!!.jsonArray[0].jsonObject["ids"]!!.jsonObject
        assertEquals(episode.externalIds["tvdb"], ids["tvdb"]!!.jsonPrimitive.content)
    }

    @Test
    fun trackerPayloads() {
        val movie = WatchedItem("movie", "Northbound", 2026, ids = mapOf("imdb" to "tt91005", "tmdb" to "91005"), watchedAt = 1_800_000_000)
        val m = TrackerPayloads.trakt(movie)["movies"]!!.jsonArray[0].jsonObject
        assertEquals("2027-01-15T08:00:00Z", m["watched_at"]!!.jsonPrimitive.content)
        assertEquals(91005L, m["ids"]!!.jsonObject["tmdb"]!!.jsonPrimitive.content.toLong())
        val ep = WatchedItem("episode", "Steam", 2024, "Kitchen Physics", 2, 3, showIds = mapOf("tvdb" to "71010"), watchedAt = 1_800_000_000)
        val season = TrackerPayloads.trakt(ep)["shows"]!!.jsonArray[0].jsonObject["seasons"]!!.jsonArray[0].jsonObject
        assertEquals(2, season["number"]!!.jsonPrimitive.content.toInt())
        assertNotNull(TrackerPayloads.simkl(ep)["shows"])
        assertEquals("Kitchen Physics Season 2", TrackerPayloads.animeSearch(ep))
        assertEquals(3 to false, TrackerPayloads.animeProgress(ep, 12))
        assertEquals(3 to true, TrackerPayloads.animeProgress(ep, 3))
        assertEquals(1 to true, TrackerPayloads.animeProgress(movie, null))
    }

    /** v0.3: music with lyrics, collections, playlists, search, Home profiles, subtitle search, streaming and ratings. */
    @Test
    fun passwordSignIn() = runBlocking {
        if (!ensure()) return@runBlocking
        val tv = PlexTv(http, base, base)
        assertEquals("mock-token", tv.signIn("demo", "siphon-demo"))
        val wrong = assertFailsWith<PlexException.BadCredentials> { tv.signIn("demo", "wrong") }
        assertEquals("That email, username or password isn't right.", wrong.message)
        assertFailsWith<PlexException.VerificationRequired> { tv.signIn("twostep", "siphon-demo") }
        assertFailsWith<PlexException.BadCredentials> { tv.signIn("twostep", "siphon-demo", "000000") }
        assertEquals("mock-token", tv.signIn("twostep", "siphon-demo", "123456"))
        assertEquals("a%26b%3Dc%20d%2B%C3%A9", formEncode("a&b=c d+é"))
    }

    @Test
    fun cacheAndLibraryFilter() = runBlocking {
        if (!ensure()) return@runBlocking
        val saved = HashMap<String, ByteArray>()
        PlexCache.store = object : ResponseStore {
            override fun get(key: String) = saved[key]
            override fun put(key: String, data: ByteArray) { saved[key] = data }
            override fun removeAll() = saved.clear()
        }
        try {
            val client = PlexServerClient(base, "mock-token", http, cacheScope = "server-1|1")
            assertFailsWith<PlexException.CacheMiss> { kotlinx.coroutines.withContext(PlexCache.CacheOnly) { client.hubs() } }
            val fresh = client.items("2", 0, 20)
            val cached = kotlinx.coroutines.withContext(PlexCache.CacheOnly) { client.items("2", 0, 20) }
            assertEquals(fresh.first.map { it.ratingKey }, cached.first.map { it.ratingKey })
            assertEquals(fresh.second, cached.second)
            val other = PlexServerClient(base, "other-token", http, cacheScope = "server-1|2")
            assertFailsWith<PlexException.CacheMiss> { kotlinx.coroutines.withContext(PlexCache.CacheOnly) { other.items("2", 0, 20) } }
            val all = client.items("1", 0, 50)
            val word = all.first[0].title.split(" ").last().lowercase()
            val found = client.items("1", 0, 50, title = word)
            assertTrue(found.first.isNotEmpty() && found.first.all { it.title.lowercase().contains(word) })
            assertTrue(found.second <= all.second)
            // Same keys as SiphonCore's PlexCache.key.
            assertEquals(16, PlexCache.key(listOf("server", "token", "/hubs")).length)
        } finally {
            PlexCache.store = null
        }
    }

    private fun folder() = kotlin.io.path.createTempDirectory("siphon-index").toFile()

    @Test
    fun libraryAndShowsOpenWithNoServer() = runBlocking {
        if (!ensure()) return@runBlocking
        val dir = folder()
        val saving = LibraryIndex(dir)
        val client = PlexServerClient(base, "mock-token", http, cacheScope = "mock|1")
        val synced = saving.sync(client, "mock|1", "2")
        val show = synced.items.first()
        saving.syncShow(client, "mock|1", show.ratingKey)
        // A new launch with no connection at all.
        val later = LibraryIndex(dir)
        assertEquals(synced.items, later.library("mock|1", "2")?.items)
        val pack = later.show("mock|1", show.ratingKey)!!
        assertEquals(show.childCount, pack.seasons.size)
        assertEquals(show.leafCount, pack.episodes.size)
        // Every show can be saved, and only what has changed is read again.
        assertEquals(synced.items.size, saving.saveShows(client, "mock|1", "2", synced.items) { true })
        assertEquals(0, LibraryIndex(dir).saveShows(client, "mock|1", "2", synced.items) { true })
        val last = synced.items.last()
        assertEquals(1, saving.saveShows(client, "mock|1", "2", synced.items.map { if (it == last) it.copy(viewedLeafCount = 99) else it }) { true })
        assertEquals(last.leafCount, LibraryIndex(dir).show("mock|1", last.ratingKey)!!.episodes.size)
        // Another profile doesn't see it, and signing out removes it.
        assertEquals(null, later.library("mock|2", "2"))
        later.removeAll()
        assertEquals(null, LibraryIndex(dir).library("mock|1", "2"))
    }

    @Test
    fun offlineClientAnswersFromTheDeviceOnly() = runBlocking {
        if (!ensure()) return@runBlocking
        PlexCache.store = FileResponseStore(folder())
        try {
            PlexServerClient(base, "mock-token", http, cacheScope = "mock|1").hubs()
            // A new address and a new token (Plex changes both) still find the saved answer.
            val offline = PlexServerClient("http://127.0.0.1:9", "newer-token", http, cacheScope = "mock|1", offline = true)
            assertEquals("Continue Watching", offline.hubs().first().title)
            assertFailsWith<PlexException.CacheMiss> { offline.playlists() }
        } finally {
            PlexCache.store = null
        }
        Unit
    }

    @Test
    fun deadHomeAddressDoesNotHoldUpTheConnection() = runBlocking {
        if (!ensure()) return@runBlocking
        val machine = PlexTv(http, base, base).servers("mock-token")[0].id
        fun server(vararg paths: String) = PlexServer(machine, "Mock", true, "mock-token", null, true, paths.map { base + it })
        var t = System.currentTimeMillis()
        assertEquals(base, ConnectionPicker.pick(server("/slow", ""), http))
        assertTrue(System.currentTimeMillis() - t < 2000)
        // Somebody else's server at the same address is never used.
        assertEquals(null, ConnectionPicker.pick(server("/other"), http))
        // The address that worked last time wins without waiting for better ones.
        t = System.currentTimeMillis()
        assertEquals(base, ConnectionPicker.pick(server("/slow", ""), http, preferred = base, graceMs = 3000))
        assertTrue(System.currentTimeMillis() - t < 1500)
    }

    @Test
    fun fileStoreRoundTrip() {
        val dir = kotlin.io.path.createTempDirectory("siphon-cache").toFile()
        val store = FileResponseStore(dir)
        store.put("k1", "hello".toByteArray())
        assertEquals("hello", String(store.get("k1")!!))
        Thread.sleep(200)
        assertEquals("hello", String(FileResponseStore(dir).get("k1")!!), "kept on disk for the next launch")
        store.removeAll()
        assertEquals(null, store.get("k1"))
    }

    @Test
    fun fullClient() = runBlocking {
        if (!ensure()) return@runBlocking
        val tv = PlexTv(http, base, base)
        val server = PlexServerClient(base, "mock-token", http)

        val artists = server.items("3", 0, 50).first
        assertEquals(listOf("artist", "artist"), artists.map { it.type })
        val albums = server.children(artists[0].ratingKey)
        assertEquals("album", albums.first().type)
        val tracks = server.children(albums[0].ratingKey)
        assertEquals(4, tracks.size)
        assertTrue(tracks.all { it.isTrack })
        val lyricsKey = assertNotNull(tracks[0].lyricsKey)
        assertNull(tracks[1].lyricsKey)
        val lyrics = LyricsParser.parse(server.lyrics(lyricsKey))
        assertEquals(LyricLine(1000, "The ferry leaves at six"), lyrics.synced.first())
        assertEquals(2, LyricsParser.index(lyrics.synced, 9000))
        assertEquals(4, server.music("3", 9, 0, 50).second)

        val collections = server.collections("1")
        assertEquals(listOf("Lighthouses & Trains"), collections.map { it.title })
        assertEquals(3, server.collectionItems(collections[0].ratingKey).size)
        val audioLists = server.playlists("audio")
        assertEquals(listOf("audio"), audioLists.map { it.playlistType })
        val mix = server.playlistItems(audioLists[0].ratingKey)
        assertEquals(5, mix.size)
        assertTrue(mix.all { it.isTrack })
        assertEquals(2, server.playlists().size)
        assertEquals(listOf("Recently Added", "Recently Added Albums"), server.sectionHubs("3").map { it.title })
        assertEquals(listOf("movie", "artist", "track"), server.searchHubs("the").map { it.type })

        val users = tv.homeUsers("mock-token")
        assertEquals(listOf("Siphon Demo", "Robin"), users.map { it.title })
        assertTrue(users[1].protected)
        try {
            tv.switchUser(users[1].uuid, "0000", "mock-token")
            fail("a wrong PIN switched profiles")
        } catch (e: PlexException.WrongPin) { }
        val kidToken = tv.switchUser(users[1].uuid, "1234", "mock-token")
        assertEquals("mock-token-kid", kidToken)
        assertEquals("Robin", tv.account(kidToken).title)
        assertEquals(kidToken, tv.servers(kidToken).first().accessToken)

        val movie = server.items("1", 0, 1).first[0]
        val subs = server.searchSubtitles(movie.ratingKey, "eng")
        assertEquals(3, subs.size)
        assertEquals(subs.map { it.score ?: 0.0 }.sortedDescending(), subs.map { it.score ?: 0.0 })
        server.addSubtitle(movie.ratingKey, assertNotNull(subs[0].key))
        val after = server.metadata(movie.ratingKey)
        assertTrue(after.media[0].parts[0].streams.any { it.displayTitle?.contains("OpenSubtitles") == true })

        val sp = StreamPlan(StreamPlan.Kind.TRANSCODE, "mpv", 2000, 1280, 720, listOf("over-bitrate"))
        val decision = server.streamDecision(sp, movie.ratingKey, 0, "remote", "test-session-2", 5000)
        assertTrue(decision.allowed)
        assertEquals(1001, decision.generalDecisionCode)
        val playlist = server.streamUrl(sp, movie.ratingKey, 0, "remote", "test-session-2", 5000)
        assertTrue("offset=5.000" in playlist)
        assertTrue("X-Plex-Client-Identifier=test-client" in playlist)
        val master = String(http.send("GET", playlist, null).first)
        assertTrue("#EXT-X-STREAM-INF:BANDWIDTH=2000000" in master)
        assertTrue("session/test-session-2/base/index.m3u8" in master)
        val log = Json.parseToJsonElement(String(http.send("GET", "$base/mock/streams", "mock-token").first))
        val last = (log as kotlinx.serialization.json.JsonArray).last() as kotlinx.serialization.json.JsonObject
        assertEquals("2000", last.str("maxVideoBitrate"))
        assertEquals("1280x720", last.str("videoResolution"))
        assertEquals(Streaming.profileExtra(sp), last.str("profileExtra") ?: last.str("X-Plex-Client-Profile-Extra"))
        server.pingStream("test-session-2")
        server.stopStream("test-session-2")

        // What the player shows on its timeline: chapters and preview pictures; and picking a track for a conversion.
        assertEquals(4, after.sourceMedia(0)?.chapters?.size)
        val part = after.media[0].parts[0]
        assertTrue(part.hasPreviews)
        val packed = http.send("GET", server.previewsUrl(part.id), "mock-token").first
        val single = http.send("GET", server.previewUrl(part.id, 4_500), "mock-token").first
        assertTrue(assertNotNull(Bif.open(java.nio.ByteBuffer.wrap(packed))).picture(4_500).contentEquals(single))
        server.selectStreams(part.id, audio = 2, subtitle = 0)
        assertTrue("X-Plex-Token=mock-token" in server.directPlayUrl(assertNotNull(after.media[0].parts[0].key)))

        server.rate(movie.ratingKey, 8.0)
        assertEquals(8.0, server.metadata(movie.ratingKey).userRating)
        server.rate(movie.ratingKey, null)
        assertNull(server.metadata(movie.ratingKey).userRating)
    }
}
