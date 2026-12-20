// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import javafx.application.Platform
import javafx.css.PseudoClass
import javafx.event.Event
import javafx.scene.Node
import javafx.scene.Parent
import javafx.scene.Scene
import javafx.scene.control.Labeled
import javafx.scene.control.ListView
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.ScrollEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** Walks through the window without showing it: -Ptrial=FOLDER gets the pictures. */
class WindowTrial {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var scene: Scene
    private var number = 0

    private fun <T> fx(what: () -> T): T {
        val done = CompletableFuture<T>()
        Platform.runLater { runCatching(what).fold(done::complete, done::completeExceptionally) }
        return done.get(20, TimeUnit.SECONDS)
    }

    private fun nodes(node: Node): List<Node> = if (!node.isVisible) emptyList() else listOf(node) + (node as? Parent)?.childrenUnmodifiable.orEmpty().flatMap(::nodes)

    private fun waitFor(text: String) {
        repeat(1200) {
            fx { scene.snapshot(null) }
            if (fx { nodes(scene.root).any { it is Labeled && it.text?.contains(text) == true } }) return
            Thread.sleep(50)
        }
        throw AssertionError("not shown: $text")
    }

    private fun picture(name: String) {
        number++
        repeat(4) { fx { scene.snapshot(null) }; Thread.sleep(120) }
        for (dark in listOf(false, true)) {
            val image = fx {
                scene.root.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), dark)
                val shot = scene.snapshot(null)
                BufferedImage(shot.width.toInt(), shot.height.toInt(), BufferedImage.TYPE_INT_RGB).also {
                    for (y in 0 until it.height) for (x in 0 until it.width) it.setRGB(x, y, shot.pixelReader.getArgb(x, y))
                }
            }
            ImageIO.write(image, "png", Path.of(System.getProperty("trial")).resolve("%02d-%s%s.png".format(number, name, if (dark) "-dark" else "")).toFile())
        }
    }

    private fun press(code: KeyCode) = fx {
        val field = scene.lookup(".search")
        Event.fireEvent(field, KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false))
    }

    @Test
    fun walk() {
        assumeNotNull(System.getProperty("trial"))
        Files.createDirectories(Path.of(System.getProperty("trial")))
        val share = folder.root.toPath().resolve("Briefe")
        val filler = listOf("Bitte bewahren Sie dieses Schreiben auf.", "Der Betrag wird in vier Teilen abgebucht.", "Mit freundlichen Grüßen", "")
        for ((i, name) in listOf("Grundsteuer 2026", "Stromrechnung Januar", "Versicherung Auto", "Meier und Söhne", "Ein sehr langer Dateiname über die Nebenkosten im Lindenweg 7").withIndex()) {
            Pdfs.write(
                share.resolve("$name.pdf"),
                *Array(6) { page -> listOf("Stadt Musterhausen", "", "Bescheid über die Grundsteuer, Seite ${page + 1}", "Nummer ${i * 100 + page}", "", "Die Rechnung liegt bei.") + List(8) { filler }.flatten() + "Ende der Seite mit einer Rechnung" },
            )
        }
        for (i in 1..3) Pdfs.write(share.resolve("Scan $i.pdf"), emptyList())
        Files.writeString(share.resolve("Kaputt.pdf"), "x")
        for (i in 1..2) Files.writeString(share.resolve("Fremd $i.pdf"), "x").toFile().setReadable(false)
        val letter = listOf("Stadt Musterhausen", "", "Garantieschein für die Waschmaschine", "Bitte bewahren Sie ihn auf.", "Mit freundlichen Grüßen")
        for (i in 1..2) Scans.write(share.resolve("Foto $i.pdf"), listOf(letter, letter), turn = 90 * i)
        System.setProperty("findapage.battery", "true")
        Platform.startup {}
        val desk = Desk(folder.root.toPath().resolve("data"))
        val scope = CoroutineScope(SupervisorJob() + Fx)
        try {
            fx { scene = Scene(MainWindow(desk, scope, {}, {}), 1200.0, 800.0) }
            waitFor("Choose folder")
            picture("welcome")
            desk.add(share)
            waitFor("13 documents")
            waitFor("Read now")
            picture("folders")
            fx { (nodes(scene.root).first { it is Labeled && it.text == "Read now" } as javafx.scene.control.Button).fire() }
            waitFor("Recognizing text")
            picture("recognizing")
            fx { (scene.lookup(".search") as TextField).text = "garantieschein" }
            waitFor("2 documents")
            press(KeyCode.DOWN)
            waitFor("Hit 1 of 2")
            picture("recognized")
            fx { (scene.lookup(".search") as TextField).text = "rechnung" }
            waitFor("5 documents")
            press(KeyCode.DOWN)
            waitFor("Hit 1 of 12")
            picture("hit")
            press(KeyCode.ENTER)
            waitFor("Hit 2 of 12")
            press(KeyCode.ENTER)
            press(KeyCode.ENTER)
            waitFor("Page 2 of 6")
            waitFor("Hit 4 of 12")
            picture("later-hit")
            val pages = scene.lookup(".pages")
            fx { Event.fireEvent(pages, ScrollEvent(ScrollEvent.SCROLL, 400.0, 300.0, 0.0, 0.0, false, false, true, true, true, false, 0.0, 800.0, 0.0, 800.0, ScrollEvent.HorizontalTextScrollUnits.NONE, 0.0, ScrollEvent.VerticalTextScrollUnits.NONE, 0.0, 0, null)) }
            picture("larger")
            fx { (scene.lookup(".search") as TextField).text = "maier" }
            waitFor("Nothing exactly")
            picture("similar")
            fx { (scene.lookup(".search") as TextField).text = "xyzqw" }
            waitFor("Nothing found")
            assertTrue(fx { nodes(scene.root).none { it is Labeled && it.text.orEmpty().startsWith("Hit ") } })
            fx { (scene.lookup(".search") as TextField).text = "kaputt" }
            waitFor("1 document")
            press(KeyCode.DOWN)
            waitFor("cannot be opened")
            picture("broken")
            assertTrue(fx { (scene.lookup(".hits") as ListView<*>).items.size } == 1)
        } finally {
            fx { desk.close() }
        }
    }
}
