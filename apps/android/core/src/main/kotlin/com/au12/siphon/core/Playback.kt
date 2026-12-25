package com.au12.siphon.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The player's own rules, shared by both apps: chapters, what a skip lands on, and what skips by itself. */
object PlayerRules {
    /** The chapter playing at [ms]. */
    fun chapter(chapters: List<Chapter>, ms: Long): Int? = chapters.indexOfLast { it.startMs <= ms }.takeIf { it >= 0 }

    /** Where "previous chapter" goes: the start of this one, or of the one before in its first three seconds. */
    fun previousChapter(chapters: List<Chapter>, ms: Long): Long {
        val i = chapter(chapters, ms) ?: return 0
        if (ms - chapters[i].startMs > 3000 || i == 0) return chapters[i].startMs
        return chapters[i - 1].startMs
    }

    fun nextChapter(chapters: List<Chapter>, ms: Long): Long? = chapters.firstOrNull { it.startMs > ms }?.startMs

    /** The intro or credits at [ms], until a second before they end. */
    fun marker(markers: List<Marker>, ms: Long): Marker? =
        markers.firstOrNull { (it.type == "intro" || it.type == "credits") && ms >= it.startMs && ms < it.endMs - 1000 }

    /** A chapter's name in a list: its own title, unless that's missing or only a time. */
    fun chapterTitle(chapter: Chapter, index: Int): String =
        chapter.title?.trim()?.takeIf { t -> t.any(Char::isLetter) } ?: "Chapter ${index + 1}"

    /**
     * Where a skip of [delta] lands. Quick taps add up: while an earlier skip is still on its way ([pending]), the next
     * one counts from there, not from where the picture still is.
     */
    fun skipTarget(position: Double, pending: Double?, delta: Double, duration: Double): Double {
        val t = maxOf(0.0, (pending ?: position) + delta)
        return if (duration > 0) minOf(t, maxOf(0.0, duration - 1)) else t
    }
}

/**
 * Plex's video preview thumbnails: many small pictures in one file (Roku's BIF format). Give it a mapped file rather than
 * one read into memory; a long movie's is over 10 MB.
 */
class Bif private constructor(private val data: ByteBuffer, private val times: LongArray, private val starts: IntArray) {
    val count: Int get() = times.size

    /** The picture showing at [ms]: the last one at or before it. */
    fun picture(ms: Long): ByteArray {
        var low = 0
        var high = times.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (times[mid] <= ms) low = mid else high = mid - 1
        }
        val out = ByteArray(starts[low + 1] - starts[low])
        val view = data.duplicate()
        view.position(starts[low])
        view.get(out)
        return out
    }

    companion object {
        private val magic = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)

        fun open(source: ByteBuffer): Bif? {
            val b = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val size = b.limit()
            if (size < 72 || magic.indices.any { b.get(it) != magic[it] }) return null
            fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
            val count = u32(12)
            val step = u32(16).let { if (it == 0L) 1000L else it }
            if (count <= 0 || count > (size - 72) / 8) return null
            val n = count.toInt()
            val starts = LongArray(n + 1) { u32(64 + it * 8 + 4) }
            if (starts.last() > size || (0 until n).any { starts[it] >= starts[it + 1] }) return null
            return Bif(b, LongArray(n) { u32(64 + it * 8) * step }, IntArray(n + 1) { starts[it].toInt() })
        }
    }
}
