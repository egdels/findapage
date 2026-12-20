// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * A page that fits the screen and grows with two fingers or two taps.
 * Once it rests, what is to be seen of it is drawn anew by [sharpen], which
 * gets that part of the page and its size in pixels: a stretched picture
 * would make small print no easier to read.
 */
@Composable
fun ZoomablePage(
    page: PdfPages.Page,
    description: String,
    sharpen: suspend (part: RectF, width: Int, height: Int) -> Bitmap?,
    modifier: Modifier = Modifier,
) {
    var screen by remember { mutableStateOf(Size.Zero) }
    var zoom by remember(page) { mutableFloatStateOf(1f) }
    /** The page's upper left corner on the screen; held in by [placed]. */
    var corner by remember(page) { mutableStateOf(Offset.Zero) }
    var sharp by remember(page) { mutableStateOf<Pair<RectF, Bitmap>?>(null) }

    fun placed(corner: Offset, zoom: Float): Rect {
        val fit = minOf(screen.width / page.bitmap.width, screen.height / page.bitmap.height) * zoom
        val size = Size(page.bitmap.width * fit, page.bitmap.height * fit)
        fun hold(at: Float, size: Float, room: Float) = if (size <= room) (room - size) / 2 else at.coerceIn(room - size, 0f)
        return Rect(Offset(hold(corner.x, size.width, screen.width), hold(corner.y, size.height, screen.height)), size)
    }

    /** What is under [at] stays there. */
    fun zoomBy(factor: Float, at: Offset, moved: Offset = Offset.Zero) {
        val before = placed(corner, zoom)
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val real = next / zoom
        zoom = next
        corner = placed(at - (at - before.topLeft) * real + moved, next).topLeft
    }

    LaunchedEffect(page, zoom, corner, screen) {
        if (zoom < SHARP_FROM || screen.isEmpty()) {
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
            .pointerInput(page) { detectTransformGestures { at, moved, factor, _ -> zoomBy(factor, at, moved) } }
            .pointerInput(page) {
                detectTapGestures(onDoubleTap = {
                    // A phone on its side: at least as wide as the screen.
                    val wide = screen.width / placed(Offset.Zero, 1f).width
                    zoomBy(if (zoom > 1.1f) 1 / zoom else maxOf(TAP_ZOOM, wide), it)
                })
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
        for (mark in page.marks) on(mark).let { drawRect(MARK, it.topLeft, it.size, blendMode = BlendMode.Multiply) }
    }
}

private fun DrawScope.picture(bitmap: Bitmap, to: Rect) = drawImage(
    bitmap.asImageBitmap(),
    dstOffset = IntOffset(to.left.roundToInt(), to.top.roundToInt()),
    dstSize = IntSize(to.width.roundToInt(), to.height.roundToInt()),
)

private val MARK = Color(0xFFFFE066)
private const val MAX_ZOOM = 10f
private const val TAP_ZOOM = 2.5f
private const val SHARP_FROM = 1.2f
private const val RESTS_AFTER_MS = 150L
