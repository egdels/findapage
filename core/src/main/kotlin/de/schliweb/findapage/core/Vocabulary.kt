// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

/**
 * The different words of the documents, for finding similar ones. Kept in
 * a few arrays: as objects, the words of a shelf of books took more memory
 * than their text. Words are only added. One that no document has any
 * more does no harm, it leads to no hit and is not offered.
 */
class Vocabulary {
    private var chars = CharArray(1 shl 12)
    private var starts = IntArray(1 shl 9)
    private var sounds = IntArray(1 shl 9)

    /** Open addressing, 1 + the number of a word. */
    private var table = IntArray(1 shl 10)
    private val added = HashSet<Long>()

    var size = 0
        private set

    /** Whether the text at this place has been looked through. */
    @Synchronized
    fun knows(place: Long): Boolean = place in added

    @Synchronized
    fun add(place: Long, texts: List<String>) {
        if (!added.add(place)) return
        for (text in texts) forEachWord(text) { start, end -> if (end - start in 3..MAX_WORD) add(text, start, end) }
    }

    @Synchronized
    operator fun contains(word: String): Boolean = table[slot(word, 0, word.length)] != 0

    /** Hands every word over as a part of an array, until the end or until
     *  [go] says no. New words are added meanwhile by nobody. */
    @Synchronized
    internal fun forEach(go: () -> Boolean, use: (chars: CharArray, start: Int, length: Int, sound: Int) -> Unit) {
        for (i in 0 until size) {
            if (i and 0xFFF == 0 && !go()) return
            use(chars, starts[i], starts[i + 1] - starts[i], sounds[i])
        }
    }

    private fun add(text: String, start: Int, end: Int) {
        val slot = slot(text, start, end)
        if (table[slot] != 0) return
        val at = starts[size]
        val length = end - start
        if (at + length > chars.size) chars = chars.copyOf(chars.size * 2)
        text.toCharArray(chars, at, start, end)
        if (size + 2 > starts.size) {
            starts = starts.copyOf(starts.size * 2)
            sounds = sounds.copyOf(sounds.size * 2)
        }
        sounds[size] = soundOf(text.substring(start, end)).hashCode()
        table[slot] = ++size
        starts[size] = at + length
        if (size * 2 > table.size) grow()
    }

    private fun slot(text: String, start: Int, end: Int): Int {
        var hash = 0
        for (i in start until end) hash = 31 * hash + text[i].code
        var slot = spread(hash) and (table.size - 1)
        while (true) {
            val word = table[slot] - 1
            if (word < 0) return slot
            val at = starts[word]
            if (starts[word + 1] - at == end - start && (start until end).all { text[it] == chars[at + it - start] }) return slot
            slot = (slot + 1) and (table.size - 1)
        }
    }

    private fun grow() {
        table = IntArray(table.size * 2)
        for (word in 0 until size) {
            var hash = 0
            for (i in starts[word] until starts[word + 1]) hash = 31 * hash + chars[i].code
            var slot = spread(hash) and (table.size - 1)
            while (table[slot] != 0) slot = (slot + 1) and (table.size - 1)
            table[slot] = word + 1
        }
    }

    private fun spread(hash: Int) = (hash * -0x61c88647).let { it xor (it ushr 15) }
}

/** Longer ones are no words, but numbers, addresses and noise. */
internal const val MAX_WORD = 40

internal inline fun forEachWord(text: String, use: (start: Int, end: Int) -> Unit) {
    var start = -1
    for (i in 0..text.length) {
        val inWord = i < text.length && text[i].isLetterOrDigit()
        if (inWord && start < 0) start = i
        if (!inWord && start >= 0) {
            use(start, i)
            start = -1
        }
    }
}
