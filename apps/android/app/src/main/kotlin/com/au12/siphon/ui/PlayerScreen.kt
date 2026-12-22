package com.au12.siphon.ui

import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.requiredSize
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Format
import com.au12.siphon.player.PlayerModel
import com.au12.siphon.player.WatchTogether
import com.au12.siphon.player.WatchTogetherSession
import kotlinx.coroutines.delay

/** What plays next: a downloaded episode, or the next item of a stream. */
data class UpNext(val title: String, val label: String?) {
    companion object { fun of(r: DownloadRecord) = UpNext(r.title, r.episodeLabel) }
}

/** The quality menu of a stream. */
class StreamControls(val quality: String, val detail: String, val change: (String) -> Unit)

/** While a stream is being prepared, or when it couldn't start. */
@Composable
fun StreamLoading(stage: String?, failure: String?, onClose: () -> Unit, onRetry: () -> Unit) {
    val t = LocalSiphon.current
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (failure != null) {
                Text(failure, color = Color.White, textAlign = TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Try again") { onRetry() }
                    SecondaryButton("Close") { onClose() }
                }
            } else {
                CircularProgressIndicator(color = t.accent)
                Text(stage ?: "Starting…", color = Color.White.copy(alpha = 0.8f))
            }
        }
        Box(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp)) {
            RoundIcon({ Icon(Icons.Filled.Close, "Close", tint = Color.White) }, onClose)
        }
    }
}

