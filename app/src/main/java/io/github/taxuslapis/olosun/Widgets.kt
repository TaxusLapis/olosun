package io.github.taxuslapis.olosun

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The study score at night: flat neutral greys, ink, one red for the playhead.
val Ground = Color(0xFF26282B)
val Bar = Color(0xFF1D1F22)
val Ink = Color(0xFFE8E8E8)
val Dim = Color(0xFFA3A8AD)
val Line = Color(0xFF45494E)
val Faint = Color(0xFF35383D)
val RowLight = Color(0xFF2E3134)
val Accent = Color(0xFFFF6A55)

private val trackColors = listOf(
    Color(0xFF7FA7C4), Color(0xFFF0BB3A), Color(0xFF4CC79A), Color(0xFFC99BE0),
    Color(0xFFF08FB0), Color(0xFF5FC7D6), Color(0xFFB7C76A), Color(0xFFD9A07F),
)

fun trackColor(id: Int) = trackColors[(id - 1).mod(trackColors.size)]

private val corner = RoundedCornerShape(2.dp)

@Composable
fun OlosunTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink, onPrimary = Bar, background = Ground, onBackground = Ink, surface = Bar, onSurface = Ink,
        surfaceVariant = RowLight, onSurfaceVariant = Dim, surfaceContainer = RowLight,
        surfaceContainerHigh = RowLight, surfaceContainerHighest = Faint, outline = Line,
        secondaryContainer = Line, onSecondaryContainer = Ink, error = Accent,
    ),
    shapes = Shapes(corner, corner, corner, corner, corner),
    // text outside a Surface would otherwise be black
    content = { CompositionLocalProvider(LocalContentColor provides Ink, content = content) },
)

/** A square 48dp control with a drawn icon; [inverted] marks the one primary action. */
@Composable
fun IconKey(icon: Int, label: String, enabled: Boolean = true, inverted: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp).clip(corner)
            .background(if (inverted) Ink else RowLight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // dim the icon only: an alpha modifier that comes and goes left the key without its fill
        val tint = if (inverted) Bar else Ink
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = tint.copy(alpha = if (enabled) 1f else 0.35f))
    }
}

/** A text control; filled with ink when [on]. */
@Composable
fun TextKey(
    text: String,
    modifier: Modifier = Modifier,
    on: Boolean = false,
    inset: Dp = 12.dp, // smaller where several keys share a narrow row
    onClick: () -> Unit,
) {
    Box(
        modifier
            .defaultMinSize(48.dp, 48.dp).clip(corner)
            .background(if (on) Ink else Faint) // RowLight is the selected strip itself
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = inset),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (on) Bar else Ink, style = MaterialTheme.typography.titleSmall, maxLines = 1) }
}

/** One finger taps and drags, two fingers scroll and zoom. Positions are pixels inside the element. */
open class Touch {
    open fun tap(at: Offset) {}
    open fun doubleTap(at: Offset) {}
    open fun longPress(at: Offset) {}
    open fun dragStart(at: Offset) {}
    /** [total] is measured from where the finger went down. */
    open fun drag(total: Offset) {}
    open fun dragEnd() {}
    open fun transform(centre: Offset, pan: Offset, zoom: Float) {}
    /** The fingers went up after a [transform]. */
    open fun transformEnd() {}
}

fun Modifier.touch(handler: Touch): Modifier = composed {
    val current by rememberUpdatedState(handler)
    pointerInput(Unit) {
        var lastTap = 0L
        var lastAt = Offset.Zero
        awaitEachGesture {
            val down = awaitFirstDown()
            val at = down.position
            var up: PointerInputChange? = null
            var fingers = 1
            var moved = false
            val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (up == null && fingers == 1 && !moved) {
                    val changes = awaitPointerEvent().changes
                    fingers = changes.count { it.pressed }.coerceAtLeast(1)
                    val first = changes.firstOrNull { it.id == down.id } ?: break
                    if (!first.pressed) up = first
                    else if ((first.position - at).getDistance() > viewConfiguration.touchSlop) {
                        moved = true
                        first.consume() // so a scrolling parent does not take the drag as well
                    }
                }
            }
            val release = up
            when {
                decided == null -> {
                    current.longPress(at)
                    while (true) { // a second finger may still come: that is a transform
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } > 1) {
                            fingers = 2
                            current.transform(event.calculateCentroid(), event.calculatePan(), event.calculateZoom())
                        }
                        event.changes.forEach { it.consume() }
                        if (event.changes.none { it.pressed }) break
                    }
                    if (fingers > 1) current.transformEnd()
                }
                release != null -> {
                    release.consume()
                    val double = release.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis &&
                        (at - lastAt).getDistance() < 4 * viewConfiguration.touchSlop
                    if (double) current.doubleTap(at) else current.tap(at)
                    lastTap = if (double) 0L else release.uptimeMillis
                    lastAt = at
                }
                else -> {
                    var dragging = fingers == 1
                    if (dragging) current.dragStart(at)
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed > 1) {
                            if (dragging) { current.dragEnd(); dragging = false }
                            fingers = 2
                            current.transform(event.calculateCentroid(), event.calculatePan(), event.calculateZoom())
                        } else if (dragging) {
                            event.changes.firstOrNull { it.id == down.id }?.let { current.drag(it.position - at) }
                        }
                        event.changes.forEach { it.consume() }
                    }
                    if (dragging) current.dragEnd()
                    if (fingers > 1) current.transformEnd()
                }
            }
        }
    }
}
