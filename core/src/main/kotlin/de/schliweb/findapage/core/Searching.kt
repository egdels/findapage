// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlin.time.measureTimedValue

/** What the search field and the list under it have in common in the apps:
 *  hits while typing, similar words a moment later, and which of them count.
 *  [trace] gets numbers only, never what was searched or found. */
@OptIn(ExperimentalCoroutinesApi::class)
class Searching(contents: Flow<Archive.Contents>, scope: CoroutineScope, private val trace: (String) -> Unit = {}) {
    /** A hit with its piece of text, worked out off the main thread. */
    class Row(val hit: Hit, val excerpt: Excerpt?)

    /** A similar word under the search field, and whether it counts. */
    class Choice(val offer: Offer, val chosen: Boolean)

    class Results(
        val query: SearchQuery,
        val exactCount: Int,
        val count: Int,
        val rows: List<Row>,
        val choices: List<Choice>,
    )

    /** What was tapped, for one text of the search field only. */
    private data class Taps(val text: String = "", val words: Map<Pair<String, String>, Boolean> = emptyMap())

    val text = MutableStateFlow("")
    private val taps = MutableStateFlow(Taps())

    private val index = contents.map(::SearchIndex)
    private var offered = "" to emptyList<Offer>()

    private class Found(val index: SearchIndex, val query: SearchQuery, val text: String, val offers: List<Offer>)

    /** The similar words come a moment after the hits: they take longer,
     *  and half a word is like many others. */
    private val found = combine(index, text) { index, text -> index to text }
        .transformLatest { (index, text) ->
            val query = SearchQuery(text)
            if (query.isEmpty) return@transformLatest emit(null)
            // While documents come in, the words offered before stay until there are new ones.
            emit(Found(index, query, text, offered.takeIf { it.first == text }?.second.orEmpty()))
            delay(OFFERS_AFTER_MS)
            val offers = timed("similar words") { index.offers(query) }
            trace("${offers.size} similar of ${index.vocabularySize} words")
            offered = text to offers
            emit(Found(index, query, text, offers))
        }

    val results: StateFlow<Results?> = combine(found, taps) { found, taps -> found to taps }
        .mapLatest { (found, taps) ->
            found ?: return@mapLatest null
            val index = found.index
            var hits = timed("search in ${index.size} documents") { index.search(found.query) }
            val exactCount = hits.size
            val tapped = if (taps.text == found.text) taps.words else emptyMap()
            // Without any hit the nearest words count at once, of every term.
            val nearest = found.offers.groupBy { it.term }.mapValues { (_, offers) -> offers.minOf { it.distance } }
            val choices = found.offers.map { offer ->
                val before = exactCount == 0 && offer.distance - nearest.getValue(offer.term) < SearchIndex.AS_NEAR
                Choice(offer, tapped[offer.term to offer.word] ?: before)
            }
            var query = found.query
            for ((term, chosen) in choices.filter { it.chosen }.groupBy { it.offer.term }) {
                query = query.with(term, chosen.mapTo(HashSet()) { it.offer.word })
            }
            if (query != found.query) hits = index.search(query)
            val rows = timed("excerpts") { hits.take(MAX_ROWS).map { Row(it, index.excerpt(it, query)) } }
            trace("$exactCount hits, ${hits.size} with similar words")
            Results(query, exactCount, hits.size, rows, choices)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    fun choose(choice: Choice) {
        val now = text.value
        val key = choice.offer.term to choice.offer.word
        taps.update { Taps(now, (if (it.text == now) it.words else emptyMap()) + (key to !choice.chosen)) }
    }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val (value, time) = measureTimedValue(block)
        trace("$what: ${time.inWholeMicroseconds / 1000.0} ms")
        return value
    }

    private companion object {
        const val MAX_ROWS = 200
        const val OFFERS_AFTER_MS = 250L
    }
}
