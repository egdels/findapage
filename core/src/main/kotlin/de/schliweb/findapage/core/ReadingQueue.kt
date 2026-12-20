// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.PriorityQueue

/**
 * The files a scan has yet to read. The newest of those found so far comes
 * first: it is what is looked for most. Of the large ones only one is out
 * at a time, as a PDF reader may take a multiple of their size.
 */
internal class ReadingQueue {
    private val newestFirst = compareByDescending<ScannedFile> { it.modified }.thenBy { it.path }
    private val small = PriorityQueue(newestFirst)
    private val large = PriorityQueue(newestFirst)
    private var largeIsOut = false
    private var closed = false
    private val changes = MutableStateFlow(0)

    fun add(file: ScannedFile) = change { (if (file.isLarge) large else small).add(file) }

    /** Nothing more is added. */
    fun close() = change { closed = true }

    /** Waits while plenty is there to be read: looking further would only
     *  take the disk's time from the reading. */
    suspend fun awaitRoom() {
        changes.first { synchronized(this) { small.size + large.size } < PLENTY }
    }

    /** After each [next]. */
    fun done(file: ScannedFile) {
        if (file.isLarge) change { largeIsOut = false }
    }

    /** Waits for a file; null when all are taken and the queue is closed. */
    suspend fun next(): ScannedFile? {
        while (true) {
            val before = changes.value
            synchronized(this) {
                val from = listOfNotNull(small.peek(), large.peek().takeIf { !largeIsOut }).minWithOrNull(newestFirst)
                if (from != null) {
                    if (from.isLarge) largeIsOut = true
                    val file = (if (from.isLarge) large else small).poll()
                    if (small.size + large.size == PLENTY - 1) changes.update { it + 1 }
                    return file
                }
                if (closed && large.isEmpty()) return null
            }
            changes.first { it != before }
        }
    }

    private fun change(what: () -> Unit) {
        synchronized(this) { what() }
        changes.update { it + 1 }
    }

    private val ScannedFile.isLarge get() = fileSize >= LARGE_BYTES

    private companion object {
        const val PLENTY = 200
        const val LARGE_BYTES = 24L shl 20
    }
}
