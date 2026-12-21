// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.Excerpt
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.Searching
import de.schliweb.findapage.core.Silence
import de.schliweb.findapage.core.silence
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.Scene
import javafx.scene.control.Alert
import javafx.scene.control.Button
import javafx.scene.control.ButtonBar
import javafx.scene.control.ButtonType
import javafx.scene.control.Label
import javafx.scene.control.ListCell
import javafx.scene.control.ListView
import javafx.scene.control.Menu
import javafx.scene.control.MenuBar
import javafx.scene.control.MenuItem
import javafx.scene.control.ProgressBar
import javafx.scene.control.SeparatorMenuItem
import javafx.scene.control.SplitPane
import javafx.scene.control.TextArea
import javafx.scene.control.TextField
import javafx.scene.control.ToggleButton
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyCombination
import javafx.scene.input.KeyEvent
import javafx.scene.input.TransferMode
import javafx.scene.layout.BorderPane
import javafx.scene.layout.FlowPane
import javafx.scene.layout.Priority
import javafx.scene.layout.StackPane
import javafx.scene.layout.VBox
import javafx.scene.text.Text
import javafx.scene.text.TextFlow
import javafx.stage.DirectoryChooser
import javafx.stage.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.Path
import java.text.DateFormat
import java.util.Date

/** The search and its hits on the left, the document on the right. */
class MainWindow(private val desk: Desk, private val scope: CoroutineScope, openElsewhere: (Path) -> Unit, showInFolder: (Path) -> Unit) : BorderPane() {
    private sealed interface Row {
        data class Heading(val title: String, val below: String, val path: String? = null) : Row
        data class Group(val silence: Silence, val count: Int, val open: Boolean, val readNow: Boolean) : Row
        data class Doc(val document: Document, val page: Int, val excerpt: Excerpt?, val inGroup: Boolean) : Row
    }

    private val view = DocumentView(scope, openElsewhere, showInFolder)
    private val field = TextField().apply { promptText = Texts.SEARCH; accessibleText = Texts.SEARCH; styleClass += "search" }
    private val status = Label().apply { styleClass += "muted" }
    private val bar = ProgressBar().apply { maxWidth = Double.MAX_VALUE }
    private val reading = Label().apply { styleClass += "muted" }
    private val readingBar = ProgressBar().apply { maxWidth = Double.MAX_VALUE }
    private val stop = Button(Texts.STOP).apply { styleClass += "link"; setOnAction { desk.stopRecognizing() } }
    private val recognizing = VBox(
        4.0,
        BorderPane(null, null, stop, null, reading).apply { BorderPane.setAlignment(reading, Pos.CENTER_LEFT) },
        readingBar,
    )
    private val away = Label().apply { styleClass += "error"; isWrapText = true }
    private val count = Label().apply { styleClass += "count"; isWrapText = true }
    private val chips = FlowPane(6.0, 6.0).apply { alignment = Pos.CENTER_LEFT }
    private val list = ListView<Row>().apply { styleClass += "hits"; setCellFactory { Cell() }; VBox.setVgrow(this, Priority.ALWAYS) }
    private val removing = Menu(Texts.REMOVE)
    private val rescan = MenuItem(Texts.RESCAN).apply { setOnAction { desk.rescan() } }
    private val unfolded = HashSet<Silence>()
    private var query = SearchQuery("")

    /** The list is being filled: what is selected then was not chosen by the user. */
    private var filling = false
    private val date = DateFormat.getDateInstance(DateFormat.MEDIUM)