@Composable
fun PlayerScreen(model: PlayerModel, next: UpNext?, stream: StreamControls? = null, onClose: () -> Unit, onNext: () -> Unit, onPip: () -> Unit) {
    val t = LocalSiphon.current
    val prefs = SiphonApp.instance.prefs
    val autoplaySetting by prefs.autoplayNext.collectAsState()
    val queued by com.au12.siphon.player.PlayQueue.items.collectAsState()
    // The play queue always moves on; otherwise Settings decides whether the next episode plays by itself.
    val autoplay = autoplaySetting || queued.isNotEmpty()
    val skipButtons by prefs.showSkipButtons.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var poked by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var findingSubs by remember { mutableStateOf(false) }
    fun poke() { controls = true; poked = System.currentTimeMillis() }

    LaunchedEffect(poked, model.paused) {
        delay(3500)
        if (!model.paused && scrub == null) controls = false
    }
    LaunchedEffect(model.ended) {
        if (model.ended && autoplay && next != null) {
            countdown = 5
            while ((countdown ?: 0) > 0) { delay(1000); countdown = countdown?.minus(1) }
            if (countdown == 0) { countdown = null; onNext() }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { if (controls) controls = false else poke() },
                    onDoubleTap = { o ->
                        when {
                            o.x < size.width / 3 -> model.skip(-10.0)
                            o.x > size.width * 2 / 3 -> model.skip(10.0)
                            else -> model.togglePause()
                        }
                    })
            }, contentAlignment = Alignment.Center) {
            // The built-in player stretches the picture to the surface, so the surface takes the picture's shape;
            // mpv keeps the picture's shape inside a full-screen surface by itself.
            // Fill makes the surface cover the screen (the edges are trimmed); stretch takes the whole screen.
            val ratio = model.videoAspect?.takeIf { model.engine == "native" && it > 0f }
            val wider = ratio != null && maxWidth / maxHeight > ratio
            val surface = when {
                ratio == null || model.scaling == "stretch" -> Modifier.fillMaxSize()
                model.scaling == "fill" -> if (wider) Modifier.requiredSize(maxWidth, maxWidth / ratio) else Modifier.requiredSize(maxHeight * ratio, maxHeight)
                wider -> Modifier.fillMaxHeight().aspectRatio(ratio)
                else -> Modifier.fillMaxWidth().aspectRatio(ratio)
            }
            AndroidView(factory = { ctx -> SurfaceView(ctx).also { model.attach(it) } }, modifier = surface)
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Sized by the picture's height in landscape; in portrait by the width, so a phone held upright doesn't
            // get subtitles taller than the letterboxed picture.
            val pictureHeight = minOf(maxHeight, maxWidth * 0.75f)
            val lift = pictureHeight * (0.06f + model.style.clampedLift * 0.035f)
            val overlay = model.overlayCues
            if (overlay != null) {
                // Siphon draws sidecar files itself, at the playhead plus the timing offset.
                var text by remember { mutableStateOf("") }
                LaunchedEffect(overlay, model.subtitleDelayMs) {
                    while (true) { text = model.overlayText(); delay(100) }
                }
                if (text.isNotEmpty()) {
                    SubtitleText(text, model.style, pictureHeight, Modifier.align(Alignment.BottomCenter).padding(horizontal = 32.dp).padding(bottom = lift))
                }
            } else if (model.cues.isNotEmpty() || model.cueBitmaps.isNotEmpty()) {
                Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 32.dp).padding(bottom = lift), horizontalAlignment = Alignment.CenterHorizontally) {
                    model.cueBitmaps.forEach { Image(it.asImageBitmap(), null, Modifier.widthIn(max = 640.dp)) }
                    if (model.cues.isNotEmpty()) SubtitleText(model.cues.joinToString("\n"), model.style, pictureHeight)
                }
            }
        }
        if (model.buffering && !model.paused) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)

        AnimatedVisibility(!model.inPip && (controls || model.paused), enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon({ Icon(Icons.Filled.Close, "Close", tint = Color.White) }, onClose)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        val it0 = model.item
                        Text(if (it0.isEpisode) it0.showTitle ?: it0.title else it0.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        if (it0.isEpisode) Text(listOfNotNull(it0.episodeLabel, it0.title).joinToString(" · "), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 1)
                        val together = WatchTogether.get(LocalContext.current)
                        if (together.isActive) Text(togetherSummary(together), color = t.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    RoundIcon({ Icon(SiphonIcons.Pip, "Picture in picture", tint = Color.White) }, onPip)
                    Spacer(Modifier.width(8.dp))
                    TogetherMenu(model)
                    Spacer(Modifier.width(8.dp))
                    TrackMenu(model, stream, onFindSubtitles = { findingSubs = true })
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(44.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { model.skip(-10.0); poke() }) { Icon(SiphonIcons.Back10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(34.dp)) }
                    IconButton(onClick = { model.togglePause(); poke() }, modifier = Modifier.size(64.dp)) {
                        Icon(if (model.paused) Icons.Filled.PlayArrow else SiphonIcons.Pause, if (model.paused) "Play" else "Pause", tint = Color.White, modifier = Modifier.size(52.dp))
                    }
                    IconButton(onClick = { model.skip(10.0); poke() }) { Icon(SiphonIcons.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(34.dp)) }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                    .safeDrawingPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Slider(value = scrub ?: model.position.toFloat(), onValueChange = { scrub = it; poke() },
                        onValueChangeFinished = { scrub?.let { model.seek(it.toDouble()) }; scrub = null },
                        valueRange = 0f..maxOf(1f, model.duration.toFloat()),
                        colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Format.clock((scrub?.toDouble() ?: model.position)), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        var speedOpen by remember { mutableStateOf(false) }
                        Box {
                            Text("${formatSpeed(model.speed)}×", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { speedOpen = true }.padding(8.dp))
                            DropdownMenu(speedOpen, { speedOpen = false }) {
                                (if (model.engine == "native") listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)
                                 else listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0)).forEach { s ->
                                    DropdownMenuItem(text = { Text((if (s == model.speed) "✓ " else "") + "${formatSpeed(s)}×") }, onClick = { speedOpen = false; model.changeSpeed(s) })
                                }
                            }
                        }
                        var scaleOpen by remember { mutableStateOf(false) }
                        Box {
                            Text(scalingLabel(model.scaling), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { scaleOpen = true }.padding(8.dp))
                            DropdownMenu(scaleOpen, { scaleOpen = false }) {
                                listOf("fit" to "The whole picture, with black bars", "fill" to "Fills the screen, trimming the edges",
                                    "stretch" to "Fills the screen, changing the shape").forEach { (k, detail) ->
                                    DropdownMenuItem(text = {
                                        Column {
                                            Text((if (k == model.scaling) "✓ " else "") + scalingLabel(k))
                                            Text(detail, fontSize = 12.sp, color = t.text3)
                                        }
                                    }, onClick = { scaleOpen = false; model.changeScaling(k) })
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Text("-" + Format.clock(maxOf(0.0, model.duration - (scrub?.toDouble() ?: model.position))), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                    }
                }
            }
        }

        val marker = model.currentMarker
        Box(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(end = 24.dp, bottom = if (controls) 110.dp else 40.dp)) {
            val c = countdown
            if (c != null && next != null) {
                Column(Modifier.width(300.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Up next · $c", color = t.accentLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(next.label, next.title).joinToString(" · "), color = Color.White, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Play now", Modifier.weight(1f)) { onNext() }
                        SecondaryButton("Cancel") { countdown = null }
                    }
                }
            } else if (skipButtons && marker != null && !model.inPip) {
                val nextEpisode = marker.type == "credits" && next != null && autoplay
                Text(if (marker.type == "intro") "Skip intro" else if (nextEpisode) "Next episode" else "Skip credits", color = t.onAccent, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(t.accent).clickable { if (nextEpisode) onNext() else model.seek(marker.endMs / 1000.0) }
                        .padding(horizontal = 18.dp, vertical = 11.dp))
            }
        }

        PlayerDialogs(model, findingSubs) { findingSubs = false }

        model.error?.let { message ->
            Column(Modifier.align(Alignment.Center).widthIn(max = 420.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.85f)).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(message, color = Color.White, textAlign = TextAlign.Center)
                PrimaryButton("Close") { onClose() }
            }
        }
    }
}

