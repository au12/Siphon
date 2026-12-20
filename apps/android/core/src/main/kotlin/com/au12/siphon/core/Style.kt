package com.au12.siphon.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// Custom themes and subtitle styles. These follow spec/reference.py exactly (derive_theme, theme_checks,
// theme_json, theme_link, parse_theme, subtitle_mpv); spec/style-cases.json holds the shared cases.

// MARK: Themes

/** A whole theme palette as hex colours, shared between devices as a file or a link. */
@Serializable
data class ThemePalette(val name: String, val light: Boolean, val colors: Map<String, String>) {
    fun color(key: String): String = colors[key] ?: "#000000"

    companion object {
        val keys = listOf("bg", "surface", "surface2", "surface3", "line", "text", "text2", "text3",
            "accent", "accentLight", "accentDeep", "onAccent", "danger", "success")
    }
}

data class RGB(val r: Int, val g: Int, val b: Int)

enum class ThemeError(val wire: String, val message: String) {
    BAD_LINK("bad-link", "That theme link is damaged."),
    NOT_A_THEME("not-a-theme", "That isn't a Siphon theme."),
    MISSING_COLORS("missing-colors", "That theme is missing some of its colours."),
}

sealed class ThemeResult {
    data class Ok(val theme: ThemePalette) : ThemeResult()
    data class Failed(val error: ThemeError) : ThemeResult()
}

object ThemeMath {
    private val darkInk = RGB(0x15, 0x12, 0x0A)
    private val white = RGB(255, 255, 255)
    private val black = RGB(0, 0, 0)
    const val LINK_PREFIX = "siphon://theme/"
    private val json = Json { ignoreUnknownKeys = true }

