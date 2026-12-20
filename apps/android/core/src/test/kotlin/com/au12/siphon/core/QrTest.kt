package com.au12.siphon.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class QrTest {
    private fun rows(m: Array<BooleanArray>) = m.map { row -> row.joinToString("") { if (it) "1" else "0" } }

    @Test fun matchesThePythonLibraryModuleForModule() {
        val text = javaClass.getResource("/qr-cases.json")!!.readText()
        val cases = Json.parseToJsonElement(text).jsonArray
        assert(cases.size >= 10)
        for (c in cases) {
            val case = c.jsonObject
            val input = case["text"]!!.jsonPrimitive.content
            val m = assertNotNull(Qr.encode(input), input)
            assertEquals(case["version"]!!.jsonPrimitive.int, (m.size - 17) / 4, "version for ${input.take(30)}")
            val r = rows(m)
            (case["rows"] as? JsonArray)?.let { expected -> assertEquals(expected.map { it.jsonPrimitive.content }, r, "modules for ${input.take(30)}") }
            val hash = MessageDigest.getInstance("SHA-256").digest(r.joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }
            assertEquals(case["sha256"]!!.jsonPrimitive.content, hash, "modules for ${input.take(30)} (version ${(m.size - 17) / 4})")
        }
    }

    @Test fun tooLongForAQrCode() {
        assertNull(Qr.encode("x".repeat(2400)))
        assertNotNull(Qr.encode("x".repeat(2300)))
    }
}
