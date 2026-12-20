// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.Place
import de.schliweb.findapage.core.RecognizedPage
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.spots
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path

class DiskPictureReaderTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val letter = listOf("Stadt Musterhausen", "", "Bescheid über die Grundsteuer", "Der Betrag von 412,80 Euro ist am 15. Februar fällig.", "Bitte bewahren Sie dieses Schreiben auf.", "Mit freundlichen Grüßen")

    private fun read(path: Path, count: Int, reader: DiskPictureReader): List<RecognizedPage> = runBlocking {
        val pages = mutableListOf<RecognizedPage>()
        reader.read(Document("", path.toString(), 0, 0, State.NO_TEXT, count, Place(0, 0, 0, 0)), (0 until count).toList()) { pages += it }
        pages
    }

    @Test
    fun readsPagesHoweverTheyLieAndLeavesOutBlankOnes() = DiskPictureReader().use { reader ->
        for (turn in listOf(0, 90, 180, 270)) {
            val file = Scans.write(folder.root.toPath().resolve("$turn.pdf"), listOf(letter, emptyList(), letter + "Seite drei"), turn)
            val pages = read(file, 3, reader)
            assertEquals(3, pages.size)
            assertEquals("", pages[1].text)
            for (word in listOf("Musterhausen", "Grundsteuer", "412,80", "fällig", "Grüßen")) assertTrue("$turn $word", word in pages[0].text)
            assertTrue("drei" in pages[2].text)
            val spot = spots(pages[0].text, pages[0].words, SearchQuery("musterhausen")).single().single()
            // Near the upper left corner of the sheet, wherever that is now.
            val (x, y) = (spot.left + spot.right) / 2 to (spot.top + spot.bottom) / 2
            assertTrue("$turn $spot", when (turn) { 0 -> x < .4 && y < .2; 90 -> x > .8 && y < .4; 180 -> x > .6 && y > .8; else -> x < .2 && y > .6 })
        }
    }

    @Test
    fun readsWritingThatIsVerySmall() = DiskPictureReader().use { reader ->
        val lines = List(30) { "Kleingedrucktes über die Versicherung" }
        val notes = read(Scans.write(folder.root.toPath().resolve("notes.pdf"), listOf(lines), size = 13f), 1, reader).single().text
        assertTrue(notes, notes.split("Versicherung").size > 27)
        // Two tiny lines on an otherwise empty page.
        val tiny = read(Scans.write(folder.root.toPath().resolve("tiny.pdf"), listOf(lines.take(2)), size = 10f), 1, reader).single().text
        assertTrue(tiny, "Versicherung" in tiny)
    }

    /** -Ptrial=FOLDER: how fast and how well, with invented pages. */
    @Test
    fun measure() {
        assumeNotNull(System.getProperty("trial"))
        val pages = List(24) { Scans.page(it) }
        fun words(text: String) = text.split(Regex("[^\\p{L}\\d]+")).filter { it.length >= 5 }
        for ((name, blur, noise) in listOf(Triple("clean", 1, 4), Triple("blurred", 5, 14))) {
            val file = Scans.write(folder.root.toPath().resolve("$name.pdf"), pages, blur = blur, noise = noise)
            for ((atOnce, readers) in listOf(1 to 4, 1 to 8, 2 to 8, 3 to 8, 4 to 8, 4 to 10)) DiskPictureReader(atOnce, readers).use { reader ->
                read(file, 1, reader)
                val start = System.nanoTime()
                val read = read(file, pages.size, reader)
                val time = (System.nanoTime() - start) / 1e6 / pages.size
                var found = 0
                var all = 0
                for ((i, page) in pages.withIndex()) {
                    val there = words(read[i].text).groupingBy { it }.eachCount().toMutableMap()
                    for (word in words(page.joinToString(" "))) {
                        all++
                        if ((there[word] ?: 0) > 0) { found++; there[word] = there.getValue(word) - 1 }
                    }
                }
                println("MEASURE %s, %d pages at once, %d readers: %.0f ms a page, %.2f %% of %d words".format(name, atOnce, readers, time, 100.0 * found / all, all))
            }
        }
    }
}
