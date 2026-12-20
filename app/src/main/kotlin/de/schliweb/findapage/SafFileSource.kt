// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import de.schliweb.findapage.core.FileSource
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.Paths
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.Walk
import de.schliweb.findapage.core.isPdfName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Collections

/**
 * Lists a document tree picked with the system's folder picker, through
 * `DocumentsContract` queries, subfolders side by side: `DocumentFile`
 * asks once per attribute and file. Taken over from Crate.
 */
class SafFileSource(private val context: Context) : FileSource {
    override suspend fun walk(folder: Folder, found: suspend (List<ScannedFile>) -> Unit): Walk = withContext(Dispatchers.IO) {
        val tree = Uri.parse(folder.uri)
        val unreadable = Collections.synchronizedList(mutableListOf<String>())
        val files = list(tree, DocumentsContract.getTreeDocumentId(tree), folder.path, Semaphore(QUERIES_IN_FLIGHT), unreadable, found)
        Walk(files.sortedBy { it.path }, unreadable.toList())
    }

    private suspend fun list(
        tree: Uri,
        documentId: String,
        path: String,
        permits: Semaphore,
        unreadable: MutableList<String>,
        found: suspend (List<ScannedFile>) -> Unit,
    ): List<ScannedFile> = coroutineScope {
        val files = mutableListOf<ScannedFile>()
        val subfolders = mutableListOf<Pair<String, String>>()
        permits.withPermit {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
            val cursor = try {
                context.contentResolver.query(children, PROJECTION, null, null, null)
            } catch (e: RuntimeException) {
                // The grant was taken back, or the provider does not know the folder any more.
                throw IOException("cannot be listed", e)
            } ?: throw FileNotFoundException()
            cursor.use {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val child = Paths.join(path, name)
                    if (it.getString(2) == Document.MIME_TYPE_DIR) {
                        subfolders.add(id to child)
                    } else if (isPdfName(name)) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()
                        files.add(ScannedFile(uri, child, if (it.isNull(3)) -1 else it.getLong(3), it.getLong(4)))
                    }
                }
            }
        }
        if (files.isNotEmpty()) found(files.toList())
        val nested = subfolders.map { (id, subPath) ->
            async {
                try {
                    list(tree, id, subPath, permits, unreadable, found)
                } catch (_: IOException) {
                    unreadable.add(subPath)
                    emptyList()
                }
            }
        }
        nested.awaitAll().forEach(files::addAll)
        files
    }

    companion object {
        private const val DEVICE = "com.android.externalstorage.documents/"
        private const val QUERIES_IN_FLIGHT = 8

        private val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )

        /** Where it lies, for people: "/Documents/Letters", on a memory card
         *  "1A2B-3C4D/Letters". Null for other apps' folders: their paths say nothing. */
        fun where(path: String): String? = if (path.startsWith(DEVICE)) path.removePrefix(DEVICE).removePrefix("primary:").replaceFirst(":/", "/") else null

        /** Describes the tree the picker returned. */
        fun folder(tree: Uri): Folder {
            val id = DocumentsContract.getTreeDocumentId(tree)
            // Two apps that provide files may use the same ids. With the "/"
            // a whole volume ("primary:") holds its folders by path too.
            val path = tree.authority + "/" + id.replaceFirst(":", ":/")
            return Folder(tree.toString(), path, id.substringAfterLast('/').substringAfterLast(':').ifBlank { id })
        }
    }
}

fun Folder.where(): String? = SafFileSource.where(path)
