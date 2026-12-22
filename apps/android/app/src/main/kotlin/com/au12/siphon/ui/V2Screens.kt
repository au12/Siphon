package com.au12.siphon.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.KeepRule
import com.au12.siphon.core.RGB
import com.au12.siphon.core.RemoveWatched
import com.au12.siphon.core.Spec
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.core.ThemeMath
import com.au12.siphon.core.ThemePalette
import com.au12.siphon.core.ThemeResult
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

// MARK: - Keep downloaded

/** "Keep downloaded" for a show: the next few unwatched episodes stay on the device, refreshed automatically. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeepSheet(showKey: String, title: String, thumb: String?, serverId: String? = null, onDismiss: () -> Unit) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    val rules by app.rules.rules.collectAsState()
    val records by app.downloads.records.collectAsState()
    val sid = serverId ?: state.server?.id
    val existing = sid?.let { id -> rules.firstOrNull { it.serverId == id && it.ratingKey == showKey } }
    var limit by remember { mutableIntStateOf(existing?.limit ?: 3) }
    var preset by remember { mutableStateOf(existing?.presetId ?: app.prefs.defaultPreset.value) }
    var removeWatched by remember { mutableStateOf(existing?.removeWatched ?: RemoveWatched.DAY) }
    var specials by remember { mutableStateOf(existing?.includeSpecials ?: false) }
    var confirmStop by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val mine = existing?.let { r -> records.filter { it.ruleId == r.id } } ?: emptyList()
    val ready = mine.count { it.state == DownloadState.READY && !it.watched }
    val coming = mine.count { it.state.isActive }
    val target = if (existing == null) 0.6f else if (existing.limit > 0) (ready.toFloat() / existing.limit).coerceIn(0f, 1f) else if (ready > 0) 1f else 0f
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = t.bg) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DropFill(target, Modifier.size(width = 44.dp, height = 56.dp), moving = coming > 0)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Keep downloaded", color = t.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(title, style = displayStyle(22), color = t.text, maxLines = 2)
                    Text(if (existing == null) "Siphon keeps the next episodes downloaded and removes the ones you've watched."
                         else listOfNotNull("$ready ready", if (coming > 0) "$coming on the way" else null).joinToString(" · "),
                        color = t.text2, fontSize = 12.sp)
                }
            }
            Column(Modifier.fillMaxWidth().card(t, 0.dp)) {
                PickRow("Keep", limit.toString(), listOf(1, 2, 3, 5, 10, 0).map { it.toString() to if (it == 0) "All unwatched" else "Next $it" }) { limit = it.toInt() }
                PickRow("Quality", preset, Spec.presets.map { it.id to it.name }) { preset = it }
                PickRow("When one is watched", removeWatched.name, listOf(RemoveWatched.NOW.name to "Remove it right away",
                    RemoveWatched.DAY.name to "Remove it after a day", RemoveWatched.NEVER.name to "Keep it")) { removeWatched = RemoveWatched.valueOf(it) }
                SwitchRow("Include specials", specials) { specials = it }
            }
            Text("Siphon checks for new episodes when it opens and in the background. Downloads follow your download settings (Wi-Fi only, charging, storage limit). Episodes you download yourself are never removed.",
                color = t.text3, fontSize = 12.sp)
            existing?.note?.let { Banner(it, "error") }
            PrimaryButton(if (existing == null) "Keep downloaded" else "Save", enabled = state.server != null) {
                val server = state.server ?: return@PrimaryButton
                val rule = (existing ?: KeepRule(serverId = server.id, serverName = server.name, ratingKey = showKey, title = title, thumb = thumb,
                    limit = limit, presetId = preset, removeWatched = removeWatched))
                    .copy(limit = limit, presetId = preset, removeWatched = removeWatched, includeSpecials = specials, enabled = true)
                (context as? MainActivity)?.askForNotifications()
                scope.launch { app.rules.save(rule) }
                onDismiss()
            }
            if (existing != null) SecondaryButton("Stop keeping downloaded", Modifier.fillMaxWidth()) { confirmStop = true }
        }
    }
    if (confirmStop && existing != null) AlertDialog(onDismissRequest = { confirmStop = false },
        title = { Text("Stop keeping $title downloaded?") },
        text = { Text("Downloads you keep become ordinary downloads.") },
        confirmButton = { TextButton(onClick = { confirmStop = false; scope.launch { app.rules.stop(existing, removeDownloads = true) }; onDismiss() }) { Text("Stop and remove its downloads", color = t.danger) } },
        dismissButton = { TextButton(onClick = { confirmStop = false; scope.launch { app.rules.stop(existing, removeDownloads = false) }; onDismiss() }) { Text("Stop, keep the downloads") } })
}

/** One keep-downloaded show in the Downloads list. */
@Composable
fun KeepRow(rule: KeepRule, onClick: () -> Unit) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val records by app.downloads.records.collectAsState()
    val checking by app.rules.checking.collectAsState()
    val mine = records.filter { it.ruleId == rule.id }
    val ready = mine.count { it.state == DownloadState.READY && !it.watched }
    val coming = mine.count { it.state.isActive }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.surface).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DropFill(if (rule.limit > 0) (ready.toFloat() / rule.limit).coerceIn(0f, 1f) else if (ready > 0) 1f else 0f, Modifier.size(width = 30.dp, height = 38.dp),
            moving = coming > 0)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(rule.title, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
            Text(listOfNotNull(if (rule.limit == 0) "All unwatched" else "Next ${rule.limit}", "$ready ready", if (coming > 0) "$coming on the way" else null)
                .joinToString(" · "), color = t.text2, fontSize = 12.sp)
            rule.note?.let { Text(it, color = t.danger, fontSize = 11.sp, maxLines = 2) }
        }
        if (rule.id in checking) CircularProgressIndicator(Modifier.size(18.dp), color = t.accent, strokeWidth = 2.dp)
        else Text("›", color = t.text3, fontSize = 20.sp)
    }
}

