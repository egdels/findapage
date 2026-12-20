// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import de.schliweb.findapage.core.ocr.Box
import de.schliweb.findapage.core.ocr.OcrEngine
import de.schliweb.findapage.core.ocr.OcrLine
import de.schliweb.findapage.core.ocr.OcrWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecognitionTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder = Folder("uri:briefe", "briefe", "Briefe")
    private var files = listOf(ScannedFile("uri:a", "briefe/a.pdf", 10, 1))
    private var pageCount = 2
    private val source = object : FileSource {
        override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit) = Walk(files, emptyList())
    }
    private var layer: List<String>? = null
    private val reader = PdfReader { PdfText(if (layer == null) State.NO_TEXT else State.SEARCHABLE, layer ?: List(pageCount) { "" }) }

    private suspend fun archive() = Archive(temporary.root, source, reader).apply { load(); add(folder); scan() }
    private fun page(text: String) = RecognizedPage(text, listOf(Placed(0, text.length, Spot(0f, 0.25f, 0.5f, 1f))))
    private fun Archive.document() = contents.value.documents.first()
    private fun Archive.text(index: Int) = contents.value.texts.page(document(), index)
    private fun attempts() = File(temporary.root, "attempts.json")

    private val twoPages = Recognizer { _, pages, page -> for (i in pages) page(page("Seite $i")) }

    @Test
    fun whatWasReadOffPicturesIsFoundAlsoAfterARestart() = runTest {
        archive().recognize(twoPages)
        val next = archive()
        assertEquals(State.SEARCHABLE, next.document().state)
        assertEquals("Seite 1", next.text(1))
        val placed = next.contents.value.texts.words(next.document(), 1).single()
        assertEquals(0 to 7, placed.start to placed.end)
        assertEquals(0.25f, placed.spot.top, 0.001f)
        assertEquals(1, SearchIndex(next.contents.value).search(SearchQuery("seite")).size)
        assertTrue(!attempts().exists())
        next.recognize { _, _, _ -> error("nothing waits") }
    }

    @Test
    fun aDocumentWithoutAnyWritingIsNotReadAgain() = runTest {
        val archive = archive()
        archive.recognize { _, _, page -> repeat(2) { page(RecognizedPage("", emptyList())) } }
        assertEquals(State.NO_TEXT, archive.document().state)
        assertTrue(!archive.document().waitsForRecognition)
    }

    private suspend fun better(everything: Boolean) =
        Archive(temporary.root, source, reader, recognition = Archive.RecognitionVersion(2, everything)).apply { load(); scan() }

    @Test
    fun aBetterRecognitionReadsPicturesOnceMoreButKeepsTextOfTheFile() = runTest {
        layer = listOf("Text der Datei", "")
        archive().recognize { _, _, page -> page(page("ungenau")) }
        val next = better(everything = true)
        assertEquals(listOf("Text der Datei", ""), listOf(next.text(0), next.text(1)))
        next.recognize { _, pages, page ->
            assertEquals(listOf(1), pages)
            page(page("genau"))
        }
        assertEquals("genau", next.text(1))
        // Only once.
        val last = better(everything = true)
        assertEquals("genau", last.text(1))
        last.recognize { _, _, _ -> error("nothing waits") }
    }

    @Test
    fun aBetterRecognitionOnThePhoneTriesOnlyWhatHasNoText() = runTest {
        files = listOf(ScannedFile("uri:a", "briefe/a.pdf", 10, 2), ScannedFile("uri:b", "briefe/b.pdf", 10, 1))
        archive().recognize { document, pages, page -> for (i in pages) page(if (document.uri == "uri:a") page("Seite $i") else RecognizedPage("", emptyList())) }
        val next = better(everything = false)
        assertEquals(listOf("uri:b"), next.contents.value.documents.filter { it.waitsForRecognition }.map { it.uri })
        next.recognize(twoPages)
        better(everything = false).recognize { _, _, _ -> error("nothing waits") }
    }

    @Test
    fun goesOnWhereItWasStopped() = runTest {
        val archive = archive()
        assertFailsWith<CancellationException> {
            archive.recognize { _, _, page ->
                page(page("Seite 0"))
                throw CancellationException()
            }
        }
        val next = archive()
        assertEquals(1, next.document().recognized)
        next.recognize { _, pages, page ->
            assertEquals(listOf(1), pages)
            page(page("Seite 1"))
        }
        assertEquals(listOf("Seite 0", "Seite 1"), listOf(next.text(0), next.text(1)))
        assertNull(next.recognizing.value)
    }

    @Test
    fun aFileThatIsAwayIsTriedAgainAndStopsNoOther() = runTest {
        files = listOf(ScannedFile("uri:a", "briefe/a.pdf", 10, 2), ScannedFile("uri:b", "briefe/b.pdf", 10, 1))
        val archive = archive()
        repeat(5) { archive.recognize { document, pages, page -> if (document.uri == "uri:a") throw IOException() else twoPages.read(document, pages, page) } }
        assertEquals(listOf(true, false), archive.contents.value.documents.map { it.waitsForRecognition })
    }

    @Test
    fun whatEndsTheAppThreeTimesIsLeftAlone() = runTest {
        archive()
        // A crash leaves the note behind.
        attempts().writeText("""{"briefe/a.pdf":{"from":0,"count":3},"briefe/b.pdf":{"from":0,"count":1}}""")
        val archive = archive()
        archive.recognize { _, _, _ -> error("must not be opened") }
        assertTrue(!archive.document().waitsForRecognition)
        assertEquals(emptyList(), archive.contents.value.texts.words(archive.document(), 1))
        assertTrue("b.pdf" in attempts().readText())
    }

    @Test
    fun scanAndRecognitionDoNotUndoEachOther() = runTest {
        files = listOf(ScannedFile("uri:a", "briefe/a.pdf", 10, 5), ScannedFile("uri:b", "briefe/b.pdf", 10, 4), ScannedFile("uri:c", "briefe/c.pdf", 10, 3))
        archive()
        val looking = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val slow = object : FileSource {
            override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk {
                found(listOf(files[0]))
                looking.complete(Unit)
                goOn.await()
                // b has changed, c is gone, d is new.
                return Walk(listOf(files[0], files[1].copy(modified = 9), ScannedFile("uri:d", "briefe/d.pdf", 10, 1)))
            }
        }
        val archive = Archive(temporary.root, slow, reader).apply { load() }
        val scan = async { archive.scan() }
        looking.await()
        archive.recognize { document, pages, page ->
            if (document.path.endsWith("b.pdf")) {
                // The scan ends while the old b is being read.
                goOn.complete(Unit)
                scan.await()
            }
            for (i in pages) page(page("${document.name} $i"))
        }
        val there = archive.contents.value
        assertEquals(listOf("a.pdf", "b.pdf", "d.pdf"), there.documents.map { it.name })
        // d came during the run; the new b is for the next one.
        assertEquals(listOf("a.pdf 0", "", "d.pdf 0"), there.documents.map { there.texts.page(it, 0) })
        assertEquals(listOf(false, true, false), there.documents.map { it.waitsForRecognition })
        archive.recognize(twoPages)
        val next = Archive(temporary.root, slow, reader).apply { load() }.contents.value
        assertEquals(listOf("a.pdf 0", "Seite 0", "d.pdf 0"), next.documents.map { next.texts.page(it, 0) })
    }

    @Test
    fun loadingAgainDoesNotWaitForTheRecognition() = runTest {
        val archive = archive()
        var loaded = false
        archive.recognize { _, _, _ ->
            withTimeout(1_000) { archive.load() }
            loaded = true
        }
        assertTrue(loaded)
    }

    @Test
    fun aLongDocumentIsOnTheDiskBeforeItsEnd() = runTest {
        pageCount = 30
        var time = 0L
        val archive = Archive(temporary.root, source, reader, clock = { time }).apply { load(); add(folder); scan() }
        archive.recognize { _, _, page ->
            repeat(30) {
                time += 5_000
                page(page("Seite $it"))
                assertEquals(it + 1, archive.recognizing.value!!.read)
                // What another start of the app would find now.
                if (it == 24) assertEquals(20, Archive(temporary.root, source, reader).apply { load() }.document().recognized)
            }
        }
    }

    @Test
    fun onlyThePagesWithoutTextAreRead() = runTest {
        layer = listOf("Brief", "", "Anlage", "")
        val archive = archive()
        assertEquals(2, archive.document().waiting)
        archive.recognize { _, pages, page ->
            assertEquals(listOf(1, 3), pages)
            for (i in pages) page(page("Bild $i"))
        }
        val next = archive()
        assertEquals(listOf("Brief", "Bild 1", "Anlage", "Bild 3"), List(4) { next.text(it) })
        assertEquals(listOf(0, 1, 0, 1), List(4) { next.contents.value.texts.words(next.document(), it).size })
        assertTrue(!next.document().waitsForRecognition)
    }

    @Test
    fun aStopBetweenPagesWithTextKeepsWhatIsLeft() = runTest {
        layer = listOf("", "Brief", "", "")
        val archive = archive()
        assertFailsWith<CancellationException> {
            archive.recognize { _, _, page ->
                page(page("Bild 0"))
                throw CancellationException()
            }
        }
        val next = archive()
        assertEquals(2, next.document().waiting)
        next.recognize { _, pages, page -> assertEquals(listOf(2, 3), pages); for (i in pages) page(page("Bild $i")) }
        assertEquals(listOf("Bild 0", "Brief", "Bild 2", "Bild 3"), List(4) { next.text(it) })
    }

    @Test
    fun anIndexWithoutTheCountGetsItWhileLoading() = runTest {
        layer = listOf("Brief", "")
        archive()
        val index = File(temporary.root, "documents.json")
        val older = index.readText().replace(Regex(",\"waiting\":\\d+"), "")
        assertTrue(older != index.readText())
        index.writeText(older)
        val archive = Archive(temporary.root, source, { error("nothing is read again") }).apply { load(); scan() }
        assertEquals(1, archive.document().waiting)
        assertEquals("Brief", archive.text(0))
    }

    @Test
    fun aChangedFileIsReadAnew() = runTest {
        archive().recognize(twoPages)
        files = listOf(ScannedFile("uri:a", "briefe/a.pdf", 10, 9))
        assertTrue(archive().document().waitsForRecognition)
    }

    private fun read(degrees: Int, vararg lines: List<OcrWord>) = OcrEngine.Upright(degrees, 100, 200, lines.map { OcrLine(it) })
    private fun word(text: String, left: Double = 10.0, top: Double = 20.0) = OcrWord(text, Box(left, top, left + 40, top + 10), 1f)

    @Test
    fun wordsAreJoinedAcrossLinesAndKeepTheirPlaces() {
        val page = RecognizedPage.of(read(0, listOf(word("Ihre"), word("Strom-", 50.0)), listOf(word("rechnung", top = 40.0), word("2024", 60.0, 40.0)), listOf(word("Haus-")), listOf(word("und"))))
        assertEquals("Ihre Stromrechnung 2024 Haus- und", page.text)
        assertEquals(listOf("Ihre", "Strom", "rechnung", "2024", "Haus-", "und"), page.words.map { page.text.substring(it.start, it.end) })
        // Both halves are marked, each on its line.
        val marks = spots(page.text, page.words, SearchQuery("stromrechnung"))
        assertEquals(listOf(0.1f, 0.2f), marks.single().map { it.top })
    }

    @Test
    fun aPartOfAWordIsMarkedInItsPlace() {
        val page = RecognizedPage.of(read(0, listOf(word("Grundsteuer"))))
        val mark = spots(page.text, page.words, SearchQuery("steuer")).single().single()
        assertEquals(0.1f + 0.4f * 5 / 11, mark.left, 0.001f)
        assertEquals(0.5f, mark.right, 0.001f)
    }

    @Test
    fun placesAreThoseOfThePageAsItLies() {
        fun spot(degrees: Int) = RecognizedPage.of(read(degrees, listOf(word("x")))).words.single().spot
        assertEquals(Spot(0.1f, 0.1f, 0.5f, 0.15f), spot(0))
        // Turned a quarter clockwise the page's left edge is on top: its foot is on the left.
        assertEquals(Spot(0.1f, 0.5f, 0.15f, 0.9f), spot(90))
        assertEquals(0.5f, spot(180).left, 0.001f)
        assertEquals(Spot(0.85f, 0.1f, 0.9f, 0.5f), spot(270))
    }
}
