// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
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
    /** A higher version than before reads once more what the older one read off pictures. */
    private val recognition: RecognitionVersion = RecognitionVersion(1),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** For the tests. */
    private val newFiles: (File, Int) -> TextFiles = ::TextFiles,
) {
    /** [everything]: all those pages; else only documents in which no text was found. */
    data class RecognitionVersion(val number: Int, val everything: Boolean = false)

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

    /** [found]: the PDFs seen so far, null when no folder is looked through any more. */
    data class Progress(val read: Int, val total: Int, val found: Int? = null)

    private val indexFile = File(directory, "documents.json")
    private val _contents = MutableStateFlow(Contents(emptyList(), emptyList(), newFiles(directory.apply { mkdirs() }, 0)))
    val contents: StateFlow<Contents> = _contents.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)

    private val _recognizing = MutableStateFlow<Progress?>(null)

    /** Pages read off their pictures; null while [recognize] does not run. */
    val recognizing: StateFlow<Progress?> = _recognizing.asStateFlow()

    /** The documents [recognize] was at when the app came to an end. */
    private val attempts = File(directory, "attempts.json")

    /** Null while no scan runs. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    /** One scan, and one [recognize], at a time. Both may run together;
     *  what changes the folders or the text files waits for both. */
    private val scanning = Mutex()
    private val reading = Mutex()

    private suspend fun <T> alone(what: suspend () -> T): T = scanning.withLock { reading.withLock { what() } }

    /** Guards [_contents], [scanned] and what is saved. */
    private val state = Any()

    /** The documents as the running scan knows them; it publishes them now and then. */
    private var scanned: HashMap<String, Document>? = null

    @Volatile
    private var loaded = false

    /** The file on disk is behind: the last write failed or is yet to come. */
    private var unsaved = false
    private var savedAt = 0L

    /** The stored text was made by an older reader: everything is read again. */
    private var outdated = false

    /** Once loaded it waits for nothing, not for a [recognize] of hours either. */
    suspend fun load() {
        if (!loaded) alone { loadFirst() }
    }

    private fun loadFirst() {
        if (loaded) return
        val stored = Snapshot.read(indexFile)
        try {
            if (stored != null) restore(stored) else startAnew(emptyList())
        } catch (_: IOException) {
            // The text is gone or cut short: the folders are read again.
            startAnew(stored?.folders.orEmpty())
        }
        readAgain()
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
        val now = _contents.value
        if (now.documents.any { it.waiting == null }) {
            _contents.value = Contents(now.folders, now.documents.map { if (it.waiting == null) counted(it, now.texts) else it }, now.texts)
            unsaved = true
        }
    }

    /** Lets pages that an older recognition read wait for this one. */
    private fun readAgain() {
        val now = _contents.value
        fun older(document: Document) = document.recognized != null && (document.recognizedBy ?: 1) < recognition.number
        if (now.documents.none(::older)) return
        val documents = now.documents.map { document ->
            if (!older(document)) return@map document
            try {
                again(document, now.texts)
            } catch (e: IOException) {
                // It stays as it is until the next start.
                log("a document could not be prepared: ${e.javaClass.simpleName}")
                document
            }
        }
        _contents.value = Contents(now.folders, documents, now.texts)
        unsaved = true
        save()
    }

    private fun again(document: Document, texts: TextFiles): Document {
        val done = document.copy(recognizedBy = recognition.number)
        if (document.state == State.NO_TEXT) return counted(done.copy(recognized = null), texts)
        if (!recognition.everything) return done
        val words = List(document.pageCount) { texts.words(document, it) }
        // Text with places was read off a picture, the other came with the file.
        val pages = List(document.pageCount) { if (words[it].isEmpty()) texts.page(document, it) else "" }
        if (pages.none(String::isEmpty)) return done
        val state = if (pages.all(String::isEmpty)) State.NO_TEXT else State.SEARCHABLE
        val place = texts.add(PreparedText(document.name, pages))
        return counted(done.copy(state = state, place = place, recognized = null), texts)
    }

    private fun counted(document: Document, texts: TextFiles) =
        document.copy(waiting = texts.emptyPages(document, document.recognized ?: 0).size)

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
    suspend fun add(folder: Folder) = alone {
        val now = _contents.value
        if (now.folders.any { it.path == folder.path || Paths.isUnder(folder.path, it.path) }) return@alone
        _contents.value = Contents(now.folders.filterNot { Paths.isUnder(it.path, folder.path) } + folder, now.documents, now.texts)
        unsaved = true
        save()
    }

    /** The text of its documents leaves the device's memory at once, not
     *  only when the files are tidied up. */
    suspend fun remove(folder: Folder) = alone {
        val now = _contents.value
        val folders = now.folders - folder
        if (folders.isEmpty()) return@alone startAnew(folders)
        val documents = now.documents.filterNot { Paths.isUnder(it.path, folder.path) }
        compact(Snapshot(if (outdated) 0 else Snapshot.CURRENT_VERSION, now.texts.generation, folders, documents), now.texts)
        unsaved = true
        save()
    }

    /** [inFlight] files are read at once. */
    suspend fun scan(inFlight: Int = 4): Summary = scanning.withLock {
        val folders = _contents.value.folders
        if (folders.isEmpty()) return@withLock Summary()
        _progress.value = Progress(0, 0, 0)
        try {
            scan(folders, inFlight)
        } finally {
            synchronized(state) { scanned = null }
            _progress.value = null
            withContext(NonCancellable) { save() }
        }
    }

    /** Looks through the folders and reads what is new in them at the same time. */
    private suspend fun scan(folders: List<Folder>, inFlight: Int): Summary {
        // From here on a [recognize] keeps its results there as well.
        val known = synchronized(state) { _contents.value.documents.associateByTo(HashMap()) { it.path }.also { scanned = it } }
        val seen = HashSet<String>()
        val waiting = ReadingQueue()
        // [state] guards all that follows, and [known] and [seen].
        var moved = false
        var looking = true
        var total = 0
        var done = 0
        var added = 0
        var updated = 0
        var failed = 0
        var removed = 0
        var still = 0
        var lastPublish = clock()
        var lastSave = lastPublish

        fun tell() {
            _progress.value = Progress(done, total, seen.size.takeIf { looking })
        }

        suspend fun found(files: List<ScannedFile>) {
            synchronized(state) {
                for (file in files) {
                    if (!seen.add(file.path)) continue
                    var document = known[file.path]
                    // The same file, reached through another folder than before.
                    if (document != null && document.uri != file.uri) {
                        document = document.copy(uri = file.uri)
                        known[file.path] = document
                        moved = true
                    }
                    if (outdated && document?.recognized == null || document == null || document.state == State.CLOSED || document.fileSize != file.fileSize || document.modified != file.modified) {
                        total++
                        waiting.add(file)
                    }
                }
                tell()
            }
            waiting.awaitRoom()
        }

        fun take(file: ScannedFile, document: Document?) = synchronized(state) {
            done++
            val before = known[file.path]
            when {
                // No space is left for its text, or it failed.
                document == null -> failed++
                // A file damaged by a sync that is still running
                // must not cost the text that was there.
                before?.state == State.SEARCHABLE && (document.state == State.UNREADABLE || document.state == State.CLOSED) -> failed++
                document.state == State.CLOSED && before?.copy(place = document.place) == document -> still++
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
            tell()
        }

        val away = coroutineScope {
            repeat(maxOf(1, inFlight)) {
                launch {
                    while (true) {
                        val file = waiting.next() ?: break
                        try {
                            take(file, read(file))
                        } finally {
                            waiting.done(file)
                        }
                    }
                }
            }
            val walks = folders.map { folder ->
                async {
                    try {
                        source.walk(folder, ::found).also { found(it.files) }
                    } catch (_: IOException) {
                        null
                    }
                }
            }.awaitAll()
            val away = folders.filterIndexed { i, _ -> walks[i] == null }
            val unreadable = walks.flatMap { it?.unreadable.orEmpty() } + away.map { it.path }
            synchronized(state) {
                // What was not seen is gone, unless the walk could not look there.
                val gone = known.keys.filter { path -> path !in seen && unreadable.none { Paths.isUnder(path, it) } }
                gone.forEach(known::remove)
                removed = gone.size
                if (gone.isNotEmpty() || moved) publish(folders, known)
                looking = false
                tell()
            }
            waiting.close()
            away
        }
        synchronized(state) {
            if (total > 0) publish(folders, known)
            if (outdated && failed == 0 && away.isEmpty()) {
                outdated = false
                unsaved = true
            }
        }
        return Summary(added, updated, removed, seen.size - total + still, failed, away)
    }

    private suspend fun read(file: ScannedFile): Document? = try {
        val text = reader.read(file)
        val texts = _contents.value.texts
        val place = texts.add(PreparedText(Paths.lastComponent(file.path), text.pages))
        counted(Document(file.uri, file.path, file.fileSize, file.modified, text.state, text.pages.size, place), texts)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // No file name in the log: it says what the letter is about.
        log("a file could not be read: ${e.javaClass.simpleName}")
        null
    }

    /**
     * Reads pages without text off their pictures until none is left or it
     * is cancelled: first documents without any text, the newest first,
     * also those a scan finds meanwhile. A long one is kept piece by
     * piece, so that it goes on where it stopped.
     */
    suspend fun recognize(recognizer: Recognizer) = reading.withLock {
        val order = compareBy<Document> { it.state != State.NO_TEXT }.thenByDescending { it.modified }
        val tried = HashSet<String>()
        fun waiting() = _contents.value.documents.filter { it.waitsForRecognition && it.path !in tried }
        var before = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val waiting = waiting()
                val document = waiting.minWithOrNull(order) ?: break
                tried += document.path
                val total = before + waiting.sumOf { it.waiting ?: 0 }
                _recognizing.value = Progress(before, total)
                if (!recognize(document, recognizer) { _recognizing.value = Progress(before + it, total) }) break
                before += document.waiting ?: 0
                _recognizing.value = Progress(before, total)
            }
        } finally {
            if (_recognizing.value != null) withContext(NonCancellable) { save() }
            _recognizing.value = null
        }
    }

    /** False when its text cannot be kept: there is no use in going on. */
    private suspend fun recognize(document: Document, recognizer: Recognizer, progress: (Int) -> Unit): Boolean {
        val texts = _contents.value.texts
        val from = document.recognized ?: 0
        var storing = true
        var begun = false
        try {
            val pages = MutableList(document.pageCount) { texts.page(document, it) }
            val words = MutableList(document.pageCount) { texts.words(document, it) }
            val todo = texts.emptyPages(document, from)
            var read = 0
            var kept = 0
            fun keep(upTo: Int, waiting: Int) {
                storing = true
                val state = if (pages.all(String::isEmpty)) State.NO_TEXT else State.SEARCHABLE
                replace(document.copy(state = state, recognized = upTo, recognizedBy = recognition.number, waiting = waiting, place = texts.add(PreparedText(document.name, pages, words))))
                kept = read
                storing = false
                if (clock() - savedAt >= SAVE_EVERY_MS) save()
            }
            if (!attempt(document.path, from)) {
                // What was read before stays, the rest is left alone.
                keep(document.pageCount, 0)
                return true
            }
            begun = true
            storing = false
            try {
                recognizer.read(document, todo) { page ->
                    if (read < todo.size) {
                        pages[todo[read]] = page.text
                        words[todo[read]] = page.words
                        read++
                        progress(read)
                        // Each piece is written anew with all before it: growing steps keep that small.
                        if (read - kept >= maxOf(KEEP_EVERY_PAGES, kept / 2)) keep(todo[read - 1] + 1, todo.size - read)
                    }
                }
                // Fewer pages than the first reader counted: there is no more to come.
                keep(document.pageCount, 0)
            } finally {
                if (read > kept && !storing) keep(todo[read - 1] + 1, todo.size - read)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not now: the next run tries it again. No file name in the log.
            log("a document could not be recognized: ${e.javaClass.simpleName}")
            return !storing
        } finally {
            if (begun) runCatching { writeAttempts(readAttempts() - document.path) }
        }
    }

    /** Notes the try before it begins. False when the same page was begun
     *  [ATTEMPTS] times and the app did not live to see the end of it. */
    private fun attempt(path: String, from: Int): Boolean {
        val all = readAttempts()
        val before = all[path]?.takeIf { it.from == from }?.count ?: 0
        if (before >= ATTEMPTS) {
            writeAttempts(all - path)
            return false
        }
        writeAttempts(all + (path to Attempt(from, before + 1)))
        return true
    }

    private fun readAttempts(): Map<String, Attempt> = try {
        Json.decodeFromString(attempts.readText())
    } catch (_: IOException) {
        emptyMap()
    } catch (_: SerializationException) {
        emptyMap()
    }

    private fun writeAttempts(all: Map<String, Attempt>) {
        if (all.isEmpty()) attempts.delete() else attempts.writeText(Json.encodeToString(all))
    }

    @Serializable
    private data class Attempt(val from: Int, val count: Int)

    /** Keeps what was read off pictures, unless a scan found the file changed or gone. */
    private fun replace(document: Document) = synchronized(state) {
        val now = _contents.value
        val scanned = scanned
        val there = if (scanned != null) scanned[document.path] else now.documents.find { it.path == document.path }
        if (there == null || there.fileSize != document.fileSize || there.modified != document.modified) return@synchronized
        val next = document.copy(uri = there.uri)
        if (scanned != null) scanned[document.path] = next
        _contents.value = Contents(now.folders, now.documents.map { if (it.path == next.path) next else it }, now.texts)
        unsaved = true
    }

    private fun publish(folders: List<Folder>, known: Map<String, Document>) {
        _contents.value = Contents(folders, known.values.sortedBy { it.path }, _contents.value.texts)
        unsaved = true
    }

    /** A write that fails (no space left) keeps what is in memory; the
     *  next scan writes again. */
    private fun save(): Unit = synchronized(state) {
        if (!unsaved) return
        savedAt = clock()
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
        const val KEEP_EVERY_PAGES = 10
        const val ATTEMPTS = 3
        const val WASTE_ALLOWED = 1L shl 20
    }
}
