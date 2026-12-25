package com.au12.siphon.ui

import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.au12.siphon.core.Marker
import com.au12.siphon.core.PlayerRules
import com.au12.siphon.player.SleepTimer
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
fun PlayerScreen(model: PlayerModel, next: UpNext?, stream: StreamControls? = null, onClose: () -> Unit, onNext: () -> Unit, onPip: () -> Unit,
                 /** The same title in this or the other player ("native" or "mpv"), from where it is. */
                 onReopen: (String) -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val prefs = SiphonApp.instance.prefs
    val together = WatchTogether.get(context)
    val autoplaySetting by prefs.autoplayNext.collectAsState()
    val queued by com.au12.siphon.player.PlayQueue.items.collectAsState()
    // The play queue always moves on; otherwise Settings decides whether the next episode plays by itself.
    val autoplay = autoplaySetting || queued.isNotEmpty()
    val skipButtons by prefs.showSkipButtons.collectAsState()
    val goOn by rememberUpdatedState(onNext)
    var controls by remember { mutableStateOf(true) }
    var poked by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var stayedHere by remember { mutableStateOf(false) }
    var findingSubs by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    /** Controls locked against stray touches; a tap shows the button that unlocks them. */
    var locked by remember { mutableStateOf(false) }
    /** How many menus are open: the controls stay for them. */
    var menus by remember { mutableIntStateOf(0) }
    var level by remember { mutableStateOf<Level?>(null) }
    fun poke() { controls = true; poked = System.currentTimeMillis() }

    // A guest in Watch Together goes where the host goes.
    val following = together.role is WatchTogetherSession.Role.Joined
    // Credits lead on to the next title when there is one and playing goes on by itself.
    val goesToNext = next != null && autoplay && !following && SleepTimer.mode != SleepTimer.Mode.EndOfTitle
    fun skip(marker: Marker) { if (marker.type == "credits" && goesToNext) goOn() else model.seek(marker.endMs / 1000.0) }

    // Here rather than in the controls, which come and go: Watch Together follows the player as long as it's open.
    DisposableEffect(model) {
        together.attach(model)
        onDispose { together.detach(model) }
    }
    SideEffect { model.remote.onNext = if (next != null) ({ goOn() }) else null }
    LaunchedEffect(poked, model.paused, scrub == null, menus) {
        delay(3500)
        if (!model.paused && scrub == null && menus == 0) controls = false
    }
    LaunchedEffect(level) { if (level != null) { delay(900); level = null } }
    // The title is over: the next one after a countdown, unless the sleep timer waited for this or the person cancels.
    LaunchedEffect(model.ended) {
        countdown = null
        stayedHere = false
        if (!model.ended || SleepTimer.titleEnded() || next == null || !autoplay || following) return@LaunchedEffect
        for (n in 5 downTo 1) {
            countdown = n
            delay(1000)
            if (stayedHere) return@LaunchedEffect
        }
        countdown = null
        goOn()
    }
    LaunchedEffect(model.currentMarker) {
        val m = model.currentMarker ?: return@LaunchedEffect
        val wanted = if (m.type == "intro") prefs.autoSkipIntro.value else prefs.autoSkipCredits.value
        if (wanted && !following && model.shouldSkipByItself(m)) skip(m)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()
            .playerGestures(model, enabled = { !locked && !model.inPip }, onLevel = { level = it })
            .pointerInput(model) {
                detectTapGestures(
                    onPress = { tryAwaitRelease(); model.holdFast(false) },
                    // Hold a finger down for double speed.
                    onLongPress = { if (!locked) model.holdFast(true) },
                    onTap = { if (controls) controls = false else poke() },
                    onDoubleTap = { o ->
                        when {
                            locked -> poke()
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
        if ((model.buffering || !model.hasPlayed) && !model.paused && model.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)

        val visible = !model.inPip && !locked && model.error == null && (controls || model.paused)
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // On a narrow screen the title gets a line of its own, so the buttons don't squeeze it away.
                    val narrow = maxWidth < 560.dp
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RoundIcon({ Icon(Icons.Filled.Close, "Close", tint = Color.White) }, onClose)
                            if (narrow) Spacer(Modifier.weight(1f)) else Titles(model, together, Modifier.weight(1f).padding(start = 4.dp))
                            RoundIcon({ Icon(SiphonIcons.Pip, "Picture in picture", tint = Color.White) }, onPip)
                            TogetherMenu(model) { menus += it }
                            TrackMenu(model, stream, { menus += it }, onFindSubtitles = { findingSubs = true })
                            MoreMenu(model, { menus += it }, onReopen, onInfo = { showInfo = !showInfo }, onLock = { locked = true; poke() })
                        }
                        if (narrow) Titles(model, together, Modifier.padding(horizontal = 4.dp))
                    }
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
                    Timeline(model, scrub) { scrub = it; poke() }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Clock(model, scrub, remaining = false)
                        Spacer(Modifier.weight(1f))
                        PlayerMenu("${formatSpeed(model.speed)}×", { menus += it }) { close ->
                            (if (model.engine == "native") listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)
                             else listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0)).forEach { s ->
                                Choice("${formatSpeed(s)}×", s == model.speed) { close(); model.changeSpeed(s) }
                            }
                        }
                        PlayerMenu(scalingLabel(model.scaling), { menus += it }) { close ->
                            listOf("fit" to "The whole picture, with black bars", "fill" to "Fills the screen, trimming the edges",
                                "stretch" to "Fills the screen, changing the shape").forEach { (k, detail) ->
                                DropdownMenuItem(text = {
                                    Column {
                                        Text((if (k == model.scaling) "✓ " else "") + scalingLabel(k))
                                        Text(detail, fontSize = 12.sp, color = t.text3)
                                    }
                                }, onClick = { close(); model.changeScaling(k) })
                            }
                        }
                        if (model.chapters.size > 1) {
                            PlayerMenu("Chapters", { menus += it }) { close ->
                                val here = remember { PlayerRules.chapter(model.chapters, (model.now * 1000).toLong()) }
                                model.chapters.forEachIndexed { i, c ->
                                    Choice("${PlayerRules.chapterTitle(c, i)} · ${Format.clock(c.startMs / 1000.0)}", i == here) { close(); model.seek(c.startMs / 1000.0) }
                                }
                            }
                        }
                        if (next != null) {
                            IconButton(onClick = onNext, modifier = Modifier.size(38.dp)) {
                                Icon(SiphonIcons.SkipNext, "Next: ${listOfNotNull(next.label, next.title).joinToString(" · ")}", tint = Color.White, modifier = Modifier.size(24.dp))
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Clock(model, scrub, remaining = true)
                    }
                }
            }
        }

        val marker = model.currentMarker
        if (!locked && !model.inPip) Box(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(end = 24.dp, bottom = if (visible) 110.dp else 40.dp)) {
            val c = countdown
            if (c != null && next != null) {
                Column(Modifier.width(300.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Up next · $c", color = t.accentLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(next.label, next.title).joinToString(" · "), color = Color.White, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Play now", Modifier.weight(1f)) { countdown = null; stayedHere = true; onNext() }
                        SecondaryButton("Cancel") { countdown = null; stayedHere = true }
                    }
                }
            } else if (skipButtons && marker != null && model.error == null && !model.ended) {
                Text(if (marker.type == "intro") "Skip intro" else if (goesToNext) "Next episode" else "Skip credits", color = t.onAccent, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(t.accent).clickable { skip(marker) }
                        .padding(horizontal = 18.dp, vertical = 11.dp))
            }
        }

        if (model.holdingFast) Badge("2×", Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 20.dp))
        level?.let { l ->
            Badge("${if (l.brightness) "Brightness" else "Volume"} ${(l.value * 100).toInt()} %", Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 20.dp))
        }
        if (locked && controls && !model.inPip) {
            PrimaryButton("Unlock the controls", Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 40.dp), wide = false) { locked = false; poke() }
        }
        if (showInfo && !model.inPip) PlaybackInfo(model, Modifier.align(Alignment.Center)) { showInfo = false }

        PlayerDialogs(model, findingSubs) { findingSubs = false }

        model.error?.let { message ->
            Column(Modifier.align(Alignment.Center).widthIn(max = 420.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.85f)).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(message, color = Color.White, textAlign = TextAlign.Center)
                PrimaryButton("Try again") { onReopen(model.engine) }
                model.otherEngine?.let { other -> SecondaryButton(if (other == "mpv") "Try mpv" else "Try the built-in player") { onReopen(other) } }
                SecondaryButton("Close") { onClose() }
            }
        }
    }
}

