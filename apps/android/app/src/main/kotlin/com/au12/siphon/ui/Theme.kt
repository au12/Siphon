package com.au12.siphon.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.au12.siphon.R
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Colours for the whole app. Every theme is free; people can also pick their own accent. */
data class SiphonColors(
    val id: String, val name: String, val bg: Color, val surface: Color, val surface2: Color, val surface3: Color, val line: Color,
    val text: Color, val text2: Color, val text3: Color, val accent: Color, val accentLight: Color, val accentDeep: Color,
    val onAccent: Color, val danger: Color, val success: Color, val isLight: Boolean = false,
) {
    val brass get() = Brush.linearGradient(listOf(accentLight, accent, accentDeep))

    fun withAccent(c: Color): SiphonColors = copy(accent = c, accentLight = lerp(c, Color.White, 0.45f), accentDeep = lerp(c, Color.Black, 0.35f),
        onAccent = if (c.luminance() > 0.5f) Color(0xFF15120A) else Color.White)

    companion object {
        private fun c(hex: Long) = Color(0xFF000000 or hex)
        val forest = SiphonColors("forest", "Forest", c(0x0B1612), c(0x0F1E18), c(0x142720), c(0x1B3229), c(0x25392F), c(0xF1ECDD), c(0xA9B2A7),
            c(0x8B958A), c(0xC9A35B), c(0xEEDBA4), c(0x8A6528), c(0x1A1408), c(0xE8735F), c(0x8FC79A))
        val ink = SiphonColors("ink", "Ink", c(0x0E0F12), c(0x15171B), c(0x1C1F24), c(0x252931), c(0x2C3038), c(0xF3EEE7), c(0xB1ADA7),
            c(0x8E8A85), c(0xD08A5A), c(0xF2C6A2), c(0x8F5430), c(0x1C1009), c(0xEC6F5C), c(0x8CC79B))
        val harbor = SiphonColors("harbor", "Harbor", c(0x0A121C), c(0x0F1A27), c(0x152334), c(0x1C2E43), c(0x233750), c(0xEAF1F7), c(0xA5B4C3),
            c(0x8597A9), c(0x5FB3C9), c(0xA9E0EC), c(0x2F7487), c(0x061218), c(0xEF7A66), c(0x8FD0A0))
        val midnight = SiphonColors("midnight", "Midnight", Color.Black, c(0x0B0B0D), c(0x141417), c(0x1D1D21), c(0x26262B), c(0xF2F2F4), c(0xA8A8AE),
            c(0x86868D), c(0xB49CFF), c(0xDCD1FF), c(0x6C55C7), c(0x120B24), c(0xFF7A6B), c(0x8ED6A0))
        val paper = SiphonColors("paper", "Paper", c(0xF6F1E6), c(0xFFFDF8), c(0xF0E9DA), c(0xE7DDC8), c(0xDDD2BB), c(0x1F2620), c(0x59625A),
            c(0x6F776F), c(0x9A7430), c(0xC9A35B), c(0x6E5120), c(0xFFFDF8), c(0xB8442F), c(0x3E7D4C), isLight = true)
        val all = listOf(forest, ink, harbor, midnight, paper)
        fun named(id: String) = all.firstOrNull { it.id == id } ?: forest

        /** A theme made in the theme editor or shared from another device. */
        fun fromPalette(p: com.au12.siphon.core.ThemePalette): SiphonColors {
            fun k(key: String) = hexColor(p.color(key), Color.Gray)
            return SiphonColors("custom", p.name, k("bg"), k("surface"), k("surface2"), k("surface3"), k("line"), k("text"), k("text2"), k("text3"),
                k("accent"), k("accentLight"), k("accentDeep"), k("onAccent"), k("danger"), k("success"), p.light)
        }
    }

    /** This theme as a shareable palette. */
    fun palette(): com.au12.siphon.core.ThemePalette = com.au12.siphon.core.ThemePalette(name, isLight, mapOf(
        "bg" to bg.toHex(), "surface" to surface.toHex(), "surface2" to surface2.toHex(), "surface3" to surface3.toHex(), "line" to line.toHex(),
        "text" to text.toHex(), "text2" to text2.toHex(), "text3" to text3.toHex(), "accent" to accent.toHex(), "accentLight" to accentLight.toHex(),
        "accentDeep" to accentDeep.toHex(), "onAccent" to onAccent.toHex(), "danger" to danger.toHex(), "success" to success.toHex()))
}

