// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

/** A document whose text is in these files. */
internal fun TextFiles.document(name: String, vararg pages: String, modified: Long = 0) =
    Document("uri:$name", "Briefe/$name", 1, modified, State.SEARCHABLE, pages.size, add(PreparedText(name, pages.toList())))