/** Brightness or volume while a finger slides up or down, 0 to 1. */
private data class Level(val brightness: Boolean, val value: Float)

/**
 * Slide up or down on the left half for brightness (this window's, so it's back to normal afterwards) and on the right
 * half for volume; pinch out to fill the screen and in to see the whole picture, as in Plex.
 */
@Composable
private fun Modifier.playerGestures(model: PlayerModel, enabled: () -> Boolean, onLevel: (Level) -> Unit): Modifier {
    val context = LocalContext.current
    val window = (context as? android.app.Activity)?.window
    val sound = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager }
    return this
        .pointerInput(model) {
            var from: Level? = null
            detectVerticalDragGestures(
                onDragStart = { o ->
                    // The edges belong to the system: its bars slide in from there.
                    val edge = 48.dp.toPx()
                    from = if (!enabled() || o.y < edge || o.y > size.height - edge) null
                    else if (o.x < size.width / 2) {
                        val set = window?.attributes?.screenBrightness ?: -1f
                        Level(true, if (set >= 0) set else runCatching {
                            android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
                        }.getOrDefault(0.5f))
                    } else Level(false, sound.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / sound.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).toFloat())
                },
                onVerticalDrag = { _, dy ->
                    from?.let { l ->
                        val now = l.copy(value = (l.value - dy / (size.height * 0.7f)).coerceIn(0f, 1f))
                        from = now
                        if (now.brightness) window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = maxOf(0.01f, now.value) } }
                        else runCatching {
                            sound.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(now.value * sound.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)), 0)
                        }
                        onLevel(now)
                    }
                })
        }
        .pointerInput(model) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var zoom = 1f
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.count { it.pressed } > 1) {
                        zoom *= event.calculateZoom()
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
                if (enabled()) {
                    if (zoom > 1.12f && model.scaling == "fit") model.changeScaling("fill")
                    else if (zoom < 0.9f && model.scaling != "fit") model.changeScaling("fit")
                }
            }
        }
}

