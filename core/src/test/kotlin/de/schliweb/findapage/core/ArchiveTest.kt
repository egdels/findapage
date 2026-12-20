// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArchiveTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder = Folder("uri:briefe", "briefe", "Briefe")
    private var files = mutableListOf<ScannedFile>()
    private var unreadable = listOf<String>()
    private var gone = false
    private val read = mutableListOf<String>()
    private var answer: (ScannedFile) -> PdfText = { PdfText(State.SEARCHABLE, listOf("text of ${it.path}")) }

    private val source = object : FileSource {
        override suspend fun walk(folder: Folder): Walk =
            if (gone) throw IOException("no access") else Walk(files.toList(), unreadable)
    }
    private val reader = PdfReader { file -> synchronized(read) { read.add(file.path) }; answer(file) }

    private fun indexFile() = File(temporary.root, "index.json")
    private fun archive(store: ArchiveStore = JsonArchiveStore(indexFile())) = Archive(store, source, reader)
    private fun file(name: String, modified: Long = 1, size: Long = 10) = ScannedFile("uri:$name", "briefe/$name", size, modified)

    @Test
    fun onlyWhatChangedIsReadAgain() = runTest {
        files = mutableListOf(file("a.pdf"), file("b.pdf"), file("c.pdf"))
        val archive = archive()
        archive.load()
        archive.choose(folder)
        assertEquals(Archive.Summary(added = 3), archive.scan())
        read.clear()
        files = mutableListOf(file("a.pdf"), file("b.pdf", modified = 2), file("d.pdf"))
        assertEquals(Archive.Summary(added = 1, updated = 1, removed = 1, unchanged = 1), archive.scan())
        assertEquals(setOf("briefe/b.pdf", "briefe/d.pdf"), read.toSet())
        assertNull(archive.progress.value)
    }

    @Test
    fun theTextIsThereAfterARestart() = runTest {
        files = mutableListOf(file("a.pdf"))
        archive().apply { load(); choose(folder); scan() }
        val next = archive().apply { load() }
        assertEquals("text of briefe/a.pdf", next.contents.value.documents.single().pages.single())
        read.clear()
        assertEquals(Archive.Summary(unchanged = 1), next.scan())
        assertTrue(read.isEmpty())
    }

    @Test
    fun aFolderThatIsAwayCostsNothing() = runTest {
        files = mutableListOf(file("a.pdf"), file("sub/b.pdf"))
        val archive = archive().apply { load(); choose(folder); scan() }
        gone = true
        assertFailsWith<IOException> { archive.scan() }
        assertEquals(2, archive.contents.value.documents.size)
        gone = false
        files = mutableListOf(file("a.pdf"))
        unreadable = listOf("briefe/sub")
        assertEquals(0, archive.scan().removed)
        unreadable = emptyList()
        assertEquals(1, archive.scan().removed)
    }

    @Test
    fun whatNeverOpensIsLeftAloneAndWhatFailedIsTriedAgain() = runTest {
        files = mutableListOf(file("broken.pdf"), file("later.pdf"))
        answer = { if ("later" in it.path) throw IOException() else PdfText(State.UNREADABLE) }
        val archive = archive().apply { load(); choose(folder) }
        assertEquals(Archive.Summary(added = 1, failed = 1), archive.scan())
        read.clear()
        archive.scan()
        assertEquals(listOf("briefe/later.pdf"), read)
    }

    @Test
    fun aHalfCopiedFileKeepsTheTextThatWasThere() = runTest {
        files = mutableListOf(file("a.pdf"))
        val archive = archive().apply { load(); choose(folder); scan() }
        files = mutableListOf(file("a.pdf", modified = 2))
        answer = { PdfText(State.UNREADABLE) }
        archive.scan()
        assertEquals(State.SEARCHABLE, archive.contents.value.documents.single().state)
        read.clear()
        archive.scan()
        assertEquals(1, read.size)
    }

    @Test
    fun aFullDiskKeepsTheTextAndIsMadeUpFor() = runTest {
        files = mutableListOf(file("a.pdf"))
        val disk = JsonArchiveStore(indexFile())
        var full = true
        val archive = archive(object : ArchiveStore {
            override fun load() = disk.load()
            override fun save(snapshot: Snapshot) = if (full) throw IOException("no space") else disk.save(snapshot)
        })
        archive.load()
        archive.choose(folder)
        archive.scan()
        assertEquals(1, archive.contents.value.documents.size)
        assertNull(disk.load())
        full = false
        archive.scan()
        assertEquals(1, disk.load()?.documents?.size)
    }

    @Test
    fun anOlderIndexIsReadAgainOnce() = runTest {
        files = mutableListOf(file("a.pdf"))
        val old = Document("uri:a.pdf", "briefe/a.pdf", 10, 1, State.SEARCHABLE, listOf("old"))
        JsonArchiveStore(indexFile()).save(Snapshot(0, folder, listOf(old)))
        val archive = archive().apply { load() }
        assertEquals("old", archive.contents.value.documents.single().pages.single())
        archive.scan()
        archive.scan()
        assertEquals(1, read.size)
        assertEquals(Snapshot.CURRENT_VERSION, JsonArchiveStore(indexFile()).load()?.version)
    }

    @Test
    fun aDamagedIndexIsStartedAnew() = runTest {
        indexFile().writeText("{\"version\":1,\"docu")
        val archive = archive().apply { load() }
        assertNull(archive.contents.value.folder)
    }

    @Test
    fun onlyPdfsAreListed() = runTest {
        val root = temporary.newFolder("real")
        listOf("a.pdf", "B.PDF", ".hidden.pdf", "c.jpg", "sub/d.pdf").forEach {
            File(root, it).apply { parentFile.mkdirs() }.writeText("x")
        }
        val walk = LocalFileSource().walk(Folder("", root.path, "real"))
        assertEquals(listOf("B.PDF", "a.pdf", "d.pdf"), walk.files.map { Paths.lastComponent(it.path) })
    }
}
