// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** What lies in one folder, links not followed. */
object FolderList {
    enum class Kind { FILE, FOLDER, OTHER, UNKNOWN }

    class Entry(val name: String, val kind: Kind, val size: Long = 0, val modified: Long = 0)

    /** Throws an IOException when the folder cannot be listed. */
    fun of(dir: Path): List<Entry> = mac?.list(dir) ?: plain(dir)

    /** Asks for every file on its own: on a share that takes milliseconds for each. */
    internal fun plain(dir: Path): List<Entry> = try {
        Files.newDirectoryStream(dir).use { stream ->
            stream.map { path ->
                val name = path.fileName.toString()
                try {
                    val about = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    val kind = if (about.isDirectory) Kind.FOLDER else if (about.isRegularFile) Kind.FILE else Kind.OTHER
                    Entry(name, kind, about.size(), about.lastModifiedTime().toMillis())
                } catch (_: IOException) {
                    Entry(name, Kind.UNKNOWN)
                }
            }
        }
    } catch (e: DirectoryIteratorException) {
        throw e.cause ?: e
    }

    private val mac = if (System.getProperty("os.name").startsWith("Mac")) Mac() else null

    /** getattrlistbulk(2) gives name, kind, size and time of many files in one go. */
    private class Mac {
        private val linker = Linker.nativeLinker()
        private fun find(name: String) = linker.defaultLookup().find(name).orElseThrow()
        private val open = linker.downcallHandle(find("open"), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))
        private val close = linker.downcallHandle(find("close"), FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        private val bulk = linker.downcallHandle(find("getattrlistbulk"), FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, JAVA_LONG))

        /** Null when the folder or its file system does not allow it. */
        fun list(dir: Path): List<Entry>? = Arena.ofConfined().use { arena ->
            val file = open.invokeWithArguments(arena.allocateFrom(dir.toString()), O_DIRECTORY or O_CLOEXEC) as Int
            if (file < 0) return null
            try {
                // struct attrlist
                val wanted = arena.allocate(24, 4)
                wanted.set(JAVA_INT, 0, 5)
                wanted.set(JAVA_INT, 4, RETURNED or NAME or KIND or MODIFIED)
                wanted.set(JAVA_INT, 16, LENGTH)
                val buffer = arena.allocate(BUFFER, 8)
                val entries = mutableListOf<Entry>()
                while (true) {
                    val count = bulk.invokeWithArguments(file, wanted, buffer, BUFFER, 0L) as Int
                    if (count < 0) return null
                    if (count == 0) return entries
                    var at = 0L
                    repeat(count) {
                        val common = buffer.get(JAVA_INT_UNALIGNED, at + 4)
                        val ofFile = buffer.get(JAVA_INT_UNALIGNED, at + 16)
                        // Only what was returned takes up room, in this order.
                        var next = at + 24
                        if (common and NAME == 0) return null
                        val name = buffer.getString(next + buffer.get(JAVA_INT_UNALIGNED, next))
                        next += 8
                        var kind = 0
                        if (common and KIND != 0) {
                            kind = buffer.get(JAVA_INT_UNALIGNED, next)
                            next += 4
                        }
                        var modified: Long? = null
                        if (common and MODIFIED != 0) {
                            modified = buffer.get(JAVA_LONG_UNALIGNED, next) * 1000 + buffer.get(JAVA_LONG_UNALIGNED, next + 8) / 1_000_000
                            next += 16
                        }
                        val size = if (ofFile and LENGTH != 0) buffer.get(JAVA_LONG_UNALIGNED, next) else null
                        entries += when {
                            kind == A_FOLDER -> Entry(name, Kind.FOLDER, modified = modified ?: 0)
                            kind == A_FILE && size != null && modified != null -> Entry(name, Kind.FILE, size, modified)
                            kind == 0 || kind == A_FILE -> Entry(name, Kind.UNKNOWN)
                            else -> Entry(name, Kind.OTHER)
                        }
                        at += buffer.get(JAVA_INT_UNALIGNED, at)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                null
            } finally {
                close.invokeWithArguments(file)
            }
        }

        private companion object {
            const val O_DIRECTORY = 0x100000
            const val O_CLOEXEC = 0x1000000
            const val NAME = 0x1
            const val KIND = 0x8
            const val MODIFIED = 0x400
            const val RETURNED = 0x80000000.toInt()
            const val LENGTH = 0x200
            const val A_FILE = 1
            const val A_FOLDER = 2
            const val BUFFER = 128L * 1024
        }
    }
}