    init {
        styleClass += "window"
        stylesheets += checkNotNull(javaClass.getResource("window.css")).toExternalForm()
        top = menus()
        val left = VBox(8.0, field, status, bar, recognizing, away, count, chips, list).apply { styleClass += "side"; minWidth = 260.0 }
        val split = SplitPane(left, view).apply { setDividerPositions(0.34) }
        SplitPane.setResizableWithParent(left, false)
        val welcome = VBox(
            20.0,
            Label("FindAPage").apply { styleClass += "heading" },
            Label(Texts.WELCOME).apply { isWrapText = true; maxWidth = 460.0 },
            Button(Texts.CHOOSE).apply { isDefaultButton = true; setOnAction { choose() } },
        ).apply { alignment = Pos.CENTER; styleClass += "welcome" }
        center = StackPane(split, welcome)
        for (node in listOf(split, welcome)) node.isVisible = false

        field.textProperty().addListener { _, _, now -> desk.text.value = now }
        field.addEventFilter(KeyEvent.KEY_PRESSED) {
            when (it.code) {
                // The arrows walk through the hits while the words stay under the fingers.
                KeyCode.DOWN -> move(1)
                KeyCode.UP -> move(-1)
                KeyCode.ENTER -> if (it.isShiftDown) view.step(-1) else if (list.selectionModel.selectedItem == null) move(1) else view.step(1)
                KeyCode.ESCAPE -> field.clear()
                else -> return@addEventFilter
            }
            it.consume()
        }
        list.selectionModel.selectedItemProperty().addListener { _, _, row -> if (!filling && row is Row.Doc) open(row) }
        list.addEventFilter(KeyEvent.KEY_PRESSED) {
            val row = list.selectionModel.selectedItem
            if (it.code == KeyCode.ENTER || it.code == KeyCode.SPACE && row is Row.Group) {
                if (row is Row.Group) fold(row.silence) else view.step(if (it.isShiftDown) -1 else 1)
                it.consume()
            }
        }
        setOnDragOver { event -> if (event.dragboard.files.any(File::isDirectory)) event.acceptTransferModes(TransferMode.LINK, TransferMode.COPY) }
        setOnDragDropped { event ->
            event.dragboard.files.filter(File::isDirectory).forEach { desk.add(it.toPath()) }
            event.isDropCompleted = true
        }

        scope.launch(Fx) {
            combine(desk.loaded, desk.contents) { loaded, contents -> loaded to contents }.collect { (loaded, contents) ->
                split.isVisible = loaded && contents.folders.isNotEmpty()
                welcome.isVisible = loaded && contents.folders.isEmpty()
                if (welcome.isVisible) view.clear()
                removing.items.setAll(contents.folders.map { folder -> MenuItem(Texts.folder(folder.name, shown(folder))).apply { isMnemonicParsing = false; setOnAction { leave(folder) } } })
                removing.isDisable = contents.folders.isEmpty()
            }
        }
        scope.launch(Fx) {
            desk.progress.collect { now ->
                rescan.isDisable = now != null
                show(status, now != null)
                show(bar, now != null && (now.total > 0 || now.found != null))
                if (now != null) status.text = now.found?.let { Texts.looking(it, now.read) } ?: Texts.reading(now.read, now.total)
                // How much there is to do is not known before all folders are through.
                if (now != null) bar.progress = if (now.found != null) ProgressBar.INDETERMINATE_PROGRESS else now.read.toDouble() / maxOf(1, now.total)
            }
        }
        scope.launch(Fx) {
            var before = false
            desk.recognizing.collect { now ->
                show(recognizing, now != null)
                if (now != null) {
                    reading.text = Texts.recognizing(now.read, now.total)
                    readingBar.progress = now.read.toDouble() / maxOf(1, now.total)
                }
                // "Read now" is offered only while it rests.
                if ((now != null) != before && desk.results.value == null) fill(null)
                before = now != null
            }
        }
        scope.launch(Fx) {
            desk.away.collect { folders ->
                show(away, folders.isNotEmpty())
                away.text = Texts.away(folders.joinToString(transform = ::shown))
            }
        }
        scope.launch(Fx) { combine(desk.results, desk.contents) { results, _ -> results }.collect(::fill) }
    }

    fun focusSearch() {
        field.requestFocus()
        field.selectAll()
    }

    private fun menus(): MenuBar {
        fun item(text: String, keys: String?, action: () -> Unit) = MenuItem(text).apply {
            keys?.let { accelerator = KeyCombination.valueOf(it) }
            setOnAction { action() }
        }
        return MenuBar(
            Menu("File", null, item(Texts.ADD, "Shortcut+O", ::choose), rescan.apply { accelerator = KeyCombination.valueOf("Shortcut+R") }, SeparatorMenuItem(), removing),
            Menu(
                "View", null, item("Find", "Shortcut+F", ::focusSearch), item(Texts.NEXT_HIT, "Shortcut+G") { view.step(1) }, item(Texts.PREVIOUS_HIT, "Shortcut+Shift+G") { view.step(-1) },
                SeparatorMenuItem(), item("Larger", "Shortcut+Plus", view::zoomIn), item("Smaller", "Shortcut+Minus", view::zoomOut), item("Fit width", "Shortcut+0", view::fit),
            ),
            Menu("Help", null, item(Texts.LICENSES, null, ::showLicenses)),
        ).apply { isUseSystemMenuBar = true }
    }

