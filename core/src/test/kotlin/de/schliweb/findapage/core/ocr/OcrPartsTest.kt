// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CtcDecoderTest {
    private val vocab = Vocab.fromLines(sequenceOf("a", "b", " "))

    /** One-hot probabilities for a class per frame. */
    private fun frames(vararg classes: Int): FloatArray {
        val out = FloatArray(classes.size * vocab.size)
        classes.forEachIndexed { t, c -> out[t * vocab.size + c] = 1f }
        return out
    }

    @Test
    fun dropsBlanksAndRepeatsAndSplitsAtSpaces() {
        // a a _ a b _ " " b  ->  "aab b"
        val d = CtcDecoder.decode(frames(1, 1, 0, 1, 2, 0, 3, 2), 8, vocab)
        assertEquals("aab b", d.text)
        assertEquals(listOf("aab", "b"), d.tokens.map { it.text })
        assertEquals(0 to 4, d.tokens[0].frameStart to d.tokens[0].frameEnd)
        assertEquals(listOf(0, 3, 4, 6, 7), d.charFrames.toList())
        assertEquals(1f, d.confidence)
    }

    @Test
    fun logitsGoThroughSoftmax() {
        val logits = floatArrayOf(0f, 2f, 0f, 0f)
        val d = CtcDecoder.decode(logits, 1, vocab)
        assertEquals("a", d.text)
        val expected = Math.exp(2.0) / (Math.exp(2.0) + 3)
        assertEquals(expected, d.confidence.toDouble(), 1e-6)
    }
}

class DbPostprocessTest {
    /** A map with probability 0.9 inside the given predicate, 0 elsewhere. */
    private fun map(w: Int, h: Int, inside: (Int, Int) -> Boolean) = FloatArray(w * h) { if (inside(it % w, it / w)) 0.9f else 0f }

    @Test
    fun straightLineGetsUnclippedAxisAlignedBox() {
        val m = map(200, 40) { x, y -> x in 20 until 180 && y in 15 until 25 }
        val box = DbPostprocess.process(m, 200, 40).single()
        // length 160, thickness 10: d = 160 * 10 * 1.5 / (2 * 170) = 7.06
        val d = 160.0 * 10 * 1.5 / 340
        assertEquals(Quad(Point(20 - d, 15 - d), Point(180 + d, 15 - d), Point(180 + d, 25 + d), Point(20 - d, 25 + d)), box.quad)
    }

    @Test
    fun tiltedLineGetsTiltedBox() {
        val angle = Math.toRadians(3.0)
        // A 300 x 8 band through (200, 60), tilted by 3 degrees.
        val m = map(400, 120) { x, y ->
            val dx = x + 0.5 - 200
            val dy = y + 0.5 - 60
            abs(dx * cos(angle) + dy * sin(angle)) < 150 && abs(-dx * sin(angle) + dy * cos(angle)) < 4
        }
        val q = DbPostprocess.process(m, 400, 120).single().quad
        val topAngle = Math.toDegrees(atan2(q.topRight.y - q.topLeft.y, q.topRight.x - q.topLeft.x))
        assertEquals(3.0, topAngle, 0.2)
        // Thin: the box is about the band's thickness plus the unclip, not the band's 24 px of drift.
        val h = Math.hypot(q.bottomLeft.x - q.topLeft.x, q.bottomLeft.y - q.topLeft.y)
        assertTrue(h < 25, "height $h")
    }

    @Test
    fun weakOrTinyComponentsAreDropped() {
        val weak = FloatArray(100 * 30) { i -> if (i % 100 in 10 until 90 && i / 100 in 10 until 20) 0.4f else 0f }
        assertTrue(DbPostprocess.process(weak, 100, 30).isEmpty())
        val tiny = map(100, 30) { x, y -> x in 10 until 13 && y in 10 until 13 }
        assertTrue(DbPostprocess.process(tiny, 100, 30).isEmpty())
    }
}

class LayoutPartsTest {
    @Test
    fun linesGroupByCentreAndSortLeftToRight() {
        val boxes = listOf(Box(10.0, 50.0, 200.0, 70.0), Box(300.0, 10.0, 400.0, 30.0), Box(10.0, 12.0, 200.0, 32.0))
        assertEquals(listOf(listOf(2, 1), listOf(0)), Lines.group(boxes))
    }

    @Test
    fun wordGapsSplitSegments() {
        // Glyph runs of 6 px with 2 px letter gaps, one 10 px word gap.
        val profile = IntArray(60)
        fun ink(from: Int, to: Int) { for (x in from until to) profile[x] = 2000 }
        ink(0, 6); ink(8, 14); ink(16, 22); ink(32, 38); ink(40, 46)
        assertEquals(listOf(0 to 21, 32 to 45), WordSplitter.segments(profile, 20))
        assertNull(WordSplitter.segments(IntArray(60) { if (it < 40) 2000 else 0 }, 20))
    }

    @Test
    fun detLetterboxIsStrideAligned() {
        val lb = DetLetterbox.of(3000, 4000, 1920)
        assertEquals(1440, lb.width)
        assertEquals(1920, lb.height)
        val small = DetLetterbox.of(500, 300, 1920)
        assertEquals(512 to 320, small.width to small.height)
        assertEquals(1.0, small.scale)
    }

    @Test
    fun quarterTurnsMovePixelsClockwise() {
        // A 3 x 2 image whose top-left pixel is marked; a fake render applies the affine to it.
        class Img(override val width: Int, override val height: Int, val marked: Pair<Double, Double>) : PageImage {
            override fun render(width: Int, height: Int, affine: DoubleArray, background: Int): PageImage {
                val (x, y) = marked.first + 0.5 to marked.second + 0.5
                return Img(width, height, (affine[0] * x + affine[1] * y + affine[2] - 0.5) to (affine[3] * x + affine[4] * y + affine[5] - 0.5))
            }
            override fun scaled(width: Int, height: Int) = throw UnsupportedOperationException()
            override fun argb() = throw UnsupportedOperationException()
        }
        val img = Img(3, 2, 0.0 to 0.0)
        // Clockwise: top-left goes to top-right, then bottom-right, then bottom-left.
        assertEquals(Triple(2, 3, 1.0 to 0.0), (img.turned(90) as Img).let { Triple(it.width, it.height, it.marked) })
        assertEquals(2.0 to 1.0, (img.turned(180) as Img).marked)
        assertEquals(Triple(2, 3, 0.0 to 2.0), (img.turned(270) as Img).let { Triple(it.width, it.height, it.marked) })
    }

    @Test
    fun wordSplitNeverCutsASurrogatePair() {
        val text = "\uD840\uDC00\uD840\uDC01\uD840\uDC02"
        // A cut between the halves of the second character moves it whole into the earlier word.
        assertEquals(0..3, WordSplitter.wholeChars(text, 0..2))
        assertEquals(4..5, WordSplitter.wholeChars(text, 3..5))
        assertEquals(0..1, WordSplitter.wholeChars(text, 0..1))
    }
}
