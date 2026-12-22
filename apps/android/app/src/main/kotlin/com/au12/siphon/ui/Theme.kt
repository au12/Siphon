package com.au12.siphon.ui

import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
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
    val onAccent: Color, val danger: Color, val success: Color, val isLight: Boolean = false, val radius: Dp = 14.dp,
) {
    /** The drop's own metal. Only the brand mark and fills shaped like it use this; buttons and bars are flat. */
    val brass get() = Brush.linearGradient(listOf(accentLight, accent, accentDeep))

    fun withAccent(c: Color): SiphonColors = copy(accent = c, accentLight = lerp(c, Color.White, 0.45f), accentDeep = lerp(c, Color.Black, 0.35f),
        onAccent = if (c.luminance() > 0.5f) Color(0xFF15120A) else Color.White)

    companion object {
        private fun c(hex: Long) = Color(0xFF000000 or hex)
        val forest = SiphonColors("forest", "Forest", c(0x0C1A15), c(0x13261F), c(0x1C352B), c(0x244237), c(0x2A4A3D), c(0xF5F0E1), c(0xB7C3B8),
            c(0x8FA095), c(0xE2B45C), c(0xF3D699), c(0xA87A2C), c(0x1D1403), c(0xF08A74), c(0x86D6A0))
        val marquee = SiphonColors("marquee", "Marquee", c(0x0F1014), c(0x181A20), c(0x23262E), c(0x2C303A), c(0x2D313B), c(0xF6F4EF), c(0xB4B6BF),
            c(0x8B8E99), c(0xFF8A4C), c(0xFFB88F), c(0xC75A22), c(0x1F0D03), c(0xFF7A6B), c(0x6FD39B), radius = 12.dp)
        val daylight = SiphonColors("daylight", "Daylight", c(0xFAF7F2), c(0xFFFFFF), c(0xEFE9DF), c(0xE6DED1), c(0xE4DCCF), c(0x1D1A2B), c(0x5B566B),
            c(0x716C81), c(0x5B3FD6), c(0x8A74E8), c(0x432BA8), c(0xFFFFFF), c(0xC23B2A), c(0x1A7A4C), isLight = true, radius = 18.dp)
        val ink = SiphonColors("ink", "Ink", c(0x0E0F12), c(0x15171B), c(0x1C1F24), c(0x252931), c(0x2C3038), c(0xF3EEE7), c(0xB1ADA7),
            c(0x8E8A85), c(0xD08A5A), c(0xF2C6A2), c(0x8F5430), c(0x1C1009), c(0xEC6F5C), c(0x8CC79B))
        val harbor = SiphonColors("harbor", "Harbor", c(0x0A121C), c(0x0F1A27), c(0x152334), c(0x1C2E43), c(0x233750), c(0xEAF1F7), c(0xA5B4C3),
            c(0x8597A9), c(0x5FB3C9), c(0xA9E0EC), c(0x2F7487), c(0x061218), c(0xEF7A66), c(0x8FD0A0))
        val midnight = SiphonColors("midnight", "Midnight", Color.Black, c(0x0B0B0D), c(0x141417), c(0x1D1D21), c(0x26262B), c(0xF2F2F4), c(0xA8A8AE),
            c(0x86868D), c(0xB49CFF), c(0xDCD1FF), c(0x6C55C7), c(0x120B24), c(0xFF7A6B), c(0x8ED6A0))
        val paper = SiphonColors("paper", "Paper", c(0xF6F1E6), c(0xFFFDF8), c(0xF0E9DA), c(0xE7DDC8), c(0xDDD2BB), c(0x1F2620), c(0x59625A),
            c(0x6F776F), c(0x9A7430), c(0xC9A35B), c(0x6E5120), c(0xFFFDF8), c(0xB8442F), c(0x3E7D4C), isLight = true)
        val all = listOf(forest, marquee, daylight, ink, harbor, midnight, paper)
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
    // The clock and the system's buttons follow Siphon's theme, not the phone's light or dark setting.
    val view = LocalView.current
    val window = (view.context as? android.app.Activity)?.window
    if (window != null) SideEffect {
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, view).run { isAppearanceLightStatusBars = colors.isLight; isAppearanceLightNavigationBars = colors.isLight }
    }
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
fun LiquidBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 5.dp) {
    val t = LocalSiphon.current
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(400), label = "fill")
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50))) {
        drawRect(t.surface3)
        drawRect(t.accent, size = Size(size.width * f, size.height))
    }
}

