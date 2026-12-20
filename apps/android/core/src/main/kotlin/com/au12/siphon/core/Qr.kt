package com.au12.siphon.core

import kotlin.math.abs

/**
 * QR codes for sharing a theme link from Android (Apple devices use Core Image). Byte mode, error correction
 * level M, the smallest version that fits, and the mask with the lowest penalty: the same codes the Python `qrcode`
 * library makes, which the tests check module for module.
 */
object Qr {
    // Level M error correction blocks for versions 1 to 40: repeated (count, total codewords, data codewords).
    private val BLOCKS: Array<IntArray> = arrayOf(
        intArrayOf(1, 26, 16), intArrayOf(1, 44, 28), intArrayOf(1, 70, 44), intArrayOf(2, 50, 32),
        intArrayOf(2, 67, 43), intArrayOf(4, 43, 27), intArrayOf(4, 49, 31), intArrayOf(2, 60, 38, 2, 61, 39),
        intArrayOf(3, 58, 36, 2, 59, 37), intArrayOf(4, 69, 43, 1, 70, 44), intArrayOf(1, 80, 50, 4, 81, 51), intArrayOf(6, 58, 36, 2, 59, 37),
        intArrayOf(8, 59, 37, 1, 60, 38), intArrayOf(4, 64, 40, 5, 65, 41), intArrayOf(5, 65, 41, 5, 66, 42), intArrayOf(7, 73, 45, 3, 74, 46),
        intArrayOf(10, 74, 46, 1, 75, 47), intArrayOf(9, 69, 43, 4, 70, 44), intArrayOf(3, 70, 44, 11, 71, 45), intArrayOf(3, 67, 41, 13, 68, 42),
        intArrayOf(17, 68, 42), intArrayOf(17, 74, 46), intArrayOf(4, 75, 47, 14, 76, 48), intArrayOf(6, 73, 45, 14, 74, 46),
        intArrayOf(8, 75, 47, 13, 76, 48), intArrayOf(19, 74, 46, 4, 75, 47), intArrayOf(22, 73, 45, 3, 74, 46), intArrayOf(3, 73, 45, 23, 74, 46),
        intArrayOf(21, 73, 45, 7, 74, 46), intArrayOf(19, 75, 47, 10, 76, 48), intArrayOf(2, 74, 46, 29, 75, 47), intArrayOf(10, 74, 46, 23, 75, 47),
        intArrayOf(14, 74, 46, 21, 75, 47), intArrayOf(14, 74, 46, 23, 75, 47), intArrayOf(12, 75, 47, 26, 76, 48), intArrayOf(6, 75, 47, 34, 76, 48),
        intArrayOf(29, 74, 46, 14, 75, 47), intArrayOf(13, 74, 46, 32, 75, 47), intArrayOf(40, 75, 47, 7, 76, 48), intArrayOf(18, 75, 47, 31, 76, 48),
    )

