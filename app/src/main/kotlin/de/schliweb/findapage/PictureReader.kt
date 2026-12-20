// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.RecognizedPage
import de.schliweb.findapage.core.Recognizer
import de.schliweb.findapage.core.ocr.NcnnModels
import de.schliweb.findapage.core.ocr.NcnnNet
import de.schliweb.findapage.core.ocr.OcrEngine
import de.schliweb.findapage.core.ocr.Vocab
import de.schliweb.findapage.core.ocr.read
import de.schliweb.findapage.core.ocr.readingScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.max

/** Reads pages as pictures with PP-OCRv5. Holds about 300 megabytes from the first page until [close]. */
class PictureReader(private val context: Context) : Recognizer, AutoCloseable {
    private val models = lazy { models(context) }
    private val engine = lazy { OcrEngine(models.value, NcnnModels.DETECTION_SIDE, READERS) }

    var count = 0
        private set
    var nanos = 0L
        private set

    override suspend fun read(document: Document, pages: List<Int>, page: suspend (RecognizedPage) -> Unit) = withContext(Dispatchers.Default) {
        val file = try {
            context.contentResolver.openFileDescriptor(Uri.parse(document.uri), "r")
        } catch (e: RuntimeException) {
            throw IOException("no access", e)
        } ?: throw FileNotFoundException()
        file.use {
            PdfRenderer(it).use { pdf ->
                for (index in pages) {
                    if (index >= pdf.pageCount) break
                    ensureActive()
                    val start = System.nanoTime()
                    val read = read(pdf, index)
                    nanos += System.nanoTime() - start
                    count++
                    page(read)
                }
            }
        }
    }

    private fun read(pdf: PdfRenderer, index: Int): RecognizedPage {
        val bitmaps = mutableListOf<Bitmap>()
        fun draw(fine: Boolean): BitmapPageImage? = try {
            BitmapPageImage(pdf.openPage(index).use { picture(it, fine) }.also(bitmaps::add))
        } catch (_: RuntimeException) {
            // A damaged page costs only itself.
            null
        }
        return try {
            engine.value.read(draw(fine = false) ?: return RecognizedPage("", emptyList())) { draw(fine = true) }
        } finally {
            bitmaps.forEach(Bitmap::recycle)
        }
    }

    private fun picture(page: PdfRenderer.Page, fine: Boolean): Bitmap {
        val scale = readingScale(page.width.toDouble(), page.height.toDouble(), fine)
        val bitmap = Bitmap.createBitmap(max(1, (page.width * scale).toInt()), max(1, (page.height * scale).toInt()), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    override fun close() {
        if (engine.isInitialized()) engine.value.close()
        if (models.isInitialized()) models.value.close()
    }

    private companion object {
        const val READERS = 4

        fun models(context: Context): NcnnModels {
            fun net(name: String, threads: Int) = NcnnNet.fromAssets(context.assets, "${NcnnModels.DIRECTORY}/$name", threads)
            return NcnnModels(
                net(NcnnModels.DETECTOR, threads = 2),
                // One thread each: the engine reads several lines at once.
                net(NcnnModels.RECOGNIZER, threads = 1),
                context.assets.open("${NcnnModels.DIRECTORY}/${NcnnModels.VOCAB}").bufferedReader().useLines { Vocab.fromLines(it) },
            )
        }
    }
}
