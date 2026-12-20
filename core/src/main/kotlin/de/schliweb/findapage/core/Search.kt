// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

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
 * "Stromrechnung". Goes through the whole text each time; the text is
 * folded once, when the index is made.
 */
class SearchIndex private constructor(private val entries: List<Entry>) {
    private class Entry(val document: Document, val name: String, val pages: List<String>) {
        /** The different words, each once; for [vocabulary]. */
        var words: List<VocabularyWord>? = null
    }

    /** Every different word of all documents, made when it is first asked for. */
    private val vocabulary: Map<String, VocabularyWord> by lazy {
        val all = HashMap<String, VocabularyWord>()
        for (entry in entries) entry.words?.forEach { all.putIfAbsent(it.text, it) }
        for (entry in entries) if (entry.words == null) {
            val own = HashSet<VocabularyWord>()
            for (text in entry.pages + entry.name) forEachWord(text) { start, end ->
                if (end - start in 3..MAX_LENGTH) {
                    val word = text.substring(start, end)
                    own.add(all.getOrPut(word) { VocabularyWord(word) })
                }
            }
            entry.words = own.toList()
        }
        all
    }

    /** The different words in all documents, for measuring. */
    val vocabularySize: Int get() = vocabulary.size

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

    /** Every term has to be in the document or its name. First come hits
     *  without similar words, then documents with all terms on one page,
     *  and the newest of them. */
    fun search(query: SearchQuery): List<Hit> {
        if (query.isEmpty) return emptyList()
        return entries.mapNotNull { hit(it, query.terms) }
            .sortedWith(
                compareByDescending<Hit> { it.exact }
                    .thenByDescending { it.wordsOnPage }
                    .thenByDescending { it.document.modified }
                    .thenBy { it.document.path },
            )
    }

    private fun hit(entry: Entry, terms: List<Term>): Hit? {
        var exact = true
        for (term in terms) {
            if (entry.has(term.text)) continue
            if (term.others.none { entry.has(it) }) return null
            exact = false
        }
        var best = 0
        var bestCount = 0
        entry.pages.forEachIndexed { index, page ->
            if (bestCount < terms.size) {
                val count = terms.count { term -> page.contains(term.text) || term.others.any { page.contains(it) } }
                if (count > bestCount) {
                    best = index
                    bestCount = count
                }
            }
        }
        return Hit(entry.document, best, bestCount, exact)
    }

    private fun Entry.has(text: String) = name.contains(text) || pages.any { it.contains(text) }

    /** Words of the documents like those of [query] that lead to more
     *  hits, nearest first. The others already chosen in it do not matter. */
    fun offers(query: SearchQuery): List<Offer> {
        val plain = SearchQuery(query.terms.map { it.copy(others = emptySet()) })
        val similar = plain.terms.filter { !it.exact }.associate { term ->
            term.text to similarWords(term.text, vocabulary.values, vocabulary.containsKey(term.text)).take(CANDIDATES)
        }
        // With two words mistyped neither has a hit while the other is
        // taken as it stands: one that is nowhere counts as its nearest.
        var base = plain
        for ((term, words) in similar) {
            if (words.isNotEmpty() && entries.none { it.has(term) }) base = base.with(term, nearest(words))
        }
        return similar.flatMap { (term, words) ->
            val offers = mutableListOf<Offer>()
            for (word in words) {
                // A word that holds one already offered brings nothing new.
                if (offers.size == MAX_OFFERS || offers.any { it.word in word.word }) continue
                val more = base.with(term, setOf(word.word))
                val count = entries.count { entry -> !entry.has(term) && hit(entry, more.terms) != null }
                if (count > 0) offers.add(Offer(term, word.word, shown(word.word), count, word.distance))
            }
            offers
        }.sortedWith(compareBy<Offer> { it.distance }.thenByDescending { it.documents })
    }

    private fun nearest(words: List<Similar>): Set<String> =
        words.filter { it.distance - words.first().distance < AS_NEAR }.mapTo(HashSet()) { it.word }

    /** [word] as the first document that has it writes it. */
    private fun shown(word: String): String {
        for (entry in entries) {
            val texts = entry.pages.asSequence().zip(entry.document.pages.asSequence()) + (entry.name to entry.document.name)
            for ((folded, text) in texts) {
                if (!folded.contains(word)) continue
                var found: String? = null
                forEachWord(folded) { start, end ->
                    if (found == null && end - start == word.length && folded.startsWith(word, start)) {
                        found = text.substring(FoldedText(text).original(start, end))
                    }
                }
                found?.let { return it }
            }
        }
        return word
    }

    companion object {
        private const val BEFORE = 40
        private const val LENGTH = 180

        /** The nearest ones, of which those are offered that lead to hits. */
        private const val CANDIDATES = 24
        private const val MAX_OFFERS = 6

        /** Distances less apart than this are the same. */
        const val AS_NEAR = 0.05

        private inline fun forEachWord(text: String, use: (Int, Int) -> Unit) {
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
