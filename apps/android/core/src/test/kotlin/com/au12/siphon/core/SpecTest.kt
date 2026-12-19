package com.au12.siphon.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal val testJson = Json { ignoreUnknownKeys = true }

internal fun spec(name: String): JsonElement {
    val dir = System.getProperty("siphon.spec") ?: error("siphon.spec not set")
    return testJson.parseToJsonElement(File(dir, name).readText())
}

internal fun JsonElement?.s(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
internal fun JsonElement?.i(): Int? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int
internal fun JsonElement?.b(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
internal fun JsonElement?.strings(): List<String> = (this as JsonArray).map { it.jsonPrimitive.content }

class SpecTest {
    @Test
    fun constantsMatchPresetsJson() {
        val s = spec("presets.json").jsonObject
        assertEquals(s["overhead"]!!.jsonPrimitive.double, Spec.OVERHEAD)
        assertEquals(s["fitTolerance"]!!.jsonPrimitive.double, Spec.FIT_TOLERANCE)
        assertEquals(s["efficiency"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }, Spec.efficiency)
        assertEquals(s["bitrateBounds"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.int } } }, Spec.bitrateBounds)
        assertEquals(s["stereoKbps"]!!.jsonObject.mapValues { it.value.jsonPrimitive.int }, Spec.stereoKbps)
        assertEquals(s["audioKbpsGuess"]!!.jsonObject.mapValues { it.value.jsonPrimitive.int }, Spec.audioKbpsGuess)
        assertEquals(s["softwareBudget"]!!.jsonObject.mapValues { it.value.jsonPrimitive.long }, Spec.softwareBudget)
        assertEquals(testJson.decodeFromJsonElement<List<Preset>>(s["presets"]!!), Spec.presets)
    }

    @Test
    fun everySharedCase() {
        val devices = testJson.decodeFromJsonElement<Map<String, DeviceCaps>>(spec("devices.json"))
        val media = testJson.decodeFromJsonElement<Map<String, SourceMedia>>(spec("media.json"))
        val cases = spec("cases.json").jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size > 20)
        for (ce in cases) {
            val c = ce.jsonObject
            val name = c["name"].s()!!
            val caps = devices.getValue(c["device"].s()!!)
            val m = media.getValue(c["media"].s()!!)
            val server = c["server"]?.let { testJson.decodeFromJsonElement<ServerCaps>(it) } ?: ServerCaps(true, true)
            val policy = c["policy"]?.let { testJson.decodeFromJsonElement<PlaybackPolicy>(it) } ?: PlaybackPolicy()
            val expect = c["expect"]!!.jsonObject

            val verdicts = Compatibility.evaluateAll(m, caps, policy)
            val ev = expect["verdicts"]!!.jsonArray
            assertEquals(ev.size, verdicts.size, name)
            verdicts.zip(ev).forEach { (v, e0) ->
                val e = e0.jsonObject
                assertEquals(e["engine"].s(), v.engine, name)
                assertEquals(e["playable"].b(), v.playable, "$name ${v.engine} playable")
                assertEquals(e["decode"].s(), v.decode, "$name ${v.engine} decode")
                assertEquals(e["issues"].strings(), v.issues, "$name ${v.engine} issues")
                assertEquals(e["notes"].strings(), v.notes, "$name ${v.engine} notes")
            }

            val plan = Planner.plan(m, c["preset"].s()!!, caps, server, policy)!!
            val ep = expect["plan"]!!.jsonObject
            assertEquals(ep["kind"].s(), plan.kind.wire, "$name kind")
            assertEquals(ep["bytes"]!!.jsonPrimitive.long, plan.bytes, "$name bytes")
            assertEquals(ep["exact"].b(), plan.exact, "$name exact")
            assertEquals(ep["engine"].s(), plan.engine, "$name engine")
            assertEquals(ep["reasons"].strings(), plan.reasons, "$name reasons")
            assertEquals(ep["warning"].b(), plan.warning, "$name warning")
            if (plan.needsServer) {
                assertEquals(ep["container"].s(), plan.container, "$name container")
                assertEquals(ep["videoCodec"].s(), plan.videoCodec, "$name videoCodec")
                assertEquals(ep["width"].i(), plan.width, "$name width")
                assertEquals(ep["height"].i(), plan.height, "$name height")
                assertEquals(ep["videoKbps"].i(), plan.videoKbps, "$name videoKbps")
                assertEquals(ep["hdr"].b(), plan.hdr, "$name hdr")
                assertEquals(ep["audioCodec"].s(), plan.audioCodec, "$name audioCodec")
                assertEquals(ep["audioChannels"].i(), plan.audioChannels, "$name audioChannels")
                assertEquals(ep["audioKbps"].i(), plan.audioKbps, "$name audioKbps")
                assertEquals(ep["audioCopy"].b(), plan.audioCopy, "$name audioCopy")
                val q = PlexDownloadRequest.query(plan, "1234", 0, "lan").map { listOf(it.first, it.second) }
                assertEquals(expect["plexQuery"]!!.jsonArray.map { it.strings() }, q, "$name plexQuery")
                assertEquals(expect["profileExtra"].s(), PlexDownloadRequest.profileExtra(plan), "$name profileExtra")
            }
        }
    }

    @Test
    fun formatting() {
        assertEquals("19.4 GB", Format.bytes(19_390_000_000))
        assertEquals("563 MB", Format.bytes(563_040_000))
        assertEquals("2h 4m", Format.duration(7_440_000))
        assertEquals("48m", Format.duration(2_880_000))
        assertEquals("1:02:03", Format.clock(3723.0))
        assertEquals("2:03", Format.clock(123.0))
    }
}
