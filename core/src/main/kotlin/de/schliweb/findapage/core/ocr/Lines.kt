// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

import kotlin.math.abs
import kotlin.math.max

/**
 * Groups boxes into visual lines, one rule for the whole layout (MakeACopy's
 * LineGrouping): boxes sorted by vertical anchor join a line while within
 * 0.6 of the taller of the line and the box. The anchor is the vertical
 * centre, except for a box much taller than the median (a drop cap), which
 * counts at the height its top edge starts and with the median height, so
 * it neither lands between two lines nor widens the tolerance.
 */
object Lines {
    private const val TOLERANCE = 0.6
    private const val TALL_FACTOR = 1.5

    /** Index lists into [boxes], lines top to bottom, each left to right. */
    fun group(boxes: List<Box>): List<List<Int>> {
        val n = boxes.size
        if (n == 0) return emptyList()
        val heights = boxes.map { max(1.0, it.height) }
        val median = heights.sorted()[n / 2]
        val tall = TALL_FACTOR * median
        val anchors = DoubleArray(n) { if (heights[it] > tall) boxes[it].top + 0.5 * median else boxes[it].centerY }
        val lineHeights = DoubleArray(n) { if (heights[it] > tall) median else heights[it] }
        val order = (0 until n).sortedWith(compareBy<Int>({ anchors[it] }, { boxes[it].left }, { it }))
        val lines = mutableListOf<MutableList<Int>>()
        var refAnchor = 0.0
        var refHeight = 0.0
        for (i in order) {
            if (lines.isNotEmpty() && abs(anchors[i] - refAnchor) <= TOLERANCE * max(refHeight, lineHeights[i])) {
                lines.last() += i
                refHeight = max(refHeight, lineHeights[i])
            } else {
                lines += mutableListOf(i)
                refAnchor = anchors[i]
                refHeight = lineHeights[i]
            }
        }
        return lines.map { line -> line.sortedWith(compareBy<Int>({ boxes[it].left }, { it })) }
    }
}
