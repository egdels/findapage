// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.Spot
import de.schliweb.findapage.core.TextFiles
import de.schliweb.findapage.core.spots
import javafx.animation.PauseTransition
import javafx.beans.property.ReadOnlyIntegerProperty
import javafx.beans.property.ReadOnlyIntegerWrapper
import javafx.scene.Cursor
import javafx.scene.canvas.Canvas
import javafx.scene.effect.BlendMode
import javafx.scene.image.Image
import javafx.scene.image.PixelBuffer
import javafx.scene.image.PixelFormat
import javafx.scene.image.WritableImage
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseEvent
import javafx.scene.input.ScrollEvent
import javafx.scene.input.ZoomEvent
import javafx.scene.layout.Region
import javafx.scene.paint.Color
import javafx.util.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The pages of a document under each other, as wide as there is room.
 *
 * The place is kept as a page and how far its top is above the edge, not
 * as a distance from the start: the heights of pages not yet seen are
 * guesses, and nothing jumps when one turns out different.
 */
class PagePane(private val scope: CoroutineScope) : Region() {
    private class Shown(val image: Image, val width: Int, val ratio: Float)

    private val canvas = Canvas()
    private var source: OpenDocument? = null
    private var document: Document? = null
    private var texts: TextFiles? = null
    private var query = SearchQuery("")
    private var count = 0

    private var top = 0
    private var above = 0.0
    private var zoom = 1.0
    private var left = 0.0

    private val ratios = HashMap<Int, Float>()
    private val shown = HashMap<Int, Shown>()
    private val failed = HashSet<Int>()
    private val letters = HashMap<Int, Letters?>()
    private val marks = HashMap<Int, List<List<Spot>>>()
    private var sharp: Sharp? = null

    private class Sharp(val page: Int, val part: FloatArray, val image: Image, val zoom: Double)

    /** Pages with hits: only for these the places are looked up. */
    private var marked = emptySet<Int>()

    /** The hit that stands out: its page and which one it is there. */
    private var current: Pair<Int, Int>? = null
    private var bring = false

    private val wishes = Channel<Unit>(Channel.CONFLATED)
    private var loader: Job? = null
    private val rest = PauseTransition(Duration.millis(150.0)).apply { setOnFinished { wishes.trySend(Unit) } }

    private val _page = ReadOnlyIntegerWrapper(0)

    /** The page in the middle, from 0. */
    val page: ReadOnlyIntegerProperty = _page.readOnlyProperty

    init {
        styleClass += "pages"
        children += canvas
        isFocusTraversable = true
        accessibleText = "Pages"
        addEventHandler(ScrollEvent.SCROLL) {
            if (it.isShortcutDown) zoomBy(Math.pow(1.0015, it.deltaY), it.x, it.y) else scroll(it.deltaX, it.deltaY)
            it.consume()
        }
        addEventHandler(ZoomEvent.ZOOM) {
            zoomBy(it.zoomFactor, it.x, it.y)
            it.consume()
        }
        var from = 0.0 to 0.0
        addEventHandler(MouseEvent.MOUSE_PRESSED) {
            requestFocus()
            from = it.x to it.y
            cursor = Cursor.CLOSED_HAND
        }
        addEventHandler(MouseEvent.MOUSE_DRAGGED) {
            scroll(it.x - from.first, it.y - from.second)
            from = it.x to it.y
        }
        addEventHandler(MouseEvent.MOUSE_RELEASED) { cursor = Cursor.DEFAULT }
        addEventHandler(MouseEvent.MOUSE_CLICKED) { if (it.clickCount == 2 && it.isStillSincePress) zoomBy(if (zoom > 1.05) 1 / zoom else 2.0, it.x, it.y) }
        addEventHandler(KeyEvent.KEY_PRESSED, ::key)
        widthProperty().addListener { _ -> change() }
        heightProperty().addListener { _ -> change() }
    }

    private fun key(event: KeyEvent) {
        if (event.isShortcutDown || event.isAltDown) return
        when (event.code) {
            KeyCode.DOWN -> scroll(0.0, -60.0)
            KeyCode.UP -> scroll(0.0, 60.0)
            KeyCode.LEFT -> scroll(60.0, 0.0)
            KeyCode.RIGHT -> scroll(-60.0, 0.0)
            KeyCode.PAGE_DOWN -> scroll(0.0, -0.9 * height)
            KeyCode.PAGE_UP -> scroll(0.0, 0.9 * height)
            KeyCode.SPACE -> scroll(0.0, if (event.isShiftDown) 0.9 * height else -0.9 * height)
            KeyCode.HOME -> show(0)
            KeyCode.END -> show(count - 1)
            else -> return
        }
        event.consume()
    }

