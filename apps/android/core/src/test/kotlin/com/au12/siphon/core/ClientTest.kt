package com.au12.siphon.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every case in spec/client-cases.json (streaming, languages, remembered tracks, lyrics), compared exactly. */
class ClientTest {
    @Test
    fun constantsMatchTheSpec() {
        val p = spec("presets.json").jsonObject
        assertEquals(testJson.decodeFromJsonElement<List<StreamQuality>>(p["streaming"]!!), Spec.streaming)
        assertEquals(testJson.decodeFromJsonElement<Map<String, String>>(p["streamingAuto"]!!), Spec.streamingAuto)
        val l = spec("languages.json").jsonObject
        assertEquals(testJson.decodeFromJsonElement<Map<String, String>>(l["twoLetter"]!!), Languages.twoLetter)
        assertEquals(testJson.decodeFromJsonElement<Map<String, String>>(l["bibliographic"]!!), Languages.bibliographic)
    }

    @Test
    fun everyClientCase() {
        val devices = testJson.decodeFromJsonElement<Map<String, DeviceCaps>>(spec("devices.json"))
        val media = testJson.decodeFromJsonElement<Map<String, SourceMedia>>(spec("media.json"))
        val cases = spec("client-cases.json").jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size > 20)
        for (e in cases) {
            val c = e.jsonObject
            val name = c["name"].s()!!
            val expect = c["expect"]!!.jsonObject
            when (c["kind"].s()) {
                "stream" -> {
                    val policy = c["policy"]?.let { testJson.decodeFromJsonElement<PlaybackPolicy>(it) } ?: PlaybackPolicy()
                    val sp = Streaming.plan(media.getValue(c["media"].s()!!), devices.getValue(c["device"].s()!!), policy, c["quality"].s()!!,
                        c["network"].s()!!, c["hlsEngine"].s() ?: "mpv")
                    val p = expect["plan"]!!.jsonObject
                    assertEquals(p["kind"].s(), sp.kind.name.lowercase(), "$name kind")
                    assertEquals(p["engine"].s(), sp.engine, "$name engine")
                    assertEquals(p["kbps"].i(), sp.kbps, "$name kbps")
                    assertEquals(p["width"].i(), sp.width, "$name width")
                    assertEquals(p["height"].i(), sp.height, "$name height")
                    assertEquals(p["reasons"].strings(), sp.reasons, "$name reasons")
                    if (sp.kind == StreamPlan.Kind.TRANSCODE) {
                        val q = Streaming.query(sp, "1234", 0, c["network"].s()!!, c["burn"].s() == "true").map { listOf(it.first, it.second) }
                        assertEquals((expect["query"] as JsonArray).map { it.strings() }, q, "$name query")
                        assertEquals(expect["profileExtra"].s(), Streaming.profileExtra(sp), "$name profile")
                    } else {
                        assertNull(expect["query"], "$name query")
                    }
                }
                "lang" -> {
                    val codes = c["codes"]!!.jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.content }
                    val keys = expect["keys"]!!.jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.content }
                    assertEquals(keys, codes.map { Languages.key(it) }, name)
                }
                "tracks" -> {
                    val streams = c["streams"]!!.jsonObject
                    val audio = streams["audio"]?.let { testJson.decodeFromJsonElement<List<TrackOptionInfo>>(it) } ?: emptyList()
                    val subs = streams["subtitles"]?.let { testJson.decodeFromJsonElement<List<TrackOptionInfo>>(it) } ?: emptyList()
                    val memory = c["memory"]?.let { testJson.decodeFromJsonElement<TrackMemory>(it) }
                    val (a, s) = TrackPicker.pick(audio, subs, memory)
                    assertEquals(expect["audio"].i(), a, "$name audio")
                    assertEquals(expect["subtitles"].i(), s, "$name subtitles")
                }
                "lrc" -> {
                    val lyrics = LyricsParser.parse(c["text"].s()!!)
                    val l = expect["lyrics"]!!.jsonObject
                    val synced = l["synced"]!!.jsonArray.map { val pair = it.jsonArray; LyricLine(pair[0].jsonPrimitive.long, pair[1].jsonPrimitive.content) }
                    assertEquals(synced, lyrics.synced, "$name synced")
                    assertEquals(l["plain"].strings(), lyrics.plain, "$name plain")
                    (c["times"] as? JsonArray)?.let { times ->
                        assertEquals(expect["index"]!!.jsonArray.map { it.jsonPrimitive.content.toInt() },
                            times.map { LyricsParser.index(lyrics.synced, it.jsonPrimitive.long) }, "$name index")
                    }
                }
                else -> error("unknown kind in $name")
            }
        }
    }
}
