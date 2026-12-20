// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** Where the text of a document is in the [TextFiles]. */
@Serializable
data class Place(val folded: Long, val foldedSize: Int, val original: Long, val originalSize: Int)

/** The text of a document as the files hold it, made where there is time. */
class PreparedText(name: String, pages: List<String>, words: List<List<Placed>>? = null) {
    /** The name and each page as the search compares them, each with a 0
     *  behind it: a search reads this straight through. */
    internal val folded: ByteArray

    /** Where each page begins and the last ends, then the pages as they are.
     *  For pages read off their pictures the same again with the words' places. */
    internal val original: ByteArray
    internal val foldedTexts: List<String> = listOf(name.folded()) + pages.map { it.folded() }

    init {
        val parts = foldedTexts.map { it.toByteArray() }
        val all = ByteBuffer.allocate(parts.sumOf { it.size + 1 })
        for (part in parts) all.put(part).put(0)
        folded = all.array()
        val plain = pages.map { it.toByteArray() }
        val header = 4 * (pages.size + 1)
        val out = ByteBuffer.allocate(header + plain.sumOf { it.size })
        var at = header
        for (page in plain) {
            out.putInt(at)
            at += page.size
        }
        out.putInt(at)
        for (page in plain) out.put(page)
        original = out.array() + if (words == null) ByteArray(0) else places(words)
    }

    private fun places(words: List<List<Placed>>): ByteArray {
        val header = 4 * (words.size + 1)
        val out = ByteBuffer.allocate(header + words.sumOf { it.size } * PLACED)
        var at = header
        for (page in words) {
            out.putInt(at)
            at += page.size * PLACED
        }
        out.putInt(at)
        for (page in words) for ((start, end, spot) in page) {
            out.putInt(start).putInt(end)
            for (edge in listOf(spot.left, spot.top, spot.right, spot.bottom)) out.putShort((edge * 0xFFFF).roundToInt().toShort())
        }
        return out.array()
    }
}

/** Bytes of one [Placed]. */
private const val PLACED = 16

/**
 * The text of all documents, in two files and not in memory: a folder of
 * books has more of it than an app may hold. Text is only ever added at
 * the end; what is no longer in use is left behind when [Archive] makes
 * new files. Reading and adding may go on at the same time.
 */
open class TextFiles private constructor(private val directory: File, val generation: Int, foldedEnd: Long, originalEnd: Long) {
    private val foldedFile = open(foldedPath(directory, generation))
    private val originalFile = open(originalPath(directory, generation))

    var foldedEnd = foldedEnd
        private set
    private var originalEnd = originalEnd

    /** The different words of all text added or looked through so far. */
    val vocabulary = Vocabulary()

    init {
        if (foldedFile.size() < foldedEnd || originalFile.size() < originalEnd) throw IOException("text is missing")
        // What a write left behind that was never recorded.
        foldedFile.truncate(foldedEnd)
        originalFile.truncate(originalEnd)
    }

    /** New and empty; files of that generation are overwritten. */
    constructor(directory: File, generation: Int) : this(directory, generation, 0, 0)

    /** Those that [documents] were recorded with. */
    constructor(directory: File, generation: Int, documents: List<Document>) : this(
        directory,
        generation,
        documents.maxOfOrNull { it.place.folded + it.place.foldedSize } ?: 0,
        documents.maxOfOrNull { it.place.original + it.place.originalSize } ?: 0,
    )

    /** Throws an IOException when there is no space; nothing is added then. */
    @Synchronized
    open fun add(text: PreparedText): Place {
        val place = Place(foldedEnd, text.folded.size, originalEnd, text.original.size)
        write(foldedFile, text.folded, place.folded)
        write(originalFile, text.original, place.original)
        foldedEnd += text.folded.size
        originalEnd += text.original.size
        vocabulary.add(place.folded, text.foldedTexts)
        return place
    }

