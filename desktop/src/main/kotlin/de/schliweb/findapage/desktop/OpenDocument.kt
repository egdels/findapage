// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.concurrent.Executors

/** One document in the window, kept open by a [PdfProcess] of its own.
 *  When that one ends at a page, a new one opens the document again. */
class OpenDocument(private val path: Path) {
    private val thread: ExecutorCoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "pdf").apply { isDaemon = true } }.asCoroutineDispatcher()
    private var process: PdfProcess? = null

    /** Closed while it still draws: that is not worth waiting for. */
    @Volatile
    private var closed = false
    private var count = 0

    /** How many pages it has. Throws [Locked], [Damaged] or an IOException. */
    suspend fun open(): Int = withContext(thread) {
        ready()
        count
    }

    suspend fun draw(page: Int, width: Int, part: FloatArray = PdfProcess.WHOLE): Drawn = withContext(thread) { ready().draw(page, width, part) }

    suspend fun letters(page: Int): Letters = withContext(thread) { ready().letters(page) }

    private fun ready(): PdfProcess {
        process?.let { if (it.alive) return it else it.close() }
        process = null
        val next = PdfProcess()
        process = next
        if (closed) next.close()
        count = next.open(path)
        return next
    }

    fun close() {
        closed = true
        process?.close()
        thread.executor.execute { process?.close() }
        thread.close()
    }
}
