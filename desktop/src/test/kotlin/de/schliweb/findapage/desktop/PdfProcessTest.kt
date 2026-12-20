// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.cleanPageText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.Random

class PdfProcessTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val letter = listOf("Sehr geehrte Damen und Herren,", "anbei die Strom-", "rechnung für das Jahr.", "Die Rechnung ist (bald) fällig.")
    private fun path(name: String): Path = folder.root.toPath().resolve(name)
    private fun scanned(path: Path) = ScannedFile("", path.toString(), Files.size(path), 0)

    @Test
    fun textOfEveryPage() = runBlocking {
        val file = Pdfs.write(path("a.pdf"), letter, emptyList(), listOf("Seite drei"))
        val text = DiskPdfReader().use { it.read(scanned(file)) }
        assertEquals(State.SEARCHABLE, text.state)
        assertEquals(listOf("Sehr geehrte Damen und Herren, anbei die Stromrechnung für das Jahr. Die Rechnung ist (bald) fällig.", "", "Seite drei"), text.pages)
    }

    @Test
    fun whatIsNoPdfIsUnreadableAndTheReaderGoesOn() = runBlocking {
        DiskPdfReader().use { reader ->
            assertEquals(State.UNREADABLE, reader.read(scanned(Files.write(path("no.pdf"), ByteArray(5000) { 7 }))).state)
            val closed = scanned(Files.write(path("closed.pdf"), ByteArray(5000) { 7 }))
            // Windows has no such switch.
            if (File(closed.path).setReadable(false)) assertEquals(State.CLOSED, reader.read(closed).state)
            assertEquals(State.CLOSED, reader.read(closed.copy(path = closed.path + " not there.pdf")).state)
            assertThrows(java.nio.file.NoSuchFileException::class.java) { runBlocking { reader.read(closed.copy(path = closed.path + " away/a.pdf")) } }
            assertEquals(State.UNREADABLE, reader.read(scanned(Files.write(path("empty.pdf"), ByteArray(0)))).state)
            assertEquals(State.NO_TEXT, reader.read(scanned(Pdfs.write(path("blank.pdf"), emptyList()))).state)
            assertEquals(State.SEARCHABLE, reader.read(scanned(Pdfs.write(path("a.pdf"), letter))).state)
        }
    }

    @Test
    fun aFileThatIsAwayIsNotDamaged() {
        PdfProcess().use { process -> assertThrows(NoSuchFileException::class.java) { process.text(path("away.pdf"), 10, 1000) } }
    }

    @Test
    fun damagedFilesDoNotEndTheReading() = runBlocking {
        val random = Random(3)
        val good = Files.readAllBytes(Pdfs.write(path("a.pdf"), letter, letter))
        DiskPdfReader().use { reader ->
            repeat(60) { i ->
                val bytes = good.copyOf(if (i % 2 == 0) good.size else random.nextInt(good.size) + 1)
                repeat(1 + i / 4) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
                reader.read(scanned(Files.write(path("$i.pdf"), bytes)))
            }
            assertEquals(State.SEARCHABLE, reader.read(scanned(path("a.pdf"))).state)
        }
    }

    @Test
    fun aPageIsDrawnWholeAndInPart() {
        val file = Pdfs.write(path("a.pdf"), letter)
        PdfProcess().use { process ->
            assertEquals(1, process.open(file))
            val page = process.draw(0, 595)
            assertEquals(842, page.height)
            fun dark(drawn: Drawn) = (0 until drawn.width * drawn.height).count { drawn.pixels.get(4 * it).toInt() and 0xFF < 128 }
            assertTrue(dark(page) in 200..5000)
            val lower = process.draw(0, 595, floatArrayOf(0f, .5f, 1f, 1f))
            assertEquals(0, dark(lower))
            val upper = process.draw(0, 1190, floatArrayOf(0f, 0f, 1f, .25f))
            assertEquals(1190, upper.width)
            assertTrue(dark(upper) > dark(page))
            assertThrows(Damaged::class.java) { process.draw(7, 595) }
            assertTrue(process.alive)
        }
    }

    @Test
    fun marksStandOnTheWordsAlsoWhenCutAndTurned() {
        for (rotate in listOf(0, 90)) PdfProcess().use { process ->
            process.open(Pdfs.write(path("a$rotate.pdf"), letter, rotate = rotate))
            val letters = process.letters(0)
            val marks = marks(cleanPageText(letters.text), letters, SearchQuery("rechnung stromrechnung"))
            // On a turned page PDFium gives the lines in another order, and the cut word is two.
            assertEquals(if (rotate == 0) listOf(2, 1) else listOf(1, 1), marks.map { it.size })
            val page = process.draw(0, 1000)
            for (spot in marks.flatten()) {
                fun dark(left: Float, top: Float, right: Float, bottom: Float): Int {
                    var count = 0
                    for (y in (top * page.height).toInt() until (bottom * page.height).toInt()) for (x in (left * page.width).toInt() until (right * page.width).toInt()) {
                        if (page.pixels.get(4 * (y * page.width + x)).toInt() and 0xFF < 128) count++
                    }
                    return count
                }
                assertTrue("$rotate $spot", dark(spot.left, spot.top, spot.right, spot.bottom) > 100)
                assertEquals("long side", rotate == 90, (spot.bottom - spot.top) * page.ratio > spot.right - spot.left)
            }
        }
    }

    @Test
    fun onlyThePartsThatAreNeededAreRead() {
        // A big picture in a file must not go through a slow network for its text.
        val file = Pdfs.write(path("big.pdf"), letter, padding = 40 shl 20)
        PdfProcess().use { process ->
            assertTrue("rechnung" in process.text(file, 10, 10_000).single())
            assertTrue("${process.bytesGiven}", process.bytesGiven < 4 shl 20)
        }
    }

    @Test
    fun picturesAreLeftOutForTheTextOnly() {
        val file = Scans.write(path("scan.pdf"), List(3) { Scans.page(it) }, noise = 10)
        PdfProcess().use { process ->
            assertEquals(listOf("", "", ""), process.text(file, 10, 10_000))
            assertTrue("${process.bytesGiven} of ${Files.size(file)}", process.bytesGiven < Files.size(file) / 10)
            process.open(file)
            val page = process.draw(1, 800)
            assertTrue((0 until page.width * page.height).count { page.pixels.get(4 * it).toInt() and 0xFF < 128 } > 5000)
        }
    }

    @Test
    fun theProcessIsShutIn() {
        val secret = Files.createTempFile(Path.of(System.getProperty("user.home")), ".findapage-test", ".txt")
        try {
            Files.writeString(secret, "x")
            val command = PdfProcess.command().toMutableList()
            val main = command.indexOf("de.schliweb.findapage.desktop.PdfWorkerKt")
            command[main] = "de.schliweb.findapage.desktop.ProbeKt"
            val said = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                PdfProcess.start(command + listOf(secret.toString(), path("a").toString(), server.localPort.toString())).inputStream.bufferedReader().readText()
            }
            assertEquals("read no, write no, net no, delete no, run no", said.trim())
        } finally {
            Files.delete(secret)
        }
    }

    @Test
    fun aReaderThatCrashedIsReplaced() = runBlocking {
        val file = Pdfs.write(path("a.pdf"), letter)
        val process = PdfProcess()
        process.kill()
        assertThrows(Damaged::class.java) { process.text(file, 1, 10) }
        assertFalse(process.alive)
        process.close()
        assertEquals(State.SEARCHABLE, DiskPdfReader().use { it.read(scanned(file)) }.state)
    }

    @Test
    fun argumentsForWindowsAreQuoted() {
        assertEquals("a", quoted("a"))
        assertEquals("\"C:\\a b\\\\\"", quoted("C:\\a b\\"))
        assertEquals("\"a\\\"b\"", quoted("a\"b"))
    }
}
