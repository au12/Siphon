package com.au12.siphon.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlexParsingTest {
    private fun metadata(file: String): PlexMetadata {
        val text = File(System.getProperty("siphon.spec"), "plex/$file").readText()
        return PlexMediaContainer.parse(text).metadata.first()
    }

    private fun check(m: SourceMedia, file: String) {
        val e = spec("plex/$file").jsonObject
        assertEquals(e["container"].s(), m.container)
        assertEquals(e["durationMs"]!!.jsonPrimitive.long, m.durationMs)
        assertEquals(e["bitrateKbps"].i(), m.bitrateKbps)
        assertEquals(e["sizeBytes"]!!.jsonPrimitive.long, m.sizeBytes)
        assertEquals(e["partCount"].i(), m.partCount)
        val ev = e["video"]!!.jsonObject
        val v = m.video!!
        assertEquals(ev["codec"].s(), v.codec)
        assertEquals(ev["width"].i(), v.width)
        assertEquals(ev["height"].i(), v.height)
        assertEquals(ev["bitDepth"].i(), v.bitDepth)
        assertEquals(ev["frameRate"].s()?.toDouble(), v.frameRate)
        assertEquals(ev["bitrateKbps"].i(), v.bitrateKbps)
        assertEquals(ev["hdr"].s(), testJson.encodeToJsonElement(HDRFormat.serializer(), v.hdr).jsonPrimitive.content)
        assertEquals(ev["dvProfile"].i(), v.dvProfile)
        assertEquals(ev["dvCompat"].i(), v.dvCompat)
        val ea = e["audio"]!!.jsonArray
        assertEquals(ea.size, m.audio.size)
        m.audio.zip(ea).forEach { (a, x0) ->
            val x = x0.jsonObject
            assertEquals(x["id"].i(), a.id); assertEquals(x["codec"].s(), a.codec); assertEquals(x["channels"].i(), a.channels)
            assertEquals(x["bitrateKbps"].i(), a.bitrateKbps); assertEquals(x["default"].b(), a.isDefault)
            assertEquals(x["language"].s(), a.language); assertEquals(x["title"].s(), a.title)
        }
        val es = e["subtitles"]!!.jsonArray
        assertEquals(es.size, m.subtitles.size)
        m.subtitles.zip(es).forEach { (s, x0) ->
            val x = x0.jsonObject
            assertEquals(x["id"].i(), s.id); assertEquals(x["codec"].s(), s.codec); assertEquals(x["forced"].b(), s.forced)
            assertEquals(x["default"].b(), s.isDefault); assertEquals(x["external"].b(), s.external); assertEquals(x["key"].s(), s.key)
            assertEquals(x["language"].s(), s.language); assertEquals(x["title"].s(), s.title)
        }
        assertEquals(e["markers"]!!.jsonArray.map { (it as JsonObject)["type"].s() }, m.markers.map { it.type })
        assertEquals(e["chapters"]!!.jsonArray.map { (it as JsonObject)["title"].s() }, m.chapters.map { it.title })
    }

    @Test
    fun movie() {
        val m = metadata("movie.json")
        assertEquals("1234", m.ratingKey)
        assertEquals("The Quiet Meridian", m.title)
        assertEquals(1_200_000L, m.viewOffset)
        assertEquals(listOf("Drama"), m.genres)
        assertEquals("mkv", m.media[0].parts[0].fileExtension)
        check(m.sourceMedia(0)!!, "movie.expected.json")
    }

    @Test
    fun episodeVersions() {
        val m = metadata("episode-versions.json")
        assertEquals("S2 E4", m.episodeLabel)
        assertEquals(1, m.bestMediaIndex)
        check(m.sourceMedia(0)!!, "episode-versions.media0.expected.json")
        check(m.sourceMedia(1)!!, "episode-versions.media1.expected.json")
        assertNull(m.sourceMedia(2))
    }

    @Test
    fun resourcesAndConnectionOrder() {
        val resources = PlexResource.parseList(File(System.getProperty("siphon.spec"), "plex/resources.json").readText())
        val servers = PlexServer.from(resources, "account")
        val expected = spec("plex/resources.expected.json").jsonObject["servers"]!!.jsonArray
        assertEquals(expected.size, servers.size)
        servers.zip(expected).forEach { (s, e0) ->
            val e = e0.jsonObject
            assertEquals(e["id"].s(), s.id); assertEquals(e["name"].s(), s.name); assertEquals(e["owned"].b(), s.owned)
            assertEquals(e["accessToken"].s(), s.accessToken); assertEquals(e["version"].s(), s.version)
            assertEquals(e["online"].b(), s.online); assertEquals(e["connectionOrder"].strings(), s.connections)
        }
    }

    @Test
    fun networkPolicy() {
        listOf("10.0.10.20", "192.168.1.5", "172.20.0.1", "100.101.102.103", "unraid.local", "tower").forEach { assertTrue(NetworkPolicy.isPrivate(it), it) }
        listOf("203.0.113.7", "172.32.0.1", "plex.example.com").forEach { assertFalse(NetworkPolicy.isPrivate(it), it) }
        assertEquals("https://plex.example.com:32400/x", NetworkPolicy.secured("http://plex.example.com:32400/x"))
        assertEquals("http://10.0.0.2:32400/x", NetworkPolicy.secured("http://10.0.0.2:32400/x"))
    }

    @Test
    fun codecNormalization() {
        assertEquals("dts", PlexCodec.normalize("DCA"))
        assertEquals("hevc", PlexCodec.normalize("h265"))
        assertEquals("pcm", PlexCodec.normalize("pcm_s24le"))
        assertEquals("pgs", PlexCodec.normalize("hdmv_pgs_subtitle"))
        assertEquals("mkv", PlexCodec.container("Matroska"))
    }
}
