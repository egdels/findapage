// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import kotlinx.serialization.Serializable

/** Why a document cannot be searched, or that it can. */
@Serializable
enum class State {
    SEARCHABLE,

    /** Opened without trouble, but no page has text: a scan without OCR. */
    NO_TEXT,

    /** Asks for a password. */
    LOCKED,

    /** Not a PDF, or one that is damaged or above the limits. */
    UNREADABLE,
}

/** One PDF. Its text is in the [TextFiles], at [place]. */
@Serializable
data class Document(
    val uri: String,
    val path: String,
    val fileSize: Long,
    val modified: Long,
    val state: State,
    val pageCount: Int,
    val place: Place,
) {
    val name: String get() = Paths.lastComponent(path)
}

/** What a [PdfReader] found in a file. */
class PdfText(val state: State, val pages: List<String> = emptyList())

/** Reads the text layer of one file. */
fun interface PdfReader {
    /** An IOException means "not now" (the provider failed): the file is
     *  tried again with the next scan. A file that will never open is
     *  reported through [PdfText.state] and left alone until it changes. */
    suspend fun read(file: ScannedFile): PdfText
}
