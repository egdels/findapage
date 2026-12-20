// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.app.Application
import android.util.Log
import de.schliweb.findapage.core.Archive
import de.schliweb.findapage.core.ocr.NcnnModels
import java.io.File

class FindAPageApplication : Application() {
    val reader by lazy { SystemPdfReader(this) }
    val archive by lazy {
        Archive(File(filesDir, "archive"), SafFileSource(this), reader, log = { Log.w(TAG, it) }, recognition = Archive.RecognitionVersion(NcnnModels.VERSION))
    }

    val recognition by lazy { Recognition(this) }

    companion object {
        const val TAG = "FindAPage"
    }
}
