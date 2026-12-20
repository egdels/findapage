// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchTest {
    private fun document(name: String, vararg pages: String, modified: Long = 0) =
        Document("uri:$name", "Briefe/$name", 1, modified, State.SEARCHABLE, pages.toList())

    private fun find(text: String, vararg documents: Document) = SearchIndex(documents.toList()).search(SearchQuery(text))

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
    fun wordsOnOnePageComeFirstThenTheNewest() {
        val apart = document("apart.pdf", "Rechnung", "Garantie", modified = 9)
        val old = document("old.pdf", "Rechnung Garantie", modified = 1)
        val new = document("new.pdf", "Garantie Rechnung", modified = 2)
        assertEquals(listOf(new, old, apart), find("rechnung garantie", apart, old, new).map { it.document })
    }

    @Test
    fun theExcerptShowsAndMarksTheWords() {
        val letter = document("a.pdf", "x ".repeat(300) + "Große Stromrechnung für die Straße " + "y ".repeat(300))
        val query = SearchQuery("strasse rechnung")
        val excerpt = assertNotNull(SearchIndex.excerpt(find("strasse rechnung", letter).single(), query))
        assertEquals(listOf("rechnung", "Straße"), excerpt.marks.map { excerpt.text.substring(it) })
        assertTrue(excerpt.text.startsWith("… ") && excerpt.text.endsWith(" …"))
    }

    @Test
    fun aHitInTheNameAloneHasNoExcerpt() {
        val letter = document("Mietvertrag.pdf", "Text")
        assertNull(SearchIndex.excerpt(find("miet", letter).single(), SearchQuery("miet")))
    }
}
