// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Folders below [root] with neither PDFs nor subfolders, and when they were
 * last changed. No file can have come into one whose time is the same, so
 * it need not be listed again: its time comes with the list of the folder
 * around it. After [LONGEST_MS] all are looked into once more, for servers
 * that are not exact about these times.
 */
internal class BareFolders(directory: Path, root: String, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = directory.resolve("bare-%016x".format(key(root)))
    private var since = clock()
    private val before = HashMap<Long, Long>()
    private val now = ConcurrentHashMap<Long, Long>()

    init {
        try {
            if (Files.exists(file)) DataInputStream(Files.newInputStream(file).buffered()).use { input ->
                val written = input.readLong()
                if (clock() - written in 0..LONGEST_MS) {
                    repeat(input.readInt()) { before[input.readLong()] = input.readLong() }
                    since = written
                }
            }
        } catch (_: IOException) {
            // Then they are all listed.
            before.clear()
        }
    }

    fun isBare(folder: Path, modified: Long): Boolean {
        val key = key(DiskFileSource.slashed(folder))
        if (modified == 0L || before[key] != modified) return false
        now[key] = modified
        return true
    }

    fun remember(folder: Path, modified: Long) {
        // What changed a moment ago may change again within the same tick.
        if (modified != 0L && clock() - modified > SETTLED_MS) now[key(DiskFileSource.slashed(folder))] = modified
    }

    /** All was looked through: what did not come up again is gone. */
    fun complete() = before.clear()

    fun save() {
        val all = before + now
        val next = file.resolveSibling("${file.fileName}.tmp")
        try {
            Files.createDirectories(file.parent)
            DataOutputStream(Files.newOutputStream(next).buffered()).use { output ->
                output.writeLong(since)
                output.writeInt(all.size)
                for ((key, modified) in all) {
                    output.writeLong(key)
                    output.writeLong(modified)
                }
            }
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // It only saves time.
        }
    }

    fun delete() {
        try {
            Files.deleteIfExists(file)
        } catch (_: IOException) {
            // It names no folder and no file.
        }
    }

    private companion object {
        val LONGEST_MS = TimeUnit.DAYS.toMillis(14)
        val SETTLED_MS = TimeUnit.MINUTES.toMillis(10)

        fun key(path: String): Long = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(path.toByteArray())).getLong()
    }
}
