// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One word of the search, or a phrase in quotes. */
data class Term(
    val text: String,
    /** In quotes: found only as it stands, and nothing like it is offered. */
    val exact: Boolean = false,
    /** Similar words that count as well, chosen by the user. */
    val others: Set<String> = emptySet(),
) {
    internal val all: List<String> get() = if (others.isEmpty()) listOf(text) else listOf(text) + others
}

/** What the search field means, as the search compares it. */
data class SearchQuery(val terms: List<Term>) {
    constructor(text: String) : this(
        TERM.findAll(text).map { match ->
            val quoted = match.groupValues[1]
            if (quoted.isEmpty()) Term(match.value.trim(*QUOTES).folded()) else Term(quoted.trim().folded(), exact = true)
        }.filter { it.text.isNotBlank() }.distinctBy { it.text }.toList(),
    )

    val isEmpty: Boolean get() = terms.isEmpty()

    /** Everything that is marked in a hit. */
    val words: List<String> get() = terms.flatMap { it.all }

    /** This search with [words] counting in place of [term] too. */
    fun with(term: String, words: Set<String>): SearchQuery =
        SearchQuery(terms.map { if (it.text == term) it.copy(others = words) else it })

    private companion object {
        val QUOTES = charArrayOf('"', '„', '“', '”')
        val TERM = Regex("[\"„“”]([^\"„“”]+)[\"„“”]?|[^\\s\"„“”]+")
    }
}

/** A similar word to offer: how the documents write it, and how many more
 *  hits there are with it. */
data class Offer(val term: String, val word: String, val shown: String, val documents: Int, val distance: Double)

/** A document that has every word, and the page to open. */
data class Hit(
    val document: Document,
    /** Counted from 0. */
    val page: Int,
    /** How many of the words are on [page]. */
    val wordsOnPage: Int,
    /** Found without any of the similar words. */
    val exact: Boolean = true,
)

/** A piece of a page around the words, and where in it they are. */
data class Excerpt(val text: String, val marks: List<IntRange>)

/**
 * Finds documents by parts of words, wherever they are: "rechnung" finds
 * "Stromrechnung". Goes through the whole text each time, in the files.
 */
class SearchIndex(private val documents: List<Document>, private val texts: TextFiles) {
    constructor(contents: Archive.Contents) : this(contents.documents, contents.texts)

    val size: Int get() = documents.size

    /** The different words known so far, for measuring. */
    val vocabularySize: Int get() = texts.vocabulary.size

    /** Every term has to be in the document or its name. First come hits
     *  without similar words, then documents with all terms on one page,
     *  and the newest of them. */
    suspend fun search(query: SearchQuery): List<Hit> {
        if (query.isEmpty) return emptyList()
        val patterns = Patterns(query)
        return texts.scan(documents, patterns.words) { i, masks -> patterns.hit(documents[i], masks) }
            .sortedWith(
                compareByDescending<Hit> { it.exact }
                    .thenByDescending { it.wordsOnPage }
                    .thenByDescending { it.document.modified }
                    .thenBy { it.document.path },
            )
    }

    /** The words of a query as bits of a scan. */
    private class Patterns(query: SearchQuery) {
        val words = query.words.distinct().take(MAX_PATTERNS)
        private val own = query.terms.map { bits(listOf(it.text)) }
        private val all = query.terms.map { bits(it.all) }

        private fun bits(texts: Collection<String>) = texts.fold(0L) { bits, text -> bits or bit(words.indexOf(text)) }

        fun hit(document: Document, masks: LongArray): Hit? {
            val everywhere = masks.fold(0L, Long::or)
            if (all.any { it and everywhere == 0L }) return null
            var best = 0
            var bestCount = 0
            for (page in 1 until masks.size) {
                val mask = masks[page]
                if (mask == 0L) continue
                val count = all.count { it and mask != 0L }
                if (count > bestCount) {
                    best = page - 1
                    bestCount = count
                    if (count == all.size) break
                }
            }
            return Hit(document, best, bestCount, own.none { it and everywhere == 0L })
        }
    }

