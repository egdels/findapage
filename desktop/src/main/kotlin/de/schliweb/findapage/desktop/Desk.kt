// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Archive
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.Paths
import de.schliweb.findapage.core.Searching
import de.schliweb.findapage.core.ocr.NcnnModels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/** What the window shows, without the window. */
class Desk(directory: Path) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock: FileLock
    private val reader = DiskPdfReader()

    init {
        Files.createDirectories(directory)
        // The text of all documents: for nobody else on this computer.
        runCatching { Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------")) }
        // Two apps writing the same index would ruin it.
        val channel = FileChannel.open(directory.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val held = try {
            channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (held == null) {
            channel.close()
            throw AlreadyRunning()
        }
        lock = held
    }

    class AlreadyRunning : Exception()

    private val source = DiskFileSource(directory.resolve("folders"))
    private val archive = Archive(directory.resolve("index").toFile(), source, reader, log = ::trace, recognition = Archive.RecognitionVersion(NcnnModels.VERSION, everything = true))
    val contents = archive.contents
    val progress = archive.progress

    /** Pages read off their pictures, null while that rests. */
    val recognizing = archive.recognizing

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _away = MutableStateFlow(emptyList<Folder>())

    /** Folders the last scan could not look into. */
    val away: StateFlow<List<Folder>> = _away
    private val searching = Searching(contents, scope, ::trace)
    val text = searching.text
    val results = searching.results
    fun choose(choice: Searching.Choice) = searching.choose(choice)

    /** What works on the archive now: a scan and the reading of pictures. A newer wish ends it: it goes on afterwards where it stopped. */
    private var work: Job = scope.launch {
        archive.load()
        _loaded.value = true
        scanAndRecognize()
    }

    /** Pictures are read as soon as the scan has caught up with the new files:
     *  to look through all folders of a share can take it many minutes more. */
    private suspend fun scanAndRecognize() = coroutineScope {
        val scan = launch { scan() }
        var caughtUp = 0
        while (scan.isActive && caughtUp < CAUGHT_UP) {
            delay(LOOK_AT_SCAN_MS)
            val now = progress.value
            caughtUp = if (now?.found != null && now.found!! > 0 && now.read == now.total) caughtUp + 1 else 0
        }
        if (scan.isActive) recognize()
        scan.join()
        recognize()
    }

    /** "Stop" holds until the next start or "Read now", which counts on battery too. */
    @Volatile
    private var stopped = false

    @Volatile
    private var asked = false

    /** Waits for the plug: pages are there, but the battery is not used up for them. */
    @Volatile
    private var waitsForPower = false

    init {
        scope.launch {
            while (true) {
                delay(LOOK_AT_POWER_MS)
                if (waitsForPower && !onBattery()) {
                    recognizeAgain()
                } else if (recognizing.value != null && !asked && onBattery()) {
                    // The plug was pulled.
                    running?.cancelAndJoin()
                    waitsForPower = true
                }
            }
        }
    }

    @Synchronized
    private fun work() = work

    @Synchronized
    private fun recognizeAgain() {
        val before = work
        waitsForPower = false
        work = scope.launch {
            try {
                // Beside a scan, if there is one, and what that still finds after it.
                recognize()
                before.join()
                recognize()
            } finally {
                // Whoever ends this means the scan, too.
                withContext(NonCancellable) { before.cancelAndJoin() }
            }
        }
    }

    fun recognizeNow() {
        asked = true
        stopped = false
        recognizeAgain()
    }

    fun stopRecognizing() {
        stopped = true
        asked = false
        running?.cancel()
    }

    /** Reads pictures now; can be ended without the scan beside it. */
    @Volatile
    private var running: Job? = null

    private suspend fun recognize() = coroutineScope { launch { readPictures() }.also { running = it }.join() }

    private suspend fun readPictures() {
        if (stopped || contents.value.documents.none { it.waitsForRecognition }) return
        if (!asked && onBattery()) {
            waitsForPower = true
            return
        }
        val started = System.nanoTime()
        val before = waiting()
        try {
            // About 300 megabytes while it runs.
            DiskPictureReader().use { archive.recognize(it) }
        } catch (e: LinkageError) {
            trace("the text recognition does not start: ${e.javaClass.simpleName}")
            if (progress.value == null) asked = false
        } finally {
            trace("recognition: ${before - waiting()} pages in ${(System.nanoTime() - started) / 1_000_000} ms, ${waiting()} wait")
        }
    }

    private fun waiting() = contents.value.documents.sumOf { it.waiting ?: 0 }

    fun add(folder: Path) = change { archive.add(DiskFileSource.folder(folder)) }

    fun remove(folder: Folder) = change {
        archive.remove(folder)
        source.forget(folder)
    }

    fun rescan() {
        if (progress.value == null) change {}
    }

    /** The window came to the front: a look for new files, not too often. */
    fun returned() {
        if (_loaded.value && System.nanoTime() - scannedAt > AGAIN_AFTER_NS) rescan()
    }

    @Volatile
    private var scannedAt = System.nanoTime()

    @Synchronized
    private fun change(what: suspend () -> Unit) {
        val before = work
        waitsForPower = false
        work = scope.launch {
            // A change itself is never broken off, only the scan behind it.
            withContext(NonCancellable) {
                before.cancelAndJoin()
                archive.load()
                what()
            }
            scanAndRecognize()
        }
    }

    private suspend fun scan() {
        val started = System.nanoTime()
        try {
            val summary = archive.scan(minOf(8, Runtime.getRuntime().availableProcessors()))
            _away.value = summary.away
            trace(
                "scan: ${(System.nanoTime() - started) / 1_000_000} ms, added ${summary.added}, updated ${summary.updated}, removed ${summary.removed}, " +
                    "unchanged ${summary.unchanged}, failed ${summary.failed}, away ${summary.away.size}",
            )
        } finally {
            scannedAt = System.nanoTime()
            reader.rest()
        }
    }

    /** Waits for the scan to end: the tests. */
    internal suspend fun settled() = work().join()

    /** What was read so far is kept. */
    override fun close() {
        runBlocking {
            work().cancelAndJoin()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        reader.close()
        lock.channel().close()
    }

    companion object {
        private const val LOOK_AT_SCAN_MS = 1_000L
        private const val CAUGHT_UP = 3
        private const val LOOK_AT_POWER_MS = 30_000L
        private const val AGAIN_AFTER_NS = 5L * 60 * 1_000_000_000

        fun inside(folder: Folder, path: String) = Paths.isUnder(path, folder.path)

        /** Numbers only, never what was searched or found, and only when asked to. */
        fun trace(message: String) {
            if (System.getProperty("findapage.trace") != null) System.err.println(message)
        }

        /** Where the index of this user belongs on this system. */
        fun directory(): Path {
            System.getProperty("findapage.data")?.let { return Path.of(it) }
            val home = System.getProperty("user.home")
            val system = System.getProperty("os.name").lowercase()
            return when {
                "mac" in system -> Path.of(home, "Library", "Application Support", "FindAPage")
                // Not LOCALAPPDATA\\FindAPage: the installer puts the app there.
                "win" in system -> Path.of(System.getenv("LOCALAPPDATA") ?: (home + File.separator + "AppData" + File.separator + "Local"), "Schliweb", "FindAPage")
                else -> Path.of(System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") } ?: "$home/.local/share", "findapage")
            }
        }
    }
}
