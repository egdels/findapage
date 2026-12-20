// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What is kept between launches beside the [TextFiles]. The version goes
 *  up when the text of unchanged files has to be read again. */
@Serializable
internal data class Snapshot(
    /** No default: the serializer would leave it out of the file. */
    val version: Int,
    /** Which [TextFiles] the documents' places are in. */
    val generation: Int,
    val folders: List<Folder> = emptyList(),
    val documents: List<Document> = emptyList(),
) {
    @OptIn(ExperimentalSerializationApi::class)
    fun writeTo(file: File) {
        val next = File(file.path + ".tmp")
        try {
            next.outputStream().use { out ->
                val buffered = out.buffered()
                json.encodeToStream(serializer(), this, buffered)
                buffered.flush()
                // Without it the renamed file can be empty after a power cut.
                out.fd.sync()
            }
            // File.renameTo replaces nothing on Windows.
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            next.delete()
        }
    }

    companion object {
        const val CURRENT_VERSION = 2

        private val json = Json { ignoreUnknownKeys = true }

        /** Null when there is nothing to go on from. A damaged one is no
         *  loss, the documents are still there. */
        fun read(file: File): Snapshot? = try {
            if (file.exists()) json.decodeFromString(serializer(), String(file.readBytes())) else null
        } catch (_: SerializationException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}
