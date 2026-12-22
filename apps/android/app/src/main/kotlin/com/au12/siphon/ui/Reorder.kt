package com.au12.siphon.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/**
 * Rows put in order by dragging their handle: with a finger or a mouse, or with the arrow keys on a focused handle.
 * One move is saved on release, and the list scrolls when a row is held near its top or bottom. Rows have a fixed height.
 */
@Composable
fun <T> ReorderableRows(items: List<T>, idOf: (T) -> String, rowHeight: Dp, list: LazyListState, onMove: (Int, Int) -> Unit,
                        row: @Composable (item: T, lifted: Boolean, handle: @Composable () -> Unit) -> Unit) {
    val t = LocalSiphon.current
    val haptics = LocalHapticFeedback.current
    val px = with(LocalDensity.current) { rowHeight.toPx() }
    val edge = with(LocalDensity.current) { 130.dp.toPx() }
    val height = LocalView.current.height
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var top by remember { mutableFloatStateOf(0f) }
    val from = items.indexOfFirst { idOf(it) == dragging }
    val target = if (from >= 0) (from + (offset / px).roundToInt()).coerceIn(0, items.lastIndex) else -1
    val now by rememberUpdatedState(items)

    LaunchedEffect(dragging) {
        while (dragging != null) {
            withFrameNanos {}
            val at = now.indexOfFirst { idOf(it) == dragging }
            if (at < 0) break
            val y = top + (at + 0.5f) * px + offset
            val speed = when {
                y < edge -> -(edge - y) / 8
                y > height - edge -> (y - (height - edge)) / 8
                else -> 0f
            }
            // The rows move under the finger, so the lifted one makes up for it.
            if (speed != 0f) offset += list.scrollBy(speed)
        }
    }

    Column(Modifier.onGloballyPositioned { top = it.positionInRoot().y }) {
        items.forEachIndexed { index, item ->
            val id = idOf(item)
            key(id) {
                val lifted = dragging == id
                val shift = when {
                    from < 0 || lifted -> 0f
                    index in (from + 1)..target -> -px
                    index in target until from -> px
                    else -> 0f
                }
                Box(Modifier.zIndex(if (lifted) 1f else 0f).height(rowHeight).fillMaxWidth().offset { IntOffset(0, (if (lifted) offset else shift).roundToInt()) }) {
                    row(item, lifted) {
                        Box(Modifier.size(44.dp).pointerInput(id) {
                            detectDragGestures(
                                onDragStart = { dragging = id; offset = 0f; haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onDragEnd = {
                                    val f = now.indexOfFirst { idOf(it) == id }
                                    val to = (f + (offset / px).roundToInt()).coerceIn(0, now.lastIndex)
                                    dragging = null; offset = 0f
                                    if (f >= 0 && to != f) onMove(f, to)
                                },
                                onDragCancel = { dragging = null; offset = 0f },
                                onDrag = { change, amount -> change.consume(); offset += amount.y })
                        }.onKeyEvent { e ->
                            val to = index + when (e.key) { Key.DirectionUp -> -1; Key.DirectionDown -> 1; else -> return@onKeyEvent false }
                            if (e.type == KeyEventType.KeyDown && to in items.indices) onMove(index, to)
                            true
                        }.focusable().semantics {
                            contentDescription = "Drag to reorder"
                            // For screen readers, where dragging isn't possible.
                            customActions = listOfNotNull(
                                if (index > 0) CustomAccessibilityAction("Play earlier") { onMove(index, index - 1); true } else null,
                                if (index < items.lastIndex) CustomAccessibilityAction("Play later") { onMove(index, index + 1); true } else null)
                        }, contentAlignment = Alignment.Center) { Icon(SiphonIcons.Drag, null, tint = if (lifted) t.accent else t.text3) }
                    }
                }
            }
        }
    }
}
