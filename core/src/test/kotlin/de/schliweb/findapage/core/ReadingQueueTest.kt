// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingQueueTest {
    private fun file(name: String, modified: Long, size: Long = 10) = ScannedFile(name, name, size, modified)
    private val large = 50L shl 20

    @Test
    fun theNewestOfThoseFoundComesFirst() = runTest {
        val queue = ReadingQueue()
        queue.add(file("old", 1))
        queue.add(file("new", 3))
        assertEquals("new", queue.next()?.path)
        queue.add(file("middle", 2))
        assertEquals("middle", queue.next()?.path)
        assertEquals("old", queue.next()?.path)
        val waits = async { queue.next() }
        runCurrent()
        assertTrue(waits.isActive)
        queue.close()
        assertNull(waits.await())
    }

    @Test
    fun lookingWaitsWhilePlentyIsToBeRead() = runTest {
        val queue = ReadingQueue()
        queue.awaitRoom()
        repeat(250) { queue.add(file("$it", it.toLong())) }
        val looking = async { queue.awaitRoom() }
        repeat(50) { queue.next() }
        runCurrent()
        assertTrue(looking.isActive)
        queue.next()
        looking.await()
    }

    @Test
    fun onlyOneLargeFileIsOut() = runTest {
        val queue = ReadingQueue()
        queue.add(file("large 1", 9, large))
        queue.add(file("large 2", 8, large))
        queue.add(file("small", 1))
        queue.close()
        val first = queue.next()!!
        assertEquals("large 1", first.path)
        assertEquals("small", queue.next()?.path)
        val waits = async { queue.next()?.path }
        runCurrent()
        assertTrue(waits.isActive)
        queue.done(first)
        assertEquals("large 2", waits.await())
    }
}
