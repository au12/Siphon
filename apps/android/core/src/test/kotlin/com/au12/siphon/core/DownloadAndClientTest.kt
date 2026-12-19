package com.au12.siphon.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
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
        assertEquals(listOf("Movies", "TV Shows"), server.sections().map { it.title })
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
}
