// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val texts by lazy { TextFiles(temporary.root, 1) }

    private fun document(name: String, vararg pages: String, modified: Long = 0) = texts.document(name, *pages, modified = modified)

    private fun find(text: String, vararg documents: Document) = runBlocking { SearchIndex(documents.toList(), texts).search(SearchQuery(text)) }
    private fun excerpt(hit: Hit, text: String) = SearchIndex(emptyList(), texts).excerpt(hit, SearchQuery(text))

    @Test
    fun findsPartsOfWordsWithoutCaseAndAccents() {
        val letter = document("a.pdf", "Ihre Stromrechnung von Café Señorita, Hauptstraße")
        for (text in listOf("rechnung", "STROM", "senorita", "hauptstrasse", "Hauptstraße")) {
            assertEquals(listOf(letter), find(text, letter).map { it.document }, text)
        }
        assertTrue(find("gas", letter).isEmpty())
        assertTrue(find("  ", letter).isEmpty())
    }

    @Test
    fun everyWordHasToBeSomewhere() {
        val letter = document("Waschmaschine.pdf", "Rechnung", "Garantie")
        assertEquals(1, find("garantie rechnung", letter).size)
        assertEquals(1, find("waschmaschine garantie", letter).size)
        assertTrue(find("garantie trockner", letter).isEmpty())
    }

    @Test
    fun thePageWithMostWordsIsOpened() {
        val letter = document("a.pdf", "Rechnung", "nichts", "Rechnung mit Garantie")
        assertEquals(2, find("rechnung garantie", letter).single().page)
        assertEquals(0, find("rechnung", letter).single().page)
    }

    @Test
    fun everyPlaceIsAHitAndOverlappingWordsAreOne() = runBlocking {
        val letter = document("a.pdf", "Rechnung und Stromrechnung", "nichts", "Rechnung")
        val index = SearchIndex(listOf(letter), texts)
        assertEquals(listOf(0, 0, 2), index.hitPages(letter, SearchQuery("rechnung")))
        assertEquals(listOf(0, 0, 2), index.hitPages(letter, SearchQuery("rechnung stromrechnung")))
    }

    @Test
    fun everyPageWithAWordIsAHit() = runBlocking {
        val letter = document("Rechnung.pdf", "nichts", "Rechnung", "", "Garantie", "nichts", "Stromrechnung")
        val index = SearchIndex(listOf(letter), texts)
        assertEquals(listOf(1, 3, 5), index.hitPages(letter, SearchQuery("rechnung garantie")))
        assertEquals(listOf(1, 3, 5), index.hitPages(letter, SearchQuery("rechnung").with("rechnung", setOf("garantie"))))
        assertEquals(emptyList(), index.hitPages(letter, SearchQuery("pdf")))
        assertEquals(emptyList(), index.hitPages(letter, SearchQuery("")))
    }

    @Test
    fun wordsOnOnePageComeFirstThenTheNewest() {
        val apart = document("apart.pdf", "Rechnung", "Garantie", modified = 9)
        val old = document("old.pdf", "Rechnung Garantie", modified = 1)
        val new = document("new.pdf", "Garantie Rechnung", modified = 2)
        assertEquals(listOf(new, old, apart), find("rechnung garantie", apart, old, new).map { it.document })
    }

    @Test
    fun theExcerptShowsAndMarksTheWords() {
        val letter = document("a.pdf", "x ".repeat(300) + "Große Stromrechnung für die Straße " + "y ".repeat(300))
        val excerpt = assertNotNull(excerpt(find("strasse rechnung", letter).single(), "strasse rechnung"))
        assertEquals(listOf("rechnung", "Straße"), excerpt.marks.map { excerpt.text.substring(it) })
        assertTrue(excerpt.text.startsWith("… ") && excerpt.text.endsWith(" …"))
    }

    @Test
    fun aHitInTheNameAloneHasNoExcerpt() {
        val letter = document("Mietvertrag.pdf", "Text")
        assertNull(excerpt(find("miet", letter).single(), "miet"))
    }

    @Test
    fun wordsDoNotReachOverPagesAndDocuments() {
        val first = document("a.pdf", "Strom", "rechnung")
        val second = document("b.pdf", "", "Gas")
        assertTrue(find("stromrechnung", first, second).isEmpty())
        assertTrue(find("rechnungb", first, second).isEmpty())
        assertEquals(1, find("gas", first, second).single().page)
        assertEquals(listOf(second), find("b.pdf", first, second).map { it.document })
    }

    @Test
    fun singleLettersAndOtherAlphabets() {
        val letter = document("1.pdf", "Счет № 7", "x")
        assertEquals(0, find("7", letter).single().page)
        assertEquals(1, find("x", letter).single().page)
        assertEquals(1, find("счет", letter).size)
        assertTrue(find("q", letter).isEmpty())
    }

    /** More text than is read in one piece, compared with the plain way. */
    @Test
    fun theSameHitsAsTheSlowWay() {
        val random = Random(1)
        val syllables = listOf("ver", "si", "che", "rung", "ab", "a", "aa", "rech", "nung", "ß", "ü", " ", " ", " ")
        fun text(length: Int) = buildString { repeat(length) { append(syllables.random(random)) } }
        val pages = List(60) { i -> List(1 + i % 4) { text(if (i == 30) 600_000 else 12_000) } + "a$i" }
        val documents = pages.mapIndexed { i, of -> document("$i", *of.toTypedArray()) }
        for (query in listOf("versicherung", "aaaa", "rechnungab ver", "a7", "a30", "ssssss u", "ungrech")) {
            val words = SearchQuery(query).words
            val expected = documents.indices.filter { i ->
                val all = (pages[i] + "$i").map { it.folded() }
                words.all { word -> all.any { word in it } }
            }
            assertEquals(expected.map { "$it" }.toSet(), find(query, *documents.toTypedArray()).map { it.document.name }.toSet(), query)
        }
        assertEquals(pages[30][1], texts.page(documents[30], 1))
    }
}
