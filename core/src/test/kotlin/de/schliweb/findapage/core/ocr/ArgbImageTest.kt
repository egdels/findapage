// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArgbImageTest {
    private fun gray(vararg values: Int) = IntArray(values.size) { 0xFF shl 24 or values[it] * 0x010101 }

    @Test
    fun turnsWithoutLoss() {
        val image = ArgbImage(3, 2, gray(1, 2, 3, 4, 5, 6))
        val right = image.turned(90)
        assertEquals(2 to 3, right.width to right.height)
        assertArrayEquals(gray(4, 1, 5, 2, 6, 3), right.argb())
        assertArrayEquals(gray(6, 5, 4, 3, 2, 1), image.turned(180).argb())
        assertArrayEquals(image.argb(), right.turned(270).argb())
    }

    @Test
    fun mixesNeighboursAndFillsTheRest() {
        val image = ArgbImage(2, 1, gray(0, 100))
        assertArrayEquals(gray(0, 25, 75, 100), image.scaled(4, 1).argb())
        assertArrayEquals(gray(50), image.scaled(1, 1).argb())
        assertArrayEquals(gray(0, 100, 7), image.render(3, 1, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), gray(7)[0]).argb())
    }

    @Test
    fun aBlankPage() {
        val paper = IntArray(80 * 80) { 0xFF shl 24 or 0xE8E8E8 + it % 3 * 0x010101 }
        assertTrue(ArgbImage(80, 80, paper).isBlank())
        for (y in 20 until 40) for (x in 20 until 40) paper[y * 80 + x] = 0xFF shl 24
        assertFalse(ArgbImage(80, 80, paper).isBlank())
    }
}
