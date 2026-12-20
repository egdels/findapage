// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** The PDF asks for a password. */
class Locked : Exception()

/** Not a PDF, or a damaged one, or one that brought the reader down. */
class Damaged : Exception()

/** The reader itself cannot be started: nothing is wrong with the file. */
class NoReader(cause: Throwable? = null) : IOException("the PDF reader does not start", cause)

/** A picture of a page or of a part of it; [ratio] is the page's height by its width. */
class Drawn(val ratio: Float, val width: Int, val height: Int, val pixels: ByteBuffer)

/** The characters of a page, each with left, top, right and bottom in parts of the page. */
class Letters(val text: String, val boxes: FloatArray)

/**
 * The app's end of one [PdfWorker]. PDFs come from anywhere, and a library
 * in C++ reads them: so it does that in a process that is shut in as far as
 * the system allows (no network, no writing, no look into the folders
 * of the user), and is ended when it takes too long.
 *
 * An IOException means that the file could not be read now. One thread at a
 * time, and after [Damaged] or an IOException look at [alive].
 */
class PdfProcess : AutoCloseable {
    private val process: Process = try {
        start(command())
    } catch (e: IOException) {
        throw NoReader(e)
    }
    private val input = DataInputStream(process.inputStream.buffered(1 shl 16))
    private val output = DataOutputStream(process.outputStream.buffered(1 shl 16))
    private var file: FileChannel? = null
    private var fileLost = false

    @Volatile
    private var deadline = Long.MAX_VALUE

    @Volatile
    private var latest = Long.MAX_VALUE
    private val guard: ScheduledFuture<*> = guards.scheduleWithFixedDelay({
        val now = System.nanoTime()
        if (deadline != Long.MAX_VALUE && now - deadline > 0 || latest != Long.MAX_VALUE && now - latest > 0) process.destroyForcibly()
    }, 1, 1, TimeUnit.SECONDS)

    init {
        try {
            begin()
            if (input.read() != Say.HELLO) throw EOFException()
            end()
        } catch (e: IOException) {
            close()
            throw NoReader(e)
        }
    }

    val alive: Boolean get() = process.isAlive

    /** For the tests. */
    internal var bytesGiven = 0L
        private set

    internal fun kill() {
        process.destroyForcibly().waitFor()
    }

    private fun begin() {
        latest = System.nanoTime() + LONGEST_NS
        deadline = System.nanoTime() + SILENT_NS
    }

    private fun end() {
        deadline = Long.MAX_VALUE
        latest = Long.MAX_VALUE
    }

    /** The text of every page as it stands in the file. */
    fun text(path: Path, maxPages: Int, maxCharacters: Int): List<String> {
        FileChannel.open(path, StandardOpenOption.READ).use { channel ->
            file = channel
            try {
                return ask({
                    writeByte(Say.TEXT)
                    writeLong(channel.size())
                    writeInt(maxPages)
                    writeInt(maxCharacters)
                }) { first ->
                    val pages = mutableListOf<String>()
                    var what = first
                    var room = maxCharacters.toLong() + maxPages
                    while (what == Say.PAGE) {
                        if (pages.size >= maxPages) throw Damaged()
                        pages += string(room).also { room -= it.length }
                        what = next()
                    }
                    check(what)
                    pages
                }
            } finally {
                file = null
            }
        }
    }

    /** How many pages it has. It stays open for [draw] and [letters]. */
    fun open(path: Path): Int {
        shut()
        val channel = FileChannel.open(path, StandardOpenOption.READ)
        file = channel
        return ask({
            writeByte(Say.OPEN)
            writeLong(channel.size())
        }) { what ->
            check(what)
            input.readInt().coerceIn(0, MOST_PAGES)
        }
    }

