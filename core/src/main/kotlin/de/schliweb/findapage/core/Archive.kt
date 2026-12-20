// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The documents of the chosen folder with their text, held in memory and
 * saved through an [ArchiveStore].
 *
 * A scan reads only files whose size or modification time changed and
 * drops those that are gone. Files appear in [contents] while the scan
 * runs, so the first scan of a large folder can be searched from the
 * start, and one that was interrupted goes on where it stopped.
 */
class Archive(
    private val store: ArchiveStore,
    private val source: FileSource,
    private val reader: PdfReader,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Contents(val folder: Folder? = null, val documents: List<Document> = emptyList())

    data class Summary(
        val added: Int = 0,
        val updated: Int = 0,
        val removed: Int = 0,
        val unchanged: Int = 0,
        /** Files that could not be read this time and are tried again. */
        val failed: Int = 0,
    )

    data class Progress(val read: Int, val total: Int)

    private val _contents = MutableStateFlow(Contents())
    val contents: StateFlow<Contents> = _contents.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)

    /** Null while no scan runs. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val scanning = Mutex()
    private var loaded = false

    /** The file on disk is behind: the last write failed or is yet to come. */
    private var unsaved = false

    /** The stored text was made by an older reader: everything is read again. */
    private var outdated = false

    suspend fun load() = scanning.withLock {
        if (loaded) return@withLock
        store.load()?.let {
            _contents.value = Contents(it.folder, it.documents)
            outdated = it.version != Snapshot.CURRENT_VERSION
        }
        loaded = true
    }

    /** Makes [folder] the one that is searched; another one's text goes. */
    suspend fun choose(folder: Folder) = scanning.withLock {
        if (_contents.value.folder?.uri == folder.uri) return@withLock
        _contents.value = Contents(folder)
        outdated = false
        unsaved = true
        save()
    }

    /** Throws an IOException when the folder cannot be listed; nothing is
     *  lost then. [inFlight] files are read at once. */
    suspend fun scan(inFlight: Int = 4): Summary = scanning.withLock {
        val folder = _contents.value.folder ?: return@withLock Summary()
        _progress.value = Progress(0, 0)
        try {
            scan(folder, inFlight)
        } finally {
            _progress.value = null
            withContext(NonCancellable) { save() }
        }
    }

    private suspend fun scan(folder: Folder, inFlight: Int): Summary {
        val walk = source.walk(folder)
        val known = HashMap<String, Document>()
        _contents.value.documents.associateByTo(known) { it.path }

        // What was not seen is gone, unless the walk could not look there.
        val seen = walk.files.mapTo(HashSet()) { it.path }
        val gone = known.keys.filter { path -> path !in seen && walk.unreadable.none { Paths.isUnder(path, it) } }
        gone.forEach(known::remove)
        if (gone.isNotEmpty()) publish(folder, known)

        val toRead = walk.files.filter { file ->
            val document = known[file.path]
            outdated || document == null || document.fileSize != file.fileSize || document.modified != file.modified
        }
        // The newest first: they are what is looked for most.
        val newestFirst = toRead.sortedByDescending { it.modified }
        var added = 0
        var updated = 0
        var failed = 0
        var lastPublish = clock()
        var lastSave = lastPublish
        _progress.value = Progress(0, toRead.size)
        coroutineScope {
            val permits = Semaphore(maxOf(1, inFlight))
            val results = Mutex()
            var done = 0
            newestFirst.map { file ->
                async {
                    val document = permits.withPermit { read(file) }
                    results.withLock {
                        done++
                        val before = known[file.path]
                        when {
                            document == null -> failed++
                            // A file damaged by a sync that is still running
                            // must not cost the text that was there.
                            before?.state == State.SEARCHABLE && document.state == State.UNREADABLE -> failed++
                            else -> {
                                known[file.path] = document
                                unsaved = true
                                if (before == null) added++ else updated++
                            }
                        }
                        val now = clock()
                        if (now - lastPublish >= PUBLISH_EVERY_MS) {
                            publish(folder, known)
                            lastPublish = now
                        }
                        if (now - lastSave >= SAVE_EVERY_MS) {
                            save()
                            lastSave = clock()
                        }
                        _progress.value = Progress(done, toRead.size)
                    }
                }
            }.forEach { it.await() }
        }
        if (toRead.isNotEmpty()) publish(folder, known)
        if (outdated && failed == 0) {
            outdated = false
            unsaved = true
        }
        return Summary(added, updated, gone.size, walk.files.size - toRead.size, failed)
    }

    private suspend fun read(file: ScannedFile): Document? = try {
        val text = reader.read(file)
        Document(file.uri, file.path, file.fileSize, file.modified, text.state, text.pages)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // No file name in the log: it says what the letter is about.
        log("a file could not be read: ${e.javaClass.simpleName}")
        null
    }

    private fun publish(folder: Folder, known: Map<String, Document>) {
        _contents.value = Contents(folder, known.values.sortedBy { it.path })
        unsaved = true
    }

    /** A write that fails (no space left) keeps what is in memory; the
     *  next scan writes again. */
    private fun save() {
        if (!unsaved) return
        val now = _contents.value
        try {
            store.save(Snapshot(if (outdated) 0 else Snapshot.CURRENT_VERSION, now.folder, now.documents))
            unsaved = false
        } catch (e: IOException) {
            log("the index could not be saved: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val PUBLISH_EVERY_MS = 1_000L
        const val SAVE_EVERY_MS = 15_000L
    }
}
