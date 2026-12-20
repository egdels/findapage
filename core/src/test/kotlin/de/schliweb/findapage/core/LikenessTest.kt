// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LikenessTest {
    private fun like(query: String, vararg words: String, known: Boolean = false) =
        similarWords(query.folded(), Vocabulary().apply { add(0, words.map { it.folded() } + if (known) listOf(query.folded()) else emptyList()) })
            .map { it.word }.filter { !known || it != query.folded() }

    @get:Rule
    val temporary = TemporaryFolder()
    private val texts by lazy { TextFiles(temporary.root, 1) }

    private fun document(name: String, vararg pages: String) = texts.document(name, *pages)

    @Test
    fun theSoundOfAWord() {
        // The example of the method's own description.
        assertEquals("65752682", soundOf("muller-ludenscheidt".replace("-", "")))
        assertEquals(1, setOf("meier", "maier", "mayer", "meyr").map(::soundOf).toSet().size)
        assertEquals("", soundOf("счет"))
    }

    @Test
    fun namesThatSoundAlike() {
        assertEquals(setOf("maier", "meyer", "mayer"), like("Meier", "Maier", "Meyer", "Mayer", "Schulze").toSet())
        assertEquals(listOf("mayr"), like("Mayer", "Mayr"))
        assertEquals(listOf("stefan"), like("Stephan", "Stefan"))
        assertEquals(listOf("karl"), like("Carl", "Karl"))
        assertEquals(listOf("muller"), like("Mueller", "Müller"))
    }

    @Test
    fun wordsWithMistakes() {
        assertEquals(listOf("versicherung", "haftpflichtversicherung"), like("Fersicherung", "Haftpflichtversicherung", "Versicherung"))
        assertEquals(listOf("steuerbescheid"), like("Steuerbescheit", "Steuerbescheid", "Steuerberater"))
        assertEquals(listOf("strom"), like("Storm", "Strom"))
    }

    @Test
    fun shortWordsAreNotLookedForInsideOthers() {
        assertTrue(like("strim", "gastronomie", "instrumente").isEmpty())
        assertTrue(like("abc", "abd").isEmpty())
    }

    @Test
    fun aWordTheDocumentsHaveIsNoMistake() {
        assertTrue(like("Rechnung", "Rechtsprechung", "Besprechung", known = true).isEmpty())
        assertFalse(like("Meier", "Meyer", known = true).isEmpty())
    }

    @Test
    fun numbersAreNeverAlike() {
        assertTrue(like("4711", "4712").isEmpty())
        assertTrue(like("vg-000123", "vg-000124").isEmpty())
    }

    @Test
    fun offersNameTheWordAsWrittenAndCountItsHits() = runTest {
        val index = SearchIndex(listOf(document("a.pdf", "Rechnung Meier"), document("b.pdf", "Rechnung Maier"), document("c.pdf", "Vertrag Maier"), document("d.pdf", "Rechnung MEYER")), texts)
        val query = SearchQuery("meier rechnung")
        assertEquals(1, index.search(query).size)
        assertEquals(setOf("Maier" to 1, "MEYER" to 1), index.offers(query).map { it.shown to it.documents }.toSet())
        val wider = index.search(query.with("meier", setOf("maier", "meyer")))
        assertEquals(listOf(true, false, false), wider.map { it.exact })
        assertEquals("a.pdf", wider.first().document.name)
    }

    @Test
    fun twoMistypedWords() = runTest {
        val index = SearchIndex(listOf(document("a.pdf", "Telefonwerk Mietvertrag"), document("b.pdf", "Telefonwerk"), document("c.pdf", "Mietvertrag")), texts)
        val offers = index.offers(SearchQuery("telefohnwerk mietvertrak"))
        assertEquals(setOf("Telefonwerk" to 1, "Mietvertrag" to 1), offers.map { it.shown to it.documents }.toSet())
        // One term as it should be: the other is not offered what does not fit.
        assertTrue(index.offers(SearchQuery("telefohnwerk kaufvertrag")).isEmpty())
    }

    @Test
    fun aWordThatHoldsAnOfferedOneIsNotOffered() = runTest {
        val index = SearchIndex(listOf(document("a.pdf", "Versicherung Haftpflichtversicherung")), texts)
        assertEquals(listOf("Versicherung"), index.offers(SearchQuery("fersicherung")).map { it.shown })
    }

    @Test
    fun quotesMeanExactlyThis() = runTest {
        val index = SearchIndex(listOf(document("a.pdf", "Herr Meyer"), document("b.pdf", "Meier, Herr"), document("c.pdf", "Herr Meier")), texts)
        assertTrue(index.offers(SearchQuery("\"Meier\"")).isEmpty())
        assertEquals(listOf("c.pdf"), index.search(SearchQuery("„Herr Meier“")).map { it.document.name })
        // While the closing quote has not been typed yet.
        assertEquals(listOf("c.pdf"), index.search(SearchQuery("\"herr mei")).map { it.document.name })
    }

    @Test
    fun theExcerptMarksTheSimilarWord() = runTest {
        val index = SearchIndex(listOf(document("a.pdf", "Die Versicherung zahlt")), texts)
        val query = SearchQuery("fersicherung").with("fersicherung", setOf("versicherung"))
        val excerpt = index.excerpt(index.search(query).single(), query)!!
        assertEquals("Versicherung", excerpt.text.substring(excerpt.marks.single()))
    }

    @Test
    fun theVocabularyGrowsAndHasEveryWordOnce() {
        val words = (0 until 20_000).map { "wort" + it.toString().map { c -> 'a' + (c - '0') }.joinToString("") }
        val vocabulary = Vocabulary().apply { add(1, words); add(2, listOf(words.joinToString(" "))); add(2, listOf("spaeter")) }
        assertEquals(words.size, vocabulary.size)
        assertTrue(words.all { it in vocabulary } && "spaeter" !in vocabulary && "wort" !in vocabulary)
        val seen = mutableListOf<String>()
        vocabulary.forEach({ true }) { chars, start, length, _ -> seen += String(chars, start, length) }
        assertEquals(words, seen)
    }
}
