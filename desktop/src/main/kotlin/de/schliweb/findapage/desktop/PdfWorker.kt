// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.foreign.ValueLayout.JAVA_BYTE
import kotlin.system.exitProcess

/*
 * The process that opens PDFs. It is asked through its standard input and
 * answers through its standard output. It gets no file name and opens no
 * file: what it needs of one it asks for piece by piece.
 */

internal object Say {
    // Requests
    const val TEXT = 1
    const val OPEN = 2
    const val DRAW = 3
    const val LETTERS = 4
    const val CLOSE = 5
    const val SIZE = 6

    // Answers
    const val HELLO = 20
    const val GIVE = 21
    const val DONE = 22
    const val LOCKED = 23
    const val DAMAGED = 24
    const val PAGE = 25
}

internal const val BLOCK = 32 * 1024
internal const val MOST_BLOCKS = 32

fun main(arguments: Array<String>) {
    val input = DataInputStream(FileInputStream(FileDescriptor.`in`).buffered(1 shl 16))
    val output = DataOutputStream(FileOutputStream(FileDescriptor.out).buffered(1 shl 16))
    if (System.getProperty("os.name") == "Linux") LinuxSandbox.enter(readable(arguments[0]))
    PdfWorker(Pdfium(arguments[0]), input, output).run()
    exitProcess(0)
}

/** What the process has to read itself: Java, its classes, PDFium. */
internal fun readable(library: String) = listOf(System.getProperty("java.home"), library) + System.getProperty("java.class.path").split(File.pathSeparator)

private class PdfWorker(private val pdfium: Pdfium, private val input: DataInputStream, private val output: DataOutputStream) {
    private var open: Pdfium.Document? = null

    fun run() {
        answer(Say.HELLO)
        output.flush()
        while (true) {
            // The end of the input: the app is gone.
            val request = input.read()
            if (request < 0) return
            try {
                when (request) {
                    Say.TEXT -> text(input.readLong(), input.readInt(), input.readInt())
                    Say.OPEN -> open()
                    Say.DRAW -> draw()
                    Say.LETTERS -> letters()
                    Say.SIZE -> {
                        val size = open?.page(input.readInt()) { it.width to it.height }
                        if (size == null) {
                            answer(Say.DAMAGED)
                        } else {
                            answer(Say.DONE)
                            output.writeFloat(size.first)
                            output.writeFloat(size.second)
                        }
                    }
                    Say.CLOSE -> {
                        open?.close()
                        open = null
                        answer(Say.DONE)
                    }
                }
            } catch (failed: Pdfium.Failed) {
                answer(if (failed.locked) Say.LOCKED else Say.DAMAGED)
            }
            output.flush()
        }
    }

    private fun answer(what: Int) = output.writeByte(what)

    private fun string(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_16LE)
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    private fun text(length: Long, maxPages: Int, maxCharacters: Int) {
        pdfium.Document(length, Cache(length), textOnly = true).use { document ->
            val pages = minOf(document.pageCount, maxPages)
            var room = maxCharacters
            for (index in 0 until pages) {
                val text = if (room == 0) "" else document.page(index) { it.text(room) }.orEmpty()
                room = maxOf(0, room - text.length)
                answer(Say.PAGE)
                string(text)
            }
        }
        answer(Say.DONE)
    }

    private fun open() {
        open?.close()
        open = null
        val length = input.readLong()
        val document = pdfium.Document(length, Cache(length))
        open = document
        answer(Say.DONE)
        output.writeInt(document.pageCount)
    }

    private fun draw() {
        val index = input.readInt()
        val fullWidth = input.readInt()
        val part = FloatArray(4) { input.readFloat() }
        val maxHeight = input.readInt()
        val drawn = open?.page(index) { page ->
            val ratio = (page.height / page.width).takeIf { it.isFinite() && it > 0 } ?: 1f
            val wide = minOf(fullWidth, (maxHeight / ratio).toInt()).coerceAtLeast(1)
            val high = (wide * ratio).toInt().coerceIn(1, maxHeight)
            val left = (part[0] * wide).toInt().coerceIn(0, wide - 1)
            val top = (part[1] * high).toInt().coerceIn(0, high - 1)
            val width = (part[2] * wide).toInt().coerceIn(left + 1, wide) - left
            val height = (part[3] * high).toInt().coerceIn(top + 1, high) - top
            page.draw(left, top, width, height, wide, high) { pixels ->
                answer(Say.DONE)
                output.writeFloat(ratio)
                output.writeInt(width)
                output.writeInt(height)
                val row = ByteArray(4 * width)
                for (y in 0 until height) {
                    java.lang.foreign.MemorySegment.copy(pixels, JAVA_BYTE, y * 4L * width, row, 0, row.size)
                    output.write(row)
                }
            }
        }
        if (drawn == null) answer(Say.DAMAGED)
    }

    private fun letters() {
        val index = input.readInt()
        val max = input.readInt()
        val (text, boxes) = open?.page(index) { it.letters(max) } ?: return answer(Say.DAMAGED)
        answer(Say.DONE)
        string(text)
        for (value in boxes) output.writeFloat(value)
    }

    /** Pieces of the file, the last ones kept. Reading on and on, more and
     *  more is asked for at once: each question costs a round trip to a share. */
    private inner class Cache(private val length: Long) : Blocks {
        private var more = 1
        private val blocks = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > KEPT
        }

        override fun read(position: Long, size: Int): ByteArray? {
            val number = position / BLOCK
            val block = blocks[number] ?: ask(number) ?: return null
            val from = (position % BLOCK).toInt()
            return block.copyOfRange(from, minOf(block.size, from + size))
        }

        private fun ask(number: Long): ByteArray? {
            more = if (number - 1 in blocks) minOf(2 * more, MOST_BLOCKS) else 1
            answer(Say.GIVE)
            output.writeLong(number * BLOCK)
            output.writeInt(minOf(length - number * BLOCK, more.toLong() * BLOCK).toInt())
            output.flush()
            val size = input.readInt()
            if (size < 0) return null
            val bytes = input.readNBytes(size)
            for (i in 0 until (size + BLOCK - 1) / BLOCK) blocks[number + i] = bytes.copyOfRange(i * BLOCK, minOf(size, (i + 1) * BLOCK))
            return blocks[number]
        }
    }

    private companion object {
        const val KEPT = 384
    }
}
