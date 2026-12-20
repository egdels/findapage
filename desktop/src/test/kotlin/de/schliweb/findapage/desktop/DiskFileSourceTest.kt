// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.ScannedFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentLinkedQueue

class DiskFileSourceTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val root: Path by lazy { temporary.root.toPath().toRealPath() }

    private fun write(name: String, size: Int = 3) = root.resolve(name).also {
        Files.createDirectories(it.parent)
        Files.write(it, ByteArray(size))
        Files.setLastModifiedTime(it, FileTime.fromMillis(1_700_000_000_123 + size))
    }

    @Test
    fun findsPdfsWithSizeTimeAndUri() = runBlocking<Unit> {
        val wanted = listOf("a.pdf", "Über uns/Größe #1 100%.PDF", "Über uns/tief/e\u0301 b.pdf", "x.pdf.d/c.pdf").mapIndexed { i, name -> write(name, i * 1000) }
        for (other in listOf("b.txt", ".hidden/d.pdf", ".e.pdf", "#recycle/f.pdf", "@eaDir/g.pdf")) write(other)
        Files.createDirectory(root.resolve("folder.pdf"))
        Files.createSymbolicLink(root.resolve("link.pdf"), wanted[0])
        val told = ConcurrentLinkedQueue<ScannedFile>()
        val walk = DiskFileSource().walk(DiskFileSource.folder(root)) { told += it }
        // As Java itself sees them.
        val want = wanted.map { file ->
            val listed = Files.newDirectoryStream(file.parent).use { stream -> stream.first { Files.isSameFile(it, file) && !Files.isSymbolicLink(it) } }
            ScannedFile(listed.toUri().toString(), listed.toString(), Files.size(file), Files.getLastModifiedTime(file).toMillis())
        }.sortedBy { it.path }
        assertEquals(want, walk.files)
        assertEquals(want, told.sortedBy { it.path })
        assertEquals(emptyList<String>(), walk.unreadable)
    }

    @Test
    fun bothWaysOfListingAgree() {
        repeat(3000) { write("many/a rather long name of a file, so that it takes several rounds $it.pdf", it % 7) }
        write("many/folder/a.pdf")
        fun seen(entries: List<FolderList.Entry>) = entries.map { listOf(it.name, it.kind, if (it.kind == FolderList.Kind.FILE) it.size to it.modified else null) }.toSet()
        val dir = root.resolve("many")
        assertEquals(3001, FolderList.of(dir).size)
        assertEquals(seen(FolderList.plain(dir)), seen(FolderList.of(dir)))
    }

    @Test
    fun aFolderThatMayNotBeOpenedIsNotTakenForEmpty() = runBlocking<Unit> {
        write("open/a.pdf")
        val closed = write("closed/b.pdf").parent
        closed.toFile().setReadable(false)
        try {
            val walk = DiskFileSource().walk(DiskFileSource.folder(root))
            assertEquals(1, walk.files.size)
            assertEquals(listOf(DiskFileSource.slashed(closed)), walk.unreadable)
        } finally {
            closed.toFile().setReadable(true)
        }
        assertThrows(FileNotFoundException::class.java) { runBlocking { DiskFileSource().walk(DiskFileSource.folder(root.resolve("none"))) } }
    }
}