    /** Another document, from [page] on. */
    fun open(document: Document, texts: TextFiles, source: OpenDocument, count: Int, page: Int) {
        clear()
        this.document = document
        this.texts = texts
        this.source = source
        this.count = count
        top = page.coerceIn(0, maxOf(0, count - 1))
        above = -GAP
        loader = scope.launch(Fx) { for (wish in wishes) load() }
        change()
    }

    /** The same file, with other text. */
    fun update(document: Document, texts: TextFiles) {
        this.document = document
        this.texts = texts
    }

    fun clear() {
        loader?.cancel()
        source = null
        document = null
        count = 0
        zoom = 1.0
        left = 0.0
        for (all in listOf(ratios, shown, letters, marks)) all.clear()
        failed.clear()
        sharp = null
        marked = emptySet()
        current = null
        change()
    }

    fun mark(query: SearchQuery, pages: Set<Int>) {
        this.query = query
        marked = pages
        marks.clear()
        change()
    }

    /** Makes one hit the current one and brings it into sight. */
    fun go(page: Int, hit: Int) {
        current = page to hit
        bring = true
        if (positions().none { it.first == page }) {
            top = page
            above = -GAP
        }
        change()
    }

    fun show(page: Int) {
        top = page.coerceIn(0, maxOf(0, count - 1))
        above = -GAP
        change()
    }

    fun zoomIn() = zoomBy(1.25, width / 2, height / 2)

    fun zoomOut() = zoomBy(0.8, width / 2, height / 2)

    fun fit() = zoomBy(1 / zoom, width / 2, height / 2)

    private fun fitted() = (width - 2 * GAP).coerceIn(50.0, WIDEST)

    private fun wide() = fitted() * zoom

    private fun high(page: Int) = wide() * (ratios[page] ?: ratios[top] ?: ratios.values.firstOrNull() ?: A4)

    private fun scroll(dx: Double, dy: Double) {
        above -= dy
        left += dx
        change()
    }

    /** What is under the pointer stays there. */
    private fun zoomBy(factor: Double, x: Double, y: Double) {
        if (count == 0) return
        val (page, at) = positions().lastOrNull { it.second <= y } ?: (top to -above)
        val inside = (y - at) / high(page)
        val across = (x - start()) / wide()
        zoom = (zoom * factor).coerceIn(0.2, 12.0)
        if (abs(zoom - 1) < 0.02) zoom = 1.0
        top = page
        above = inside * high(page) - y
        left = x - across * wide() - (width - wide()) / 2
        change()
    }

    /** Where the pages begin from the left. */
    private fun start(): Double {
        val room = width - wide()
        if (room >= 0) left = 0.0 else left = left.coerceIn(room / 2 - GAP, -room / 2 + GAP)
        return room / 2 + left
    }

    /** Holds the place inside the document, with [top] the first page in sight. */
    private fun settle() {
        while (above > high(top) + GAP && top < count - 1) above -= high(top++) + GAP
        while (above < 0 && top > 0) above += high(--top) + GAP
        // Not beyond the end, and then not before the start.
        var bottom = -above
        var last = top
        while (last < count && bottom < height) bottom += high(last++) + GAP
        if (last == count && bottom < height) {
            above -= height - bottom
            while (above < 0 && top > 0) above += high(--top) + GAP
        }
        if (top == 0 && above < -GAP) above = -GAP
    }

    /** The pages in sight and where they begin. */
    private fun positions(): List<Pair<Int, Double>> {
        if (count == 0) return emptyList()
        settle()
        val all = mutableListOf<Pair<Int, Double>>()
        var y = -above
        var page = top
        while (page < count && y < height) {
            all += page to y
            y += high(page++) + GAP
        }
        return all
    }

    private fun change() {
        requestLayout()
        wishes.trySend(Unit)
    }

    override fun layoutChildren() {
        canvas.width = width
        canvas.height = height
        if (bring) bringCurrent()
        draw()
        // Other pages may have come into sight; without anything missing this ends here.
        wishes.trySend(Unit)
    }

    /** Once it is known where on its page the hit is. */
    private fun bringCurrent() {
        val (page, hit) = current ?: return
        val places = marks[page] ?: return
        bring = false
        val spot = places.getOrNull(hit)?.firstOrNull() ?: return
        val y = positions().firstOrNull { it.first == page }?.second
        val middle = (spot.top + spot.bottom) / 2 * high(page)
        if (y == null || y + middle !in 0.12 * height..0.88 * height) {
            top = page
            above = middle - 0.4 * height
        }
        val x = start() + (spot.left + spot.right) / 2 * wide()
        if (x !in 0.05 * width..0.95 * width) left += width / 2 - x
    }

