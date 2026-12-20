// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import javafx.application.Application
import javafx.application.ColorScheme
import javafx.application.Platform
import javafx.css.PseudoClass
import javafx.geometry.Rectangle2D
import javafx.scene.Scene
import javafx.scene.control.Alert
import javafx.scene.image.Image
import javafx.stage.Screen
import javafx.stage.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

fun main(arguments: Array<String>) = Application.launch(App::class.java, *arguments)

class App : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Fx)
    private var desk: Desk? = null

    override fun start(stage: Stage) {
        val directory = Desk.directory()
        val desk = try {
            Desk(directory)
        } catch (_: Desk.AlreadyRunning) {
            Alert(Alert.AlertType.INFORMATION, Texts.ALREADY).showAndWait()
            return stage.close()
        }
        this.desk = desk
        val window = MainWindow(desk, scope, openElsewhere = { hostServices.showDocument(it.toUri().toString()) }, showInFolder = ::showInFolder)
        stage.title = "FindAPage"
        // For the portable app: nothing else tells Linux and Windows about it.
        App::class.java.getResourceAsStream("icon.png")?.use { stage.icons += Image(it) }
        stage.scene = Scene(window, 1200.0, 800.0)
        stage.minWidth = 640.0
        stage.minHeight = 420.0
        val preferences = Platform.getPreferences()
        fun colors() = window.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), preferences.colorScheme == ColorScheme.DARK)
        preferences.colorSchemeProperty().addListener { _ -> colors() }
        colors()
        val place = directory.resolve("window.properties")
        restore(stage, place)
        stage.setOnHiding { save(stage, place) }
        stage.focusedProperty().addListener { _, _, focused -> if (focused) desk.returned() }
        stage.show()
        window.focusSearch()
    }

    override fun stop() {
        scope.cancel()
        desk?.close()
    }

    private fun showInFolder(file: Path) {
        val system = System.getProperty("os.name").lowercase()
        try {
            when {
                "mac" in system -> ProcessBuilder("/usr/bin/open", "-R", file.toString()).start()
                "win" in system -> ProcessBuilder("explorer.exe", "/select,$file").start()
                else -> hostServices.showDocument(file.parent.toUri().toString())
            }
        } catch (_: IOException) {
            // There is no file manager.
        }
    }

    private fun restore(stage: Stage, place: Path) {
        val kept = Properties()
        try {
            Files.newBufferedReader(place).use(kept::load)
        } catch (_: IOException) {
            return
        }
        fun value(name: String) = kept.getProperty(name)?.toDoubleOrNull()
        val x = value("x") ?: return
        val y = value("y") ?: return
        val width = value("width")?.takeIf { it >= 300 } ?: return
        val height = value("height")?.takeIf { it >= 300 } ?: return
        // The screen it was on may be gone.
        if (Screen.getScreensForRectangle(Rectangle2D(x + 50, y, width - 100, 60.0)).isEmpty()) return
        stage.x = x
        stage.y = y
        stage.width = width
        stage.height = height
        stage.isMaximized = kept.getProperty("maximized") == "true"
    }

    private fun save(stage: Stage, place: Path) {
        val kept = Properties()
        for ((name, value) in mapOf("x" to stage.x, "y" to stage.y, "width" to stage.width, "height" to stage.height)) kept[name] = value.toString()
        kept["maximized"] = stage.isMaximized.toString()
        try {
            Files.newBufferedWriter(place).use { kept.store(it, null) }
        } catch (_: IOException) {
            // It opens in its first size next time.
        }
    }
}
