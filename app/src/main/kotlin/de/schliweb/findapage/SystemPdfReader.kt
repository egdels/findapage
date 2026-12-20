// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import de.schliweb.findapage.core.MAX_CHARACTERS
import de.schliweb.findapage.core.PdfReader
import de.schliweb.findapage.core.PdfText
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.cleanPageText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Reads the text layer with the PDF reader of the system. */
class SystemPdfReader(private val context: Context) : PdfReader {
    /** Time spent opening documents and reading text, summed over all files. */
    val openNanos = AtomicLong()
    val textNanos = AtomicLong()

    override suspend fun read(file: ScannedFile): PdfText = withContext(Dispatchers.IO) {
        if (file.fileSize == 0L) return@withContext PdfText(State.UNREADABLE)
        val start = System.nanoTime()
        val descriptor = try {
            context.contentResolver.openFileDescriptor(Uri.parse(file.uri), "r")
        } catch (_: FileNotFoundException) {
            // Listed, but not to be had; the next scan tries again.
            return@withContext PdfText(State.CLOSED)
        } catch (_: SecurityException) {
            return@withContext PdfText(State.CLOSED)
        } catch (e: RuntimeException) {
            throw IOException("no access", e)
        } ?: return@withContext PdfText(State.CLOSED)
        descriptor.use {
            if (it.statSize > MAX_BYTES) return@withContext PdfText(State.UNREADABLE)
            val opened = System.nanoTime()
            openNanos.addAndGet(opened - start)
            try {
                val pages = PdfRenderer(it).use { pdf ->
                    var room = MAX_CHARACTERS
                    List(minOf(pdf.pageCount, MAX_PAGES)) { index ->
                        ensureActive()
                        pdf.openPage(index).use { page ->
                            val raw = page.textContents.joinToString("\n") { part -> part.text }
                            cleanPageText(raw.take(room)).also { text -> room -= text.length }
                        }
                    }
                }
                PdfText(if (pages.all(String::isEmpty)) State.NO_TEXT else State.SEARCHABLE, pages)
            } catch (_: SecurityException) {
                PdfText(State.LOCKED)
            } catch (_: IOException) {
                PdfText(State.UNREADABLE)
            } catch (_: IllegalStateException) {
                PdfText(State.UNREADABLE)
            } catch (_: IllegalArgumentException) {
                PdfText(State.UNREADABLE)
            } finally {
                textNanos.addAndGet(System.nanoTime() - opened)
            }
        }
    }

    private companion object {
        const val MAX_BYTES = 500L * 1024 * 1024
        const val MAX_PAGES = 2_000
    }
}
