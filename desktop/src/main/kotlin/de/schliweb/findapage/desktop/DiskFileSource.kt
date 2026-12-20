// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.FileSource
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.Walk
import de.schliweb.findapage.core.isPdfName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue

/** Folders of this computer and of shares that are connected to it. */
class DiskFileSource : FileSource {
    override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk = withContext(Dispatchers.IO) {
        val root = Path.of(folder.path)
        if (!Files.isDirectory(root)) throw FileNotFoundException()
        // Where a share was connected an empty folder may be left over.
        // Taking it for the share would forget everything that was read.
        if (isMountPoint(folder.path) && Files.newDirectoryStream(root).use { !it.iterator().hasNext() }) throw FileNotFoundException()
        val walk = Looking(found).all(root)
        // The connection broke on the way: what is missing is not gone.
        if (!Files.isDirectory(root)) throw FileNotFoundException()
        walk
    }

    /** Several folders at once: over a network most of the time goes by waiting. */
    private class Looking(private val found: suspend (List<ScannedFile>) -> Unit) {
        private val permits = Semaphore(AT_ONCE)
        private val files = ConcurrentLinkedQueue<ScannedFile>()
        private val unreadable = ConcurrentLinkedQueue<String>()

        suspend fun all(root: Path): Walk {
            coroutineScope { look(root, encoded(root), isRoot = true) }
            return Walk(files.sortedBy { it.path }, unreadable.toList())
        }

        private suspend fun CoroutineScope.look(dir: Path, uri: String, isRoot: Boolean = false) {
            val entries = try {
                permits.withPermit {
                    ensureActive()
                    FolderList.of(dir)
                }
            } catch (e: IOException) {
                if (isRoot) throw e
                unreadable += slashed(dir)
                return
            }
            val here = mutableListOf<ScannedFile>()
            for (entry in entries) {
                val path = dir.resolve(entry.name)
                when (entry.kind) {
                    FolderList.Kind.FOLDER -> if (!isHidden(entry.name)) launch { look(path, uri + "/" + encoded(entry.name)) }
                    FolderList.Kind.FILE -> if (isPdfName(entry.name)) here += ScannedFile(uri + "/" + encoded(entry.name), slashed(path), entry.size, entry.modified)
                    FolderList.Kind.UNKNOWN -> {
                        unreadable += slashed(path)
                        // What cannot even be looked at is not taken for deleted.
                        if (isPdfName(entry.name)) unreadable += slashed(dir)
                    }
                    FolderList.Kind.OTHER -> {}
                }
            }
            if (here.isNotEmpty()) {
                files += here
                found(here)
            }
        }
    }

    companion object {
        private const val AT_ONCE = 16

        /** Where a NAS keeps what was deleted, and its thumbnails. */
        private val BINS = setOf("#recycle", "@eadir", "\$recycle.bin", "system volume information")

        private fun isHidden(name: String) = name.startsWith(".") || name.lowercase() in BINS

        private fun isMountPoint(path: String) = listOf("/Volumes/", "/mnt/", "/media/", "/run/media/").any(path::startsWith)

        fun slashed(path: Path): String = path.toString().replace('\\', '/')

        private fun encoded(path: Path) = path.toUri().toString().trimEnd('/')

        /** As [Path.toUri] writes it. That asks for each file whether it is
         *  a folder, which takes its time on a share; here it asks the disk. */
        private fun encoded(name: String) = encoded(LOCAL.resolve(name)).substring(encoded(LOCAL).length + 1)

        private val LOCAL: Path = Path.of(System.getProperty("java.home")).toAbsolutePath()

        fun folder(path: Path): Folder {
            val real = path.toAbsolutePath().normalize()
            return Folder(real.toUri().toString(), slashed(real), real.fileName?.toString() ?: real.toString())
        }
    }
}
