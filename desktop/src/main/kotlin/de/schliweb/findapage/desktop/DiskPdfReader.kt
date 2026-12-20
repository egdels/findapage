// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.MAX_CHARACTERS
import de.schliweb.findapage.core.PdfReader
import de.schliweb.findapage.core.PdfText
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.cleanPageText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedDeque

/** Reads the text layer, with as many [PdfProcess]es as are asked at once. */
class DiskPdfReader : PdfReader, AutoCloseable {
    private val idle = ConcurrentLinkedDeque<PdfProcess>()

    override suspend fun read(file: ScannedFile): PdfText = withContext(Dispatchers.IO) {
        if (file.fileSize == 0L || file.fileSize > MAX_BYTES) return@withContext PdfText(State.UNREADABLE)
        val path = Path.of(file.path)
        val process = idle.pollFirst() ?: PdfProcess()
        try {
            val raw = process.text(path, MAX_PAGES, MAX_CHARACTERS)
            val pages = raw.map { ensureActive(); cleanPageText(it) }
            PdfText(if (pages.all(String::isEmpty)) State.NO_TEXT else State.SEARCHABLE, pages)
        } catch (_: Locked) {
            PdfText(State.LOCKED)
        } catch (_: Damaged) {
            PdfText(State.UNREADABLE)
        } catch (e: FileSystemException) {
            // With the share gone nothing is known about the file.
            if (e !is NoSuchFileException && e !is AccessDeniedException || !Files.isDirectory(path.parent)) throw e
            PdfText(State.CLOSED)
        } finally {
            if (process.alive) idle.addFirst(process) else process.close()
        }
    }

    /** They are not needed until the next new file. */
    fun rest() {
        while (true) (idle.pollFirst() ?: return).close()
    }

    override fun close() = rest()

    private companion object {
        const val MAX_BYTES = 4_000_000_000L
        const val MAX_PAGES = 5_000
    }
}
