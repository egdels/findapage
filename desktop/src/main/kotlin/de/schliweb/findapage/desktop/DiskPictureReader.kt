// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.RecognizedPage
import de.schliweb.findapage.core.Recognizer
import de.schliweb.findapage.core.ocr.ArgbImage
import de.schliweb.findapage.core.ocr.NcnnModels
import de.schliweb.findapage.core.ocr.NcnnNet
import de.schliweb.findapage.core.ocr.OcrEngine
import de.schliweb.findapage.core.ocr.Vocab
import de.schliweb.findapage.core.ocr.read
import de.schliweb.findapage.core.ocr.readingScale
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.math.ceil

/** Reads pages as pictures with PP-OCRv5, several at a time. The pictures
 *  are drawn by a [PdfProcess]; here they are nothing but pixels. */
class DiskPictureReader(
    private val atOnce: Int = AT_ONCE,
    private val readers: Int = maxOf(2, Runtime.getRuntime().availableProcessors() - 2),
) : Recognizer, AutoCloseable {
    private val models = lazy(::load)
    private val engine = lazy { OcrEngine(models.value, NcnnModels.FINE_SIDE, readers) }

    override suspend fun read(document: Document, pages: List<Int>, page: suspend (RecognizedPage) -> Unit) = withContext(Dispatchers.IO) {
        Pictures(Path.of(document.path)).use { pictures ->
            val count = pictures.open()
            coroutineScope {
                val begun = ArrayDeque<Deferred<RecognizedPage>>()
                for (index in pages) {
                    if (index >= count) break
                    if (begun.size >= atOnce) page(begun.removeFirst().await())
                    begun += async {
                        ensureActive()
                        val picture = pictures.draw(index, fine = false)
                        if (picture == null) RecognizedPage("", emptyList()) else engine.value.read(picture) { pictures.draw(index, fine = true) }
                    }
                }
                for (read in begun) page(read.await())
            }
        }
    }

    /** One document; a page that brings the process down costs only itself. */
    private class Pictures(private val path: Path) : AutoCloseable {
        private var process: PdfProcess? = null

        @Synchronized
        fun open(): Int = try {
            ready().second
        } catch (_: Damaged) {
            0
        } catch (_: Locked) {
            0
        }

        private var count = 0

        private fun ready(): Pair<PdfProcess, Int> {
            process?.let { if (it.alive) return it to count else it.close() }
            val next = PdfProcess()
            process = next
            count = next.open(path)
            return next to count
        }

        @Synchronized
        fun draw(index: Int, fine: Boolean): ArgbImage? = try {
            val (process, _) = ready()
            val (width, height) = process.size(index)
            val wide = ceil(width * readingScale(width.toDouble(), height.toDouble(), fine)).toInt().coerceIn(1, PdfProcess.HIGHEST)
            val drawn = process.draw(index, wide)
            val pixels = IntArray(drawn.width * drawn.height)
            drawn.pixels.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(pixels)
            ArgbImage(drawn.width, drawn.height, pixels)
        } catch (_: Damaged) {
            null
        }

        @Synchronized
        override fun close() {
            process?.close()
        }
    }

    override fun close() {
        if (engine.isInitialized()) engine.value.close()
        if (models.isInitialized()) models.value.close()
    }

    companion object {
        const val AT_ONCE = 2

        private fun load(): NcnnModels {
            val folder = File(checkNotNull(System.getProperty("findapage.models")))
            return NcnnModels(
                NcnnNet.fromFiles(File(folder, NcnnModels.DETECTOR), threads = 1),
                NcnnNet.fromFiles(File(folder, NcnnModels.RECOGNIZER), threads = 1),
                File(folder, NcnnModels.VOCAB).useLines { Vocab.fromLines(it) },
            )
        }
    }
}
