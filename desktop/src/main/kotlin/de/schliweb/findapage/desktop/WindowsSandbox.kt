// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.util.concurrent.TimeUnit

/**
 * Starts the PDF process in an AppContainer, as Windows does with apps from
 * its store: no network, and only files that allow it by name, so none of
 * the user. It may start no other program and use no clipboard, and ends
 * with this app.
 */
internal object WindowsSandbox {
    private const val NAME = "de.schliweb.findapage.pdf"
    private val linker = Linker.nativeLinker()

    private fun function(library: String, name: String, vararg arguments: MemoryLayout) = linker.downcallHandle(
        SymbolLookup.libraryLookup(library, Arena.global()).find(name).orElseThrow(), FunctionDescriptor.of(JAVA_INT, *arguments),
    )

    // Handles are written as numbers.
    private val createPipe = function("kernel32", "CreatePipe", ADDRESS, ADDRESS, ADDRESS, JAVA_INT)
    private val setHandle = function("kernel32", "SetHandleInformation", JAVA_LONG, JAVA_INT, JAVA_INT)
    private val initAttributes = function("kernel32", "InitializeProcThreadAttributeList", ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
    private val setAttribute = function("kernel32", "UpdateProcThreadAttribute", ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS)

    /** With a place for the error number before its arguments. */
    private val createProcess = linker.downcallHandle(
        SymbolLookup.libraryLookup("kernel32", Arena.global()).find("CreateProcessW").orElseThrow(),
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
        Linker.Option.captureCallState("GetLastError"),
    )
    private val setJob = function("kernel32", "SetInformationJobObject", JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT)
    private val createJob = linker.downcallHandle(
        SymbolLookup.libraryLookup("kernel32", Arena.global()).find("CreateJobObjectW").orElseThrow(), FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS),
    )
    private val closeHandle = function("kernel32", "CloseHandle", JAVA_LONG)
    private val readFile = function("kernel32", "ReadFile", JAVA_LONG, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    private val writeFile = function("kernel32", "WriteFile", JAVA_LONG, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    private val terminate = function("kernel32", "TerminateProcess", JAVA_LONG, JAVA_INT)
    private val wait = function("kernel32", "WaitForSingleObject", JAVA_LONG, JAVA_INT)
    private val exitCode = function("kernel32", "GetExitCodeProcess", JAVA_LONG, ADDRESS)
    private val createProfile = function("userenv", "CreateAppContainerProfile", ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val deleteProfile = function("userenv", "DeleteAppContainerProfile", ADDRESS)
    private val deriveSid = function("userenv", "DeriveAppContainerSidFromAppContainerName", ADDRESS, ADDRESS)
    private val sidToText = function("advapi32", "ConvertSidToStringSidW", ADDRESS, ADDRESS)

    private fun Arena.wide(text: String): MemorySegment = allocateFrom(text, Charsets.UTF_16LE)

    /** Who the process is to Windows. It starts only with a profile, an
     *  empty folder and some entries of this user, gone when the app ends. */
    private val sid: MemorySegment by lazy {
        Arena.ofConfined().use { arena ->
            val found = arena.allocate(ADDRESS)
            val made = createProfile.invokeWithArguments(arena.wide(NAME), arena.wide("FindAPage"), arena.wide("Reads PDFs for FindAPage"), MemorySegment.NULL, 0, found) as Int
            Runtime.getRuntime().addShutdownHook(Thread { Arena.ofConfined().use { deleteProfile.invokeWithArguments(it.wide(NAME)) } })
            // Else it is still there, after a crash.
            if (made != 0 && deriveSid.invokeWithArguments(arena.wide(NAME), found) as Int != 0) throw IOException("no AppContainer")
            found.get(ADDRESS, 0)
        }
    }

    /** Lets it read what belongs to the app: the folders it was unpacked to do not allow it by themselves. */
    fun allow(paths: List<String>) {
        val name = Arena.ofConfined().use { arena ->
            val text = arena.allocate(ADDRESS)
            if (sidToText.invokeWithArguments(sid, text) as Int == 0) throw IOException("no name for the AppContainer")
            text.get(ADDRESS, 0).reinterpret(1024).getString(0, Charsets.UTF_16LE)
        }
        val program = (System.getenv("SystemRoot") ?: "C:\\Windows") + "\\System32\\icacls.exe"
        for (path in paths) {
            val rights = if (File(path).isDirectory) "(OI)(CI)(RX)" else "(RX)"
            val process = ProcessBuilder(program, path, "/grant", "*$name:$rights", "/q").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    fun start(command: List<String>, directory: String): Process = Arena.ofConfined().use { arena ->
        val open = mutableListOf<Long>()
        fun ok(result: Any?) {
            if (result as Int == 0) throw IOException("the AppContainer does not start")
        }
        try {
            fun pipe(): Pair<Long, Long> {
                val ends = arena.allocate(JAVA_LONG, 2)
                ok(createPipe.invokeWithArguments(ends, ends.asSlice(8), MemorySegment.NULL, PIPE))
                return (ends.get(JAVA_LONG, 0) to ends.get(JAVA_LONG, 8)).also { open += it.toList() }
            }
            val (itsInput, toIt) = pipe()
            val (fromIt, itsOutput) = pipe()
            // Nothing else of this app is handed on.
            val handed = arena.allocate(JAVA_LONG, 2)
            handed.set(JAVA_LONG, 0, itsInput)
            handed.set(JAVA_LONG, 8, itsOutput)
            for (handle in listOf(itsInput, itsOutput)) ok(setHandle.invokeWithArguments(handle, 1, 1))

            val job = createJob.invokeWithArguments(MemorySegment.NULL, MemorySegment.NULL) as Long
            if (job == 0L) throw IOException("no job")
            open += job
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION: one process, no error window, ends when this app does.
            val limits = arena.allocate(144, 8)
            limits.set(JAVA_INT, 16, 0x8 or 0x400 or 0x2000)
            limits.set(JAVA_INT, 40, 1)
            ok(setJob.invokeWithArguments(job, 9, limits, 144))
            // No clipboard, no windows of others, no logging off …
            ok(setJob.invokeWithArguments(job, 4, arena.allocateFrom(JAVA_INT, 0xFF), 4))

            val size = arena.allocate(JAVA_LONG)
            initAttributes.invokeWithArguments(MemorySegment.NULL, 4, 0, size)
            val attributes = arena.allocate(size.get(JAVA_LONG, 0), 16)
            ok(initAttributes.invokeWithArguments(attributes, 4, 0, size))
            fun attribute(what: Long, value: MemorySegment) = ok(setAttribute.invokeWithArguments(attributes, 0, what, value, value.byteSize(), MemorySegment.NULL, MemorySegment.NULL))
            attribute(0x20002, handed)
            // SECURITY_CAPABILITIES: who, and no capability at all.
            attribute(0x20009, arena.allocate(24, 8).also { it.set(ADDRESS, 0, sid) })
            attribute(0x2000D, arena.allocateFrom(JAVA_LONG, job))
            attribute(0x2000E, arena.allocateFrom(JAVA_INT, 1))

            // STARTUPINFOEXW
            val startup = arena.allocate(112, 8)
            startup.set(JAVA_INT, 0, 112)
            startup.set(JAVA_INT, 60, 0x100)
            startup.set(JAVA_LONG, 80, itsInput)
            startup.set(JAVA_LONG, 88, itsOutput)
            startup.set(ADDRESS, 104, attributes)
            val about = arena.allocate(24, 8)
            // Windows itself puts the container's own folders in place of the user's.
            val surroundings = listOf("LOCALAPPDATA", "SystemRoot", "TEMP", "TMP").mapNotNull { name -> System.getenv(name)?.let { "$name=$it\u0000" } }.joinToString("")
            val error = arena.allocate(Linker.Option.captureStateLayout())
            val started =
                createProcess.invokeWithArguments(
                    error, arena.wide(command.first()), arena.wide(command.joinToString(" ", transform = ::quoted)), MemorySegment.NULL, MemorySegment.NULL, 1,
                    // Extended start, Unicode surroundings, no console.
                    0x80000 or 0x400 or 0x8, arena.wide(surroundings), arena.wide(directory), startup, about,
                ) as Int
            if (started == 0) throw IOException("the AppContainer does not start: error ${error.get(JAVA_INT, 0)}")
            for (handle in listOf(itsInput, itsOutput, about.get(JAVA_LONG, 8))) close(handle)
            open.clear()
            Contained(about.get(JAVA_LONG, 0), about.get(JAVA_INT, 16).toLong(), job, Out(toIt), In(fromIt))
        } finally {
            open.forEach(::close)
        }
    }

    private fun close(handle: Long) {
        closeHandle.invokeWithArguments(handle)
    }

    private class In(private val handle: Long) : InputStream() {
        private val arena = Arena.ofShared()
        private val buffer = arena.allocate(PIPE.toLong())
        private val count = arena.allocate(JAVA_INT)
        private var closed = false

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        @Synchronized
        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (closed) throw IOException("closed")
            // It fails when the other side is gone.
            if (readFile.invokeWithArguments(handle, buffer, minOf(length, PIPE), count, MemorySegment.NULL) as Int == 0) return -1
            val size = count.get(JAVA_INT, 0)
            if (size == 0) return -1
            MemorySegment.copy(buffer, JAVA_BYTE, 0, into, offset, size)
            return size
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            close(handle)
            arena.close()
        }
    }

    private class Out(private val handle: Long) : OutputStream() {
        private val arena = Arena.ofShared()
        private val buffer = arena.allocate(PIPE.toLong())
        private val count = arena.allocate(JAVA_INT)
        private var closed = false

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        @Synchronized
        override fun write(from: ByteArray, offset: Int, length: Int) {
            if (closed) throw IOException("closed")
            var done = 0
            while (done < length) {
                val size = minOf(length - done, PIPE)
                MemorySegment.copy(from, offset + done, buffer, JAVA_BYTE, 0, size)
                if (writeFile.invokeWithArguments(handle, buffer, size, count, MemorySegment.NULL) as Int == 0) throw IOException("the process is gone")
                done += count.get(JAVA_INT, 0)
            }
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            close(handle)
            arena.close()
        }
    }

    /** To be closed with its streams, when nobody uses it any more. */
    private class Contained(private val handle: Long, private val number: Long, private val job: Long, private val out: OutputStream, private val from: InputStream) : Process(), AutoCloseable {
        private var closed = false

        override fun getOutputStream() = out
        override fun getInputStream() = from
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun pid() = number

        @Synchronized
        override fun isAlive() = !closed && wait.invokeWithArguments(handle, 0) as Int != 0

        override fun waitFor(): Int {
            while (isAlive) Thread.sleep(10)
            return exitValue()
        }

        @Synchronized
        override fun exitValue(): Int {
            if (closed) return -1
            if (isAlive) throw IllegalThreadStateException()
            return Arena.ofConfined().use { arena -> arena.allocate(JAVA_INT).also { exitCode.invokeWithArguments(handle, it) }.get(JAVA_INT, 0) }
        }

        @Synchronized
        override fun destroy() {
            if (!closed) terminate.invokeWithArguments(handle, 1)
        }

        override fun close() {
            destroy()
            // A read that still waits ends with the process.
            from.close()
            out.close()
            synchronized(this) {
                if (closed) return
                closed = true
                close(handle)
                close(job)
            }
        }
    }

    private const val PIPE = 1 shl 16
}

/** As the C library of the other side takes it apart again. */
internal fun quoted(argument: String): String {
    if (argument.isNotEmpty() && argument.none { it == ' ' || it == '\t' || it == '"' }) return argument
    val out = StringBuilder("\"")
    var slashes = 0
    for (c in argument) {
        if (c == '\\') {
            slashes++
            continue
        }
        repeat(if (c == '"') 2 * slashes + 1 else slashes) { out.append('\\') }
        slashes = 0
        out.append(c)
    }
    repeat(2 * slashes) { out.append('\\') }
    return out.append('"').toString()
}
