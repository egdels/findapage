// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.Searching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.time.measureTimedValue

class SearchViewModel(private val app: Application) : AndroidViewModel(app) {
    private val archive = (app as FindAPageApplication).archive
    val contents = archive.contents
    val progress = archive.progress
    val recognizing = archive.recognizing
    private val recognition = (app as FindAPageApplication).recognition

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _away = MutableStateFlow(emptyList<Folder>())

    /** Folders the last scan could not look into. */
    val away: StateFlow<List<Folder>> = _away
    private val searching = Searching(contents, viewModelScope, ::trace)
    val text = searching.text
    val results = searching.results
    fun choose(choice: Searching.Choice) = searching.choose(choice)

    /** For measuring; 4 unless the trial build is told otherwise. */
    var inFlight = 4

    /** What works on the archive now. A newer wish ends a scan: it goes on
     *  afterwards where it stopped. */
    private var work: Job = viewModelScope.launch(Dispatchers.Default) {
        timed("loading the index") { archive.load() }
        _loaded.value = true
        scan()
    }

    fun add(tree: Uri) {
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        change { archive.add(SafFileSource.folder(tree)) }
    }

    fun remove(folder: Folder) = change { archive.remove(folder) }

    fun rescan() {
        if (progress.value == null) change {}
    }

    private fun change(what: suspend () -> Unit) {
        val before = work
        work = viewModelScope.launch(Dispatchers.Default) {
            var interrupted = false
            // A change itself is never broken off, only the scan behind it.
            withContext(NonCancellable) {
                before.cancelAndJoin()
                interrupted = recognition.stop()
                archive.load()
                what()
                releaseUnused()
            }
            scan(interrupted)
        }
    }

    /** Without waiting for the charger. */
    fun recognizeNow() {
        recognition.start()
    }

    fun stopRecognizing() {
        viewModelScope.launch { recognition.stop() }
    }

    /** Gives back the access to folders that are not searched any more. */
    private fun releaseUnused() {
        val used = contents.value.folders.mapTo(HashSet()) { it.uri }
        for (permission in app.contentResolver.persistedUriPermissions) if (permission.uri.toString() !in used) try {
            app.contentResolver.releasePersistableUriPermission(permission.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Was taken back already.
        }
    }

    private suspend fun scan(before: Boolean = false) {
        val interrupted = recognition.stop() || before
        val reader = (app as FindAPageApplication).reader
        reader.openNanos.set(0)
        reader.textNanos.set(0)
        val summary = timed("scan with $inFlight in flight") { archive.scan(inFlight) }
        _away.value = summary.away
        val waiting = contents.value.documents.filter { it.waitsForRecognition }
        trace("${waiting.sumOf { it.waiting ?: 0 }} pages in ${waiting.size} documents wait for the recognition")
        // It goes on where it stopped.
        if (interrupted) recognition.start() else recognition.schedule()
        trace(
            "added ${summary.added}, updated ${summary.updated}, removed ${summary.removed}, unchanged ${summary.unchanged}, " +
                "failed ${summary.failed}, away ${summary.away.size}, " +
                "opening ${reader.openNanos.get() / 1_000_000} ms, text ${reader.textNanos.get() / 1_000_000} ms",
        )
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
}