    /** [part] is left, top, right and bottom in parts of the page, which as a whole would be [width] pixels wide. */
    fun draw(page: Int, width: Int, part: FloatArray = WHOLE): Drawn = ask({
        writeByte(Say.DRAW)
        writeInt(page)
        writeInt(width)
        for (value in part) writeFloat(value)
        writeInt(HIGHEST)
    }) { what ->
        check(what)
        val ratio = input.readFloat()
        val wide = input.readInt()
        val high = input.readInt()
        if (!(ratio > 0) || wide !in 1..width || high !in 1..HIGHEST || 4L * wide * high > MOST_BYTES) throw Damaged()
        Drawn(ratio, wide, high, ByteBuffer.wrap(bytes(4 * wide * high)))
    }

    /** Width and height of a page in points. */
    fun size(page: Int): Pair<Float, Float> = ask({
        writeByte(Say.SIZE)
        writeInt(page)
    }) { what ->
        check(what)
        (input.readFloat() to input.readFloat()).also { (width, height) -> if (!(width > 0 && height > 0 && width < 1e6f && height < 1e6f)) throw Damaged() }
    }

    fun letters(page: Int): Letters = ask({
        writeByte(Say.LETTERS)
        writeInt(page)
        writeInt(MOST_LETTERS)
    }) { what ->
        check(what)
        val text = string(2L * MOST_LETTERS)
        val boxes = FloatArray(text.length * 4)
        ByteBuffer.wrap(bytes(boxes.size * 4)).asFloatBuffer().get(boxes)
        Letters(text, boxes)
    }

    private fun <T> ask(request: DataOutputStream.() -> Unit, answer: (Int) -> T): T {
        fileLost = false
        begin()
        try {
            output.request()
            output.flush()
            return answer(next())
        } catch (e: Damaged) {
            if (fileLost) throw IOException("the file could not be read")
            throw e
        } catch (e: Locked) {
            throw e
        } catch (e: InterruptedIOException) {
            process.destroyForcibly()
            throw e
        } catch (e: IOException) {
            // The process is gone: it crashed at this file, or it was ended.
            process.destroyForcibly()
            if (fileLost) throw e
            throw Damaged()
        } finally {
            end()
        }
    }

    /** The next answer that is not a question for a piece of the file. */
    private fun next(): Int {
        while (true) {
            val what = input.read()
            if (what < 0) throw EOFException()
            if (what != Say.GIVE) {
                deadline = System.nanoTime() + SILENT_NS
                return what
            }
            val position = input.readLong()
            val size = input.readInt()
            // A slow share is not the reader's fault.
            deadline = Long.MAX_VALUE
            val piece = piece(position, size)
            deadline = System.nanoTime() + SILENT_NS
            if (piece == null) {
                fileLost = true
                output.writeInt(-1)
            } else {
                bytesGiven += piece.size
                output.writeInt(piece.size)
                output.write(piece)
            }
            output.flush()
        }
    }

    private fun piece(position: Long, size: Int): ByteArray? {
        val channel = file ?: return null
        if (position < 0 || size !in 1..MOST_AT_ONCE) return null
        val buffer = ByteBuffer.allocate(size)
        return try {
            while (buffer.hasRemaining()) if (channel.read(buffer, position + buffer.position()) < 0) return null
            buffer.array()
        } catch (_: IOException) {
            null
        }
    }

    private fun check(what: Int) {
        when (what) {
            Say.DONE -> {}
            Say.LOCKED -> throw Locked()
            else -> throw Damaged()
        }
    }

    private fun bytes(size: Int): ByteArray = input.readNBytes(size).also { if (it.size < size) throw EOFException() }

    private fun string(most: Long): String {
        val size = input.readInt()
        if (size < 0 || size > 2 * most) throw Damaged()
        return String(bytes(size), Charsets.UTF_16LE)
    }

    private fun shut() {
        runCatching { file?.close() }
        file = null
    }

    override fun close() {
        guard.cancel(false)
        process.destroyForcibly()
        (process as? AutoCloseable)?.close()
        shut()
    }

