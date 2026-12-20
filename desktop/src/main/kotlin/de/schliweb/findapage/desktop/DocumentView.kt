// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.SearchIndex
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.Silence
import de.schliweb.findapage.core.TextFiles
import javafx.application.Platform
import javafx.geometry.Pos
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.control.OverrunStyle
import javafx.scene.control.Tooltip
import javafx.scene.layout.BorderPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.StackPane
import javafx.scene.layout.VBox
import javafx.scene.shape.SVGPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path

/** The right half of the window: a document, and the way from hit to hit. */
class DocumentView(private val scope: CoroutineScope, private val openElsewhere: (Path) -> Unit, private val showInFolder: (Path) -> Unit) : BorderPane() {
    private val pages = PagePane(scope)
    private val name = Label().apply { styleClass += "name"; textOverrun = OverrunStyle.CENTER_ELLIPSIS; minWidth = 0.0 }
    private val place = Label().apply { styleClass += "muted"; minWidth = USE_PREF_SIZE }
    private val hit = Label().apply { styleClass += "hit"; minWidth = USE_PREF_SIZE }
    private val previous = icon(UP, Texts.PREVIOUS_HIT) { step(-1) }
    private val next = icon(DOWN, Texts.NEXT_HIT) { step(1) }
    private val hitBar = HBox(8.0, hit, previous, next).apply { alignment = Pos.CENTER }
    private val message = Label().apply { isWrapText = true }
    private val failure = VBox(16.0, message, Button(Texts.OPEN).apply { setOnAction { document?.let { openElsewhere(Path.of(it.path)) } } }).apply { alignment = Pos.CENTER }

    private var document: Document? = null
    private var query = SearchQuery("")
    private var source: OpenDocument? = null
    private var opening: Job? = null

    /** The page of every hit, and which of them is the current one. */
    private var hits = emptyList<Int>()
    private var current = -1

    init {
        styleClass += "document"
        val elsewhere = icon(OUT, Texts.OPEN) { document?.let { openElsewhere(Path.of(it.path)) } }
        val folder = icon(FOLDER, Texts.SHOW) { document?.let { showInFolder(Path.of(it.path)) } }
        val names = HBox(10.0, name, place).apply { alignment = Pos.CENTER_LEFT; HBox.setHgrow(this, Priority.ALWAYS); minWidth = 0.0 }
        top = HBox(12.0, names, hitBar, HBox(elsewhere, folder)).apply { styleClass += "bar"; alignment = Pos.CENTER }
        center = StackPane(pages, failure)
        // Set while the pages are laid out: a label must not change then.
        pages.page.addListener { _ -> Platform.runLater(::label) }
        clear()
    }

    fun show(document: Document, texts: TextFiles, query: SearchQuery, page: Int) {
        val now = this.document
        if (document.path == now?.path && document.fileSize == now.fileSize && document.modified == now.modified) {
            this.document = document
            // Its pages may have been read off their pictures meanwhile.
            if (source != null && !failure.isVisible && (query != this.query || document.place != now.place)) {
                pages.update(document, texts)
                search(document, texts, query, null)
            }
            return
        }
        close()
        this.document = document
        this.query = query
        name.text = document.name
        name.tooltip = Tooltip(document.path)
        top.isVisible = true
        hits = emptyList()
        current = -1
        failure.isVisible = false
        pages.isVisible = true
        val source = OpenDocument(Path.of(document.path))
        this.source = source
        label()
        opening = scope.launch(Fx) {
            try {
                val count = source.open()
                pages.open(document, texts, source, count, page)
                label()
                search(document, texts, query, page)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Locked) {
                fail(Texts.LOCKED_PAGE)
            } catch (_: Damaged) {
                fail(Texts.CANNOT_OPEN)
            } catch (_: NoReader) {
                fail(Texts.CANNOT_OPEN)
            } catch (_: IOException) {
                fail(if (document.state == State.CLOSED) Texts.why(Silence.CLOSED) else Texts.AWAY_PAGE)
            }
        }
    }

    private fun fail(what: String) {
        message.text = what
        failure.isVisible = true
        pages.isVisible = false
        label()
    }

    private var looking: Job? = null

    /** With [page] the first hit there becomes the current one, else the nearest. */
    private fun search(document: Document, texts: TextFiles, query: SearchQuery, page: Int?) {
        this.query = query
        looking?.cancel()
        looking = scope.launch(Fx) {
            hits = try {
                withContext(Dispatchers.Default) { SearchIndex(listOf(document), texts).hitPages(document, query) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            pages.mark(query, hits.toSet())
            val from = page ?: pages.page.get()
            current = hits.indexOfFirst { it >= from }.takeIf { it >= 0 } ?: (hits.size - 1)
            if (current >= 0 && (page == null || hits[current] == page)) go() else label()
        }
    }

    /** Other words, the same document. */
    fun search(texts: TextFiles, query: SearchQuery) {
        val document = document ?: return
        if (source != null && !failure.isVisible && query != this.query) search(document, texts, query, null)
    }

    fun step(by: Int) {
        if (current + by !in hits.indices) return
        current += by
        go()
    }

    private fun go() {
        val page = hits[current]
        pages.go(page, current - hits.indexOf(page))
        label()
    }

    private fun label() {
        val count = document?.pageCount ?: 0
        place.text = if (count > 0 && !failure.isVisible) Texts.page(pages.page.get() + 1, count) else ""
        hitBar.isVisible = hits.isNotEmpty() && !failure.isVisible
        hitBar.isManaged = hitBar.isVisible
        hit.text = Texts.hit(current + 1, hits.size)
        previous.isDisable = current <= 0
        next.isDisable = current >= hits.size - 1
    }

    fun clear() {
        close()
        document = null
        hits = emptyList()
        top.isVisible = false
        failure.isVisible = false
        pages.isVisible = false
    }

    private fun close() {
        opening?.cancel()
        looking?.cancel()
        pages.clear()
        source?.close()
        source = null
    }

    fun zoomIn() = pages.zoomIn()

    fun zoomOut() = pages.zoomOut()

    fun fit() = pages.fit()

    fun focusPages() = pages.requestFocus()

    private fun icon(path: String, says: String, action: () -> Unit) = Button().apply {
        styleClass += "icon"
        graphic = SVGPath().apply { content = path; styleClass += "shape" }
        accessibleText = says
        tooltip = Tooltip(says)
        isFocusTraversable = false
        setOnAction { action() }
    }

    private companion object {
        const val UP = "M2,10 L8,4 L14,10 L12.6,11.4 L8,6.8 L3.4,11.4 Z"
        const val DOWN = "M2,6 L8,12 L14,6 L12.6,4.6 L8,9.2 L3.4,4.6 Z"
        const val OUT = "M9,1 H15 V7 H13.4 V3.7 L7.6,9.5 L6.5,8.4 L12.3,2.6 H9 Z M2,3 H7 V4.6 H3.6 V12.4 H11.4 V9 H13 V14 H2 Z"
        const val FOLDER = "M1,3 H6.5 L8,4.6 H15 V13.5 H1 Z M2.6,6.2 V11.9 H13.4 V6.2 Z"
    }
}
