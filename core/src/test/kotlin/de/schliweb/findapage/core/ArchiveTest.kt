// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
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
        override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk =
            if (gone) throw IOException("no access")
            else Walk(files.filter { Paths.isUnder(it.path, folder.path) }, unreadable)
    }
    private val reader = PdfReader { file -> synchronized(read) { read.add(file.path) }; answer(file) }

    private fun indexFile() = File(temporary.root, "documents.json")
    private fun archive(newFiles: (File, Int) -> TextFiles = ::TextFiles) = Archive(temporary.root, source, reader, newFiles = newFiles)
    private fun Archive.text() = contents.value.run { texts.page(documents.single(), 0) }
    private fun textFiles() = temporary.root.list()!!.filter { it.endsWith(".bin") }
    private fun file(name: String, modified: Long = 1, size: Long = 10) = ScannedFile("uri:$name", "briefe/$name", size, modified)

    @Test
    fun onlyWhatChangedIsReadAgain() = runTest {
        files = mutableListOf(file("a.pdf"), file("b.pdf"), file("c.pdf"))
        val archive = archive()
        archive.load()
        archive.add(folder)
        assertEquals(Archive.Summary(added = 3), archive.scan())
        read.clear()
        files = mutableListOf(file("a.pdf"), file("b.pdf", modified = 2), file("d.pdf"))
        assertEquals(Archive.Summary(added = 1, updated = 1, removed = 1, unchanged = 1), archive.scan())
        assertEquals(setOf("briefe/b.pdf", "briefe/d.pdf"), read.toSet())
        assertNull(archive.progress.value)
    }

    @Test
    fun aFileThatDoesNotOpenIsShownAndTriedWithEveryScan() = runTest {
        files = mutableListOf(file("a.pdf"), file("b.pdf"))
        answer = { if ("b.pdf" in it.path) PdfText(State.CLOSED) else PdfText(State.SEARCHABLE, listOf("text")) }
        val archive = archive().apply { load(); add(folder) }
        assertEquals(Archive.Summary(added = 2), archive.scan())
        assertEquals(listOf(null, Silence.CLOSED), archive.contents.value.documents.map { it.silence })
        read.clear()
        assertEquals(Archive.Summary(unchanged = 2), archive.scan())
        assertEquals(listOf("briefe/b.pdf"), read)
        answer = { PdfText(State.SEARCHABLE, listOf("text")) }
        assertEquals(Archive.Summary(updated = 1, unchanged = 1), archive.scan())
        // What was read once is not given up for it.
        files = mutableListOf(file("a.pdf", modified = 2), file("b.pdf"))
        answer = { PdfText(State.CLOSED) }
        assertEquals(1, archive.scan().failed)
        assertEquals(listOf(State.SEARCHABLE, State.SEARCHABLE), archive.contents.value.documents.map { it.state })
    }

    @Test
    fun readsWhileItStillLooks() = runTest {
        val first = CompletableDeferred<Unit>()
        val slow = object : FileSource {
            override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk {
                found(listOf(file("a.pdf")))
                // Goes on only after the first was read.
                first.await()
                found(listOf(file("b.pdf"), file("a.pdf")))
                return Walk(listOf(file("a.pdf"), file("b.pdf")))
            }
        }
        val archive = Archive(temporary.root, slow, { file -> first.complete(Unit); answer(file) }).apply { load(); add(folder) }
        assertEquals(Archive.Summary(added = 2), archive.scan())
    }

    @Test
    fun whatWasReadBeforeAFolderWentAwayStays() = runTest {
        val broken = object : FileSource {
            override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk {
                found(listOf(file("a.pdf")))
                throw IOException("the connection broke")
            }
        }
        val archive = Archive(temporary.root, broken, reader).apply { load(); add(folder) }
        assertEquals(Archive.Summary(added = 1, away = listOf(folder)), archive.scan())
        assertEquals(1, archive.contents.value.documents.size)
    }

    @Test
    fun theTextIsThereAfterARestart() = runTest {
        files = mutableListOf(file("a.pdf"))
        archive().apply { load(); add(folder); scan() }
        val next = archive().apply { load() }
        assertEquals("text of briefe/a.pdf", next.text())
        read.clear()
        assertEquals(Archive.Summary(unchanged = 1), next.scan())
        assertTrue(read.isEmpty())
    }

    @Test
    fun aFolderThatIsAwayCostsNothing() = runTest {
        files = mutableListOf(file("a.pdf"), file("sub/b.pdf"))
        val archive = archive().apply { load(); add(folder); scan() }
        gone = true
        assertEquals(listOf(folder), archive.scan().away)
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
        val archive = archive().apply { load(); add(folder) }
        assertEquals(Archive.Summary(added = 1, failed = 1), archive.scan())
        read.clear()
        archive.scan()
        assertEquals(listOf("briefe/later.pdf"), read)
    }

    @Test
    fun aHalfCopiedFileKeepsTheTextThatWasThere() = runTest {
        files = mutableListOf(file("a.pdf"))
        val archive = archive().apply { load(); add(folder); scan() }
        files = mutableListOf(file("a.pdf", modified = 2))
        answer = { PdfText(State.UNREADABLE) }
        archive.scan()
        assertEquals(State.SEARCHABLE, archive.contents.value.documents.single().state)
        read.clear()
        archive.scan()
        assertEquals(1, read.size)
    }

    @Test
    fun aFullDiskIsMadeUpFor() = runTest {
        files = mutableListOf(file("a.pdf"), file("b.pdf"))
        var full = true
        val archive = archive { directory, generation ->
            object : TextFiles(directory, generation) {
                override fun add(text: PreparedText) = if (full) throw IOException("no space") else super.add(text)
            }
        }
        archive.load()
        archive.add(folder)
        assertEquals(Archive.Summary(failed = 2), archive.scan())
        full = false
        assertEquals(Archive.Summary(added = 2), archive.scan())
        assertEquals(2, archive().apply { load() }.contents.value.documents.size)
    }

    @Test
    fun anOlderIndexIsReadAgainOnce() = runTest {
        files = mutableListOf(file("a.pdf"))
        archive().apply { load(); add(folder); scan() }
        indexFile().writeText(indexFile().readText().replace("\"version\":${Snapshot.CURRENT_VERSION}", "\"version\":1"))
        read.clear()
        val archive = archive().apply { load() }
        assertEquals("text of briefe/a.pdf", archive.text())
        archive.scan()
        archive.scan()
        assertEquals(1, read.size)
        assertEquals(Snapshot.CURRENT_VERSION, Snapshot.read(indexFile())?.version)
    }

    @Test
    fun withoutItsTextTheFolderIsReadAgain() = runTest {
        files = mutableListOf(file("a.pdf"))
        archive().apply { load(); add(folder); scan() }
        temporary.root.listFiles()!!.first { it.name.startsWith("text-") }.writeBytes(ByteArray(3))
        val archive = archive().apply { load() }
        assertEquals(listOf(folder), archive.contents.value.folders)
        assertEquals(1, archive.scan().added)
        assertEquals("text of briefe/a.pdf", archive.text())
    }

    @Test
    fun textNoLongerInUseGoesWithTheNextStart() = runTest {
        val long = "x".repeat(400_000)
        answer = { PdfText(State.SEARCHABLE, listOf(it.modified.toString() + long)) }
        val archive = archive().apply { load() }
        archive.add(folder)
        for (time in 1L..9L) {
            files = mutableListOf(file("a.pdf", modified = time), file("b.pdf", modified = 1))
            archive.scan()
        }
        val before = temporary.root.listFiles()!!.sumOf { it.length() }
        val next = archive().apply { load() }
        assertTrue(temporary.root.listFiles()!!.sumOf { it.length() } < before / 3)
        assertEquals(2, textFiles().size)
        assertEquals("9$long", next.contents.value.run { texts.page(documents.first(), 0) })
        assertEquals(listOf("briefe/a.pdf"), SearchIndex(next.contents.value).search(SearchQuery("9xxx")).map { it.document.path })
        // What is still searched with goes on working.
        assertEquals("9$long", archive.contents.value.run { texts.page(documents.first(), 0) })
        assertEquals(Archive.Summary(unchanged = 2), next.scan())
    }

    private val other = Folder("uri:other", "other", "Other")
    private fun Archive.paths() = contents.value.documents.map { it.path }

    @Test
    fun aRemovedFolderLeavesNothingBehind() = runTest {
        files = mutableListOf(file("a.pdf"), ScannedFile("uri:b", "other/b.pdf", 1, 1))
        val archive = archive().apply { load(); add(folder); add(other); scan() }
        assertEquals(listOf("briefe/a.pdf", "other/b.pdf"), archive.paths())
        archive.remove(folder)
        assertEquals(listOf("other/b.pdf"), archive.paths())
        assertEquals("text of other/b.pdf", archive.text())
        assertTrue(textFiles().none { "briefe" in File(temporary.root, it).readText() })
        assertTrue("briefe" !in indexFile().readText())
        assertEquals(listOf(other), archive().apply { load() }.contents.value.folders)
        archive.remove(other)
        assertEquals(0, textFiles().sumOf { File(temporary.root, it).length() })
        assertTrue(archive.contents.value.folders.isEmpty())
    }

    @Test
    fun oneFolderAwayDoesNotStopTheOther() = runTest {
        files = mutableListOf(file("a.pdf"), ScannedFile("uri:b", "other/b.pdf", 1, 1))
        val halfAway = object : FileSource {
            override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit) = if (folder == other) throw IOException() else source.walk(folder)
        }
        Archive(temporary.root, source, reader).apply { load(); add(folder); add(other); scan() }
        files[0] = file("a.pdf", modified = 2)
        val summary = Archive(temporary.root, halfAway, reader).apply { load() }.scan()
        assertEquals(Archive.Summary(updated = 1, away = listOf(other)), summary)
        assertEquals(2, archive().apply { load() }.contents.value.documents.size)
    }

    @Test
    fun noFileTwiceWhenOneFolderIsInAnother() = runTest {
        files = mutableListOf(file("sub/a.pdf"), file("b.pdf"))
        val inner = Folder("uri:sub", "briefe/sub", "sub")
        val archive = archive().apply { load(); add(inner); scan(); add(inner) }
        assertEquals(1, archive.contents.value.folders.size)
        read.clear()
        files[0] = files[0].copy(uri = "uri:new")
        archive.add(folder)
        assertEquals(listOf(folder), archive.contents.value.folders)
        assertEquals(Archive.Summary(added = 1, unchanged = 1), archive.scan())
        assertEquals(listOf("briefe/b.pdf"), read)
        assertEquals("uri:new", archive.contents.value.documents.last().uri)
        archive.add(inner)
        assertEquals(listOf(folder), archive.contents.value.folders)
    }

    @Test
    fun aDamagedIndexIsStartedAnew() = runTest {
        indexFile().writeText("{\"version\":1,\"docu")
        val archive = archive().apply { load() }
        assertTrue(archive.contents.value.folders.isEmpty())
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
