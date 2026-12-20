// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import org.junit.Test
import kotlin.test.assertEquals

class TextTest {
    @Test
    fun wordsCutAtALinesEndArePutTogether() {
        assertEquals("Ihre Stromrechnung liegt bei", cleanPageText("Ihre Strom-\r\nrechnung liegt\nbei"))
        assertEquals("Stromrechnung", cleanPageText("Strom\u0002\r\nrechnung"))
        assertEquals("Stromrechnung", cleanPageText("Strom\uFFFErechnung"))
        assertEquals("Stromrechnung", cleanPageText("Strom\u2010\nrechnung"))
        assertEquals("vg-1", "VG\u20111".folded())
    }

    @Test
    fun hyphensThatBelongThereStay() {
        assertEquals("Strom- und Gasrechnung", cleanPageText("Strom-\nund Gasrechnung"))
        assertEquals("Baden- Baden", cleanPageText("Baden-\nBaden"))
        assertEquals("VG-000123", cleanPageText("VG-000123"))
    }

    @Test
    fun whatCannotBeSeenGoes() {
        assertEquals("a b", cleanPageText("\u0000a\u200B \t\r\n b\uFFFF"))
    }

    @Test
    fun foldingIgnoresCaseAccentsAndSharpS() {
        assertEquals("strasse", "Straße".folded())
        assertEquals("senorita", "Señorita".folded())
        assertEquals("gruße".folded(), "GRU\u0308SSE".replace("\u0308", "").folded())
        assertEquals("finanzamt", "ﬁnanzamt".folded())
    }

    @Test
    fun foldedTextKnowsWhereItCameFrom() {
        val text = "Große Straße, schön"
        val folded = FoldedText(text)
        for (word in listOf("Große", "Straße", "schön")) {
            val at = folded.folded.indexOf(word.folded())
            assertEquals(word, text.substring(folded.original(at, at + word.folded().length)))
        }
    }
}
