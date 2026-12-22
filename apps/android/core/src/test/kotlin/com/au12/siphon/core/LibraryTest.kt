package com.au12.siphon.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Every case in spec/library-cases.json and spec/style-cases.json, compared exactly with what reference.py computed. */
class LibraryTest {
    @Test
    fun everyLibraryCase() {
        val cases = spec("library-cases.json").jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size > 30)
        for (ce in cases) {
            val c = ce.jsonObject
            val name = c["name"].s()!!
            val expect = c["expect"]!!.jsonObject
            when (c["kind"].s()) {
                "browse" -> {
                    // Written and read back, so the round trip to disk is covered too.
                    val items = testJson.decodeFromJsonElement<List<PlexMetadata>>(c["items"]!!)
                        .map { testJson.decodeFromString(PlexMetadata.serializer(), testJson.encodeToString(PlexMetadata.serializer(), it)) }
                    val query = testJson.decodeFromJsonElement<LibraryQuery>(c["query"]!!)
                    val out = query.apply(items, c["available"].strings().toSet())
                    assertEquals(expect["keys"].strings(), out.map { it.ratingKey }, "$name keys")
                    if (query.sort == "titleSort") {
                        assertEquals(expect["letters"]!!.jsonArray.map { it.strings() }, LibraryQuery.letters(out).map { listOf(it.first, "${it.second}") }, "$name letters")
                    }
                }
                "rule" -> {
                    val plan = RulePlanner.plan(testJson.decodeFromJsonElement<RuleSpec>(c["rule"]!!),
                        testJson.decodeFromJsonElement<List<RuleEpisode>>(c["episodes"]!!),
                        testJson.decodeFromJsonElement<List<RuleRecord>>(c["records"]!!), c["now"]!!.jsonPrimitive.long)
                    assertEquals(expect["add"].strings(), plan.add, "$name add")
                    assertEquals(expect["remove"].strings(), plan.remove, "$name remove")
                }
                "storage" -> {
                    val plan = StoragePlanner.plan(testJson.decodeFromJsonElement(c["settings"]!!), testJson.decodeFromJsonElement(c["disk"]!!),
                        testJson.decodeFromJsonElement(c["adds"]!!), testJson.decodeFromJsonElement(c["evictable"]!!))
                    assertEquals(expect["accept"].strings(), plan.accept, "$name accept")
                    assertEquals(expect["evict"].strings(), plan.evict, "$name evict")
                    val b = expect["blocked"]
                    if (b == null || b is JsonNull) {
                        assertNull(plan.blocked, "$name blocked")
                    } else {
                        val bo = b.jsonObject
                        assertEquals(bo["id"].s(), plan.blocked?.id, "$name blocked id")
                        assertEquals(bo["shortBytes"]!!.jsonPrimitive.long, plan.blocked?.shortBytes, "$name shortBytes")
                        assertEquals(bo["reason"].s(), plan.blocked?.reason, "$name reason")
                    }
                }
                "gate" -> {
                    val reason = TransferGate.check(testJson.decodeFromJsonElement(c["settings"]!!), testJson.decodeFromJsonElement(c["env"]!!),
                        c["override"].b() ?: false)
                    assertEquals(expect["allowed"].b(), reason == null, "$name allowed")
                    assertEquals(expect["reason"].s(), reason?.wire, "$name reason")
                }
                else -> fail("unknown kind in $name")
            }
        }
    }

    @Test
    fun everyStyleCase() {
        val cases = spec("style-cases.json").jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size > 20)
        for (ce in cases) {
            val c = ce.jsonObject
            val name = c["name"].s()!!
            val expect = c["expect"]!!.jsonObject
            when (c["kind"].s()) {
                "derive" -> {
                    val base = c["base"]!!.jsonObject
                    fun hex(k: String) = ThemeMath.parseHex(base[k].s())!!
                    val theme = ThemeMath.derive(c["themeName"].s(), hex("bg"), hex("surface"), hex("text"), hex("accent"))
                    compare(theme, expect["theme"]!!.jsonObject, name)
                    val (checks, warnings) = ThemeMath.checks(theme.colors)
                    assertEquals(expect["checks"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }, checks, "$name checks")
                    assertEquals(expect["warnings"].strings(), warnings, "$name warnings")
                    assertEquals(expect["json"].s(), ThemeMath.json(theme), "$name json")
                    assertEquals(expect["link"].s(), ThemeMath.link(theme), "$name link")
                }
                "parse" -> when (val r = ThemeMath.parse(c["text"].s()!!)) {
                    is ThemeResult.Ok -> {
                        assertNull(expect["error"], "$name should fail")
                        compare(r.theme, expect["theme"]!!.jsonObject, name)
                        assertEquals(expect["json"].s(), ThemeMath.json(r.theme), "$name json")
                    }
                    is ThemeResult.Failed -> assertEquals(expect["error"].s(), r.error.wire, "$name error")
                }
                "subtitle" -> {
                    val style = testJson.decodeFromJsonElement<SubtitleStyle>(c["style"]!!)
                    assertEquals(expect["mpv"]!!.jsonArray.map { it.strings() }, style.mpvOptions.map { listOf(it.first, it.second) }, "$name mpv")
                }
                "cues" -> {
                    val cues = SubtitleCues.parse(c["text"].s()!!, c["format"].s()!!)
                    val expected = expect["cues"]!!.jsonArray.map { val a = it.jsonArray; SubtitleCue(a[0].jsonPrimitive.long, a[1].jsonPrimitive.long, a[2].s()!!) }
                    assertEquals(expected, cues, "$name cues")
                    for (at in expect["at"]!!.jsonArray) {
                        val a = at.jsonArray
                        val t = a[0].jsonPrimitive.long
                        val d = a[1].jsonPrimitive.long
                        assertEquals(a[2].s(), SubtitleCues.activeText(cues, t, d), "$name at $t delay $d")
                    }
                }
                else -> fail("unknown kind in $name")
            }
        }
    }

    private fun compare(theme: ThemePalette, e: JsonObject, name: String) {
        assertEquals(e["name"].s(), theme.name, "$name name")
        assertEquals(e["light"].b(), theme.light, "$name light")
        assertEquals(e["colors"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }, theme.colors, "$name colors")
    }

    @Test
    fun themeRoundTrip() {
        val t = ThemeMath.derive("Round Trip", RGB(10, 20, 30), RGB(20, 30, 40), RGB(240, 240, 230), RGB(200, 160, 90))
        assertEquals(ThemeResult.Ok(t), ThemeMath.parse(ThemeMath.link(t)))
        assertEquals(ThemeResult.Ok(t), ThemeMath.parse(ThemeMath.json(t)))
    }
}

