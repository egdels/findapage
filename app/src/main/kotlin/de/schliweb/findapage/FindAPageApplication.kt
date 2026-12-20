// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.app.Application
import android.util.Log
import de.schliweb.findapage.core.Archive
import de.schliweb.findapage.core.JsonArchiveStore
import java.io.File

class FindAPageApplication : Application() {
    val reader by lazy { SystemPdfReader(this) }
    val archive by lazy {
        Archive(JsonArchiveStore(File(filesDir, "index.json")), SafFileSource(this), reader, log = { Log.w(TAG, it) })
    }

    companion object {
        const val TAG = "FindAPage"
    }
}
