// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

/** The words of the search field, as the search compares them. */
class SearchQuery(text: String) {
    val words: List<String> = text.split(Regex("\\s+")).map { it.folded() }.filter { it.isNotEmpty() }.distinct()
    val isEmpty: Boolean get() = words.isEmpty()
}

/** A document that has every word, and the page to open. */
data class Hit(
    val document: Document,
    /** Counted from 0. */
    val page: Int,
    /** How many of the words are on [page]. */
    val wordsOnPage: Int,
)

/** A piece of a page around the words, and where in it they are. */
data class Excerpt(val text: String, val marks: List<IntRange>)

/**
 * Finds documents by parts of words, wherever they are: "rechnung" finds
 * "Stromrechnung". Goes through the whole text each time; the text is
 * folded once, when the index is made.
 */
class SearchIndex private constructor(private val entries: List<Entry>) {
    private class Entry(val document: Document, val name: String, val pages: List<String>)

    /** The index of [documents]; what [previous] already folded is taken over. */
    constructor(documents: List<Document>, previous: SearchIndex? = null) : this(
        (previous?.entries.orEmpty().associateBy { it.document.path }).let { old ->
            documents.map { document ->
                old[document.path]?.takeIf { it.document === document }
                    ?: Entry(document, document.name.folded(), document.pages.map { it.folded() })
            }
        },
    )

    val size: Int get() = entries.size

    /** Every word has to be in the document or its name. First come
     *  documents with all the words on one page, and the newest of them. */
    fun search(query: SearchQuery): List<Hit> {
        if (query.isEmpty) return emptyList()
        return entries.mapNotNull { hit(it, query.words) }
            .sortedWith(
                compareByDescending<Hit> { it.wordsOnPage }
                    .thenByDescending { it.document.modified }
                    .thenBy { it.document.path },
            )
    }

    private fun hit(entry: Entry, words: List<String>): Hit? {
        for (word in words) {
            if (!entry.name.contains(word) && entry.pages.none { it.contains(word) }) return null
        }
        var best = 0
        var bestCount = 0
        entry.pages.forEachIndexed { index, page ->
            if (bestCount < words.size) {
                val count = words.count { page.contains(it) }
                if (count > bestCount) {
                    best = index
                    bestCount = count
                }
            }
        }
        return Hit(entry.document, best, bestCount)
    }

    companion object {
        private const val BEFORE = 40
        private const val LENGTH = 180

        /** Null when none of the words is on the page: the name was the hit. */
        fun excerpt(hit: Hit, query: SearchQuery): Excerpt? {
            val text = hit.document.pages.getOrNull(hit.page) ?: return null
            val page = FoldedText(text)
            val found = query.words.flatMap { word -> occurrences(page, word) }.sortedBy { it.first }
            if (found.isEmpty()) return null
            // Where the most different words are near each other.
            val start = found.maxBy { a -> found.filter { it.first in a.first until a.first + LENGTH - BEFORE }.distinctBy { it.word }.size }.first
            var from = maxOf(0, start - BEFORE)
            if (from > 0) from = text.indexOf(' ', from).takeIf { it in 0 until start }?.plus(1) ?: from
            val to = minOf(text.length, from + LENGTH)
            val lead = if (from > 0) "… " else ""
            val marks = found.filter { it.first >= from && it.last < to }
                .map { (it.first - from + lead.length)..(it.last - from + lead.length) }
            return Excerpt(lead + text.substring(from, to) + if (to < text.length) " …" else "", marks)
        }

        private class Occurrence(val word: String, val first: Int, val last: Int)

        private fun occurrences(page: FoldedText, word: String): List<Occurrence> = buildList {
            var at = page.folded.indexOf(word)
            while (at >= 0) {
                val range = page.original(at, at + word.length)
                add(Occurrence(word, range.first, range.last))
                at = page.folded.indexOf(word, at + word.length)
            }
        }
    }
}
