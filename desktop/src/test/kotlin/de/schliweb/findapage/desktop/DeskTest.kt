// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Silence
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.silence
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class DeskTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val root: Path get() = folder.root.toPath()
    private fun names(desk: Desk) = desk.contents.value.documents.map { it.name }

    @Test
    fun readsAFolderAndFindsWhatIsInIt() = runBlocking<Unit> {
        Pdfs.write(root.resolve("share/a/Strom.pdf"), listOf("Stromrechnung"))
        Pdfs.write(root.resolve("share/#recycle/Alt.pdf"), listOf("Stromrechnung"))
        Pdfs.write(root.resolve("share/.hidden/Alt.pdf"), listOf("Stromrechnung"))
        Files.writeString(root.resolve("share/kaputt.pdf"), "nothing")
        Desk(root.resolve("data")).use { desk ->
            desk.add(root.resolve("share"))
            desk.settled()
            assertEquals(listOf("Strom.pdf", "kaputt.pdf"), names(desk))
            assertEquals(listOf(State.SEARCHABLE, State.UNREADABLE), desk.contents.value.documents.map { it.state })
            desk.text.value = "rechnung"
            assertEquals(1, desk.results.first { it != null }!!.count)
            assertThrows(Desk.AlreadyRunning::class.java) { Desk(root.resolve("data")) }
        }
    }

    @Test
    fun textComesOffPictures() = runBlocking<Unit> {
        Scans.write(root.resolve("share/Scan.pdf"), listOf(listOf("Stromrechnung für Januar", "Der Betrag ist sofort fällig.", "Mit freundlichen Grüßen")))
        try {
            System.setProperty("findapage.battery", "true")
            Desk(root.resolve("data")).use { desk ->
                desk.add(root.resolve("share"))
                desk.settled()
                assertEquals(listOf(Silence.WAITING), desk.contents.value.documents.map { it.silence })
                desk.recognizeNow()
                desk.settled()
                assertEquals(listOf(null), desk.contents.value.documents.map { it.silence })
                desk.text.value = "stromrechnung"
                assertEquals(1, desk.results.first { it != null }!!.count)
            }
        } finally {
            System.clearProperty("findapage.battery")
        }
    }

    @Test
    fun aShareThatIsAwayIsNotForgotten() = runBlocking<Unit> {
        Pdfs.write(root.resolve("share/Strom.pdf"), listOf("Stromrechnung"))
        Desk(root.resolve("data")).use {
            it.add(root.resolve("share"))
            it.settled()
        }
        Files.move(root.resolve("share"), root.resolve("away"))
        Desk(root.resolve("data")).use { desk ->
            desk.settled()
            assertEquals(listOf("share"), desk.away.value.map { it.name })
            assertEquals(listOf("Strom.pdf"), names(desk))
            Files.move(root.resolve("away"), root.resolve("share"))
            Files.delete(root.resolve("share/Strom.pdf"))
            desk.rescan()
            desk.settled()
            assertEquals(emptyList<String>(), names(desk))
            assertEquals(0, desk.away.value.size)
        }
    }
}
