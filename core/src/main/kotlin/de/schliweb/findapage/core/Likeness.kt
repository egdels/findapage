// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

/** A word of the documents that is like a word of the search. */
data class Similar(
    /** As the search compares it. */
    val word: String,
    /** 0 is nearest. */
    val distance: Double,
)

/**
 * The words like [query] (folded), nearest first: those that sound alike
 * ("Meier", "Maier"), those that write an umlaut the other way, and those
 * that are a letter or two off ("Fersicherung"). Words that hold [query]
 * are left out, the plain search finds them.
 *
 * Where the documents have [query] as a word, it is no mistake, and only
 * its near relatives count: "Rechnung" is not to bring "Besprechung". The
 * limits were measured, measured on invented pages read with Tesseract.
 */
fun similarWords(query: String, vocabulary: Vocabulary, go: () -> Boolean = { true }): List<Similar> {
    // Numbers are right or wrong, never alike.
    if (query.length < MIN_LENGTH || query.length > MAX_WORD || !query.all { it.isLetter() }) return emptyList()
    val matcher = Matcher(query, query in vocabulary)
    val found = mutableListOf<Similar>()
    vocabulary.forEach(go) { chars, start, length, sound ->
        val distance = matcher.distance(chars, start, length, sound)
        if (distance >= 0) found += Similar(String(chars, start, length), distance)
    }
    return found.sortedWith(compareBy({ it.distance }, { it.word }))
}

private const val MIN_LENGTH = 4

private class Matcher(query: String, private val known: Boolean) {
    private val query = query.toCharArray()
    private val plain = CharArray(query.length)
    private val plainLength = withoutUmlauts(this.query, 0, query.length, plain)
    private val sound = soundOf(query).let { if (it.length >= 2) it.hashCode() else null }
    private val rows = Array(3) { IntArray(MAX_WORD + 1) }
    private val other = CharArray(MAX_WORD)

    /** Negative when it is not alike. */
    fun distance(chars: CharArray, start: Int, length: Int, sound: Int): Double {
        val n = plainLength
        // Most words end here: too short to hold or to be it.
        if (length < n - 2) return NO
        if (holds(chars, start, length, query, query.size)) return NO
        val m = withoutUmlauts(chars, start, length, other)
        val excess = 0.02 * maxOf(0, m - n)
        if (holds(other, 0, m, plain, n)) return excess
        // The same sound, and not written all too differently.
        if (sound == this.sound && length - query.size in -2..2) {
            val limit = maxOf(2, query.size / 3)
            val edits = edits(query, query.size, chars, start, length, inside = false, limit)
            if (edits <= limit) return 0.5 + 0.1 * edits
        }
        if (n < MIN_LENGTH) return NO
        if (n < 7 || known) {
            if (n - m !in -1..1 || plain[0] != other[0]) return NO
            return if (edits(plain, n, other, 0, m, inside = false, 1) <= 1) 1.0 else NO
        }
        val limit = if (n < 10) 1 else 2
        if (m < n - limit) return NO
        val edits = edits(plain, n, other, 0, m, inside = true, limit)
        return if (edits <= limit) edits + excess else NO
    }

    private fun holds(text: CharArray, start: Int, length: Int, part: CharArray, size: Int): Boolean {
        for (at in start..start + length - size) {
            var k = 0
            while (k < size && text[at + k] == part[k]) k++
            if (k == size) return true
        }
        return false
    }

    /** Letters to change, add, leave out or swap to make [a] of [b], or of
     *  any part of it when [inside]; more than [limit] is not worked out. */
    private fun edits(a: CharArray, n: Int, b: CharArray, start: Int, m: Int, inside: Boolean, limit: Int): Int {
        var before = rows[0]
        var last = rows[1]
        var now = rows[2]
        for (j in 0..m) last[j] = if (inside) 0 else j
        var leastBefore = 0
        for (i in 1..n) {
            now[0] = i
            var least = i
            val letter = a[i - 1]
            for (j in 1..m) {
                val c = b[start + j - 1]
                var cost = minOf(last[j], now[j - 1]) + 1
                cost = minOf(cost, last[j - 1] + if (letter == c) 0 else 1)
                if (i > 1 && j > 1 && letter == b[start + j - 2] && a[i - 2] == c) cost = minOf(cost, before[j - 2] + 1)
                now[j] = cost
                if (cost < least) least = cost
            }
            if (least > limit && leastBefore > limit) return least
            leastBefore = least
            val free = before
            before = last
            last = now
            now = free
        }
        if (!inside) return last[m]
        var best = Int.MAX_VALUE
        for (j in 0..m) best = minOf(best, last[j])
        return best
    }

    private companion object {
        const val NO = -1.0
    }
}

/** "mueller" and, folded, "müller" are both "muller". Returns the length. */
private fun withoutUmlauts(chars: CharArray, start: Int, length: Int, out: CharArray): Int {
    var size = 0
    var i = start
    while (i < start + length) {
        val c = chars[i++]
        out[size++] = c
        if ((c == 'a' || c == 'o' || c == 'u') && i < start + length && chars[i] == 'e') i++
    }
    return size
}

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