fun lerp(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f)

fun parseHex(hex: String): Color? = hex.removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

fun Color.toHex(): String = String.format(java.util.Locale.US, "#%02X%02X%02X",
    (red * 255).roundToInt().coerceIn(0, 255), (green * 255).roundToInt().coerceIn(0, 255), (blue * 255).roundToInt().coerceIn(0, 255))

val LocalSiphon = staticCompositionLocalOf { SiphonColors.forest }

@Composable
fun SiphonTheme(content: @Composable () -> Unit) {
    val prefs = SiphonApp.instance.prefs
    val id by prefs.themeId.collectAsState()
    val accent by prefs.accentHex.collectAsState()
    val custom by prefs.customTheme.collectAsState()
    val mine = custom
    var colors = if (id == "custom" && mine != null) SiphonColors.fromPalette(mine) else SiphonColors.named(id)
    if (id != "custom") parseHex(accent)?.let { colors = colors.withAccent(it) }
    val scheme: ColorScheme = if (colors.isLight) lightColorScheme(primary = colors.accent, onPrimary = colors.onAccent, background = colors.bg,
        surface = colors.surface, onSurface = colors.text, onBackground = colors.text, surfaceVariant = colors.surface2, outline = colors.line,
        error = colors.danger)
    else darkColorScheme(primary = colors.accent, onPrimary = colors.onAccent, background = colors.bg, surface = colors.surface,
        onSurface = colors.text, onBackground = colors.text, surfaceVariant = colors.surface2, onSurfaceVariant = colors.text2, outline = colors.line,
        error = colors.danger, secondaryContainer = colors.surface3, onSecondaryContainer = colors.text, surfaceContainer = colors.surface)
    CompositionLocalProvider(LocalSiphon provides colors) {
        MaterialTheme(colorScheme = scheme, typography = SiphonTypography, content = content)
    }
}

/** Titles: Fraunces (soft, a little wonky). Bundled static instances, SIL Open Font License. */
val Display = FontFamily(
    Font(R.font.siphon_fraunces_medium, FontWeight.Medium),
    Font(R.font.siphon_fraunces_semi_bold, FontWeight.SemiBold),
    Font(R.font.siphon_fraunces_bold, FontWeight.Bold),
)

/** Everything you read: Radio Canada. */
val Body = FontFamily(
    Font(R.font.siphon_radio_canada_regular, FontWeight.Normal),
    Font(R.font.siphon_radio_canada_medium, FontWeight.Medium),
    Font(R.font.siphon_radio_canada_semi_bold, FontWeight.SemiBold),
    Font(R.font.siphon_radio_canada_bold, FontWeight.Bold),
)

private val SiphonTypography = Typography().let { d ->
    // Radio Canada is open enough on its own; Material's extra tracking (up to 0.5 sp) makes it look airy.
    fun TextStyle.body() = copy(fontFamily = Body, letterSpacing = (letterSpacing.value.coerceAtMost(0.1f)).sp)
    fun TextStyle.title() = copy(fontFamily = Display, fontWeight = FontWeight.SemiBold)
    d.copy(
        displayLarge = d.displayLarge.title(), displayMedium = d.displayMedium.title(), displaySmall = d.displaySmall.title(),
        headlineLarge = d.headlineLarge.title(), headlineMedium = d.headlineMedium.title(), headlineSmall = d.headlineSmall.title(),
        titleLarge = d.titleLarge.title(), titleMedium = d.titleMedium.body(), titleSmall = d.titleSmall.body(),
        bodyLarge = d.bodyLarge.body(), bodyMedium = d.bodyMedium.body(), bodySmall = d.bodySmall.body(),
        labelLarge = d.labelLarge.body(), labelMedium = d.labelMedium.body(), labelSmall = d.labelSmall.body(),
    )
}
fun displayStyle(size: Int, weight: FontWeight = FontWeight.SemiBold) = TextStyle(fontFamily = Display, fontWeight = weight, fontSize = size.sp)