    private fun draw() {
        val g = canvas.graphicsContext2D
        g.clearRect(0.0, 0.0, width, height)
        val places = positions()
        _page.value = places.lastOrNull { it.second <= height / 2 }?.first ?: top
        val x = start()
        val wide = wide()
        for ((page, y) in places) {
            val high = high(page)
            g.fill = Color.WHITE
            g.fillRect(x, y, wide, high)
            shown[page]?.let { g.drawImage(it.image, x, y, wide, high) }
            sharp?.takeIf { it.page == page && it.zoom == zoom }?.let { (it.part.map(Float::toDouble)).let { (l, t, r, b) -> g.drawImage(it.image, x + l * wide, y + t * high, (r - l) * wide, (b - t) * high) } }
            g.globalBlendMode = BlendMode.MULTIPLY
            for ((i, places1) in marks[page].orEmpty().withIndex()) {
                g.fill = if (current?.first == page && current?.second == i) CURRENT else MARK
                for (spot in places1) g.fillRect(x + spot.left * wide, y + spot.top * high, (spot.right - spot.left) * wide, (spot.bottom - spot.top) * high)
            }
            g.globalBlendMode = BlendMode.SRC_OVER
        }
    }

    /** Fetches what is missing, what is in sight first; begins anew when the place changed meanwhile. */
    private suspend fun load() {
        while (true) {
            val source = source ?: return
            val scale = scene?.window?.renderScaleX ?: 1.0
            val seen = positions().map { it.first }
            if (seen.isEmpty() || width < 60) return
            val near = seen + listOf(seen.last() + 1, seen.first() - 1, seen.last() + 2).filter { it in 0 until count }
            shown.keys.retainAll(near.toSet())
            val wanted = minOf((wide() * scale).roundToInt(), MOST_PIXELS)
            val page = seen.firstOrNull { it !in shown && it !in failed }
                ?: seen.firstOrNull { it in marked && it !in marks }
                ?: seen.firstOrNull { it !in failed && shown.getValue(it).width != wanted }
                ?: near.firstOrNull { it !in shown && it !in failed }
            if (page == null) return sharpen(source, seen, scale)
            try {
                if (shown[page]?.width != wanted && (page !in shown || page in marks || page !in marked)) {
                    val drawn = source.draw(page, wanted)
                    ratios[page] = drawn.ratio
                    // A very high page comes smaller than asked for.
                    shown[page] = Shown(image(drawn), wanted, drawn.ratio)
                } else {
                    marks[page] = find(source, page)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed += page
                marks.putIfAbsent(page, emptyList())
            }
            requestLayout()
        }
    }

    private suspend fun find(source: OpenDocument, page: Int): List<List<Spot>> {
        val document = document ?: return emptyList()
        val texts = texts ?: return emptyList()
        val query = query
        val (text, words) = withContext(Dispatchers.IO) { texts.page(document, page) to texts.words(document, page) }
        if (words.isNotEmpty()) return spots(text, words, query)
        val letters = letters.getOrPut(page) { source.letters(page) } ?: return emptyList()
        return withContext(Dispatchers.Default) { marks(text, letters, query) }
    }

    /** Beyond the size of a whole page's picture the part in sight is drawn by itself, once it rests. */
    private suspend fun sharpen(source: OpenDocument, seen: List<Int>, scale: Double) {
        if (wide() * scale <= MOST_PIXELS) {
            sharp = null
            return
        }
        val (page, y) = positions().maxBy { (page, y) -> minOf(height, y + high(page)) - maxOf(0.0, y) }
        if (page in failed || page !in seen) return
        val x = start()
        val part = floatArrayOf(
            (-x / wide()).coerceIn(0.0, 1.0).toFloat(), (-y / high(page)).coerceIn(0.0, 1.0).toFloat(),
            ((width - x) / wide()).coerceIn(0.0, 1.0).toFloat(), ((height - y) / high(page)).coerceIn(0.0, 1.0).toFloat(),
        )
        val now = sharp
        if (now != null && now.page == page && now.zoom == zoom && now.part.contentEquals(part)) return
        if (asked?.contentEquals(part) != true) {
            asked = part
            rest.playFromStart()
            return
        }
        val zoomed = zoom
        try {
            sharp = Sharp(page, part, image(source.draw(page, (wide() * scale).roundToInt(), part)), zoomed)
            requestLayout()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The stretched picture stays.
        }
    }

    private var asked: FloatArray? = null

    private fun image(drawn: Drawn): Image =
        WritableImage(PixelBuffer(drawn.width, drawn.height, drawn.pixels, PixelFormat.getByteBgraPreInstance()))

    private companion object {
        const val GAP = 16.0
        const val WIDEST = 1_100.0
        const val A4 = 1.414f
        const val MOST_PIXELS = 2_400
        val MARK: Color = Color.web("#FFE27A")
        val CURRENT: Color = Color.web("#FF9F2E")
    }
}
