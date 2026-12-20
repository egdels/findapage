// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.FileSource
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.Walk
import de.schliweb.findapage.core.isPdfName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Folders of this computer and of shares that are connected to it. */
class DiskFileSource : FileSource {
    override suspend fun walk(folder: Folder): Walk = withContext(Dispatchers.IO) {
        val root = Path.of(folder.path)
        if (!Files.isDirectory(root)) throw FileNotFoundException()
        // Where a share was connected an empty folder may be left over.
        // Taking it for the share would forget everything that was read.
        if (isMountPoint(folder.path) && Files.newDirectoryStream(root).use { !it.iterator().hasNext() }) throw FileNotFoundException()
        val files = mutableListOf<ScannedFile>()
        val unreadable = mutableListOf<String>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attributes: BasicFileAttributes): FileVisitResult {
                ensureActive()
                return if (dir != root && isHidden(dir.fileName.toString())) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                if (attributes.isRegularFile && isPdfName(file.fileName.toString())) {
                    files += ScannedFile(file.toUri().toString(), slashed(file), attributes.size(), attributes.lastModifiedTime().toMillis())
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, e: IOException): FileVisitResult {
                if (file == root) throw e
                unreadable += slashed(file)
                // What cannot even be looked at is not taken for deleted.
                if (isPdfName(file.fileName.toString())) unreadable += slashed(file.parent)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, e: IOException?): FileVisitResult {
                if (e != null) unreadable += slashed(dir)
                return FileVisitResult.CONTINUE
            }
        })
        // The connection broke on the way: what is missing is not gone.
        if (!Files.isDirectory(root)) throw FileNotFoundException()
        Walk(files.sortedBy { it.path }, unreadable)
    }

    companion object {
        /** Where a NAS keeps what was deleted, and its thumbnails. */
        private val BINS = setOf("#recycle", "@eadir", "\$recycle.bin", "system volume information")

        private fun isHidden(name: String) = name.startsWith(".") || name.lowercase() in BINS

        private fun isMountPoint(path: String) = listOf("/Volumes/", "/mnt/", "/media/", "/run/media/").any(path::startsWith)

        fun slashed(path: Path): String = path.toString().replace('\\', '/')

        fun folder(path: Path): Folder {
            val real = path.toAbsolutePath().normalize()
            return Folder(real.toUri().toString(), slashed(real), real.fileName?.toString() ?: real.toString())
        }
    }
}
