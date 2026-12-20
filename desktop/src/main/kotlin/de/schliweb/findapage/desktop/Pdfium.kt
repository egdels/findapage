// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_DOUBLE
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/** Gives a piece of the file, or null when it cannot be had. */
fun interface Blocks {
    fun read(position: Long, size: Int): ByteArray?
}

/**
 * The functions of PDFium this app needs. Only [PdfWorker] uses it, in a
 * process of its own. One thread only.
 */
class Pdfium(library: String) {
    private val linker = Linker.nativeLinker()
    private val symbols = SymbolLookup.libraryLookup(library, Arena.global())

    /** "unsigned long" has four bytes on Windows and eight elsewhere. */
    private val long = linker.canonicalLayouts().getValue("long")
    private val wide = long.byteSize() == 8L

    private fun function(name: String, result: MemoryLayout?, vararg arguments: MemoryLayout): MethodHandle = linker.downcallHandle(
        symbols.find(name).orElseThrow(),
        if (result == null) FunctionDescriptor.ofVoid(*arguments) else FunctionDescriptor.of(result, *arguments),
    )

    private val loadDocument = function("FPDF_LoadCustomDocument", ADDRESS, ADDRESS, ADDRESS)
    private val closeDocument = function("FPDF_CloseDocument", null, ADDRESS)
    private val lastError = function("FPDF_GetLastError", long)
    private val pageCount = function("FPDF_GetPageCount", JAVA_INT, ADDRESS)
    private val loadPage = function("FPDF_LoadPage", ADDRESS, ADDRESS, JAVA_INT)
    private val closePage = function("FPDF_ClosePage", null, ADDRESS)
    private val pageWidth = function("FPDF_GetPageWidthF", JAVA_FLOAT, ADDRESS)
    private val pageHeight = function("FPDF_GetPageHeightF", JAVA_FLOAT, ADDRESS)
    private val loadText = function("FPDFText_LoadPage", ADDRESS, ADDRESS)
    private val closeText = function("FPDFText_ClosePage", null, ADDRESS)
    private val countCharacters = function("FPDFText_CountChars", JAVA_INT, ADDRESS)
    private val getText = function("FPDFText_GetText", JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
    private val getUnicode = function("FPDFText_GetUnicode", JAVA_INT, ADDRESS, JAVA_INT)
    private val getBox = function("FPDFText_GetLooseCharBox", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val toDevice = function(
        "FPDF_PageToDevice", JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_DOUBLE, JAVA_DOUBLE, ADDRESS, ADDRESS,
    )
    private val createBitmap = function("FPDFBitmap_CreateEx", ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)
    private val render = function("FPDF_RenderPageBitmap", null, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT)
    private val destroyBitmap = function("FPDFBitmap_Destroy", null, ADDRESS)

    init {
        function("FPDF_InitLibrary", null).invokeWithArguments()
    }

    class Failed(val locked: Boolean) : Exception()

    private fun MethodHandle.address(vararg arguments: Any) = invokeWithArguments(*arguments) as MemorySegment
    private fun MethodHandle.int(vararg arguments: Any) = invokeWithArguments(*arguments) as Int
    private val MemorySegment.isNull get() = address() == 0L

    /** [textOnly]: pictures are not read from the file. PDFium asks for them
     *  with every page, though it does nothing with them for the text. */
    inner class Document(length: Long, private val blocks: Blocks, private val textOnly: Boolean = false) : AutoCloseable {
        private val arena = Arena.ofConfined()
        private val handle: MemorySegment
        val pageCount: Int

        init {
            val type = MethodType.methodType(Int::class.java, MemorySegment::class.java, if (wide) Long::class.java else Int::class.java, MemorySegment::class.java, if (wide) Long::class.java else Int::class.java)
            val method = MethodHandles.lookup().bind(this, if (wide) "block" else "smallBlock", type)
            val callback = linker.upcallStub(method, FunctionDescriptor.of(JAVA_INT, ADDRESS, long, ADDRESS, long), arena)
            val access = arena.allocate(24, 8)
            if (wide) access.set(JAVA_LONG, 0, length) else access.set(JAVA_INT, 0, length.toInt())
            access.set(ADDRESS, 8, callback)
            handle = loadDocument.address(access, MemorySegment.NULL)
            if (handle.isNull) {
                val error = (lastError.invokeWithArguments() as Number).toInt()
                arena.close()
                throw Failed(error == PASSWORD || error == SECURITY)
            }
            pageCount = this@Pdfium.pageCount.int(handle)
        }

        @Suppress("unused")
        fun block(nothing: MemorySegment, position: Long, to: MemorySegment, size: Long): Int = try {
            if (textOnly && size >= WORTH_LEAVING_OUT && isPicture(position)) {
                to.reinterpret(size).fill(0)
                return 1
            }
            var done = 0L
            while (done < size) {
                val piece = blocks.read(position + done, minOf(size - done, PIECE).toInt())
                if (piece == null || piece.isEmpty()) return 0
                MemorySegment.copy(piece, 0, to.reinterpret(size), JAVA_BYTE, done, piece.size)
                done += piece.size
            }
            1
        } catch (_: Throwable) {
            // Nothing may be thrown into C++.
            0
        }

        /** Whether the stream that starts at [position] belongs to a picture.
         *  PDFium asks for the whole of a stream at once, and its dictionary
         *  stands right before it. */
        private fun isPicture(position: Long): Boolean {
            val from = maxOf(0, position - DICTIONARY)
            val before = StringBuilder()
            while (from + before.length < position) {
                val piece = blocks.read(from + before.length, (position - from - before.length).toInt())
                if (piece == null || piece.isEmpty()) return false
                before.append(String(piece, Charsets.ISO_8859_1))
            }
            if (!before.trimEnd('\r', '\n').endsWith("stream")) return false
            val start = before.lastIndexOf("obj")
            return start >= 0 && !before.startsWith("end", maxOf(0, start - 3)) && PICTURE in before.substring(start)
        }

        @Suppress("unused")
        fun smallBlock(nothing: MemorySegment, position: Int, to: MemorySegment, size: Int): Int =
            block(nothing, Integer.toUnsignedLong(position), to, Integer.toUnsignedLong(size))

        /** Null for a page that is too damaged to be opened. */
        fun <T> page(index: Int, use: (Page) -> T): T? {
            val page = loadPage.address(handle, index)
            if (page.isNull) return null
            try {
                return use(Page(page))
            } finally {
                closePage.invokeWithArguments(page)
            }
        }

        override fun close() {
            closeDocument.invokeWithArguments(handle)
            arena.close()
        }
    }

    inner class Page(private val handle: MemorySegment) {
        val width = pageWidth.invokeWithArguments(handle) as Float
        val height = pageHeight.invokeWithArguments(handle) as Float

        private fun <T> text(nothing: T, use: (MemorySegment, Int) -> T): T {
            val text = loadText.address(handle)
            if (text.isNull) return nothing
            try {
                val count = countCharacters.int(text)
                return if (count <= 0) nothing else use(text, count)
            } finally {
                closeText.invokeWithArguments(text)
            }
        }

        fun text(max: Int): String = text("") { text, all ->
            val count = minOf(all, max)
            Arena.ofConfined().use { arena ->
                val buffer = arena.allocate(2L * (count + 1), 2)
                val written = getText.int(text, 0, count, buffer)
                if (written <= 1) "" else String(buffer.asSlice(0, 2L * (written - 1)).toArray(JAVA_BYTE), Charsets.UTF_16LE)
            }
        }

        /** The text and for each of its characters left, top, right and
         *  bottom in parts of the page as it is shown. */
        fun letters(max: Int): Pair<String, FloatArray> = text("" to FloatArray(0)) { text, all ->
            Arena.ofConfined().use { arena ->
                val string = StringBuilder()
                val boxes = ArrayList<FloatArray>()
                val box = arena.allocate(16, 4)
                val x = arena.allocate(JAVA_INT)
                val y = arena.allocate(JAVA_INT)
                for (i in 0 until minOf(all, max)) {
                    val code = getUnicode.int(text, i)
                    if (code == 0 || !Character.isValidCodePoint(code)) continue
                    val spot = FloatArray(4)
                    if (getBox.int(text, i, box) != 0) {
                        fun corner(px: Float, py: Float): Pair<Float, Float> {
                            toDevice.int(handle, 0, 0, GRID, GRID, 0, px.toDouble(), py.toDouble(), x, y)
                            return x.get(JAVA_INT, 0) / GRID.toFloat() to y.get(JAVA_INT, 0) / GRID.toFloat()
                        }
                        val (x1, y1) = corner(box.get(JAVA_FLOAT, 0), box.get(JAVA_FLOAT, 4))
                        val (x2, y2) = corner(box.get(JAVA_FLOAT, 8), box.get(JAVA_FLOAT, 12))
                        spot[0] = minOf(x1, x2)
                        spot[1] = minOf(y1, y2)
                        spot[2] = maxOf(x1, x2)
                        spot[3] = maxOf(y1, y2)
                    }
                    val before = string.length
                    string.appendCodePoint(code)
                    repeat(string.length - before) { boxes += spot }
                }
                string.toString() to FloatArray(boxes.size * 4) { boxes[it / 4][it % 4] }
            }
        }

        /** The part of the page from [left], [top] on that fills [width] by [height] pixels
         *  when the whole page has [fullWidth] by [fullHeight]: four bytes each, blue first. */
        fun draw(left: Int, top: Int, width: Int, height: Int, fullWidth: Int, fullHeight: Int, use: (MemorySegment) -> Unit) {
            Arena.ofConfined().use { arena ->
                val pixels = arena.allocate(4L * width * height, 16).fill(-1)
                val bitmap = createBitmap.address(width, height, BGRA, pixels, 4 * width)
                if (bitmap.isNull) throw OutOfMemoryError()
                try {
                    render.invokeWithArguments(bitmap, handle, -left, -top, fullWidth, fullHeight, 0, ANNOTATIONS)
                } finally {
                    destroyBitmap.invokeWithArguments(bitmap)
                }
                use(pixels)
            }
        }
    }

    private companion object {
        const val PASSWORD = 4
        const val SECURITY = 5
        const val BGRA = 4
        const val ANNOTATIONS = 1
        const val GRID = 1 shl 20
        const val PIECE = 1L shl 20

        /** A jump costs a disk more time than to read on for a bit. */
        const val WORTH_LEAVING_OUT = 64L * 1024
        const val DICTIONARY = 2048L
        val PICTURE = Regex("/Subtype\\s*/Image\\b")
    }
}