/**
 * The brand's drop with liquid at [fraction]. While downloads are [moving] in, the surface waves gently; otherwise it
 * is still, so a list of kept shows costs nothing to draw.
 */
@Composable
fun DropFill(fraction: Float, modifier: Modifier = Modifier, moving: Boolean = false) {
    val t = LocalSiphon.current
    val level by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(900), label = "drop")
    val phase = if (moving) {
        rememberInfiniteTransition(label = "wave").animateFloat(0f, 2 * PI.toFloat(),
            infiniteRepeatable(tween(2800, easing = LinearEasing)), label = "phase")
    } else null
    Canvas(modifier) {
        val drop = dropOutline(size)
        drawPath(drop, t.surface3)
        clipPath(drop) {
            val y = size.height * (1 - level)
            val shift = phase?.value ?: 0f
            val amplitude = if (phase == null || level <= 0f || level >= 1f) 0f else size.height * 0.035f
            val wave = Path().apply {
                moveTo(0f, size.height)
                lineTo(0f, y)
                val steps = 24
                for (i in 0..steps) {
                    val x = size.width * i / steps
                    lineTo(x, y + sin(i.toFloat() / steps * 2 * PI.toFloat() + shift) * amplitude)
                }
                lineTo(size.width, size.height)
                close()
            }
            drawPath(wave, t.brass)
        }
        drawPath(drop, t.accent.copy(alpha = 0.7f), style = Stroke(width = 1.5.dp.toPx()))
    }
}

