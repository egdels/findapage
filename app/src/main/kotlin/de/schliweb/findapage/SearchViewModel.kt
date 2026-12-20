// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.schliweb.findapage.core.Excerpt
import de.schliweb.findapage.core.Hit
import de.schliweb.findapage.core.Offer
import de.schliweb.findapage.core.SearchIndex
import de.schliweb.findapage.core.SearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.time.measureTimedValue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(private val app: Application) : AndroidViewModel(app) {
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

    private val archive = (app as FindAPageApplication).archive
    val contents = archive.contents
    val progress = archive.progress

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _folderAway = MutableStateFlow(false)
    val folderAway: StateFlow<Boolean> = _folderAway
    val text = MutableStateFlow("")
    private val taps = MutableStateFlow(Taps())

    /** For measuring; 4 unless the trial build is told otherwise. */
    var inFlight = 4

    private var last: SearchIndex? = null
    private val index = contents.map { now ->
        timed("folding") { SearchIndex(now.documents, last) }.also { last = it }
    }.flowOn(Dispatchers.Default)

    private class Found(val index: SearchIndex, val query: SearchQuery, val text: String, val offers: List<Offer>)

    /** The similar words come a moment after the hits: they take longer,
     *  and half a word is like many others. */
    private val found = combine(index, text) { index, text -> index to text }
        .transformLatest { (index, text) ->
            val query = SearchQuery(text)
            if (query.isEmpty) return@transformLatest emit(null)
            emit(Found(index, query, text, emptyList()))
            delay(OFFERS_AFTER_MS)
            val offers = timed("similar words") { index.offers(query) }
            trace("${offers.size} similar of ${index.vocabularySize} words")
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
            val rows = timed("excerpts") { hits.take(MAX_ROWS).map { Row(it, SearchIndex.excerpt(it, query)) } }
            trace("$exactCount hits, ${hits.size} with similar words")
            Results(query, exactCount, hits.size, rows, choices)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun choose(choice: Choice) {
        val now = text.value
        val key = choice.offer.term to choice.offer.word
        taps.update { Taps(now, (if (it.text == now) it.words else emptyMap()) + (key to !choice.chosen)) }
    }

    init {
        viewModelScope.launch(Dispatchers.Default) {
            timed("loading the index") { archive.load() }
            _loaded.value = true
            scan()
        }
    }

    fun choose(tree: Uri) {
        val before = contents.value.folder?.uri
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        viewModelScope.launch(Dispatchers.Default) {
            archive.choose(SafFileSource.folder(tree))
            if (before != null && before != tree.toString()) runCatching {
                app.contentResolver.releasePersistableUriPermission(Uri.parse(before), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scan()
        }
    }

    fun rescan() {
        if (progress.value == null) viewModelScope.launch(Dispatchers.Default) { scan() }
    }

    private suspend fun scan() {
        if (contents.value.folder == null) return
        val reader = (app as FindAPageApplication).reader
        reader.openNanos.set(0)
        reader.textNanos.set(0)
        _folderAway.value = try {
            val summary = timed("scan with $inFlight in flight") { archive.scan(inFlight) }
            trace("$summary, opening ${reader.openNanos.get() / 1_000_000} ms, text ${reader.textNanos.get() / 1_000_000} ms")
            false
        } catch (_: IOException) {
            true
        }
    }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val (value, time) = measureTimedValue(block)
        trace("$what: ${time.inWholeMicroseconds / 1000.0} ms")
        return value
    }

    /** Numbers only, never what was searched or found. */
    private fun trace(message: String) {
        if (BuildConfig.BUILD_TYPE == "trial") Log.i(FindAPageApplication.TAG, message)
    }

    private companion object {
        const val MAX_ROWS = 200
        const val OFFERS_AFTER_MS = 250L
    }
}