    /** Words of the documents like those of [query] that lead to more
     *  hits, nearest first. The others already chosen in it do not matter. */
    suspend fun offers(query: SearchQuery): List<Offer> {
        val terms = query.terms.take(MAX_PATTERNS / 4)
        if (terms.none { !it.exact && it.text.length > 3 }) return emptyList()
        texts.collectWords(documents)
        val job = currentCoroutineContext()[Job]
        val room = (MAX_PATTERNS - terms.size) / terms.size
        val similar = terms.map { term ->
            if (term.exact) emptyList() else similarWords(term.text, texts.vocabulary) { job?.isActive != false }.take(minOf(CANDIDATES, room))
        }
        if (similar.all { it.isEmpty() }) return emptyList()

        val words = (terms.map { it.text } + similar.flatten().map { it.word }).distinct()
        val found = texts.scan(documents, words) { i, masks -> masks.fold(0L, Long::or).let { if (it == 0L) null else i to it } }
        fun bitsOf(texts: List<String>) = texts.fold(0L) { bits, text -> bits or bit(words.indexOf(text)) }

        // With two words mistyped neither has a hit while the other is
        // taken as it stands: one that is nowhere counts as its nearest.
        val counting = terms.mapIndexed { i, term ->
            val own = bitsOf(listOf(term.text))
            if (found.any { it.second and own != 0L }) own else own or bitsOf(nearest(similar[i]))
        }
        return terms.indices.flatMap { t ->
            val own = bitsOf(listOf(terms[t].text))
            val offers = mutableListOf<Offer>()
            for (word in similar[t]) {
                // A word that holds one already offered brings nothing new.
                if (offers.size == MAX_OFFERS || offers.any { it.word in word.word }) continue
                val bits = bitsOf(listOf(word.word))
                val hits = found.filter { (_, mask) ->
                    mask and own == 0L && mask and bits != 0L && counting.indices.all { it == t || counting[it] and mask != 0L }
                }
                if (hits.isNotEmpty()) offers += Offer(terms[t].text, word.word, shown(word.word, hits.map { documents[it.first] }), hits.size, word.distance)
            }
            offers
        }.sortedWith(compareBy<Offer> { it.distance }.thenByDescending { it.documents })
    }

    private fun nearest(words: List<Similar>): List<String> =
        words.filter { it.distance - words.first().distance < AS_NEAR }.map { it.word }

    /** [word] as one of [documents] writes it. */
    private suspend fun shown(word: String, documents: List<Document>): String {
        for (document in documents.take(LOOK_AT)) {
            val page = texts.scan(listOf(document), listOf(word)) { _, masks -> masks.indexOfFirst { it != 0L } }.single()
            val text = if (page == 0) document.name else texts.page(document, page - 1)
            val folded = FoldedText(text)
            forEachWord(folded.folded) { start, end ->
                if (end - start == word.length && folded.folded.startsWith(word, start)) return text.substring(folded.original(start, end))
            }
        }
        return word
    }

    /** For every place in [document] where one of the words is its page,
     *  from 0: three on the first page and one on the third are 0, 0, 0, 2. */
    suspend fun hitPages(document: Document, query: SearchQuery): List<Int> {
        if (query.isEmpty) return emptyList()
        val pages = texts.scan(listOf(document), Patterns(query).words) { _, masks -> (1 until masks.size).filter { masks[it] != 0L } }.single()
        return pages.flatMap { page ->
            currentCoroutineContext().ensureActive()
            List(FoldedText(texts.page(document, page - 1)).places(query).size) { page - 1 }
        }
    }

    /** Null when none of the words is on the page: the name was the hit. */
    fun excerpt(hit: Hit, query: SearchQuery): Excerpt? {
        if (hit.wordsOnPage == 0) return null
        return excerpt(texts.page(hit.document, hit.page), query)
    }

    companion object {
        private const val BEFORE = 40
        private const val LENGTH = 180
        private const val MAX_PATTERNS = 64

        /** The nearest ones, of which those are offered that lead to hits. */
        private const val CANDIDATES = 24
        private const val MAX_OFFERS = 6

        /** Documents that are asked how they write a word. */
        private const val LOOK_AT = 5

        /** Distances less apart than this are the same. */
        const val AS_NEAR = 0.05

        private fun bit(index: Int) = if (index < 0) 0L else 1L shl index

        fun excerpt(text: String, query: SearchQuery): Excerpt? {
            val page = FoldedText(text)
            val found = query.words.flatMap { word -> occurrences(page, word) }.sortedBy { it.first }
            if (found.isEmpty()) return null
            val start = densest(found)
            var from = maxOf(0, start - BEFORE)
            if (from > 0) from = text.indexOf(' ', from).takeIf { it in 0 until start }?.plus(1) ?: from
            val to = minOf(text.length, from + LENGTH)
            val lead = if (from > 0) "… " else ""
            val marks = found.filter { it.first >= from && it.last < to }
                .map { (it.first - from + lead.length)..(it.last - from + lead.length) }
            return Excerpt(lead + text.substring(from, to) + if (to < text.length) " …" else "", marks)
        }

        /** Where the most different words are near each other. */
        private fun densest(found: List<Occurrence>): Int {
            var best = found.first().first
            var bestCount = 0
            for ((i, occurrence) in found.withIndex()) {
                val words = HashSet<String>()
                var k = i
                while (k < found.size && found[k].first < occurrence.first + LENGTH - BEFORE) words += found[k++].word
                if (words.size > bestCount) {
                    best = occurrence.first
                    bestCount = words.size
                }
            }
            return best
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
