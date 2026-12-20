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

    /** Listed in its folder, but the system does not open it: no right to,
     *  or a name it cannot pass on to the server. Tried with every scan. */
    CLOSED,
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
    /** Up to which page those without text were read off their pictures; null when none was tried. */
    val recognized: Int? = null,
    /** How many pages are yet to be read off their pictures; null in an index that did not count them. */
    val waiting: Int? = null,
    /** The version of the recognition that read them; null for the first one. */
    val recognizedBy: Int? = null,
) {
    val waitsForRecognition: Boolean get() = (waiting ?: 0) > 0

    val name: String get() = Paths.lastComponent(path)
}

/** Why a document, or a part of it, cannot be searched. */
enum class Silence { WAITING, NO_TEXT, LOCKED, UNREADABLE, CLOSED, PARTLY }

val Document.silence: Silence?
    get() = when (state) {
        State.SEARCHABLE -> if (waitsForRecognition) Silence.PARTLY else null
        State.NO_TEXT -> if (waitsForRecognition) Silence.WAITING else Silence.NO_TEXT
        State.LOCKED -> Silence.LOCKED
        State.UNREADABLE -> Silence.UNREADABLE
        State.CLOSED -> Silence.CLOSED
    }

/** What a [PdfReader] found in a file. */
class PdfText(val state: State, val pages: List<String> = emptyList())

/** How much text of one document is kept. */
const val MAX_CHARACTERS = 5_000_000

/** Reads the text layer of one file. */
fun interface PdfReader {
    /** An IOException means "not now" (the provider failed): the file is
     *  tried again with the next scan. A file that will never open is
     *  reported through [PdfText.state] and left alone until it changes. */
    suspend fun read(file: ScannedFile): PdfText
}

/** Reads the text off the pictures of the pages of one document. */
fun interface Recognizer {
    /** Hands over the pages of these numbers (counted from 0), in order.
     *  Throws an IOException when the file cannot be had now. */
    suspend fun read(document: Document, pages: List<Int>, page: suspend (RecognizedPage) -> Unit)
}