// MARK: - Brand

/** The Siphon drop with its play cutout, from the icon's own geometry (1024 grid). */
fun dropPath(size: Size): Path {
    val s = minOf(size.width, size.height) / 1024f
    val ox = size.width / 2 - 512 * s
    val oy = size.height / 2 - 512 * s
    fun x(v: Float) = ox + v * s
    fun y(v: Float) = oy + v * s
    return Path().apply {
        fillType = PathFillType.EvenOdd
        moveTo(x(512f), y(168f))
        lineTo(x(713.4f), y(441.9f))
        arcTo(androidx.compose.ui.geometry.Rect(x(262f), y(340f), x(762f), y(840f)), -36.3f, 252.6f, false)
        close()
        moveTo(x(430f), y(486f))
        lineTo(x(430f), y(694f))
        quadraticTo(x(430f), y(722f), x(463.2f), y(712.9f))
        lineTo(x(639.2f), y(608.9f))
        quadraticTo(x(664f), y(590f), x(639.2f), y(571.1f))
        lineTo(x(463.2f), y(467.1f))
        quadraticTo(x(430f), y(458f), x(430f), y(486f))
        close()
    }
}

@Composable
fun BrandMark(size: Dp, modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    Canvas(modifier.size(size)) { drawPath(dropPath(this.size), brush = Brush.linearGradient(listOf(t.accentLight, t.accent, t.accentDeep))) }
}

// MARK: - Progress with a little life in it

@Composable
fun LiquidBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val t = LocalSiphon.current
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(400), label = "fill")
    val phase by rememberInfiniteTransition(label = "wave").animateFloat(0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "phase")
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50))) {
        drawRect(t.surface3)
        val w = size.width * f
        if (w <= 0f) return@Canvas
        val amp = minOf(2.5f, size.height / 3)
        val p = Path().apply {
            moveTo(0f, 0f)
            lineTo(maxOf(0f, w - amp * 2), 0f)
            var yy = 0f
            while (yy <= size.height) {
                lineTo(w - amp + amp * sin(yy / size.height * 2 * PI.toFloat() + phase), yy)
                yy += 1f
            }
            lineTo(0f, size.height)
            close()
        }
        drawPath(p, Brush.horizontalGradient(listOf(t.accentDeep, t.accent, t.accentLight), 0f, maxOf(w, 1f)))
    }
}

@Composable
fun StripeBar(fraction: Float?, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val t = LocalSiphon.current
    val shift by rememberInfiniteTransition(label = "stripes").animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "shift")
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50))) {
        drawRect(t.surface3)
        val step = 10.dp.toPx()
        var x = -step * 2 + shift * step * 2
        while (x < size.width + step) {
            drawPath(Path().apply {
                moveTo(x, size.height); lineTo(x + step, 0f); lineTo(x + step * 1.6f, 0f); lineTo(x + step * 0.6f, size.height); close()
            }, t.accent.copy(alpha = 0.28f))
            x += step * 2
        }
        if (fraction != null) drawRect(t.accent.copy(alpha = 0.75f), size = Size(size.width * fraction.coerceIn(0.02f, 1f), size.height))
    }
}

@Composable
fun SweepBar(modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val t = LocalSiphon.current
    val p by rememberInfiniteTransition(label = "sweep").animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "p")
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50))) {
        drawRect(t.accent.copy(alpha = 0.55f))
        val w = size.width * 0.35f
        val x = size.width * 1.35f * p - w
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, t.accentLight.copy(alpha = 0.9f), Color.Transparent), x, x + w), Offset(x, 0f), Size(w, size.height))
    }
}

@Composable
fun RecordProgress(r: DownloadRecord, fraction: Float, height: Dp = 6.dp) {
    when (r.state) {
        DownloadState.CONVERTING, DownloadState.WAITING_FOR_SERVER -> StripeBar(r.serverProgress?.let { (it / 100).toFloat() }, height = height)
        DownloadState.VERIFYING -> SweepBar(height = height)
        DownloadState.DOWNLOADING, DownloadState.PAUSED, DownloadState.QUEUED -> LiquidBar(fraction, height = height)
        else -> {}
    }
}