    /** Adds the text of [document] from [other] files. */
    @Synchronized
    internal fun copy(other: TextFiles, document: Document): Document {
        val from = document.place
        val place = Place(foldedEnd, from.foldedSize, originalEnd, from.originalSize)
        write(foldedFile, other.read(other.foldedFile, from.folded, from.foldedSize), place.folded)
        write(originalFile, other.read(other.originalFile, from.original, from.originalSize), place.original)
        foldedEnd += from.foldedSize
        originalEnd += from.originalSize
        return document.copy(place = place)
    }

    /** Returns when everything added is on the disk. */
    fun sync() {
        foldedFile.force(false)
        originalFile.force(false)
    }

    /** One page as the document writes it; empty beyond the last one read. */
    fun page(document: Document, index: Int): String {
        if (index !in 0 until document.pageCount) return ""
        val place = document.place
        val bounds = ByteBuffer.wrap(read(originalFile, place.original + 4L * index, 8))
        val start = bounds.getInt()
        return String(read(originalFile, place.original + start, bounds.getInt() - start))
    }

    /** The pages from number [from] on that have no text. */
    fun emptyPages(document: Document, from: Int): List<Int> {
        // Of the longest books the reader leaves out the end: those pages only seem empty.
        val cutShort = document.recognized == null && document.place.originalSize >= MAX_CHARACTERS
        if (from >= document.pageCount || cutShort) return emptyList()
        val table = ByteBuffer.wrap(read(originalFile, document.place.original + 4L * from, 4 * (document.pageCount - from + 1)))
        val starts = IntArray(document.pageCount - from + 1) { table.getInt() }
        return (from until document.pageCount).filter { starts[it - from] == starts[it - from + 1] }
    }

    /** Where the words of a page stand that was read off its picture. */
    fun words(document: Document, index: Int): List<Placed> {
        if (document.recognized == null || index !in 0 until document.pageCount) return emptyList()
        val place = document.place
        val table = place.original + ByteBuffer.wrap(read(originalFile, place.original + 4L * document.pageCount, 4)).getInt()
        val bounds = ByteBuffer.wrap(read(originalFile, table + 4L * index, 8))
        val start = bounds.getInt()
        val bytes = ByteBuffer.wrap(read(originalFile, table + start, bounds.getInt() - start))
        fun edge() = (bytes.getShort().toInt() and 0xFFFF) / 65535f
        return List(bytes.limit() / PLACED) { Placed(bytes.getInt(), bytes.getInt(), Spot(edge(), edge(), edge(), edge())) }
    }

    /** Puts the words of those [documents] into [vocabulary] whose words are
     *  not there yet. */
    suspend fun collectWords(documents: List<Document>): Unit = coroutineScope {
        for (document in documents) {
            if (vocabulary.knows(document.place.folded)) continue
            ensureActive()
            val text = String(read(foldedFile, document.place.folded, document.place.foldedSize))
            vocabulary.add(document.place.folded, listOf(text))
        }
    }

    /**
     * Looks for up to 64 [patterns] at once, in the text of [documents]. For
     * each document [found] gets its index, and for the name (0) and each
     * page (from 1) the patterns in it, as bits. Called from several threads.
     */
    suspend fun <T> scan(documents: List<Document>, patterns: List<String>, found: (Int, LongArray) -> T?): List<T> = coroutineScope {
        val finder = Finder(patterns.map { it.toByteArray() })
        // Pieces of the file that are read at once.
        val order = documents.indices.sortedBy { documents[it].place.folded }
        val pieces = mutableListOf<List<Int>>()
        var piece = mutableListOf<Int>()
        for (i in order) {
            val place = documents[i].place
            if (piece.isNotEmpty() && place.folded + place.foldedSize - documents[piece.first()].place.folded > PIECE) {
                pieces += piece
                piece = mutableListOf()
            }
            piece += i
        }
        if (piece.isNotEmpty()) pieces += piece

        val next = AtomicInteger()
        val workers = minOf(pieces.size, Runtime.getRuntime().availableProcessors())
        List(workers) {
            async {
                val results = mutableListOf<T>()
                var buffer = ByteArray(0)
                while (true) {
                    ensureActive()
                    val mine = pieces.getOrNull(next.getAndIncrement()) ?: break
                    val start = documents[mine.first()].place.folded
                    val size = documents[mine.last()].place.let { (it.folded - start + it.foldedSize).toInt() }
                    if (buffer.size < size) buffer = ByteArray(maxOf(size, PIECE))
                    read(foldedFile, start, size, buffer)
                    for (i in mine) {
                        val document = documents[i]
                        val masks = LongArray(document.pageCount + 1)
                        finder.find(buffer, (document.place.folded - start).toInt(), document.place.foldedSize, masks)
                        found(i, masks)?.let(results::add)
                    }
                }
                results
            }
        }.flatMap { it.await() }
    }