/** A plain drop (no play cutout), for fills. */
private fun dropOutline(size: Size): Path {
    val w = size.width
    val h = size.height
    return Path().apply {
        moveTo(w / 2, 0f)
        cubicTo(w * 0.78f, h * 0.30f, w, h * 0.52f, w, h * 0.68f)
        cubicTo(w, h * 0.88f, w * 0.78f, h, w / 2, h)
        cubicTo(w * 0.22f, h, 0f, h * 0.88f, 0f, h * 0.68f)
        cubicTo(0f, h * 0.52f, w * 0.22f, h * 0.30f, w / 2, 0f)
        close()
    }
}

// MARK: - Shared rows

@Composable
fun PickRow(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    val t = LocalSiphon.current
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable { open = true }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = t.text, modifier = Modifier.weight(1f))
            Text(options.firstOrNull { it.first == current }?.second ?: current, color = t.text2)
        }
        DropdownMenu(open, { open = false }) { options.forEach { (k, v) -> DropdownMenuItem(text = { Text(v) }, onClick = { open = false; onPick(k) }) } }
    }
}

@Composable
fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalSiphon.current
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = t.text, modifier = Modifier.weight(1f))
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = t.accent, checkedThumbColor = t.onAccent))
    }
}

@Composable
fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    val t = LocalSiphon.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, color = t.text)
        Slider(value, onChange, valueRange = range, steps = steps, colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent))
    }
}

// MARK: - Colour picking (Compose has no colour picker)

/** A colour swatch row that opens a hue, saturation and brightness picker with a hex field. */
@Composable
fun ColorRow(label: String, hex: String, onPick: (String) -> Unit) {
    val t = LocalSiphon.current
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = t.text, modifier = Modifier.weight(1f))
        Text(hex.uppercase(), color = t.text3, fontSize = 12.sp)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(28.dp).clip(CircleShape).background(hexColor(hex, Color.Gray)).border(1.dp, t.line, CircleShape))
    }
    if (open) ColorDialog(label, hex, { open = false }) { onPick(it); open = false }
}

@Composable
fun ColorDialog(title: String, initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val t = LocalSiphon.current
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(hexColor(initial, Color.Gray).toArgb(), it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var sat by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    var text by remember { mutableStateOf(initial.uppercase()) }
    fun current(): String = String.format(java.util.Locale.US, "#%06X", 0xFFFFFF and android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(hexColor(current(), Color.Gray)))
                Text("Hue", fontSize = 12.sp)
                Slider(hue, { hue = it; text = current() }, valueRange = 0f..360f, colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent))
                Text("Colour", fontSize = 12.sp)
                Slider(sat, { sat = it; text = current() }, colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent))
                Text("Brightness", fontSize = 12.sp)
                Slider(value, { value = it; text = current() }, colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent))
                OutlinedTextField(text, { s ->
                    text = s
                    ThemeMath.parseHex(s)?.let { c ->
                        val hsv = FloatArray(3); android.graphics.Color.colorToHSV(android.graphics.Color.rgb(c.r, c.g, c.b), hsv)
                        hue = hsv[0]; sat = hsv[1]; value = hsv[2]
                    }
                }, singleLine = true, label = { Text("Hex") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
            }
        },
        confirmButton = { TextButton(onClick = { onPick(ThemeMath.parseHex(text)?.let { ThemeMath.hex(it) } ?: current()) }) { Text("Use", color = t.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private fun Color.toArgb(): Int = android.graphics.Color.argb((alpha * 255).roundToInt(), (red * 255).roundToInt(), (green * 255).roundToInt(), (blue * 255).roundToInt())

// MARK: - Themes

/** Make your own theme from four colours; Siphon works out the rest and checks it stays readable. Free, like every theme. */
@Composable
fun ThemeEditorScreen(nav: Nav) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val prefs = app.prefs
    val context = LocalContext.current
    val start = remember { prefs.customTheme.value ?: t.palette() }
    var name by remember { mutableStateOf(prefs.customTheme.value?.name ?: "My theme") }
    var bg by remember { mutableStateOf(start.color("bg")) }
    var surface by remember { mutableStateOf(start.color("surface")) }
    var text by remember { mutableStateOf(start.color("text")) }
    var accent by remember { mutableStateOf(start.color("accent")) }
    fun rgb(h: String) = ThemeMath.parseHex(h) ?: RGB(0, 0, 0)
    val palette = ThemeMath.derive(name, rgb(bg), rgb(surface), rgb(text), rgb(accent))
    val warnings = ThemeMath.checks(palette.colors).second
    Column(Modifier.fillMaxSize()) {
        TopBar("Your theme", onBack = { nav.pop() })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 30.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemePreview(SiphonColors.fromPalette(palette))
            Column(Modifier.fillMaxWidth().card(t, 0.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth().padding(12.dp))
                ColorRow("Background", bg) { bg = it }
                ColorRow("Cards", surface) { surface = it }
                ColorRow("Text", text) { text = it }
                ColorRow("Accent", accent) { accent = it }
            }
            Text("Siphon works out the other shades (secondary text, lines, button text) from these four.", color = t.text3, fontSize = 12.sp)
            warnings.forEach { w -> Banner(themeWarning(w), "error") }
            PrimaryButton("Use this theme") {
                prefs.setCustomTheme(palette)
                prefs.set("themeId", "custom")
            }
            SecondaryButton("Share this theme", Modifier.fillMaxWidth()) {
                val link = ThemeMath.link(palette)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "A Siphon theme: ${palette.name}")
                    .putExtra(Intent.EXTRA_TEXT, "Open this link on a device with Siphon to add the \"${palette.name}\" theme:\n$link"), "Share the theme"))
            }
            val link = remember(palette) { ThemeMath.link(palette) }
            Row(Modifier.fillMaxWidth().card(t, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                QrImage(link, Modifier.size(150.dp))
                Spacer(Modifier.width(14.dp))
                Text("Scan this with another phone's camera, or share the link, to add this theme to Siphon there.", color = t.text2, fontSize = 13.sp)
            }
        }
    }
}