fun statusLine(r: DownloadRecord, fraction: Double, bytesDone: Long): String = when (r.state) {
    DownloadState.QUEUED -> r.error ?: "Waiting to start"
    DownloadState.WAITING_FOR_SERVER -> r.error ?: "Waiting for ${r.serverName} to start converting"
    DownloadState.CONVERTING -> "Converting on ${r.serverName}" + (r.serverProgress?.let { " ${it.toInt()} %" } ?: "") + if (r.hardwareConversion == true) " · hardware" else ""
    DownloadState.DOWNLOADING -> r.error ?: "${Format.bytes(bytesDone)} of ${Format.bytes(r.bytesTotal)} · ${(fraction * 100).toInt()} %"
    DownloadState.VERIFYING -> "Checking it plays…"
    DownloadState.READY -> "Ready · ${Format.bytes(r.bytesTotal)}"
    DownloadState.PAUSED -> "Paused · ${(fraction * 100).toInt()} %"
    DownloadState.FAILED -> r.error ?: "Failed"
}

// MARK: - Surfaces

fun Modifier.card(t: SiphonColors, padding: Dp = 16.dp) = this
    .clip(RoundedCornerShape(16.dp)).background(t.surface).border(1.dp, t.line, RoundedCornerShape(16.dp)).padding(padding)