    // Alignment pattern centres for versions 1 to 40.
    private val ALIGN: Array<IntArray> = arrayOf(
        intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26), intArrayOf(6, 30),
        intArrayOf(6, 34), intArrayOf(6, 22, 38), intArrayOf(6, 24, 42), intArrayOf(6, 26, 46), intArrayOf(6, 28, 50),
        intArrayOf(6, 30, 54), intArrayOf(6, 32, 58), intArrayOf(6, 34, 62), intArrayOf(6, 26, 46, 66), intArrayOf(6, 26, 48, 70),
        intArrayOf(6, 26, 50, 74), intArrayOf(6, 30, 54, 78), intArrayOf(6, 30, 56, 82), intArrayOf(6, 30, 58, 86), intArrayOf(6, 34, 62, 90),
        intArrayOf(6, 28, 50, 72, 94), intArrayOf(6, 26, 50, 74, 98), intArrayOf(6, 30, 54, 78, 102), intArrayOf(6, 28, 54, 80, 106), intArrayOf(6, 32, 58, 84, 110),
        intArrayOf(6, 30, 58, 86, 114), intArrayOf(6, 34, 62, 90, 118), intArrayOf(6, 26, 50, 74, 98, 122), intArrayOf(6, 30, 54, 78, 102, 126), intArrayOf(6, 26, 52, 78, 104, 130),
        intArrayOf(6, 30, 56, 82, 108, 134), intArrayOf(6, 34, 60, 86, 112, 138), intArrayOf(6, 30, 58, 86, 114, 142), intArrayOf(6, 34, 62, 90, 118, 146), intArrayOf(6, 30, 54, 78, 102, 126, 150),
        intArrayOf(6, 24, 50, 76, 102, 128, 154), intArrayOf(6, 28, 54, 80, 106, 132, 158), intArrayOf(6, 32, 58, 84, 110, 136, 162), intArrayOf(6, 26, 54, 82, 110, 138, 166), intArrayOf(6, 30, 58, 86, 114, 142, 170),
    )

    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun mul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    private fun dataCodewords(version: Int): Int {
        val g = BLOCKS[version - 1]
        var n = 0
        for (i in g.indices step 3) n += g[i] * g[i + 2]
        return n
    }

    /** The modules, row by row (true is dark), without the quiet zone; null when [text] is too long for a QR code. */
    fun encode(text: String): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..40).firstOrNull { v -> 4 + (if (v < 10) 8 else 16) + bytes.size * 8 <= dataCodewords(v) * 8 } ?: return null
        val codewords = codewords(bytes, version)
        val size = version * 4 + 17
        val base = Array(size) { arrayOfNulls<Boolean>(size) }
        functionPatterns(base, version)
        var best: Array<BooleanArray>? = null
        var bestScore = 0
        for (mask in 0 until 8) {
            val m = Array(size) { r -> base[r].copyOf() }
            formatBits(m, mask)
            if (version >= 7) versionBits(m, version)
            place(m, codewords, mask)
            val modules = Array(size) { r -> BooleanArray(size) { c -> m[r][c] == true } }
            val score = penalty(modules)
            if (mask == 0 || score < bestScore) { best = modules; bestScore = score }
        }
        return best
    }

    private fun codewords(bytes: ByteArray, version: Int): IntArray {
        val capacity = dataCodewords(version) * 8
        val bits = ArrayList<Boolean>(capacity)
        fun put(value: Int, length: Int) { for (i in length - 1 downTo 0) bits.add((value ushr i) and 1 == 1) }
        put(4, 4)
        put(bytes.size, if (version < 10) 8 else 16)
        for (b in bytes) put(b.toInt() and 0xFF, 8)
        repeat(minOf(4, capacity - bits.size)) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)
        var pad = 0
        while (bits.size < capacity) { put(if (pad % 2 == 0) 0xEC else 0x11, 8); pad++ }
        val data = IntArray(bits.size / 8) { i -> (0 until 8).fold(0) { acc, j -> (acc shl 1) or (if (bits[i * 8 + j]) 1 else 0) } }
        // Split into blocks, add each block's error correction, then interleave.
        val g = BLOCKS[version - 1]
        val dc = ArrayList<IntArray>()
        val ec = ArrayList<IntArray>()
        var offset = 0
        for (i in g.indices step 3) {
            repeat(g[i]) {
                val total = g[i + 1]
                val count = g[i + 2]
                val block = data.copyOfRange(offset, offset + count)
                offset += count
                dc.add(block)
                ec.add(remainder(block, total - count))
            }
        }
        val out = ArrayList<Int>()
        for (i in 0 until dc.maxOf { it.size }) for (b in dc) if (i < b.size) out.add(b[i])
        for (i in 0 until ec.maxOf { it.size }) for (b in ec) if (i < b.size) out.add(b[i])
        return out.toIntArray()
    }

    /** Reed-Solomon error correction codewords for one block. */
    private fun remainder(data: IntArray, degree: Int): IntArray {
        // The generator: (x - a^0)(x - a^1)…, highest power first.
        var gen = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(gen.size + 1)
            for (j in gen.indices) {
                next[j] = next[j] xor gen[j]
                next[j + 1] = next[j + 1] xor mul(gen[j], EXP[i])
            }
            gen = next
        }
        val rem = IntArray(degree)
        for (d in data) {
            val factor = d xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            if (factor != 0) for (j in 0 until degree) rem[j] = rem[j] xor mul(gen[j + 1], factor)
        }
        return rem
    }

    private fun functionPatterns(m: Array<Array<Boolean?>>, version: Int) {
        val size = m.size
        fun finder(row: Int, col: Int) {
            for (r in -1..7) for (c in -1..7) {
                val rr = row + r
                val cc = col + c
                if (rr < 0 || rr >= size || cc < 0 || cc >= size) continue
                m[rr][cc] = (r in 0..6 && (c == 0 || c == 6)) || (c in 0..6 && (r == 0 || r == 6)) || (r in 2..4 && c in 2..4)
            }
        }
        finder(0, 0); finder(size - 7, 0); finder(0, size - 7)
        val pos = ALIGN[version - 1]
        for (row in pos) for (col in pos) {
            if (m[row][col] != null) continue
            for (r in -2..2) for (c in -2..2) m[row + r][col + c] = r == -2 || r == 2 || c == -2 || c == 2 || (r == 0 && c == 0)
        }
        for (i in 8 until size - 8) {
            if (m[i][6] == null) m[i][6] = i % 2 == 0
            if (m[6][i] == null) m[6][i] = i % 2 == 0
        }
    }

    private fun bchDigit(value: Int): Int { var v = value; var d = 0; while (v != 0) { d++; v = v ushr 1 }; return d }

    private fun formatBits(m: Array<Array<Boolean?>>, mask: Int) {
        val size = m.size
        val data = mask // level M is 00
        var d = data shl 10
        while (bchDigit(d) - bchDigit(0x537) >= 0) d = d xor (0x537 shl (bchDigit(d) - bchDigit(0x537)))
        val bits = ((data shl 10) or d) xor 0x5412
        for (i in 0 until 15) {
            val on = (bits ushr i) and 1 == 1
            when {
                i < 6 -> m[i][8] = on
                i < 8 -> m[i + 1][8] = on
                else -> m[size - 15 + i][8] = on
            }
            when {
                i < 8 -> m[8][size - i - 1] = on
                i < 9 -> m[8][15 - i] = on
                else -> m[8][14 - i] = on
            }
        }
        m[size - 8][8] = true
    }

    private fun versionBits(m: Array<Array<Boolean?>>, version: Int) {
        val size = m.size
        var d = version shl 12
        while (bchDigit(d) - bchDigit(0x1F25) >= 0) d = d xor (0x1F25 shl (bchDigit(d) - bchDigit(0x1F25)))
        val bits = (version shl 12) or d
        for (i in 0 until 18) {
            val on = (bits ushr i) and 1 == 1
            m[i / 3][i % 3 + size - 11] = on
            m[i % 3 + size - 11][i / 3] = on
        }
    }

    private fun masked(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> (r / 2 + c / 3) % 2 == 0
        5 -> (r * c) % 2 + (r * c) % 3 == 0
        6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
        else -> ((r * c) % 3 + (r + c) % 2) % 2 == 0
    }

    private fun place(m: Array<Array<Boolean?>>, data: IntArray, mask: Int) {
        val size = m.size
        var inc = -1
        var row = size - 1
        var bit = 7
        var index = 0
        for (start in size - 1 downTo 1 step 2) {
            // Columns go in pairs from the right, stepping over the vertical timing pattern in column 6.
            val col = if (start <= 6) start - 1 else start
            while (true) {
                for (c in intArrayOf(col, col - 1)) {
                    if (m[row][c] == null) {
                        var dark = index < data.size && (data[index] ushr bit) and 1 == 1
                        if (masked(mask, row, c)) dark = !dark
                        m[row][c] = dark
                        bit--
                        if (bit == -1) { index++; bit = 7 }
                    }
                }
                row += inc
                if (row < 0 || row >= size) { row -= inc; inc = -inc; break }
            }
        }
    }

    /** The standard penalty: long runs, 2×2 blocks, finder-like patterns, and an unbalanced share of dark modules. */
    internal fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var score = 0
        // Runs of five or more in rows and columns.
        for (vertical in listOf(false, true)) {
            for (a in 0 until n) {
                var run = 0
                var last = false
                for (b in 0 until n) {
                    val v = if (vertical) m[b][a] else m[a][b]
                    if (b > 0 && v == last) run++ else { if (run >= 5) score += run - 2; run = 1; last = v }
                }
                if (run >= 5) score += run - 2
            }
        }
        for (r in 0 until n - 1) for (c in 0 until n - 1) {
            val v = m[r][c]
            if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) score += 3
        }
        // 1:1:3:1:1 with four light modules on one side.
        fun pattern(get: (Int) -> Boolean, start: Int): Boolean {
            val core = !get(start + 1) && get(start + 4) && !get(start + 5) && get(start + 6) && !get(start + 9)
            if (!core) return false
            return (get(start) && get(start + 2) && get(start + 3) && !get(start + 7) && !get(start + 8) && !get(start + 10)) ||
                (!get(start) && !get(start + 2) && !get(start + 3) && get(start + 7) && get(start + 8) && get(start + 10))
        }
        for (a in 0 until n) for (s in 0 until n - 10) {
            if (pattern({ m[a][it] }, s)) score += 40
            if (pattern({ m[it][a] }, s)) score += 40
        }
        var dark = 0
        for (row in m) for (v in row) if (v) dark++
        val percent = dark.toDouble() / (n * n)
        score += (abs(percent * 100 - 50) / 5).toInt() * 10
        return score
    }
}
