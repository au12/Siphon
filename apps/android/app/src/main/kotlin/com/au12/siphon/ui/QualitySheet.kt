package com.au12.siphon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.siphon.AppLog
import com.au12.siphon.DeviceInfo
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadPlan
import com.au12.siphon.core.Format
import com.au12.siphon.core.Planner
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.Preset
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.Spec
import com.au12.siphon.core.StorageAdd
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Picks a quality for a title or a batch of episodes, with the size and what it will look like, and starts the download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualitySheet(items: List<PlexMetadata>, onDismiss: () -> Unit) {
    val t = LocalSiphon.current
    val context = LocalContext.current
    val app = SiphonApp.instance
    val state by app.session.state.collectAsState()
    var full by remember { mutableStateOf<List<PlexMetadata>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var mediaIndex by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pastLimit by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val caps = remember { DeviceInfo.profile(context) }
    LaunchedEffect(Unit) {
        val c = state.client ?: run { error = "Not connected to your server."; return@LaunchedEffect }
        try {
            val need = items.filter { it.media.firstOrNull()?.parts?.firstOrNull()?.streams.isNullOrEmpty() }
            val byKey = items.associateBy { it.ratingKey }.toMutableMap()
            if (need.isNotEmpty()) c.metadata(need.map { it.ratingKey }).forEach { byKey[it.ratingKey] = it }
            full = items.mapNotNull { byKey[it.ratingKey] }.filter { it.isPlayable }
            if (full.isNullOrEmpty()) error = "Nothing here can be downloaded."
        } catch (e: Exception) { error = "Couldn't read the file details from Plex: ${e.message}" }
    }
    data class Option(val preset: Preset, val plans: List<Triple<PlexMetadata, Int, Pair<SourceMedia, DownloadPlan>>>) {
        val bytes get() = plans.sumOf { it.third.second.bytes }
        val exact get() = plans.all { it.third.second.exact }
        val unavailable get() = plans.any { it.third.second.kind == DownloadPlan.Kind.UNAVAILABLE }
    }
    val options = full?.let { list ->
        Spec.presets.map { p ->
            Option(p, list.mapNotNull { m ->
                val index = if (items.size == 1) mediaIndex ?: m.bestMediaIndex else m.bestMediaIndex
                val source = m.sourceMedia(index) ?: return@mapNotNull null
                Triple(m, index, source to Planner.plan(source, p, caps, state.serverCaps, app.prefs.policy))
            })
        }.let { all ->
            // A quality above the file's own would only download the original again, so it isn't offered twice.
            val original = all.firstOrNull { it.preset.id == "original" }
            all.filter { o -> o === original || original == null || o.plans.any { it.third.second.kind != DownloadPlan.Kind.ORIGINAL } || o.bytes != original.bytes }
        }
    } ?: emptyList()
    val recommended = options.firstOrNull { it.preset.id == "original" && it.plans.all { p -> "plays-as-is" in p.third.second.reasons } }?.preset?.id
        ?: options.firstOrNull { it.preset.id != "original" && !it.unavailable }?.preset?.id ?: "original"
    if (selected == null && options.isNotEmpty()) {
        val pref = app.prefs.defaultPreset.value
        selected = options.firstOrNull { it.preset.id == pref && !it.unavailable }?.preset?.id ?: recommended
    }
    val choice = options.firstOrNull { it.preset.id == selected }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = t.bg) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val first = items.first()
            Text(if (items.size == 1) (if (first.type == "episode") "${first.grandparentTitle ?: ""} · ${first.episodeLabel ?: ""}" else first.title) else "${items.size} episodes",
                style = displayStyle(22), color = t.text)
            if (!state.canConvert) Banner("Converting downloads uses Plex's Downloads feature, which needs Plex Pass on your Plex account. Without it, Siphon downloads the original file, which plays here as long as this device supports it.", "warning")
            error?.let { Banner(it, "error") }
            if (full == null && error == null) CircularProgressIndicator(color = t.accent, modifier = Modifier.align(Alignment.CenterHorizontally))
            val single = full?.singleOrNull()
            if (items.size == 1 && single != null && single.media.size > 1) {
                Text("Version", color = t.text3, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    single.media.forEachIndexed { i, media ->
                        val on = (mediaIndex ?: single.bestMediaIndex) == i
                        Text(listOfNotNull(media.videoResolution, media.videoCodec?.uppercase(), media.parts.firstOrNull()?.size?.let { Format.bytes(it) }).joinToString(" · "),
                            color = if (on) t.onAccent else t.text, fontSize = 13.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) t.accent else t.surface3).clickable { mediaIndex = i }.padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                }
            }
            for (o in options) {
                val on = o.preset.id == selected
                val plan = o.plans.firstOrNull()?.third
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) t.surface3 else t.surface)
                    .border(1.dp, if (on) t.accent.copy(alpha = 0.7f) else t.line, RoundedCornerShape(14.dp))
                    .clickable(enabled = !o.unavailable) { selected = o.preset.id }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (on) t.accent else t.text3, CircleShape), contentAlignment = Alignment.Center) {
                        if (on) Box(Modifier.size(10.dp).clip(CircleShape).background(t.accent))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(o.preset.name, color = t.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            if (o.preset.id == recommended) Pill("Recommended", t.accent)
                            if (plan?.second?.kind == DownloadPlan.Kind.REMUX) Pill("Repackaged")
                            if (plan?.second?.warning == true && !o.unavailable) Pill("May stutter", t.danger)
                        }
                        if (plan != null) Text(if (o.unavailable) "Needs Plex Pass" else Format.detail(plan.second, plan.first), color = t.text2, fontSize = 12.sp, maxLines = 2)
                    }
                    Text(if (o.unavailable) "—" else (if (o.exact) "" else "≈") + Format.bytes(o.bytes), color = if (o.unavailable) t.text3 else t.text, fontWeight = FontWeight.SemiBold)
                }
            }
            choice?.plans?.firstOrNull()?.third?.second?.let { plan ->
                Text(Format.explanation(plan, state.server?.name ?: "your server", null), color = t.text2, fontSize = 13.sp)
            }
            val storage = choice?.let { o -> app.downloads.storagePlan(o.plans.map { com.au12.siphon.core.StorageAdd(it.first.ratingKey, it.third.second.bytes, pastLimit) }, app.rules.playingId) }
            if (choice != null && storage != null) {
                val free = app.downloads.freeBytes()
                val blocked = storage.blocked
                when {
                    blocked != null && blocked.reason == "limit" -> {
                        Text("This goes past your storage limit by ${Format.bytes(blocked.shortBytes)}.", color = t.danger, fontSize = 12.sp)
                        SecondaryButton("Download anyway") { pastLimit = true }
                    }
                    blocked != null -> Text("Needs ${Format.bytes(blocked.shortBytes)} more free space on this device (${Format.bytes(free)} free, ${app.prefs.keepFreeGB.value} GB kept free).",
                        color = t.danger, fontSize = 12.sp)
                    storage.evict.isNotEmpty() -> Text("Makes room by removing ${storage.evict.size} watched episode${if (storage.evict.size == 1) "" else "s"} that Siphon kept downloaded.",
                        color = t.text2, fontSize = 12.sp)
                    else -> Text("${Format.bytes(free)} free on this device.", color = t.text3, fontSize = 12.sp)
                }
            }
            val label = choice?.let { o -> (if (items.size == 1) "Download" else "Download ${o.plans.size}") + if (o.unavailable) "" else " · ${if (o.exact) "" else "≈"}${Format.bytes(o.bytes)}" } ?: "Download"
            PrimaryButton(if (adding) "Adding…" else label, enabled = choice != null && !choice.unavailable && !adding && state.downloadsAllowed && storage?.blocked == null) {
                val o = choice ?: return@PrimaryButton
                val server = state.server ?: return@PrimaryButton
                val plan = storage ?: return@PrimaryButton
                if (plan.blocked != null) return@PrimaryButton
                adding = true
                (context as? MainActivity)?.askForNotifications()
                scope.launch {
                    for (id in plan.evict) {
                        app.downloads.record(id)?.let { AppLog.info("Making room: removing watched ${it.displayTitle}") }
                        app.downloads.remove(id)
                    }
                    for ((m, index, sp) in o.plans) app.downloads.add(m, o.preset.id, sp.second, sp.first, index, server)
                    adding = false
                    onDismiss()
                }
            }
        }
    }
}