    companion object {
        private val windows = File.separatorChar == '\\'

        /** The folder it starts in has to be one it may look into. */
        internal fun start(command: List<String>): Process {
            val home = System.getProperty("java.home")
            if (windows && shutIn) return WindowsSandbox.start(command, home)
            return plain(command, home)
        }

        private fun plain(command: List<String>, home: String) =
            ProcessBuilder(command).directory(File(home)).redirectError(ProcessBuilder.Redirect.DISCARD).also { it.environment().clear() }.start()

        /** Windows only: whether the process starts in its container, tried once. */
        internal val shutIn: Boolean by lazy {
            val command = command()
            try {
                val works = greets(command) || run {
                    WindowsSandbox.allow(readable(command.last()))
                    greets(command)
                }
                Desk.trace("the PDF process is ${if (works) "" else "not "}shut in")
                works
            } catch (e: IOException) {
                Desk.trace("the PDF process is not shut in: ${e.message}")
                false
            }
        }

        private fun greets(command: List<String>): Boolean {
            val process = WindowsSandbox.start(command, System.getProperty("java.home"))
            val late = guards.schedule({ process.destroyForcibly() }, 30, TimeUnit.SECONDS)
            return try {
                process.inputStream.read() == Say.HELLO
            } finally {
                late.cancel(false)
                (process as AutoCloseable).close()
            }
        }

        val WHOLE = floatArrayOf(0f, 0f, 1f, 1f)
        const val HIGHEST = 12_000
        private const val MOST_BYTES = 400L shl 20
        private const val MOST_PAGES = 100_000
        private const val MOST_LETTERS = 200_000
        private const val MOST_AT_ONCE = MOST_BLOCKS * BLOCK

        /** Without any answer; and altogether, for one request. */
        private val SILENT_NS = TimeUnit.SECONDS.toNanos(java.lang.Long.getLong("findapage.silent", 60))
        private val LONGEST_NS = TimeUnit.MINUTES.toNanos(15)

        private val guards = Executors.newSingleThreadScheduledExecutor { Thread(it, "pdf guard").apply { isDaemon = true } }

        internal const val SANDBOX = "/usr/bin/sandbox-exec"

        internal fun command(): List<String> {
            val library = System.getProperty("findapage.pdfium") ?: throw NoReader()
            val home = System.getProperty("java.home")
            val java = home + File.separator + "bin" + File.separator + if (File.separatorChar == '\\') "java.exe" else "java"
            val classes = System.getProperty("java.class.path").split(File.pathSeparator).filter { "javafx-" !in it && it.isNotEmpty() }.map { File(it).absolutePath }
            val worker = listOf(
                java, "-Xlog:disable", "-Xmx256m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", "-XX:+DisableAttachMechanism",
                "-XX:-CreateCoredumpOnCrash", "-XX:+SuppressFatalErrorMessage", "--enable-native-access=ALL-UNNAMED",
                "-cp", classes.joinToString(File.pathSeparator), "de.schliweb.findapage.desktop.PdfWorkerKt", library,
            )
            if (!File(SANDBOX).canExecute()) return worker
            return listOf(SANDBOX, "-p", profile(java, listOf(home, library) + classes)) + worker
        }

        /** What the process may do: run this Java and read it, its classes and the system. */
        internal fun profile(java: String, readable: List<String>): String {
            fun quoted(path: String) = "\"" + File(path).canonicalPath.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            return """
                (version 1)
                (allow default)
                (deny network*)
                (deny file-write*)
                (deny process-fork)
                (deny process-exec*)
                (allow process-exec* (literal ${quoted(java)}))
                (deny file-read-data (subpath "/Users") (subpath "/Volumes") (subpath "/private/var") (subpath "/private/tmp"))
                (allow file-read-data ${readable.joinToString(" ") { "(subpath ${quoted(it)})" }})
                (deny mach-lookup (global-name "com.apple.pasteboard.1"))
                (deny appleevent-send)
            """.trimIndent()
        }
    }
}