@Composable
private fun Badge(text: String, modifier: Modifier) =
    Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp,
        modifier = modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 8.dp))

@Composable
private fun Titles(model: PlayerModel, together: WatchTogetherSession, modifier: Modifier) {
    val t = LocalSiphon.current
    val item = model.item
    Column(modifier) {
        Text(if (item.isEpisode) item.showTitle ?: item.title else item.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.isEpisode) Text(listOfNotNull(item.episodeLabel, item.title).joinToString(" · "), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (together.isActive) Text(togetherSummary(together), color = t.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        when (SleepTimer.mode) {
            SleepTimer.Mode.Off -> null
            SleepTimer.Mode.EndOfTitle -> "Stops when this ends"
            is SleepTimer.Mode.Minutes -> SleepTimer.endsAt?.let { "Stops at ${android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(it))}" }
        }?.let { Text(it, color = t.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    }
}

/** The part of the controls that redraws as the picture plays, kept to itself. */
@Composable
private fun Clock(model: PlayerModel, scrub: Float?, remaining: Boolean) {
    val at = scrub?.toDouble() ?: model.position
    Text(if (remaining) "-" + Format.clock(maxOf(0.0, model.duration - at)) else Format.clock(at), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
}

/** The timeline: chapter marks on it, and the picture and chapter at the finger while dragging. */
@Composable
private fun Timeline(model: PlayerModel, scrub: Float?, onScrub: (Float?) -> Unit) {
    val t = LocalSiphon.current
    val length = maxOf(1f, model.duration.toFloat())
    var picture by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(scrub?.toInt()) {
        if (scrub == null) picture = null
        else model.previews.picture((scrub * 1000).toLong())?.let { picture = it }
    }
    BoxWithConstraints {
        val width = maxWidth
        val thumb = 10.dp
        fun x(seconds: Float) = thumb + (width - thumb * 2) * (seconds / length).coerceIn(0f, 1f)
        val dropped by rememberUpdatedState(scrub)
        Slider(value = (scrub ?: model.position.toFloat()).coerceIn(0f, length), onValueChange = onScrub,
            onValueChangeFinished = { dropped?.let { model.seek(it.toDouble()) }; onScrub(null) },
            valueRange = 0f..length, modifier = Modifier.semantics { contentDescription = "Timeline" },
            colors = SliderDefaults.colors(thumbColor = t.accent, activeTrackColor = t.accent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)))
        if (model.chapters.size > 1) model.chapters.filter { it.startMs > 0 }.forEach { c ->
            Box(Modifier.align(Alignment.CenterStart).offset(x = x(c.startMs / 1000f) - 1.dp).size(2.dp, 10.dp).background(Color.White.copy(alpha = 0.75f)))
        }
        if (scrub != null) {
            val w = 176.dp
            val chapter = if (model.chapters.size > 1) PlayerRules.chapter(model.chapters, (scrub * 1000).toLong()) else null
            Column(Modifier.align(Alignment.TopStart).offset(x = (x(scrub) - w / 2).coerceIn(0.dp, maxOf(0.dp, width - w)))
                // Above the timeline, without taking room in the layout.
                .layout { m, c -> val p = m.measure(c.copy(minHeight = 0, maxHeight = Constraints.Infinity)); layout(p.width, 0) { p.place(0, -p.height - 4.dp.roundToPx()) } }
                .width(w), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.FillWidth) }
                Text(Format.clock(scrub.toDouble()), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (chapter != null) Text(PlayerRules.chapterTitle(model.chapters[chapter], chapter), color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A word under the timeline that opens a menu. [onOpen] gets +1 when it opens and -1 when it closes. */
@Composable
private fun PlayerMenu(label: String, onOpen: (Int) -> Unit, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { open = true }.padding(horizontal = 8.dp, vertical = 10.dp))
        DropdownMenu(open, { open = false }) { WhileOpen(onOpen); content { open = false } }
    }
}

/** Counts an open menu, so the controls it hangs from don't fade away under it. */
@Composable
private fun WhileOpen(onOpen: (Int) -> Unit) {
    DisposableEffect(Unit) {
        onOpen(1)
        onDispose { onOpen(-1) }
    }
}

@Composable
private fun Choice(text: String, on: Boolean, onClick: () -> Unit) = DropdownMenuItem(text = { Text((if (on) "✓ " else "") + text) }, onClick = onClick)

@Composable
private fun Timing(title: String, ms: Int, set: (Int) -> Unit) {
    PlayerMenuTitle("$title · %+.1f s".format(java.util.Locale.US, ms / 1000.0))
    Row(Modifier.padding(horizontal = 8.dp)) {
        listOf(-500 to "−0.5", -100 to "−0.1", 100 to "+0.1", 500 to "+0.5").forEach { (d, label) ->
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { set(ms + d) }.padding(horizontal = 10.dp, vertical = 12.dp))
        }
    }
    if (ms != 0) DropdownMenuItem(text = { Text("Reset timing") }, onClick = { set(0) })
}

@Composable
private fun PlayerMenuTitle(text: String) = Text(text, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 280.dp))

/** Sleep timer, the other player, playback info and the lock. */
@Composable
private fun MoreMenu(model: PlayerModel, onOpen: (Int) -> Unit, onReopen: (String) -> Unit, onInfo: () -> Unit, onLock: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIcon({ Icon(Icons.Filled.MoreVert, "More", tint = if (SleepTimer.mode != SleepTimer.Mode.Off) LocalSiphon.current.accent else Color.White) }) { open = true }
        DropdownMenu(open, { open = false }) {
            WhileOpen(onOpen)
            model.otherEngine?.let { other ->
                DropdownMenuItem(text = { Text(if (other == "mpv") "Switch to mpv" else "Switch to the built-in player") }, onClick = { open = false; onReopen(other) })
            }
            DropdownMenuItem(text = { Text("Playback info") }, onClick = { open = false; onInfo() })
            DropdownMenuItem(text = { Text("Lock the controls") }, onClick = { open = false; onLock() })
            HorizontalDivider()
            PlayerMenuTitle("Sleep timer")
            Choice("Off", SleepTimer.mode == SleepTimer.Mode.Off) { open = false; SleepTimer.set(SleepTimer.Mode.Off) }
            SleepTimer.choices.forEach { n -> Choice("$n minutes", SleepTimer.mode == SleepTimer.Mode.Minutes(n)) { open = false; SleepTimer.set(SleepTimer.Mode.Minutes(n)) } }
            Choice("When this ends", SleepTimer.mode == SleepTimer.Mode.EndOfTitle) { open = false; SleepTimer.set(SleepTimer.Mode.EndOfTitle) }
        }
    }
}

/** What's playing and how: the file, the player, the decoder, the connection. */
@Composable
private fun PlaybackInfo(model: PlayerModel, modifier: Modifier, onClose: () -> Unit) {
    var facts by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(model) { while (true) { facts = model.facts(); delay(1000) } }
    Column(modifier.widthIn(max = 380.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.8f)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Playback info", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) { Icon(Icons.Filled.Close, "Close playback info", tint = Color.White, modifier = Modifier.size(18.dp)) }
        }
        facts.forEach { (name, value) ->
            Row {
                Text(name, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, modifier = Modifier.width(110.dp))
                Text(value, color = Color.White, fontSize = 13.sp)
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
private fun TogetherMenu(model: PlayerModel, onOpen: (Int) -> Unit) {
    val context = LocalContext.current
    val together = WatchTogether.get(context)
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIcon({ Icon(SiphonIcons.People, "Watch together", tint = if (together.isActive) LocalSiphon.current.accent else Color.White) }) { open = true }
        DropdownMenu(open, { open = false }) {
            WhileOpen(onOpen)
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
private fun TrackMenu(model: PlayerModel, stream: StreamControls?, onOpen: (Int) -> Unit, onFindSubtitles: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIcon({ Icon(SiphonIcons.Subtitles, "Audio, subtitles and quality", tint = Color.White) }) { open = true }
        DropdownMenu(open, { open = false }) {
            WhileOpen(onOpen)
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
            Timing("Subtitle timing", model.subtitleDelayMs, model::setSubtitleDelay)
            if (model.engine == "mpv") Timing("Sound timing", model.audioDelayMs, model::setAudioDelay)
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Find subtitles…") }, onClick = { open = false; onFindSubtitles() })
            if (model.engine == "native" && model.overlayCues == null && model.subtitleDelayMs != 0) {
                Text("Timing applies to subtitle files; mpv also shifts subtitles inside the file.", fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 260.dp))
            }
        }
    }
}