    private fun choose() {
        val shares = File("/Volumes").takeIf { it.isDirectory && desk.contents.value.folders.isEmpty() && (it.list()?.size ?: 0) > 1 }
        DirectoryChooser().apply { title = Texts.CHOOSE; initialDirectory = shares }.showDialog(scene.window)?.let { desk.add(it.toPath()) }
    }

    /** FindAPage's licence and those of the parts of others it contains. */
    private fun showLicenses() {
        val text = MainWindow::class.java.getResource("/licenses.txt")?.readText() ?: return
        val area = TextArea(text).apply { isEditable = false; styleClass += "licenses" }
        Stage().apply {
            initOwner(scene.window)
            title = Texts.LICENSES
            scene = Scene(BorderPane(area).apply { styleClass += "window"; stylesheets += this@MainWindow.stylesheets }, 720.0, 640.0)
            show()
        }
    }

    /** Asked because "remove" may sound like deleting the files. */
    private fun leave(folder: Folder) {
        val remove = ButtonType(Texts.REMOVE, ButtonBar.ButtonData.OK_DONE)
        val alert = Alert(Alert.AlertType.NONE, shown(folder) + "\n\n" + Texts.REMOVE_WHAT, ButtonType(Texts.CANCEL, ButtonBar.ButtonData.CANCEL_CLOSE), remove)
        alert.initOwner(scene.window)
        alert.headerText = Texts.remove(folder.name)
        alert.dialogPane.styleClass += "window"
        alert.dialogPane.stylesheets += stylesheets
        if (alert.showAndWait().orElse(null) == remove) desk.remove(folder)
    }

    private fun show(node: Node, visible: Boolean) {
        node.isVisible = visible
        node.isManaged = visible
    }

    private fun open(row: Row.Doc) = view.show(row.document, desk.contents.value.texts, query, row.page)

    private fun move(by: Int) {
        var at = list.selectionModel.selectedIndex
        do at += by while (at in list.items.indices && list.items[at] !is Row.Doc)
        if (at !in list.items.indices) return
        list.selectionModel.select(at)
        list.scrollTo(maxOf(0, at - 2))
    }

    private fun fold(silence: Silence) {
        if (!unfolded.remove(silence)) unfolded += silence
        fill(desk.results.value)
    }

    private fun fill(found: Searching.Results?) {
        val selected = (list.selectionModel.selectedItem as? Row.Doc)?.document?.path
        val rows = if (found == null) overview() else found.rows.map { Row.Doc(it.hit.document, it.hit.page, it.excerpt, false) }
        val again = query == (found?.query ?: SearchQuery(""))
        query = found?.query ?: SearchQuery("")
        filling = true
        // While documents come in only what changed is drawn anew, and the list stays where it is.
        if (rows.size == list.items.size) {
            for (i in rows.indices) if (list.items[i] != rows[i]) list.items[i] = rows[i]
        } else {
            list.items.setAll(rows)
        }
        val at = if (selected == null) -1 else rows.indexOfFirst { it is Row.Doc && it.document.path == selected }
        if (at >= 0) list.selectionModel.select(at) else list.selectionModel.clearSelection()
        if (!again) list.scrollTo(0)
        filling = false
        // The open document marks the new words; another one opens only when asked for.
        val row = rows.getOrNull(at) as? Row.Doc
        if (row != null) open(row) else view.search(desk.contents.value.texts, query)

        show(count, found != null)
        if (found != null) count.text = when {
            found.count == 0 -> Texts.NOTHING
            found.exactCount == 0 -> Texts.ONLY_SIMILAR
            else -> Texts.documents(found.exactCount) + (if (found.count > found.exactCount) Texts.andSimilar(found.count - found.exactCount) else "") +
                if (found.count > found.rows.size) Texts.firstOf(found.rows.size) else ""
        }
        val choices = found?.choices.orEmpty().take(MAX_CHIPS)
        show(chips, choices.isNotEmpty())
        chips.children.setAll(
            listOf(Label(Texts.SIMILAR)) + choices.map { choice ->
                ToggleButton("${choice.offer.shown} ${choice.offer.documents}").apply {
                    styleClass += "chip"
                    isMnemonicParsing = false
                    isSelected = choice.chosen
                    setOnAction { desk.choose(choice) }
                }
            },
        )
    }

