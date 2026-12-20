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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.time.measureTimedValue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(private val app: Application) : AndroidViewModel(app) {
    /** A hit with its piece of text, worked out off the main thread. */
    class Row(val hit: Hit, val excerpt: Excerpt?)
    class Results(val text: String, val count: Int, val rows: List<Row>)

    private val archive = (app as FindAPageApplication).archive
    val contents = archive.contents
    val progress = archive.progress

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _folderAway = MutableStateFlow(false)
    val folderAway: StateFlow<Boolean> = _folderAway
    val text = MutableStateFlow("")

    /** For measuring; 4 unless the trial build is told otherwise. */
    var inFlight = 4

    private var last: SearchIndex? = null
    private val index = contents.map { now ->
        timed("folding") { SearchIndex(now.documents, last) }.also { last = it }
    }.flowOn(Dispatchers.Default)

    val results: StateFlow<Results?> = combine(index, text) { index, text -> index to text }
        .mapLatest { (index, text) ->
            val query = SearchQuery(text)
            if (query.isEmpty) return@mapLatest null
            val hits = timed("search in ${index.size} documents") { index.search(query) }
            val rows = timed("excerpts") { hits.take(MAX_ROWS).map { Row(it, SearchIndex.excerpt(it, query)) } }
            trace("${hits.size} hits")
            Results(text, hits.size, rows)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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
    }
}
