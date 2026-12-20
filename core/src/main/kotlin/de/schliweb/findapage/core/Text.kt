// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import java.text.Normalizer

/**
 * The text of a page as it is kept: one line, words cut at a line's end
 * put together again ("Strom-/rechnung"), everything that cannot be seen
 * taken out.
 */
fun cleanPageText(raw: String): String = raw
    // Pdfium reports a hyphen at a line's end as U+0002 or U+FFFE. Before
    // "und" and "oder" the hyphen stands for a word of its own.
    .replace(CUT_WORD, "")
    .replace(UNSEEN, " ")
    .replace(SPACES, " ")
    .trim()

private val CUT_WORD = Regex("(?<=\\p{L})(?:[\\u0002\\uFFFE\\u00AD]|[-\\u2010](?=[ \\t]*[\\r\\n]))\\s*(?=\\p{Ll})(?!(?:und|oder|and|or)\\b)")
private val UNSEEN = Regex("[\\p{Cc}\\p{Cf}\\uFFFD-\\uFFFF]")
private val SPACES = Regex("\\s+")

/**
 * Text as the search compares it: lower case, without accents, "ß" as
 * "ss". One character at a time, so that [FoldedText] can say where in
 * the original a match is.
 */
fun String.folded(): String {
    val out = StringBuilder(length)
    for (c in this) fold(c, out)
    return out.toString()
}

/** [folded], and for every folded character where it came from. */
class FoldedText(text: String) {
    val folded: String
    private val origin: IntArray
    private val length = text.length

    init {
        val out = StringBuilder(text.length)
        var map = IntArray(text.length + 8)
        for (i in text.indices) {
            val before = out.length
            fold(text[i], out)
            if (out.length > map.size) map = map.copyOf(out.length * 2)
            for (k in before until out.length) map[k] = i
        }
        folded = out.toString()
        origin = map
    }

    /** The part of the original behind [start] until [end] of [folded]. */
    fun original(start: Int, end: Int): IntRange {
        val last = if (end < folded.length) maxOf(origin[end], origin[end - 1] + 1) else length
        return origin[start] until last
    }
}

/** The places of [query]'s words in this text, in order; words that overlap are one place. */
fun FoldedText.places(query: SearchQuery): List<IntRange> {
    val found = query.words.flatMap { word ->
        buildList {
            var at = folded.indexOf(word)
            while (at >= 0) {
                add(original(at, at + word.length))
                at = folded.indexOf(word, at + word.length)
            }
        }
    }.sortedBy { it.first }
    val places = mutableListOf<IntRange>()
    for (place in found) {
        val last = places.lastOrNull()
        if (last != null && place.first <= last.last) places[places.size - 1] = last.first..maxOf(last.last, place.last) else places += place
    }
    return places
}

private fun fold(c: Char, out: StringBuilder) {
    if (c.code < 0x80) {
        out.append(if (c in 'A'..'Z') c + 32 else c)
        return
    }
    when (c) {
        'ß', 'ẞ' -> out.append("ss")
        'æ', 'Æ' -> out.append("ae")
        'œ', 'Œ' -> out.append("oe")
        'ø', 'Ø' -> out.append('o')
        'ł', 'Ł' -> out.append('l')
        'ς' -> out.append('σ')
        // Hyphens of their own, as macOS and typesetters write them.
        '\u2010', '\u2011' -> out.append('-')
        else -> if (c.isSurrogate()) out.append(c) else
            // Compatibility forms too: some PDFs hold "ﬁ" as one sign.
            for (d in Normalizer.normalize(c.toString(), Normalizer.Form.NFKD)) {
                if (Character.getType(d) != Character.NON_SPACING_MARK.toInt()) out.append(d.lowercaseChar())
            }
    }
}