@Composable
fun StripeBar(fraction: Float?, modifier: Modifier = Modifier, height: Dp = 5.dp) {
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
fun SweepBar(modifier: Modifier = Modifier, height: Dp = 5.dp) {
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
    .clip(RoundedCornerShape(t.radius)).background(t.surface).border(1.dp, t.line, RoundedCornerShape(t.radius)).padding(padding)

private val grey = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) })

/**
 * A poster or backdrop: the saved copy for downloads, otherwise the server's resized image with the token in a header.
 * Out of reach ([near] false) it stays, greyed out.
 */
@Composable
fun Poster(url: String?, file: File? = null, title: String = "", ratio: Float = 2f / 3f, modifier: Modifier = Modifier, corner: Dp = 10.dp, near: Boolean = true) {
    val t = LocalSiphon.current
    Box(modifier.aspectRatio(ratio).clip(RoundedCornerShape(corner)).background(t.surface2)) {
        // Its title stands in for the picture until that's there (a greyed-out one would let it show through).
        var loaded by remember(url, file) { mutableStateOf(false) }
        if (!loaded) Text(title, color = t.text3, style = displayStyle(13), modifier = Modifier.align(Alignment.Center).padding(8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 3)
        Picture(url, file, Modifier.fillMaxSize(), near) { loaded = true }
    }
}

/** The picture alone, filling its space. */
@Composable
fun Picture(url: String?, file: File? = null, modifier: Modifier = Modifier, near: Boolean = true, onLoaded: () -> Unit = {}) {
    val data: Any = file?.takeIf { it.exists() } ?: url ?: return
    val context = LocalContext.current
    val request = androidx.compose.runtime.remember(data) {
        val builder = ImageRequest.Builder(context).data(data).crossfade(150)
        if (data is String) {
            val session = SiphonApp.instance.session
            session.imageToken?.let { builder.httpHeaders(NetworkHeaders.Builder().set("X-Plex-Token", it).build()) }
            val key = com.au12.siphon.LibraryModel.artworkKey(session.state.value.server?.id, data)
            builder.diskCacheKey(key).memoryCacheKey(key)
        }
        builder.build()
    }
    AsyncImage(request, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier, onSuccess = { onLoaded() },
        alpha = if (near) 1f else 0.42f, colorFilter = if (near) null else grey)
}

// MARK: - Icons the core icon set doesn't have

private fun icon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .path(fill = androidx.compose.ui.graphics.SolidColor(Color.White), pathFillType = PathFillType.EvenOdd, pathBuilder = block).build()

/** Shapes from Google's Material icons (Apache 2.0) that the core set leaves out, as path data. */
private fun material(name: String, data: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(androidx.compose.ui.graphics.vector.addPathNodes(data), fill = androidx.compose.ui.graphics.SolidColor(Color.White)).build()

object SiphonIcons {
    val Tv = material("Tv", "M21,3H3C1.9,3 1,3.9 1,5v12c0,1.1 0.9,2 2,2h5v2h8v-2h5c1.1,0 2,-0.9 2,-2V5C23,3.9 22.1,3 21,3zM21,17H3V5h18V17z")
    val Movie = material("Movie", "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4C2.9,4 2,4.9 2,6v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4H18z")
    val Music = material("Music", "M12,3v10.55C11.41,13.21 10.73,13 10,13c-2.21,0 -4,1.79 -4,4s1.79,4 4,4s4,-1.79 4,-4V7h4V3H12z")
    val Library = material("Library", "M4,6H2v14c0,1.1 0.9,2 2,2h14v-2H4V6zM20,2H8C6.9,2 6,2.9 6,4v12c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4C22,2.9 21.1,2 20,2zM20,16H8V4h12V16zM12,14.5v-9l6,4.5L12,14.5z")
    val Shuffle = material("Shuffle", "M10.59,9.17L5.41,4L4,5.41l5.17,5.17L10.59,9.17zM14.5,4l2.04,2.04L4,18.59L5.41,20L17.96,7.46L20,9.5V4H14.5zM14.83,13.41l-1.41,1.41l3.13,3.13L14.5,20H20v-5.5l-2.04,2.04L14.83,13.41z")
    val Eye = material("Eye", "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5C21.27,7.61 17,4.5 12,4.5zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5s5,2.24 5,5S14.76,17 12,17zM12,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3s3,-1.34 3,-3S13.66,9 12,9z")
    val Offline = material("Offline", "M19.35,10.04C18.67,6.59 15.64,4 12,4c-1.48,0 -2.85,0.43 -4.01,1.17l1.46,1.46C10.21,6.23 11.08,6 12,6c3.04,0 5.5,2.46 5.5,5.5V12H19c1.66,0 3,1.34 3,3c0,1.13 -0.64,2.11 -1.56,2.62l1.45,1.45C23.16,18.16 24,16.68 24,15C24,12.36 21.95,10.22 19.35,10.04zM3,5.27l2.75,2.74C2.56,8.15 0,10.77 0,14c0,3.31 2.69,6 6,6h11.73l2,2L21,20.73L4.27,4L3,5.27zM7.73,10l8,8H6c-2.21,0 -4,-1.79 -4,-4s1.79,-4 4,-4H7.73z")
    val Queue = material("Queue", "M3,10h11v2H3zM3,6h11v2H3zM3,14h7v2H3zM16,13v8l6,-4z")
    val QueueAdd = material("QueueAdd", "M14,10H2v2h12V10zM14,6H2v2h12V6zM18,14v-4h-2v4h-4v2h4v4h2v-4h4v-2H18zM2,16h8v-2H2V16z")
    val Sort = material("Sort", "M3,18h6v-2H3V18zM3,6v2h18V6H3zM3,13h12v-2H3V13z")
    val Storage = material("Storage", "M2,20h20v-4H2V20zM4,17h2v2H4V17zM2,4v4h20V4H2zM6,7H4V5h2V7zM2,14h20v-4H2V14zM4,11h2v2H4V11z")
    val Palette = material("Palette", "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5c0,-0.39 -0.15,-0.74 -0.39,-1.01c-0.23,-0.26 -0.38,-0.61 -0.38,-0.99c0,-0.83 0.67,-1.5 1.5,-1.5H16c2.76,0 5,-2.24 5,-5C21,6.58 16.97,3 12,3zM6.5,12C5.67,12 5,11.33 5,10.5S5.67,9 6.5,9S8,9.67 8,10.5S7.33,12 6.5,12zM9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5S11,5.67 11,6.5S10.33,8 9.5,8zM14.5,8C13.67,8 13,7.33 13,6.5S13.67,5 14.5,5S16,5.67 16,6.5S15.33,8 14.5,8zM17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9S19,9.67 19,10.5S18.33,12 17.5,12z")
    val Collections = material("Collections", "M11.99,18.54l-7.37,-5.73L3,14.07l9,7l9,-7l-1.63,-1.27L11.99,18.54zM12,16l7.36,-5.73L21,9l-9,-7L3,9l1.63,1.27L12,16z")
    val Plane = material("Plane", "M21,16v-2l-8,-5V3.5C13,2.67 12.33,2 11.5,2S10,2.67 10,3.5V9l-8,5v2l8,-2.5V19l-2,1.5V22l3.5,-1l3.5,1v-1.5L13,19v-5.5L21,16z")
    val Drop = material("Drop", "M12,2c-5.33,4.55 -8,8.48 -8,11.8c0,4.98 3.8,8.2 8,8.2s8,-3.22 8,-8.2C20,10.48 17.33,6.55 12,2z")
    val Drag = material("Drag", "M20,9H4v2h16V9zM4,15h16v-2H4V15z")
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