    private fun read(file: FileChannel, at: Long, size: Int, into: ByteArray = ByteArray(size)): ByteArray {
        val buffer = ByteBuffer.wrap(into, 0, size)
        while (buffer.hasRemaining()) if (file.read(buffer, at + buffer.position()) < 0) throw EOFException()
        return into
    }

    private fun write(file: FileChannel, bytes: ByteArray, at: Long) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) file.write(buffer, at + buffer.position())
    }

    companion object {
        private const val PIECE = 1 shl 20

        /** Not a RandomAccessFile: on Windows [removeOthers] could not delete it while it is open. */
        private fun open(file: File): FileChannel = FileChannel.open(file.toPath(), CREATE, READ, WRITE)

        private fun foldedPath(directory: File, generation: Int) = File(directory, "search-$generation.bin")
        private fun originalPath(directory: File, generation: Int) = File(directory, "text-$generation.bin")

        /** Removes the files of every generation but [keep]. Whoever still
         *  reads one of them can do so to the end. */
        internal fun removeOthers(directory: File, keep: Int?) {
            val name = Regex("(?:search|text)-(\\d+)\\.bin")
            directory.listFiles()?.forEach { file ->
                val generation = name.matchEntire(file.name)?.groupValues?.get(1) ?: return@forEach
                if (generation != keep?.toString()) file.delete()
            }
        }
    }
}

/** Finds several byte patterns in one go: the first two bytes of each are
 *  in a table, and only where they match is the rest compared. */
private class Finder(private val patterns: List<ByteArray>) {
    /** For the first two bytes 1 + the first pattern that starts so. */
    private val first = ByteArray(1 shl 16)
    private val following = IntArray(patterns.size)

    init {
        require(patterns.size <= 64 && patterns.none { it.isEmpty() })
        for ((i, pattern) in patterns.withIndex()) if (pattern.size > 1) {
            val key = key(pattern[0], pattern[1])
            following[i] = first[key].toInt()
            first[key] = (i + 1).toByte()
        }
    }

    /** One letter is too little for the table. */
    private val single = patterns.withIndex().filter { it.value.size == 1 }

    private fun key(a: Byte, b: Byte) = (a.toInt() and 0xFF shl 8) or (b.toInt() and 0xFF)

    /** [masks] gets a bit for every pattern, per part that ends with a 0. */
    fun find(text: ByteArray, start: Int, size: Int, masks: LongArray) {
        val end = start + size
        var part = 0
        var mask = 0L
        var i = start
        while (i < end) {
            val a = text[i]
            if (a.toInt() == 0) {
                if (part < masks.size) masks[part] = mask
                part++
                mask = 0
                i++
                continue
            }
            // There is always a byte after this one: the 0.
            var candidate = first[(a.toInt() and 0xFF shl 8) or (text[i + 1].toInt() and 0xFF)].toInt()
            while (candidate != 0) {
                val pattern = patterns[candidate - 1]
                val bit = 1L shl (candidate - 1)
                if (mask and bit == 0L && i + pattern.size <= end && matches(text, i, pattern)) mask = mask or bit
                candidate = following[candidate - 1]
            }
            for ((index, pattern) in single) if (pattern[0] == a) mask = mask or (1L shl index)
            i++
        }
    }

    private fun matches(text: ByteArray, at: Int, pattern: ByteArray): Boolean {
        for (k in 2 until pattern.size) if (text[at + k] != pattern[k]) return false
        return true
    }
}
