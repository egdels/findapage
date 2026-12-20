// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Archive
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.Paths
import de.schliweb.findapage.core.Searching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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

    private val archive = Archive(directory.resolve("index").toFile(), DiskFileSource(), reader, log = ::trace)
    val contents = archive.contents
    val progress = archive.progress

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val _away = MutableStateFlow(emptyList<Folder>())

    /** Folders the last scan could not look into. */
    val away: StateFlow<List<Folder>> = _away
    private val searching = Searching(contents, scope, ::trace)
    val text = searching.text
    val results = searching.results
    fun choose(choice: Searching.Choice) = searching.choose(choice)

    /** What works on the archive now. A newer wish ends a scan: it goes on
     *  afterwards where it stopped. */
    private var work: Job = scope.launch {
        archive.load()
        _loaded.value = true
        scan()
    }

    fun add(folder: Path) = change { archive.add(DiskFileSource.folder(folder)) }

    fun remove(folder: Folder) = change { archive.remove(folder) }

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
        work = scope.launch {
            // A change itself is never broken off, only the scan behind it.
            withContext(NonCancellable) {
                before.cancelAndJoin()
                archive.load()
                what()
            }
            scan()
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
    internal suspend fun settled() = work.join()

    /** What was read so far is kept. */
    override fun close() {
        runBlocking { work.cancelAndJoin() }
        scope.coroutineContext[Job]?.cancel()
        reader.close()
        lock.channel().close()
    }

    companion object {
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
                "win" in system -> Path.of(System.getenv("LOCALAPPDATA") ?: (home + File.separator + "AppData" + File.separator + "Local"), "FindAPage")
                else -> Path.of(System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") } ?: "$home/.local/share", "findapage")
            }
        }
    }
}