/** A QR code, dark on white with the quiet zone scanners need, whatever the theme. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val modules = remember(text) { com.au12.siphon.core.Qr.encode(text) }
    Canvas(modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color.White)) {
        val m = modules ?: return@Canvas
        val cells = m.size + 8
        val cell = size.minDimension / cells
        for (r in m.indices) for (c in m.indices) {
            if (m[r][c]) drawRect(Color(0xFF111111), Offset((c + 4) * cell, (r + 4) * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

fun themeWarning(key: String) = when (key) {
    "text" -> "Text may be hard to read on this background."
    "text2", "text3" -> "Secondary text may be hard to read on this background."
    "accent" -> "The accent may be hard to see on this background."
    else -> "Text on buttons may be hard to read."
}

/** A small mock of Siphon's screens in a theme, so a change can be judged before using it. */
@Composable
fun ThemePreview(c: SiphonColors) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(22.dp, 28.dp)) { drawPath(dropPath(size), c.brass) }
            Spacer(Modifier.width(10.dp))
            Text("Siphon", style = displayStyle(20), color = c.text, modifier = Modifier.weight(1f))
            Text("Ready", color = c.onAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(c.accent).padding(horizontal = 10.dp, vertical = 5.dp))
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(14.dp)).padding(12.dp)) {
            Box(Modifier.size(46.dp, 66.dp).clip(RoundedCornerShape(8.dp)).background(c.surface3))
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("The Long Exposure", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("1080p · HEVC · 2.1 GB", color = c.text2, fontSize = 12.sp)
                Box(Modifier.width(160.dp).height(5.dp).clip(RoundedCornerShape(50)).background(c.surface3)) {
                    Box(Modifier.width(110.dp).height(5.dp).clip(RoundedCornerShape(50)).background(c.accent))
                }
                Text("Checked to play", color = c.text3, fontSize = 11.sp)
            }
        }
    }
}