    fun parseHex(value: String?): RGB? {
        var s = value?.trim() ?: return null
        if (s.startsWith("#")) s = s.substring(1)
        if (s.length != 6 || !s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val v = s.toInt(16)
        return RGB((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
    }

    fun hex(c: RGB): String = String.format(Locale.US, "#%02X%02X%02X", c.r, c.g, c.b)

    fun mix(a: RGB, b: RGB, t: Double): RGB =
        RGB(rnd(a.r + (b.r - a.r) * t), rnd(a.g + (b.g - a.g) * t), rnd(a.b + (b.b - a.b) * t))

    private fun linear(c: Int): Double {
        val x = c / 255.0
        return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(c: RGB): Double = 0.2126 * linear(c.r) + 0.7152 * linear(c.g) + 0.0722 * linear(c.b)

    fun contrast(a: RGB, b: RGB): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun round2(x: Double): Double = rnd(x * 100) / 100.0

    val minimums = listOf("text" to 4.5, "text2" to 4.5, "text3" to 3.0, "accent" to 3.0, "onAccent" to 4.5)

    /** Contrast ratios (rounded to 2 places) and the keys that fall short of WCAG's guidance. */
    fun checks(colors: Map<String, String>): Pair<Map<String, Double>, List<String>> {
        fun c(k: String) = parseHex(colors[k]) ?: black
        val checks = mapOf(
            "text" to round2(contrast(c("text"), c("bg"))),
            "text2" to round2(contrast(c("text2"), c("bg"))),
            "text3" to round2(contrast(c("text3"), c("bg"))),
            "accent" to round2(contrast(c("accent"), c("bg"))),
            "onAccent" to round2(contrast(c("onAccent"), c("accent"))),
        )
        return checks to minimums.filter { checks.getValue(it.first) < it.second }.map { it.first }
    }

    /** Control characters dropped, spaces trimmed, at most 40 characters (Unicode code points). */
    fun cleanName(name: String?): String {
        val points = (name ?: "").codePoints().toArray().filter { it >= 32 && it != 127 }.toMutableList()
        fun trim() {
            while (points.isNotEmpty() && points.first() == ' '.code) points.removeAt(0)
            while (points.isNotEmpty() && points.last() == ' '.code) points.removeAt(points.size - 1)
        }
        trim()
        if (points.size > 40) {
            while (points.size > 40) points.removeAt(points.size - 1)
            trim()
        }
        val s = String(points.toIntArray(), 0, points.size)
        return s.ifEmpty { "Custom" }
    }

    /** A whole palette from four picked colours: background, surface, text and accent. */
    fun derive(name: String?, bg: RGB, surface: RGB, text: RGB, accent: RGB): ThemePalette {
        val light = luminance(bg) > 0.4
        val on = if (contrast(darkInk, accent) >= contrast(white, accent)) darkInk else white
        val colors = mapOf(
            "bg" to bg, "surface" to surface,
            "surface2" to mix(surface, text, 0.04), "surface3" to mix(surface, text, 0.08), "line" to mix(surface, text, 0.14),
            "text" to text, "text2" to mix(text, bg, 0.30), "text3" to mix(text, bg, 0.42),
            "accent" to accent, "accentLight" to mix(accent, white, 0.45), "accentDeep" to mix(accent, black, 0.35),
            "onAccent" to on,
            "danger" to if (light) RGB(0xB8, 0x44, 0x2F) else RGB(0xE8, 0x73, 0x5F),
            "success" to if (light) RGB(0x3E, 0x7D, 0x4C) else RGB(0x8F, 0xC7, 0x9A),
        )
        return ThemePalette(cleanName(name), light, ThemePalette.keys.associateWith { hex(colors.getValue(it)) })
    }

    /** The canonical compact form shared between devices: fixed key order, no spaces. */
    fun json(t: ThemePalette): String {
        val name = t.name.replace("\\", "\\\\").replace("\"", "\\\"")
        val colors = ThemePalette.keys.joinToString(",") { "\"$it\":\"${t.color(it)}\"" }
        return "{\"siphonTheme\":1,\"name\":\"$name\",\"colors\":{$colors}}"
    }

    fun link(t: ThemePalette): String =
        LINK_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(json(t).toByteArray(Charsets.UTF_8))

    /** Reads a theme file or link. Missing shades are derived from the four base colours. */
    fun parse(input: String): ThemeResult {
        var text = input.trim()
        if (text.startsWith(LINK_PREFIX)) {
            val code = text.substring(LINK_PREFIX.length)
            if (code.isEmpty() || !code.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' } || code.length % 4 == 1) {
                return ThemeResult.Failed(ThemeError.BAD_LINK)
            }
            val bytes = try { Base64.getUrlDecoder().decode(code) } catch (e: IllegalArgumentException) { return ThemeResult.Failed(ThemeError.BAD_LINK) }
            text = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                return ThemeResult.Failed(ThemeError.BAD_LINK)
            }
        }
        val obj = try { json.parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null } ?: return ThemeResult.Failed(ThemeError.NOT_A_THEME)
        val version = (obj["siphonTheme"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val raw = obj["colors"] as? JsonObject
        if (version != 1 || raw == null) return ThemeResult.Failed(ThemeError.NOT_A_THEME)
        fun color(k: String): RGB? = (raw[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { parseHex(it) }
        val bg = color("bg")
        val surface = color("surface")
        val text2 = color("text")
        val accent = color("accent")
        if (bg == null || surface == null || text2 == null || accent == null) return ThemeResult.Failed(ThemeError.MISSING_COLORS)
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
        val theme = derive(name, bg, surface, text2, accent)
        val colors = theme.colors.toMutableMap()
        for (k in ThemePalette.keys) color(k)?.let { colors[k] = hex(it) }
        return ThemeResult.Ok(theme.copy(colors = colors, light = luminance(parseHex(colors["bg"]) ?: black) > 0.4))
    }
}

// MARK: Subtitle style

@Serializable
data class SubtitleStyle(
    /** Percent of the normal size, 50–200. */
    val size: Int = 100,
    /** "sans", "serif", "rounded" or "mono". */
    val font: String = "sans",
    val color: String = "#FFFFFF",
    /** "outline", "shadow", "box" or "none". */
    val edge: String = "outline",
    val edgeColor: String = "#000000",
    /** Background opacity for "box", percent. */
    val boxOpacity: Int = 75,
    /** Steps up from the bottom, 0–10. */
    val lift: Int = 0,
    val bold: Boolean = false,
    /** Also restyle subtitles that bring their own styling (ASS). */
    val overrideStyled: Boolean = false,
) {
    val clampedSize: Int get() = size.coerceIn(50, 200)
    val clampedLift: Int get() = lift.coerceIn(0, 10)
    val clampedOpacity: Int get() = boxOpacity.coerceIn(0, 100)

    /** mpv options in the order they are set (mpv 0.39 or newer names). */
    val mpvOptions: List<Pair<String, String>>
        get() {
            val colorHex = ThemeMath.parseHex(color)?.let { ThemeMath.hex(it) } ?: "#FFFFFF"
            val edgeRGB = ThemeMath.parseHex(edgeColor) ?: RGB(0, 0, 0)
            val opts = mutableListOf("sub-scale" to "${clampedSize / 100}." + String.format(Locale.US, "%02d", clampedSize % 100),
                "sub-color" to colorHex, "sub-bold" to if (bold) "yes" else "no")
            when (edge) {
                "box" -> opts += listOf("sub-border-style" to "background-box", "sub-outline-size" to "0", "sub-shadow-offset" to "4",
                    "sub-back-color" to alphaHex(edgeRGB, clampedOpacity))
                "shadow" -> opts += listOf("sub-border-style" to "outline-and-shadow", "sub-outline-size" to "0", "sub-shadow-offset" to "2",
                    "sub-back-color" to alphaHex(edgeRGB, 80))
                "none" -> opts += listOf("sub-border-style" to "outline-and-shadow", "sub-outline-size" to "0", "sub-shadow-offset" to "0")
                else -> opts += listOf("sub-border-style" to "outline-and-shadow", "sub-outline-size" to "2.5", "sub-shadow-offset" to "0",
                    "sub-outline-color" to ThemeMath.hex(edgeRGB))
            }
            opts += "sub-margin-y" to (22 + clampedLift * 16).toString()
            opts += "sub-ass-override" to if (overrideStyled) "force" else "scale"
            return opts
        }

    companion object {
        /** Older mpv (before 0.39) names for options that were renamed; used when a new name is refused. */
        val legacyNames = mapOf("sub-outline-size" to "sub-border-size", "sub-outline-color" to "sub-border-color")

        internal fun alphaHex(c: RGB, opacity: Int): String =
            String.format(Locale.US, "#%02X%02X%02X%02X", rnd(opacity * 255 / 100.0), c.r, c.g, c.b)
    }
}

// MARK: Subtitle files

/** One timed line of a subtitle file. */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/**
 * Reads SRT, WebVTT and (plainly) ASS/SSA files for Siphon's own subtitle overlay on the built-in players, so styling
 * and timing work the same on every engine. Follows parse_subtitles and active_text in spec/reference.py.
 */
object SubtitleCues {
    private val time = Regex("(?:([0-9]+):)?([0-9]{1,2}):([0-9]{1,2})[,.]([0-9]{1,3})")
    private val tag = Regex("<[^>]*>")
    private val assTag = Regex("\\{[^}]*\\}")

    fun parse(input: String, format: String): List<SubtitleCue> {
        val text = input.trimStart('\uFEFF').replace("\r\n", "\n").replace("\r", "\n")
        val cues = if (format == "ass" || format == "ssa") ass(text) else srtVtt(text)
        return cues.withIndex().sortedWith(compareBy({ it.value.startMs }, { it.value.endMs }, { it.index })).map { it.value }
    }

    /** What shows at [timeMs] when subtitles are shifted by [delayMs] (positive: later). */
    fun activeText(cues: List<SubtitleCue>, timeMs: Long, delayMs: Long): String {
        val t = timeMs - delayMs
        return cues.filter { it.startMs <= t && t < it.endMs }.joinToString("\n") { it.text }
    }

    private fun ms(m: MatchResult): Long {
        val h = m.groups[1]?.value?.toLong() ?: 0L
        val frac = (m.groupValues[4] + "00").take(3).toLong()
        return ((h * 60 + m.groupValues[2].toLong()) * 60 + m.groupValues[3].toLong()) * 1000 + frac
    }

    private fun strip(s: String): String = s.trim(' ', '\t')

    private fun clean(lines: List<String>): String {
        var text = lines.joinToString("\n")
        text = assTag.replace(tag.replace(text, ""), "")
        text = text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        return text.split("\n").map(::strip).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun srtVtt(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val block = mutableListOf<String>()
        for (line in text.split("\n") + "") {
            if (strip(line).isNotEmpty()) { block += line; continue }
            if (block.isEmpty()) continue
            val first = strip(block[0])
            val skip = listOf("NOTE", "STYLE", "REGION", "WEBVTT").any { first.startsWith(it) }
            val at = block.indexOfFirst { it.contains("-->") }
            if (!skip && at >= 0) {
                val arrow = block[at].indexOf("-->")
                val left = block[at].substring(0, arrow)
                val right = block[at].substring(arrow + 3)
                val token = strip(right).split(' ', '\t').firstOrNull { it.isNotEmpty() }
                val a = time.find(left)
                val b = token?.let { time.matchAt(it, 0) }
                if (a != null && b != null) {
                    val start = ms(a)
                    val end = ms(b)
                    val body = clean(block.subList(at + 1, block.size))
                    if (end > start && body.isNotEmpty()) cues += SubtitleCue(start, end, body)
                }
            }
            block.clear()
        }
        return cues
    }

    private fun ass(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var fields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var inEvents = false
        for (line in text.split("\n")) {
            val t = strip(line)
            if (t.startsWith("[")) { inEvents = t.lowercase() == "[events]"; continue }
            if (!inEvents) continue
            val lower = t.lowercase()
            if (lower.startsWith("format:")) {
                fields = t.substring(7).split(",").map { strip(it).lowercase() }
            } else if (lower.startsWith("dialogue:")) {
                val parts = t.substring(9).split(",", limit = maxOf(1, fields.size))
                val si = fields.indexOf("start")
                val ei = fields.indexOf("end")
                val ti = fields.indexOf("text")
                if (parts.size < fields.size || si < 0 || ei < 0 || ti < 0) continue
                val a = time.matchEntire(strip(parts[si])) ?: continue
                val b = time.matchEntire(strip(parts[ei])) ?: continue
                val raw = parts[ti].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
                val body = clean(raw.split("\n"))
                val start = ms(a)
                val end = ms(b)
                if (end > start && body.isNotEmpty()) cues += SubtitleCue(start, end, body)
            }
        }
        return cues
    }
}
