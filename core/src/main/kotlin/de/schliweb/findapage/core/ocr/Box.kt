// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr


/** An axis-aligned rectangle in page pixels; [right] and [bottom] are exclusive. */
data class Box(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2
    val centerY: Double get() = (top + bottom) / 2
}

/** The bounding box of [corners]. */
fun Quad.bounds(): Box {
    val c = corners
    return Box(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
}

/**
 * The bounding box of the strip from [uStart] to [uEnd] along this quad's
 * reading direction (top-left to top-right), both in [0, 1].
 */
fun Quad.strip(uStart: Double, uEnd: Double): Box {
    val a = uStart.coerceIn(0.0, 1.0)
    val b = uEnd.coerceIn(0.0, 1.0)
    fun along(p: Point, q: Point, u: Double) = Point(p.x + u * (q.x - p.x), p.y + u * (q.y - p.y))
    val pts = listOf(along(topLeft, topRight, a), along(topLeft, topRight, b), along(bottomLeft, bottomRight, a), along(bottomLeft, bottomRight, b))
    return Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

/**
 * A detected text region (a line or a piece of one) as a rectangle that
 * may be slightly rotated, corners in reading order; with the detector's
 * mean probability.
 */
data class TextBox(val quad: Quad, val score: Double) {
    val bounds: Box get() = quad.bounds()
}

/** One recognised word, its box on the page, its confidence in [0, 1]. */
data class OcrWord(val text: String, val box: Box, val confidence: Float)

/** Words of one text line, left to right. */
data class OcrLine(val words: List<OcrWord>)
