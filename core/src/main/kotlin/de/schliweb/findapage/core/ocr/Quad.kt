// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

data class Point(val x: Double, val y: Double)

/**
 * A text box in image coordinates (y grows downwards), corners in reading
 * order: top-left, top-right, bottom-right, bottom-left.
 */
data class Quad(val topLeft: Point, val topRight: Point, val bottomRight: Point, val bottomLeft: Point) {
    val corners: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun map(transform: (Point) -> Point): Quad =
        Quad(transform(topLeft), transform(topRight), transform(bottomRight), transform(bottomLeft))
}
