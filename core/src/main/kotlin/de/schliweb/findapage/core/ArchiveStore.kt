// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException

/** What is kept between launches. The version goes up when the text of
 *  unchanged files has to be read again. */
@Serializable
data class Snapshot(
    /** No default: the serializer would leave it out of the file. */
    val version: Int,
    val folder: Folder? = null,
    val documents: List<Document> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

interface ArchiveStore {
    /** Null when there is nothing to go on from. */
    fun load(): Snapshot?

    /** Throws an IOException when it cannot be written. */
    fun save(snapshot: Snapshot)
}

/** One JSON file, written beside the old one and renamed into its place. */
class JsonArchiveStore(private val file: File) : ArchiveStore {
    private val json = Json { ignoreUnknownKeys = true }

    /** A damaged index is no loss, the documents are still there. */
    override fun load(): Snapshot? = try {
        if (file.exists()) json.decodeFromString(Snapshot.serializer(), String(file.readBytes(), Charsets.UTF_8)) else null
    } catch (_: SerializationException) {
        null
    } catch (_: IOException) {
        null
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun save(snapshot: Snapshot) {
        val next = File(file.path + ".tmp")
        try {
            next.outputStream().buffered().use { json.encodeToStream(Snapshot.serializer(), snapshot, it) }
            if (!next.renameTo(file)) throw IOException("could not replace the index")
        } finally {
            next.delete()
        }
    }
}
