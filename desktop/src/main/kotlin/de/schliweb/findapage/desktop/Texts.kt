// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Silence

/** What the app says. */
object Texts {
    const val WELCOME = "Choose the folder with your scanned PDFs, on this computer or on a connected share. FindAPage reads their text and keeps it here. It changes nothing in the folder."
    const val CHOOSE = "Choose folder"
    const val ADD = "Add folder…"
    const val RESCAN = "Look for new files"
    const val REMOVE = "Remove folder"
    const val CANCEL = "Cancel"
    const val SEARCH = "Search"
    const val LOOKING = "Looking for changes…"
    const val NOTHING = "Nothing found"
    const val ONLY_SIMILAR = "Nothing exactly like that, but similar:"
    const val SIMILAR = "Similar:"
    const val FOUND_BY_NAME = "They are found by their file names only."
    const val CANNOT_OPEN = "This document cannot be opened."
    const val LOCKED_PAGE = "This document needs a password."
    const val AWAY_PAGE = "The file cannot be reached now."
    const val OPEN = "Open in another app"
    const val SHOW = "Show in folder"
    const val PREVIOUS_HIT = "Previous hit"
    const val NEXT_HIT = "Next hit"
    const val READ_NOW = "Read now"
    const val STOP = "Stop"
    const val LICENSES = "Licenses"
    const val ALREADY = "FindAPage is running already."

    fun folder(name: String, path: String) = "$name – $path"
    fun remove(name: String) = "Remove “$name”?"
    const val REMOVE_WHAT = "FindAPage forgets the text of these documents. The PDFs themselves stay where they are."
    fun looking(found: Int, read: Int) = if (found == 0) LOOKING else "Looking for PDFs: %,d found".format(found) + if (read > 0) ", %,d read".format(read) else ""
    fun reading(done: Int, all: Int) = "Reading $done of $all"
    fun recognizing(done: Int, all: Int) = "Recognizing text: %,d of %,d pages".format(done, all)
    fun away(names: String) = "“$names” cannot be reached. What was read before can still be searched."
    fun documents(count: Int) = if (count == 1) "1 document" else "%,d documents".format(count)
    fun andSimilar(count: Int) = " and %,d similar".format(count)
    fun firstOf(count: Int) = ", the first $count are shown"
    fun page(page: Int, of: Int) = "Page $page of $of"
    fun hit(hit: Int, of: Int) = "Hit $hit of $of"
    fun hits(count: Int) = if (count == 1) "1 hit" else "$count hits"
    fun notSearchable(count: Int) = if (count == 1) "1 document is not searchable" else "%,d documents are not searchable".format(count)

    fun title(silence: Silence) = when (silence) {
        Silence.WAITING -> "Waiting for text recognition"
        Silence.NO_TEXT -> "No text in it"
        Silence.LOCKED -> "Needs a password"
        Silence.UNREADABLE -> "Cannot be read"
        Silence.CLOSED -> "Cannot be opened"
        Silence.PARTLY -> "Some pages without text"
    }

    fun why(silence: Silence) = when (silence) {
        Silence.WAITING -> "Pictures of pages only. Their text is read while the computer is plugged in"
        Silence.NO_TEXT -> "Nothing that can be read was found on the pages"
        Silence.LOCKED -> "FindAPage does not ask for passwords"
        Silence.UNREADABLE -> "Damaged, too large or not a PDF. Tried again when the file changes"
        Silence.CLOSED -> "The computer lists these files but does not open them. They may belong to someone else, or a share writes the umlauts in their names in another way. Tried again with every scan"
        Silence.PARTLY -> "Searchable except for pages that are only pictures. They are read while the computer is plugged in"
    }
}