/** Adds a theme someone shared: a link or the theme file's text. */
@Composable
fun ThemeImportScreen(nav: Nav, initial: String) {
    val t = LocalSiphon.current
    val app = SiphonApp.instance
    val context = LocalContext.current
    var text by remember { mutableStateOf(initial) }
    val result = if (text.isBlank()) null else ThemeMath.parse(text)
    Column(Modifier.fillMaxSize()) {
        TopBar("Add a theme", onBack = { nav.pop() })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 30.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(text, { text = it }, label = { Text("Paste a theme link or file") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
            SecondaryButton("Paste") {
                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { text = it }
            }
            when (result) {
                is ThemeResult.Ok -> {
                    ThemePreview(SiphonColors.fromPalette(result.theme))
                    PrimaryButton("Use ${result.theme.name}") {
                        app.prefs.setCustomTheme(result.theme)
                        app.prefs.set("themeId", "custom")
                        nav.pop()
                    }
                }
                is ThemeResult.Failed -> Banner(result.error.message, "error")
                null -> {}
            }
        }
    }
}

// MARK: - Subtitles

/** How subtitles look, on mpv and the built-in player alike, with a live preview. */
@Composable
fun SubtitleStyleScreen(nav: Nav) {
    val t = LocalSiphon.current
    val prefs = SiphonApp.instance.prefs
    val style by prefs.subtitleStyle.collectAsState()
    fun set(change: (SubtitleStyle) -> SubtitleStyle) = prefs.setSubtitleStyle(change(style))
    Column(Modifier.fillMaxSize()) {
        TopBar("Subtitles", onBack = { nav.pop() })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 30.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF29384A), Color(0xFF6B5C3D))))) {
                val h = maxHeight
                SubtitleText("The tide comes back for everyone.\nEven the lighthouse keeper.", style, h,
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = h * (0.06f + style.clampedLift * 0.035f)))
            }
            Column(Modifier.fillMaxWidth().card(t, 0.dp)) {
                SliderRow("Size · ${style.clampedSize} %", style.clampedSize.toFloat(), 50f..200f, 14) { v -> set { it.copy(size = (v / 10).roundToInt() * 10) } }
                PickRow("Font", style.font, listOf("sans" to "Sans serif", "serif" to "Serif", "mono" to "Monospaced")) { f -> set { it.copy(font = f) } }
                ColorRow("Colour", style.color) { c -> set { it.copy(color = c) } }
                SwitchRow("Bold", style.bold) { b -> set { it.copy(bold = b) } }
                PickRow("Edge", style.edge, listOf("outline" to "Outline", "shadow" to "Drop shadow", "box" to "Background box", "none" to "None")) { e -> set { it.copy(edge = e) } }
                if (style.edge != "none") ColorRow(if (style.edge == "box") "Box colour" else "Edge colour", style.edgeColor) { c -> set { it.copy(edgeColor = c) } }
                if (style.edge == "box") SliderRow("Box opacity · ${style.clampedOpacity} %", style.clampedOpacity.toFloat(), 0f..100f, 19) { v -> set { it.copy(boxOpacity = (v / 5).roundToInt() * 5) } }
                SliderRow(if (style.clampedLift == 0) "Position · bottom" else "Position · ${style.clampedLift} up", style.clampedLift.toFloat(), 0f..10f, 9) { v -> set { it.copy(lift = v.roundToInt()) } }
                SwitchRow("Also restyle subtitles with their own styling", style.overrideStyled) { o -> set { it.copy(overrideStyled = o) } }
            }
            Text("Styled subtitles (ASS, often used for anime and signs) keep their own look unless you restyle them; they still follow the size. Timing can be adjusted while watching, from the subtitles menu.",
                color = t.text3, fontSize = 12.sp)
            SecondaryButton("Reset to the default", Modifier.fillMaxWidth()) { prefs.setSubtitleStyle(SubtitleStyle()) }
        }
    }
}