class RuleStoreTest {
    @Test
    fun rulesRoundTripAndMissingFile() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val store = RuleStore(java.io.File(dir, "rules.json"))
        assertEquals(emptyList(), store.load())
        val rule = KeepRule(serverId = "s1", serverName = "Home", ratingKey = "42", title = "Harbor Lights", limit = 3, presetId = "720",
            removeWatched = RemoveWatched.DAY, note = "Storage limit reached")
        store.save(listOf(rule))
        assertEquals(listOf(rule), store.load())
        dir.deleteRecursively()
    }

    @Test
    fun watchedStateKeepsItsTime() {
        val r = DownloadRecord(id = "a", serverId = "s", serverName = "S", ratingKey = "1", type = "episode", title = "E", presetId = "original",
            plan = DownloadPlan(DownloadPlan.Kind.ORIGINAL, bytes = 1, exact = true, engine = "mpv", reasons = emptyList(), warning = false),
            source = SourceMedia(container = "mkv", durationMs = 1000), mediaIndex = 0, engine = "mpv", parts = emptyList(), order = 0.0)
        val w = r.markWatched(true, at = 5_000)
        assertEquals(5_000L, w.watchedAt)
        assertEquals(5L, w.ruleRecord(false).watchedAt)
        assertEquals(5_000L, w.markWatched(true, at = 9_000).watchedAt)
        assertEquals(null, w.markWatched(false).watchedAt)
    }
}
