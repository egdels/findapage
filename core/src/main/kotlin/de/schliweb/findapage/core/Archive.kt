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
import java.io.File
import java.io.IOException

/**
 * The documents of the chosen folders, with their text in [TextFiles].
 *
 * A scan reads only files whose size or modification time changed and
 * drops those that are gone. Files appear in [contents] while the scan
 * runs, so the first scan of a large folder can be searched from the
 * start, and one that was interrupted goes on where it stopped.
 */
class Archive(
    /** Belongs to the archive alone. */
    private val directory: File,
    private val source: FileSource,
    private val reader: PdfReader,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** For the tests. */
    private val newFiles: (File, Int) -> TextFiles = ::TextFiles,
) {
    class Contents(val folders: List<Folder>, val documents: List<Document>, val texts: TextFiles)

    data class Summary(
        val added: Int = 0,
        val updated: Int = 0,
        val removed: Int = 0,
        val unchanged: Int = 0,
        /** Files that could not be read this time and are tried again. */
        val failed: Int = 0,
        /** Folders that could not be listed. Their documents stay. */
        val away: List<Folder> = emptyList(),
    )

    data class Progress(val read: Int, val total: Int)

    private val indexFile = File(directory, "documents.json")
    private val _contents = MutableStateFlow(Contents(emptyList(), emptyList(), newFiles(directory.apply { mkdirs() }, 0)))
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
        val stored = Snapshot.read(indexFile)
        try {
            if (stored != null) restore(stored) else startAnew(emptyList())
        } catch (_: IOException) {
            // The text is gone or cut short: the folders are read again.
            startAnew(stored?.folders.orEmpty())
        }
        loaded = true
    }

    private fun restore(stored: Snapshot) {
        val texts = TextFiles(directory, stored.generation, stored.documents)
        val used = stored.documents.sumOf { it.place.foldedSize.toLong() }
        if (texts.foldedEnd > 2 * used + WASTE_ALLOWED) {
            compact(stored, texts)
        } else {
            _contents.value = Contents(stored.folders, stored.documents, texts)
            TextFiles.removeOthers(directory, stored.generation)
        }
        outdated = stored.version != Snapshot.CURRENT_VERSION
    }

    /** Texts of changed and removed files stay in the files until they
     *  make up more than half. Done while nobody searches yet. */
    private fun compact(stored: Snapshot, old: TextFiles) {
        val texts = newFiles(directory, stored.generation + 1)
        try {
            val documents = stored.documents.map { texts.copy(old, it) }
            texts.sync()
            stored.copy(generation = texts.generation, documents = documents).writeTo(indexFile)
            _contents.value = Contents(stored.folders, documents, texts)
            TextFiles.removeOthers(directory, texts.generation)
        } catch (_: IOException) {
            // No space for both: goes on with the old ones.
            _contents.value = Contents(stored.folders, stored.documents, old)
            TextFiles.removeOthers(directory, stored.generation)
        }
    }

    private fun startAnew(folders: List<Folder>) {
        val generation = _contents.value.texts.generation + 1
        _contents.value = Contents(folders, emptyList(), newFiles(directory, generation))
        outdated = false
        unsaved = true
        save()
        TextFiles.removeOthers(directory, generation)
    }

    /** A folder inside one that is there already changes nothing; one
     *  around others takes their place and their documents. */
    suspend fun add(folder: Folder) = scanning.withLock {
        val now = _contents.value
        if (now.folders.any { it.path == folder.path || Paths.isUnder(folder.path, it.path) }) return@withLock
        _contents.value = Contents(now.folders.filterNot { Paths.isUnder(it.path, folder.path) } + folder, now.documents, now.texts)
        unsaved = true
        save()
    }

    /** The text of its documents leaves the device's memory at once, not
     *  only when the files are tidied up. */
    suspend fun remove(folder: Folder) = scanning.withLock {
        val now = _contents.value
        val folders = now.folders - folder
        if (folders.isEmpty()) return@withLock startAnew(folders)
        val documents = now.documents.filterNot { Paths.isUnder(it.path, folder.path) }
        compact(Snapshot(if (outdated) 0 else Snapshot.CURRENT_VERSION, now.texts.generation, folders, documents), now.texts)
        unsaved = true
        save()
    }

    /** [inFlight] files are read at once. */
    suspend fun scan(inFlight: Int = 4): Summary = scanning.withLock {
        val folders = _contents.value.folders
        if (folders.isEmpty()) return@withLock Summary()
        _progress.value = Progress(0, 0)
        try {
            scan(folders, inFlight)
        } finally {
            _progress.value = null
            withContext(NonCancellable) { save() }
        }
    }

    private suspend fun scan(folders: List<Folder>, inFlight: Int): Summary {
        val away = mutableListOf<Folder>()
        val walks = folders.mapNotNull { folder ->
            try {
                source.walk(folder)
            } catch (_: IOException) {
                away += folder
                null
            }
        }
        val walk = Walk(walks.flatMap { it.files }, walks.flatMap { it.unreadable } + away.map { it.path })
        val known = HashMap<String, Document>()
        _contents.value.documents.associateByTo(known) { it.path }

        // What was not seen is gone, unless the walk could not look there.
        val seen = walk.files.mapTo(HashSet()) { it.path }
        val gone = known.keys.filter { path -> path !in seen && walk.unreadable.none { Paths.isUnder(path, it) } }
        gone.forEach(known::remove)
        // The same file, reached through another folder than before.
        var moved = false
        for (file in walk.files) known[file.path]?.let {
            if (it.uri != file.uri) {
                known[file.path] = it.copy(uri = file.uri)
                moved = true
            }
        }
        if (gone.isNotEmpty() || moved) publish(folders, known)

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
                            // No space is left for its text, or it failed.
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
                            publish(folders, known)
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
        if (toRead.isNotEmpty()) publish(folders, known)
        if (outdated && failed == 0 && away.isEmpty()) {
            outdated = false
            unsaved = true
        }
        return Summary(added, updated, gone.size, walk.files.size - toRead.size, failed, away)
    }

    private suspend fun read(file: ScannedFile): Document? = try {
        val text = reader.read(file)
        val place = _contents.value.texts.add(PreparedText(Paths.lastComponent(file.path), text.pages))
        Document(file.uri, file.path, file.fileSize, file.modified, text.state, text.pages.size, place)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // No file name in the log: it says what the letter is about.
        log("a file could not be read: ${e.javaClass.simpleName}")
        null
    }

    private fun publish(folders: List<Folder>, known: Map<String, Document>) {
        _contents.value = Contents(folders, known.values.sortedBy { it.path }, _contents.value.texts)
        unsaved = true
    }

    /** A write that fails (no space left) keeps what is in memory; the
     *  next scan writes again. */
    private fun save() {
        if (!unsaved) return
        val now = _contents.value
        try {
            now.texts.sync()
            Snapshot(if (outdated) 0 else Snapshot.CURRENT_VERSION, now.texts.generation, now.folders, now.documents).writeTo(indexFile)
            unsaved = false
        } catch (e: IOException) {
            log("the index could not be saved: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val PUBLISH_EVERY_MS = 1_000L
        const val SAVE_EVERY_MS = 15_000L
        const val WASTE_ALLOWED = 1L shl 20
    }
}
