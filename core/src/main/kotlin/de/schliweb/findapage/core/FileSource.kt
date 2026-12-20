// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileNotFoundException

/** A folder the user chose: the URI that grants access (a document tree
 *  on Android), the path its documents' paths start with, and a name. */
@Serializable
data class Folder(val uri: String, val path: String, val name: String)

/** A file the walk found, with the two facts that decide whether it has
 *  to be read again: size (-1 when the provider does not know it) and
 *  modification time. */
data class ScannedFile(val uri: String, val path: String, val fileSize: Long, val modified: Long)

/** What a walk found, and the subfolders it could not look into. */
data class Walk(val files: List<ScannedFile>, val unreadable: List<String> = emptyList())

/** Lists the PDFs of a folder with its subfolders, sorted by path, hidden
 *  ones left out. Reads nothing in them. */
interface FileSource {
    /** Throws an IOException when [folder] itself cannot be listed. May tell
     *  [found] what it comes across on the way, from several threads at once.
     *  That returns only when the walk is to go on. */
    suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit = {}): Walk
}

fun isPdfName(name: String): Boolean = !name.startsWith(".") && Paths.extension(name) == "pdf"

/** Plain files, for the tests. */
class LocalFileSource : FileSource {
    override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk {
        val root = File(folder.path)
        if (!root.isDirectory) throw FileNotFoundException(folder.path)
        val unreadable = mutableListOf<String>()
        val files = root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .onFail { dir, _ -> unreadable.add(dir.path) }
            .filter { it.isFile && isPdfName(it.name) }
            .map { ScannedFile(it.toURI().toString(), it.path, it.length(), it.lastModified()) }
            .toList()
        return Walk(files.sortedBy { it.path }, unreadable)
    }
}

/** Path operations on plain "/"-separated strings: the paths are built
 *  from document names and are not file system paths. */
object Paths {
    fun lastComponent(path: String): String = path.substringAfterLast('/')

    fun extension(name: String): String = if ('.' in name) name.substringAfterLast('.').lowercase() else ""

    fun isUnder(path: String, folder: String): Boolean =
        path.startsWith(if (folder.endsWith("/")) folder else "$folder/")

    fun join(folder: String, name: String): String =
        if (folder.isEmpty() || folder.endsWith("/")) folder + name else "$folder/$name"
}
