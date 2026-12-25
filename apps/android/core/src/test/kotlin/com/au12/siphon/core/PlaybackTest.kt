package com.au12.siphon.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlaybackTest {
    private val chapters = listOf(Chapter("Opening", 0, 60_000), Chapter("00:01:00.000", 60_000, 120_000), Chapter(null, 120_000, 180_000))

    @Test
    fun chapters() {
        assertEquals(0, PlayerRules.chapter(chapters, 59_999))
        assertEquals(1, PlayerRules.chapter(chapters, 60_000))
        assertNull(PlayerRules.chapter(emptyList(), 5))
        assertEquals(120_000, PlayerRules.nextChapter(chapters, 60_000))
        assertNull(PlayerRules.nextChapter(chapters, 130_000))
        assertEquals(60_000, PlayerRules.previousChapter(chapters, 70_000))
        assertEquals(0, PlayerRules.previousChapter(chapters, 62_000))
        assertEquals(0, PlayerRules.previousChapter(chapters, 1000))
        assertEquals(listOf("Opening", "Chapter 2", "Chapter 3"), chapters.mapIndexed { i, c -> PlayerRules.chapterTitle(c, i) })
    }

    @Test
    fun skipsAddUp() {
        assertEquals(110.0, PlayerRules.skipTarget(100.0, null, 10.0, 600.0))
        assertEquals(120.0, PlayerRules.skipTarget(100.0, 110.0, 10.0, 600.0))
        assertEquals(0.0, PlayerRules.skipTarget(4.0, null, -10.0, 600.0))
        assertEquals(599.0, PlayerRules.skipTarget(595.0, null, 10.0, 600.0))
        assertEquals(15.0, PlayerRules.skipTarget(5.0, null, 10.0, 0.0))
    }

    @Test
    fun markers() {
        val m = listOf(Marker("commercial", 0, 90_000), Marker("intro", 10_000, 40_000))
        assertNull(PlayerRules.marker(m, 9_999))
        assertEquals("intro", PlayerRules.marker(m, 10_000)?.type)
        assertNull(PlayerRules.marker(m, 39_000))
    }

    private fun bif(pictures: List<ByteArray>, step: Int): ByteArray {
        val head = 64 + 8 * (pictures.size + 1)
        val b = ByteBuffer.allocate(head + pictures.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        b.put(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)).putInt(0).putInt(pictures.size).putInt(step)
        b.position(64)
        var at = head
        pictures.forEachIndexed { i, p -> b.putInt(i).putInt(at); at += p.size }
        b.putInt(-1).putInt(at)
        pictures.forEach { b.put(it) }
        return b.array()
    }

    private val file = bif(listOf(byteArrayOf(1), byteArrayOf(2, 2), byteArrayOf(3, 3, 3)), 2000)

    @Test
    fun previewPictures() {
        val b = assertNotNull(Bif.open(ByteBuffer.wrap(file)))
        assertEquals(3, b.count)
        assertContentEquals(byteArrayOf(1), b.picture(0))
        assertContentEquals(byteArrayOf(2, 2), b.picture(3_999))
        assertContentEquals(byteArrayOf(3, 3, 3), b.picture(4_000))
        assertContentEquals(byteArrayOf(3, 3, 3), b.picture(9_999_999))
    }

    @Test
    fun brokenPreviewFiles() {
        for (n in file.indices) assertNull(Bif.open(ByteBuffer.wrap(file.copyOf(n))), "cut at $n")
        assertNull(Bif.open(ByteBuffer.wrap(ByteArray(200))))
        val huge = file.copyOf()
        for (i in 12..15) huge[i] = -1
        assertNull(Bif.open(ByteBuffer.wrap(huge)))
    }
}
