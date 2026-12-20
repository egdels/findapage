// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import de.schliweb.findapage.core.FoldedText
import de.schliweb.findapage.core.Placed
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.spots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/** The pages of one document as pictures. The file stays open until
 *  [close]: opening one with hundreds of pages takes a moment. */
class PdfPages(private val context: Context, private val uri: Uri) {
    /** The whole page, and where the words are, as parts of its width and height. */
    class Page(val bitmap: Bitmap, val count: Int, val marks: List<RectF>)

    private val lock = Mutex()
    private var closed = false
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    /** [text] is what the search knows of the page, [words] where its words
     *  stand if the PDF itself does not know. Throws an IOException or a
     *  RuntimeException when there is nothing to show. */
    suspend fun page(index: Int, text: () -> String, words: () -> List<Placed>, search: SearchQuery): Page = with(index) { pdf, page ->
        val scale = WIDTH.toFloat() / page.width
        val height = (page.height * scale).toInt().coerceIn(1, MAX_HEIGHT)
        val bitmap = white(WIDTH, height)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val known = text()
        val marks = spots(known, words(), search).map { RectF(it.left, it.top, it.right, it.bottom) } + spellings(known, search)
            .flatMap { word -> page.searchText(word).flatMap { it.bounds }.map { tall(it, word.length) } }
            .map { RectF(it.left / page.width, it.top / page.height, it.right / page.width, it.bottom / page.height) }
        Page(bitmap, pdf.pageCount, marks)
    }

    /** A [part] of the page (in parts of its width and height) in so many pixels. */
    suspend fun part(index: Int, part: RectF, width: Int, height: Int): Bitmap = with(index) { _, page ->
        val matrix = Matrix()
        matrix.setRectToRect(
            RectF(part.left * page.width, part.top * page.height, part.right * page.width, part.bottom * page.height),
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            Matrix.ScaleToFit.FILL,
        )
        white(width, height).also { page.render(it, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    }

    private suspend fun <T> with(index: Int, use: (PdfRenderer, PdfRenderer.Page) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!closed)
            val pdf = renderer ?: open()
            pdf.openPage(index).use { use(pdf, it) }
        }
    }

    private fun open(): PdfRenderer {
        val file = context.contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException()
        descriptor = file
        return PdfRenderer(file).also { renderer = it }
    }

    /** Waits off the main thread for a page that is still being drawn. */
    fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                closed = true
                renderer?.close()
                descriptor?.close()
            }
        }
    }

    private fun white(width: Int, height: Int) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
}

/** The invisible text of a scan has a font without shapes (MakeACopy,
 *  Tesseract): the system gives such a word the right place and width but
 *  no height, a line along its foot. The height follows from the letters'
 *  width then. */
private fun tall(bounds: RectF, letters: Int): RectF {
    if (bounds.width() <= FLAT && bounds.height() > FLAT) {
        // On its side. Which side is up is not said: both get their share.
        val half = 1.2f * bounds.height() / letters
        return RectF(bounds.left - half, bounds.top, bounds.right + half, bounds.bottom)
    }
    if (bounds.height() > FLAT) return bounds
    val letter = bounds.width() / letters
    return RectF(bounds.left, bounds.bottom - 1.9f * letter, bounds.right, bounds.bottom + 0.5f * letter)
}

/** The words as this page writes them: the system's search knows nothing
 *  of "strasse" for "Straße". */
private fun spellings(page: String, search: SearchQuery): Set<String> {
    val text = FoldedText(page)
    return search.words.flatMapTo(LinkedHashSet()) { word ->
        buildList {
            var at = text.folded.indexOf(word)
            while (at >= 0) {
                add(page.substring(text.original(at, at + word.length)).lowercase())
                at = text.folded.indexOf(word, at + word.length)
            }
        }
    }
}

/** In points; smaller than any writing. */
private const val FLAT = 2f
private const val WIDTH = 1440
private const val MAX_HEIGHT = 6000
