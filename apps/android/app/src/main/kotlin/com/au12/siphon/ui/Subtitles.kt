package com.au12.siphon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.core.ThemeMath

/** Parses "#RRGGBB" into a colour, or [fallback]. */
fun hexColor(hex: String?, fallback: Color): Color =
    ThemeMath.parseHex(hex)?.let { Color(it.r, it.g, it.b) } ?: fallback

/** Subtitle text drawn by Siphon (cues on ExoPlayer, sidecar files, the style preview), in the chosen style. */
@Composable
fun SubtitleText(text: String, style: SubtitleStyle, pictureHeight: Dp, modifier: Modifier = Modifier) {
    val size = (maxOf(11f, pictureHeight.value * 0.052f) * style.clampedSize / 100f)
    val color = hexColor(style.color, Color.White)
    val edge = hexColor(style.edgeColor, Color.Black)
    val family = when (style.font) {
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val base = TextStyle(fontSize = size.sp, fontFamily = family, fontWeight = if (style.bold) FontWeight.Bold else FontWeight.SemiBold,
        textAlign = TextAlign.Center, lineHeight = (size * 1.18f).sp)
    when (style.edge) {
        "box" -> Text(text, style = base.copy(color = color), modifier = modifier
            .background(edge.copy(alpha = style.clampedOpacity / 100f), RoundedCornerShape((size * 0.18f).dp))
            .padding(horizontal = (size * 0.35f).dp, vertical = (size * 0.1f).dp))
        "shadow" -> Text(text, style = base.copy(color = color, shadow = Shadow(edge.copy(alpha = 0.85f), Offset(0f, size * 0.12f), size * 0.18f)), modifier = modifier)
        "none" -> Text(text, style = base.copy(color = color), modifier = modifier)
        else -> Box(modifier, contentAlignment = Alignment.Center) {
            // An outline: the text stroked in the edge colour, then filled on top.
            Text(text, style = base.copy(color = edge, drawStyle = Stroke(width = size * 0.22f, join = StrokeJoin.Round)))
            Text(text, style = base.copy(color = color))
        }
    }
}
