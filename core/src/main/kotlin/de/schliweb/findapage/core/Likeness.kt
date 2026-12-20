// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlin.math.abs

/** A word of the documents that is like a word of the search. */
data class Similar(
    /** As the search compares it. */
    val word: String,
    /** 0 is nearest. */
    val distance: Double,
)

/** One of the different words in all documents. */
class VocabularyWord(val text: String) {
    internal val sound: String by lazy(LazyThreadSafetyMode.PUBLICATION) { soundOf(text) }
    internal val plain: String = withoutUmlauts(text)
}

/**
 * The words like [query] (folded), nearest first: those that sound alike
 * ("Meier", "Maier"), those that write an umlaut the other way, and those
 * that are a letter or two off ("Fersicherung"). Words that hold [query]
 * are left out, the plain search finds them.
 *
 * With [known], where the documents have [query] as a word, it is no
 * mistake, and only its near relatives count: "Rechnung" is not to bring
 * "Besprechung". The limits were measured, measured on invented pages read with Tesseract.
 */
fun similarWords(query: String, vocabulary: Collection<VocabularyWord>, known: Boolean): List<Similar> {
    // Numbers are right or wrong, never alike.
    if (query.length < MIN_LENGTH || query.length > MAX_LENGTH || !query.all { it.isLetter() }) return emptyList()
    val matcher = Matcher(query, known)
    return vocabulary.mapNotNull { word -> matcher.distance(word)?.let { Similar(word.text, it) } }
        .sortedWith(compareBy({ it.distance }, { it.word }))
}

private const val MIN_LENGTH = 4
internal const val MAX_LENGTH = 40

private class Matcher(private val query: String, private val known: Boolean) {
    private val plain = withoutUmlauts(query)
    private val sound = soundOf(query)
    private val rows = Array(3) { IntArray(MAX_LENGTH + 1) }

    fun distance(word: VocabularyWord): Double? {
        val text = word.text
        if (text.length < 3 || text.length > MAX_LENGTH || query in text) return null
        if (plain in word.plain) return excess(word)
        // The same sound, and not written all too differently.
        if (sound.length >= 2 && abs(query.length - text.length) <= 2 && sound == word.sound) {
            val edits = edits(query, text, inside = false)
            if (edits <= maxOf(2, query.length / 3)) return 0.5 + 0.1 * edits
        }
        val n = plain.length
        if (n < MIN_LENGTH) return null
        if (n < 7 || known) {
            if (abs(n - word.plain.length) > 1 || plain[0] != word.plain[0]) return null
            return if (edits(plain, word.plain, inside = false) <= 1) 1.0 else null
        }
        val edits = edits(plain, word.plain, inside = true)
        return if (edits <= if (n < 10) 1 else 2) edits + excess(word) else null
    }

    /** Among equals the word that has the least around the match comes first. */
    private fun excess(word: VocabularyWord) = 0.02 * maxOf(0, word.plain.length - plain.length)

    /** Letters to change, add, leave out or swap to make [a] of [b], or of
     *  any part of it when [inside]. */
    private fun edits(a: String, b: String, inside: Boolean): Int {
        var before = rows[0]
        var last = rows[1]
        var now = rows[2]
        for (j in 0..b.length) last[j] = if (inside) 0 else j
        for (i in 1..a.length) {
            now[0] = i
            for (j in 1..b.length) {
                var cost = minOf(last[j], now[j - 1]) + 1
                cost = minOf(cost, last[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) cost = minOf(cost, before[j - 2] + 1)
                now[j] = cost
            }
            val free = before
            before = last
            last = now
            now = free
        }
        if (!inside) return last[b.length]
        var best = Int.MAX_VALUE
        for (j in 0..b.length) best = minOf(best, last[j])
        return best
    }
}

/** "mueller" and, folded, "müller" are both "muller". */
private fun withoutUmlauts(folded: String): String =
    if ('e' !in folded) folded else folded.replace("ae", "a").replace("oe", "o").replace("ue", "u")

/** The Kölner Phonetik of a folded word: digits for how German says its
 *  consonants, the same for "meier" and "mayr". Empty for other scripts. */
internal fun soundOf(folded: String): String {
    val text = folded.replace("ph", "f")
    val codes = StringBuilder()
    for (i in text.indices) {
        val before = if (i > 0) text[i - 1] else ' '
        val after = if (i + 1 < text.length) text[i + 1] else ' '
        when (text[i]) {
            'a', 'e', 'i', 'j', 'o', 'u', 'y' -> codes.append('0')
            'b', 'p' -> codes.append('1')
            'd', 't' -> codes.append(if (after in "csz") '8' else '2')
            'f', 'v', 'w' -> codes.append('3')
            'g', 'k', 'q' -> codes.append('4')
            'c' -> codes.append(
                when {
                    i == 0 -> if (after in "ahkloqrux") '4' else '8'
                    before in "sz" -> '8'
                    else -> if (after in "ahkoqux") '4' else '8'
                },
            )
            'x' -> codes.append(if (before in "ckq") "8" else "48")
            'l' -> codes.append('5')
            'm', 'n' -> codes.append('6')
            'r' -> codes.append('7')
            's', 'z' -> codes.append('8')
        }
    }
    val out = StringBuilder()
    for (i in codes.indices) {
        val code = codes[i]
        if (i > 0 && code == codes[i - 1]) continue
        // Vowels count only at the beginning.
        if (code != '0' || out.isEmpty()) out.append(code)
    }
    return out.toString()
}