@Composable
private fun PlayerDialogs(model: PlayerModel, findingSubs: Boolean, onDone: () -> Unit) {
    if (findingSubs) SubtitleSearchDialog(model, onDone)
}

private fun scalingLabel(mode: String) = when (mode) { "fill" -> "Fill"; "stretch" -> "Stretch"; else -> "Fit" }

private fun formatSpeed(s: Double) = if (s % 1.0 == 0.0) "${s.toInt()}" else "$s"

@Composable
internal fun RoundIcon(icon: @Composable () -> Unit, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onClick), contentAlignment = Alignment.Center) { icon() }
}

private fun togetherSummary(w: WatchTogetherSession): String = when (val r = w.role) {
    WatchTogetherSession.Role.Hosting -> if (w.people.isEmpty()) "Watch Together · waiting for others" else "Watching with " + w.people.joinToString(", ")
    is WatchTogetherSession.Role.Joined -> "Watching with ${r.host}"
    WatchTogetherSession.Role.Off -> ""
}

/** Host or end Watch Together. Joining is on Home, so a guest opens what the host plays. */
@Composable
private fun TogetherMenu(model: PlayerModel) {
    val context = LocalContext.current
    val together = WatchTogether.get(context)
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(model) { together.attach(model) }
    DisposableEffect(model) { onDispose { together.detach(model) } }
    Box {
        RoundIcon({ Icon(SiphonIcons.People, "Watch together", tint = if (together.isActive) LocalSiphon.current.accent else Color.White) }) { open = true }
        DropdownMenu(open, { open = false }) {
            when (val r = together.role) {
                WatchTogetherSession.Role.Off -> {
                    DropdownMenuItem(text = { Text("Watch together") }, onClick = { open = false; together.startHosting(context, model) })
                    Text("Others on this network open Watch Together in Siphon and join. Everyone needs this title downloaded or the server in reach.",
                        fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 260.dp))
                }
                WatchTogetherSession.Role.Hosting -> {
                    if (together.people.isEmpty()) Text("Waiting for others to join", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    together.people.forEach { Text(it, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                    DropdownMenuItem(text = { Text("End Watch Together") }, onClick = { open = false; together.stop() })
                }
                is WatchTogetherSession.Role.Joined -> {
                    Text("Following ${r.host}", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    DropdownMenuItem(text = { Text("Leave") }, onClick = { open = false; together.stop() })
                }
            }
        }
    }
}

@Composable
private fun TrackMenu(model: PlayerModel, stream: StreamControls?, onFindSubtitles: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIcon({ Icon(SiphonIcons.Subtitles, "Audio, subtitles and quality", tint = Color.White) }) { open = true }
        DropdownMenu(open, { open = false }) {
            if (stream != null) {
                Text("Quality · ${stream.detail}", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 280.dp))
                com.au12.siphon.core.Spec.streaming.forEach { q ->
                    DropdownMenuItem(text = { Text((if (q.id == stream.quality) "✓ " else "") + q.name) },
                        onClick = { open = false; if (q.id != stream.quality) stream.change(q.id) })
                }
                HorizontalDivider()
            }
            if (model.audio.isNotEmpty()) {
                Text("Audio", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                model.audio.forEach { a -> DropdownMenuItem(text = { Text((if (a.selected) "✓ " else "") + a.title) }, onClick = { open = false; model.selectAudio(a.id) }) }
                HorizontalDivider()
            }
            Text("Subtitles", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            DropdownMenuItem(text = { Text((if (model.subs.none { it.selected }) "✓ " else "") + "Off") }, onClick = { open = false; model.selectSubtitle(null) })
            model.subs.forEach { s -> DropdownMenuItem(text = { Text((if (s.selected) "✓ " else "") + s.title) }, onClick = { open = false; model.selectSubtitle(s.id) }) }
            HorizontalDivider()
            Text("Subtitle timing · %+.1f s".format(java.util.Locale.US, model.subtitleDelayMs / 1000.0), fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            DropdownMenuItem(text = { Text("Earlier by 0.5 s") }, onClick = { model.setSubtitleDelay(model.subtitleDelayMs - 500) })
            DropdownMenuItem(text = { Text("Earlier by 0.1 s") }, onClick = { model.setSubtitleDelay(model.subtitleDelayMs - 100) })
            DropdownMenuItem(text = { Text("Later by 0.1 s") }, onClick = { model.setSubtitleDelay(model.subtitleDelayMs + 100) })
            DropdownMenuItem(text = { Text("Later by 0.5 s") }, onClick = { model.setSubtitleDelay(model.subtitleDelayMs + 500) })
            if (model.subtitleDelayMs != 0) DropdownMenuItem(text = { Text("Reset timing") }, onClick = { model.setSubtitleDelay(0) })
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Find subtitles…") }, onClick = { open = false; onFindSubtitles() })
            if (model.engine == "native" && model.overlayCues == null && model.subtitleDelayMs != 0) {
                Text("Timing applies to subtitle files; mpv also shifts subtitles inside the file.", fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 260.dp))
            }
        }
    }
}