@Composable
fun Banner(text: String, kind: String = "info", modifier: Modifier = Modifier) {
    val t = LocalSiphon.current
    val c = when (kind) { "error" -> t.danger; "warning" -> t.accentLight; else -> t.accent }
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.copy(alpha = 0.1f)).border(1.dp, c.copy(alpha = 0.25f), RoundedCornerShape(12.dp)).padding(12.dp)) {
        Box(Modifier.padding(top = 5.dp).size(7.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(10.dp))
        Text(text, color = t.text2, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (enabled) t.brass else Brush.linearGradient(listOf(t.surface3, t.surface3)))
        .clickable(enabled = enabled, onClick = onClick).padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) t.onAccent else t.text3, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalSiphon.current
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(t.surface3).border(1.dp, t.line, RoundedCornerShape(12.dp))
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp), contentAlignment = Alignment.Center) {
        Text(text, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
fun Pill(text: String, tint: Color? = null) {
    val t = LocalSiphon.current
    Text(text, color = tint ?: t.text2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background((tint ?: t.text3).copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 3.dp))
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = displayStyle(20), color = LocalSiphon.current.text, modifier = modifier)
}

@Composable
fun EmptyState(title: String, message: String) {
    val t = LocalSiphon.current
    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BrandMark(44.dp)
        Text(title, style = displayStyle(20), color = t.text)
        Text(message, color = t.text2, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** A poster or backdrop: the saved copy for downloads, otherwise the server's resized image with the token in a header. */
@Composable
fun Poster(url: String?, file: File? = null, title: String = "", ratio: Float = 2f / 3f, modifier: Modifier = Modifier, corner: Dp = 10.dp) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val token = SiphonApp.instance.session.imageToken
    Box(modifier.aspectRatio(ratio).clip(RoundedCornerShape(corner)).background(Brush.verticalGradient(listOf(t.surface3, t.surface)))) {
        Text(title, color = t.text3, style = displayStyle(13), modifier = Modifier.align(Alignment.Center).padding(8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 3)
        val data: Any? = file?.takeIf { it.exists() } ?: url
        if (data != null) {
            val builder = ImageRequest.Builder(context).data(data).crossfade(true)
            if (data is String && token != null) builder.httpHeaders(NetworkHeaders.Builder().set("X-Plex-Token", token).build())
            if (data is String) {
                // Cache artwork by server and path, not address, so it stays cached between home and away connections.
                val server = SiphonApp.instance.session.state.value.server?.id ?: ""
                val key = server + "|" + data.substringAfter("://").substringAfter('/')
                builder.diskCacheKey(key).memoryCacheKey(key)
            }
            AsyncImage(builder.build(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

// MARK: - Icons the core icon set doesn't have

private fun icon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .path(fill = androidx.compose.ui.graphics.SolidColor(Color.White), pathFillType = PathFillType.EvenOdd, pathBuilder = block).build()

object SiphonIcons {
    val Pause = icon("Pause") { moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close(); moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close() }
    val Download = icon("Download") { moveTo(11f, 3f); lineTo(13f, 3f); lineTo(13f, 13.2f); lineTo(16.6f, 9.6f); lineTo(18f, 11f); lineTo(12f, 17f); lineTo(6f, 11f); lineTo(7.4f, 9.6f); lineTo(11f, 13.2f); close(); moveTo(5f, 19f); lineTo(19f, 19f); lineTo(19f, 21f); lineTo(5f, 21f); close() }
    val Back10 = icon("Back10") { moveTo(12f, 5f); lineTo(12f, 1f); lineTo(7f, 6f); lineTo(12f, 11f); lineTo(12f, 7f); curveTo(15.3f, 7f, 18f, 9.7f, 18f, 13f); curveTo(18f, 16.3f, 15.3f, 19f, 12f, 19f); curveTo(8.7f, 19f, 6f, 16.3f, 6f, 13f); lineTo(4f, 13f); curveTo(4f, 17.4f, 7.6f, 21f, 12f, 21f); curveTo(16.4f, 21f, 20f, 17.4f, 20f, 13f); curveTo(20f, 8.6f, 16.4f, 5f, 12f, 5f); close() }
    val Forward10 = icon("Forward10") { moveTo(12f, 5f); lineTo(12f, 1f); lineTo(17f, 6f); lineTo(12f, 11f); lineTo(12f, 7f); curveTo(8.7f, 7f, 6f, 9.7f, 6f, 13f); curveTo(6f, 16.3f, 8.7f, 19f, 12f, 19f); curveTo(15.3f, 19f, 18f, 16.3f, 18f, 13f); lineTo(20f, 13f); curveTo(20f, 17.4f, 16.4f, 21f, 12f, 21f); curveTo(7.6f, 21f, 4f, 17.4f, 4f, 13f); curveTo(4f, 8.6f, 7.6f, 5f, 12f, 5f); close() }
    val Subtitles = icon("Subtitles") { moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close(); moveTo(6f, 13f); lineTo(6f, 15f); lineTo(14f, 15f); lineTo(14f, 13f); close(); moveTo(16f, 13f); lineTo(16f, 15f); lineTo(18f, 15f); lineTo(18f, 13f); close() }
    val SkipNext = icon("SkipNext") { moveTo(6f, 6f); lineTo(14.5f, 12f); lineTo(6f, 18f); close(); moveTo(16f, 6f); lineTo(18f, 6f); lineTo(18f, 18f); lineTo(16f, 18f); close() }
    val SkipPrevious = icon("SkipPrevious") { moveTo(6f, 6f); lineTo(8f, 6f); lineTo(8f, 18f); lineTo(6f, 18f); close(); moveTo(9.5f, 12f); lineTo(18f, 6f); lineTo(18f, 18f); close() }
    val People = icon("People") {
        moveTo(6f, 8f); arcTo(3f, 3f, 0f, true, true, 12f, 8f); arcTo(3f, 3f, 0f, true, true, 6f, 8f); close()
        moveTo(2f, 19f); curveTo(2f, 15.5f, 5f, 13f, 9f, 13f); curveTo(13f, 13f, 16f, 15.5f, 16f, 19f); close()
        moveTo(14f, 9f); arcTo(2.5f, 2.5f, 0f, true, true, 19f, 9f); arcTo(2.5f, 2.5f, 0f, true, true, 14f, 9f); close()
        moveTo(17.5f, 19f); lineTo(22f, 19f); curveTo(22f, 16.2f, 20.2f, 14f, 17f, 14f); curveTo(16.6f, 14f, 16.2f, 14f, 15.9f, 14.1f); curveTo(17f, 15.3f, 17.5f, 17f, 17.5f, 19f); close()
    }
    val Pip = icon("Pip") { moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 19f); lineTo(3f, 19f); close(); moveTo(12f, 11f); lineTo(12f, 17f); lineTo(19f, 17f); lineTo(19f, 11f); close() }
}
