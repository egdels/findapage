// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ZoomablePageTest {
    @get:Rule
    val compose = createComposeRule()

    /** The part of the page that was drawn sharp last. */
    private var part: RectF? = null
    private val page get() = compose.onNodeWithContentDescription("page")

    /** The page is drawn sharp a moment after the last movement. */
    private fun rest() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun show(height: Int = 100, marks: List<List<RectF>> = emptyList(), left: Float = 0f, right: Float = 1f, current: Int? = null) {
        val shown = PdfPages.Page(Bitmap.createBitmap(100, height, Bitmap.Config.ARGB_8888), 1, marks, left, right)
        compose.setContent {
            ZoomablePage(
                shown,
                "page",
                { part, width, height -> this.part = part; Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) },
                Modifier.size(300.dp),
                current,
            )
        }
    }

    @Test
    fun twoTapsGoInAndOutAgain() {
        show()
        page.performTouchInput { doubleClick(center) }
        rest()
        assertEquals(1 / 2.5f, part!!.width(), 0.02f)
        assertEquals(0.5f, part!!.centerX(), 0.02f)
        page.performTouchInput { doubleClick(center) }
        rest()
        assertEquals("the whole page again", 1f, part!!.width(), 0.001f)
    }

    @Test
    fun emptyMarginsAreLeftOut() {
        show(left = 0.1f, right = 0.9f)
        rest()
        assertEquals(0.1f, part!!.left, 0.01f)
        assertEquals(0.9f, part!!.right, 0.01f)
        page.performTouchInput { swipeRight() }
        rest()
        assertEquals("sideways is the parent's", 0.1f, part!!.left, 0.01f)
    }

    @Test
    fun aHitBelowTheScreenIsBroughtIntoIt() {
        show(height = 400, marks = listOf(listOf(RectF(.4f, .6f, .6f, .62f))), current = 0)
        rest()
        assertTrue("$part", part!!.top < 0.6f && part!!.bottom > 0.62f)
        page.performTouchInput { swipeUp() }
        rest()
        assertTrue("$part", part!!.top > 0.6f)
    }

    @Test
    fun twoFingersGoInAndOneMovesNotBeyondTheEdge() {
        show()
        page.performTouchInput {
            pinch(percentOffset(.45f, .5f), percentOffset(.1f, .5f), percentOffset(.55f, .5f), percentOffset(.9f, .5f))
        }
        rest()
        assertTrue("$part", part!!.width() in 0.08f..0.3f)
        repeat(8) { page.performTouchInput { swipeRight() } }
        rest()
        assertEquals(0f, part!!.left, 0.001f)
        page.performTouchInput { pinch(Offset(10f, 10f), center - Offset(5f, 5f), Offset(right - 10f, bottom - 10f), center + Offset(5f, 5f)) }
        rest()
        assertEquals("the whole page again", 1f, part!!.width(), 0.001f)
    }
}
