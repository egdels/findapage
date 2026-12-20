// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import androidx.test.platform.app.InstrumentationRegistry
import de.schliweb.findapage.core.ScannedFile
import de.schliweb.findapage.core.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SystemPdfReaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun state(uri: String) = runBlocking { SystemPdfReader(context).read(ScannedFile(uri, "a.pdf", 10, 1)).state }

    @Test
    fun whatTheSystemDoesNotOpenIsClosed() {
        assertEquals(State.CLOSED, state(File(context.cacheDir, "not there.pdf").toURI().toString()))
        // No right to it.
        assertEquals(State.CLOSED, state("content://com.android.externalstorage.documents/document/primary%3ADocuments%2Fa.pdf"))
    }
}
