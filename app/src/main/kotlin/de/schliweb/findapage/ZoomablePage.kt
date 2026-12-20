// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A page as wide as the screen, without its empty margins. It moves up
 * and down, and grows with two fingers or two taps. Sideways movements are
 * left to the parent until it has grown. Once it rests, what is to be seen
 * of it is drawn anew by [sharpen], which gets that part of the page and
 * its size in pixels, if the picture would be stretched.
 *
 * The buttons over it cover [above] and [below]: its ends can be moved out
 * from under them, and the mark number [current] is brought between them.
 */
@Composable
fun ZoomablePage(
    page: PdfPages.Page,
    description: String,
    sharpen: suspend (part: RectF, width: Int, height: Int) -> Bitmap?,
    modifier: Modifier = Modifier,
    current: Int? = null,
    above: Dp = 0.dp,
    below: Dp = 0.dp,
    onGrown: (Boolean) -> Unit = {},
    onTap: () -> Unit = {},
) {
    var screen by remember { mutableStateOf(Size.Zero) }
    /** 1 is the width of the screen. */
    var zoom by remember(page) { mutableFloatStateOf(1f) }
    /** The page's upper left corner on the screen; held in by [placed]. */
    var corner by remember(page) { mutableStateOf(Offset(0f, Float.MAX_VALUE)) }
    var sharp by remember(page) { mutableStateOf<Pair<RectF, Bitmap>?>(null) }
    var seenBefore by remember(page) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var gliding by remember(page) { mutableStateOf<Job?>(null) }
    val top = with(LocalDensity.current) { above.toPx() }
    val bottom = with(LocalDensity.current) { below.toPx() }
    val tapped by rememberUpdatedState(onTap)

    fun home() = screen.width / (page.bitmap.width * (page.right - page.left))
    fun least() = minOf(1f, (screen.height - top - bottom) / page.bitmap.height / home(), screen.width / page.bitmap.width / home())

    fun placed(corner: Offset, zoom: Float): Rect {
        val size = Size(page.bitmap.width * home() * zoom, page.bitmap.height * home() * zoom)
        val x = when {
            size.width <= screen.width -> (screen.width - size.width) / 2
            zoom <= 1f -> (screen.width / 2 - (page.left + page.right) / 2 * size.width).coerceIn(screen.width - size.width, 0f)
            else -> corner.x.coerceIn(screen.width - size.width, 0f)
        }
        val room = screen.height - top - bottom
        val y = if (size.height <= room) top + (room - size.height) / 2 else corner.y.coerceIn(screen.height - bottom - size.height, top)
        return Rect(Offset(x, y), size)
    }

    /** What is under [at] stays there. */
    fun zoomBy(factor: Float, at: Offset, moved: Offset = Offset.Zero) {
        val before = placed(corner, zoom)
        val next = (zoom * factor).coerceIn(least(), MAX_ZOOM)
        val real = next / zoom
        zoom = next
        corner = placed(at - (at - before.topLeft) * real + moved, next).topLeft
        onGrown(zoom > GROWN)
    }

    LaunchedEffect(page, current, screen) {
        val mark = current?.let(page.marks::getOrNull)?.firstOrNull()
        if (screen.isEmpty() || mark == null) return@LaunchedEffect
        gliding?.cancel()
        val all = placed(corner, zoom)
        val x = all.left + mark.centerX() * all.width
        val y = all.top + mark.centerY() * all.height
        val margin = (screen.height - top - bottom) * EDGE
        val moved = Offset(
            if (x < screen.width * EDGE || x > screen.width * (1 - EDGE)) screen.width / 2 - x else 0f,
            if (y < top + margin || y > screen.height - bottom - margin) top + (screen.height - top - bottom) / 2 - y else 0f,
        )
        val target = placed(all.topLeft + moved, zoom).topLeft
        if (seenBefore) Animatable(all.topLeft, Offset.VectorConverter).animateTo(target) { corner = value } else corner = target
        seenBefore = true
    }

    LaunchedEffect(page, zoom, corner, screen) {
        if (screen.isEmpty() || home() * zoom < SHARP_FROM) {
            sharp = null
            return@LaunchedEffect
        }
        delay(RESTS_AFTER_MS)
        val all = placed(corner, zoom)
        val seen = all.intersect(Rect(Offset.Zero, screen))
        if (seen.isEmpty) return@LaunchedEffect
        val part = RectF(
            (seen.left - all.left) / all.width, (seen.top - all.top) / all.height,
            (seen.right - all.left) / all.width, (seen.bottom - all.top) / all.height,
        )
        sharpen(part, seen.width.roundToInt().coerceAtLeast(1), seen.height.roundToInt().coerceAtLeast(1))?.let { sharp = part to it }
    }

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { screen = it.toSize() }
            .semantics { contentDescription = description }
            .pointerInput(page, top, bottom) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    gliding?.cancel()
                    val speed = VelocityTracker()
                    speed.addPointerInputChange(down)
                    var way = Offset.Zero
                    var mine = false
                    var fingers = 1
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        if (!mine && event.changes.any { it.isConsumed }) return@awaitEachGesture
                        val pressed = event.changes.count { it.pressed }
                        fingers = maxOf(fingers, pressed)
                        val pan = event.calculatePan()
                        way += pan
                        if (!mine) {
                            val far = way.getDistance() > viewConfiguration.touchSlop
                            mine = pressed > 1 || far && (zoom > GROWN || abs(way.y) > abs(way.x))
                            // Sideways: the parent turns the page.
                            if (far && !mine) return@awaitEachGesture
                        }
                        if (mine) {
                            event.changes.firstOrNull { it.id == down.id }?.let(speed::addPointerInputChange)
                            zoomBy(event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it != Offset.Unspecified } ?: down.position, pan)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                    if (mine && fingers == 1) {
                        val velocity = speed.calculateVelocity()
                        gliding = scope.launch {
                            Animatable(corner, Offset.VectorConverter).animateDecay(Offset(velocity.x, velocity.y), exponentialDecay(GLIDE)) {
                                corner = placed(value, zoom).topLeft
                            }
                        }
                    }
                }
            }
            .pointerInput(page, top, bottom) {
                detectTapGestures(onTap = { tapped() }, onDoubleTap = { zoomBy(if (zoom > 1.1f) 1 / zoom else TAP_ZOOM / zoom, it) })
            },
    ) {
        if (screen.isEmpty()) return@Canvas
        val all = placed(corner, zoom)
        fun on(part: RectF) = Rect(
            all.left + part.left * all.width, all.top + part.top * all.height,
            all.left + part.right * all.width, all.top + part.bottom * all.height,
        )
        picture(page.bitmap, all)
        sharp?.let { (part, bitmap) -> picture(bitmap, on(part)) }
        for ((i, mark) in page.marks.withIndex()) for (part in mark) {
            on(part).let { drawRect(if (i == current) CURRENT else MARK, it.topLeft, it.size, blendMode = BlendMode.Multiply) }
        }
    }
}

private fun DrawScope.picture(bitmap: Bitmap, to: Rect) = drawImage(
    bitmap.asImageBitmap(),
    dstOffset = IntOffset(to.left.roundToInt(), to.top.roundToInt()),
    dstSize = IntSize(to.width.roundToInt(), to.height.roundToInt()),
)

private val MARK = Color(0xFFFFE27A)
private val CURRENT = Color(0xFFFF9F2E)
private const val MAX_ZOOM = 10f
private const val TAP_ZOOM = 2.5f
private const val GROWN = 1.02f
private const val SHARP_FROM = 1.15f
private const val RESTS_AFTER_MS = 150L
private const val GLIDE = 1.5f

/** A mark nearer to the edge than this part of the screen is moved to the middle. */
private const val EDGE = 0.08f
