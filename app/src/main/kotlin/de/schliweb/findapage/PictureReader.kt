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
import de.schliweb.findapage.core.ocr.NcnnNet
import de.schliweb.findapage.core.ocr.OcrEngine
import de.schliweb.findapage.core.ocr.OcrModel
import de.schliweb.findapage.core.ocr.OcrModels
import de.schliweb.findapage.core.ocr.Tensor
import de.schliweb.findapage.core.ocr.Vocab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Reads pages as pictures with PP-OCRv5. Holds some hundred megabytes from the first page until [close]. */
class PictureReader(private val context: Context) : Recognizer, AutoCloseable {
    private val models = lazy { AssetModels(context) }
    private val engine = lazy { OcrEngine(models.value, DETECTION_SIDE, READERS) }

    var pages = 0
        private set
    var nanos = 0L
        private set

    override suspend fun read(document: Document, from: Int, page: suspend (RecognizedPage) -> Unit) = withContext(Dispatchers.Default) {
        val file = try {
            context.contentResolver.openFileDescriptor(Uri.parse(document.uri), "r")
        } catch (e: RuntimeException) {
            throw IOException("no access", e)
        } ?: throw FileNotFoundException()
        file.use {
            PdfRenderer(it).use { pdf ->
                for (index in from until min(pdf.pageCount, document.pageCount)) {
                    ensureActive()
                    val start = System.nanoTime()
                    val read = read(pdf, index)
                    nanos += System.nanoTime() - start
                    pages++
                    page(read)
                }
            }
        }
    }

    private fun read(pdf: PdfRenderer, index: Int): RecognizedPage {
        val bitmap = try {
            pdf.openPage(index).use(::picture)
        } catch (_: RuntimeException) {
            // A damaged page costs only itself.
            return RecognizedPage("", emptyList())
        }
        return try {
            RecognizedPage.of(engine.value.recognize(BitmapPageImage(bitmap)))
        } finally {
            bitmap.recycle()
        }
    }

    /** A4 at 200 dpi. Smaller pages as large as that, long receipts and posters with bounds. */
    private fun picture(page: PdfRenderer.Page): Bitmap {
        val long = max(page.width, page.height).toDouble()
        val scale = min(max(LONG_SIDE / long, DPI / 72), sqrt(MAX_PIXELS / (page.width.toDouble() * page.height)))
        val bitmap = Bitmap.createBitmap(max(1, (page.width * scale).toInt()), max(1, (page.height * scale).toInt()), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    override fun close() {
        if (engine.isInitialized()) engine.value.close()
        if (models.isInitialized()) models.value.close()
    }

    private class AssetModels(private val context: Context) : OcrModels, AutoCloseable {
        private val detectorNet = NcnnNet.fromAssets(context.assets, "$DIRECTORY/det", threads = 2)

        // One thread each: the engine reads several lines at once.
        private val recognizerNet = NcnnNet.fromAssets(context.assets, "$DIRECTORY/$LATIN", threads = 1)

        override val detector = OcrModel { input ->
            val out = detectorNet.run(input)
            Tensor(out.data, longArrayOf(1, 1, out.height.toLong(), out.width.toLong()))
        }
        override val recognizer = OcrModel { input ->
            val out = recognizerNet.run(input)
            Tensor(out.data, longArrayOf(1, out.height.toLong(), out.width.toLong()))
        }
        override val vocab = context.assets.open("$DIRECTORY/${LATIN}_dict.txt").bufferedReader().useLines { Vocab.fromLines(it) }

        private fun NcnnNet.run(input: Tensor) = run(input.data, input.shape[1].toInt(), input.shape[2].toInt(), input.shape[3].toInt())

        override fun close() {
            detectorNet.close()
            recognizerNet.close()
        }
    }

    private companion object {
        const val DIRECTORY = "paddleocr"
        const val LATIN = "latin_PP-OCRv5_mobile_rec"

        /** Half the memory of 1920, and on letters nothing lost. */
        const val DETECTION_SIDE = 960
        const val READERS = 4
        const val DPI = 200.0
        const val LONG_SIDE = 2339.0
        const val MAX_PIXELS = 8_000_000.0
    }
}