    /** While nothing is searched: the folders, and what in them cannot be searched. */
    private fun overview(): List<Row> {
        val now = desk.contents.value
        val rows = mutableListOf<Row>()
        for (folder in now.folders) rows += Row.Heading(folder.name, Texts.documents(now.documents.count { Desk.inside(folder, it.path) }), shown(folder))
        val silent = now.documents.filter { it.silence != null }.sortedByDescending { it.modified }
            .groupBy { it.silence }
        val none = silent.filterKeys { it != Silence.PARTLY }.values.sumOf { it.size }
        if (none > 0) rows += Row.Heading(Texts.notSearchable(none), Texts.FOUND_BY_NAME)
        for (silence in Silence.entries) {
            val these = silent[silence] ?: continue
            val first = silence == Silence.WAITING || silence == Silence.PARTLY && Silence.WAITING !in silent
            rows += Row.Group(silence, these.size, silence in unfolded, first && desk.recognizing.value == null)
            if (silence in unfolded) these.mapTo(rows) { Row.Doc(it, 0, null, true) }
        }
        return rows
    }

    private inner class Cell : ListCell<Row>() {
        init {
            // As wide as the list, so that the text is broken and not cut.
            prefWidth = 0.0
            setOnMouseClicked { (item as? Row.Group)?.let { fold(it.silence) } }
        }

        override fun updateItem(row: Row?, empty: Boolean) {
            super.updateItem(row, empty)
            text = null
            graphic = if (empty) null else when (row) {
                null -> null
                is Row.Heading -> VBox(2.0, Label(row.title).apply { styleClass += "title"; isWrapText = true }).apply {
                    // Folders of the same name are told apart by it.
                    row.path?.let { children += path(it) }
                    children += muted(row.below)
                }
                is Row.Group -> VBox(2.0, Label("${if (row.open) "▾" else "▸"} ${Texts.title(row.silence)} · ${"%,d".format(row.count)}").apply { styleClass += "group" }, muted(Texts.why(row.silence))).apply {
                    if (row.readNow) children += Button(Texts.READ_NOW).apply { styleClass += "link"; setOnAction { desk.recognizeNow() } }
                }
                is Row.Doc -> VBox(3.0).apply {
                    children += Label(row.document.name).apply { styleClass += "doc"; textOverrun = javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS }
                    row.excerpt?.let { children += marked(it) }
                    val day = date.format(Date(row.document.modified))
                    children += muted(if (row.inGroup || row.document.pageCount == 0) day else day + " · " + Texts.page(row.page + 1, row.document.pageCount))
                }
            }
            isDisable = row is Row.Heading
        }
    }

    /** Its path as this system writes it. */
    private fun shown(folder: Folder) = File(folder.path).path

    private fun path(path: String) = Label(path).apply {
        styleClass += "muted"
        textOverrun = javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS
    }

    private fun muted(text: String) = Label(text).apply { styleClass += "muted"; isWrapText = true }

    private fun marked(excerpt: Excerpt): TextFlow {
        val flow = TextFlow().apply { styleClass += "excerpt" }
        var at = 0
        fun add(to: Int, mark: Boolean) {
            if (to > at) flow.children += Text(excerpt.text.substring(at, to)).apply { styleClass += if (mark) "marked" else "plain" }
            at = maxOf(at, to)
        }
        for (mark in excerpt.marks.sortedBy { it.first }) {
            add(mark.first, false)
            add(mark.last + 1, true)
        }
        add(excerpt.text.length, false)
        return flow
    }

    private companion object {
        const val MAX_CHIPS = 8
    }
}
