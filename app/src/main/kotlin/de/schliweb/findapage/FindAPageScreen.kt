// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.Excerpt
import de.schliweb.findapage.core.Folder
import de.schliweb.findapage.core.Paths
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.Searching
import de.schliweb.findapage.core.Silence
import de.schliweb.findapage.core.silence
import java.util.Date

@Composable
fun FindAPageScreen(model: SearchViewModel) {
    val loaded by model.loaded.collectAsStateWithLifecycle()
    val contents by model.contents.collectAsStateWithLifecycle()
    var openPath by rememberSaveable { mutableStateOf<String?>(null) }
    var openPage by rememberSaveable { mutableStateOf(0) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(model::add) }
    val open = contents.documents.firstOrNull { it.path == openPath }

    // Back from a document, the list is where it was left.
    val places = rememberSaveableStateHolder()

    Surface(Modifier.fillMaxSize()) {
        // The page goes behind the clock and the buttons of the system.
        Column(if (loaded && open != null) Modifier else Modifier.safeDrawingPadding()) {
            when {
                !loaded -> {}
                contents.folders.isEmpty() -> Welcome { pick.launch(null) }
                open != null -> {
                    BackHandler { openPath = null }
                    val results by model.results.collectAsStateWithLifecycle()
                    PageScreen(open, contents.texts, openPage, results?.query ?: SearchQuery(""), onPage = { openPage = it }, onBack = { openPath = null })
                }
                else -> places.SaveableStateProvider("search") {
                    SearchScreen(model, onAddFolder = { pick.launch(null) }) { document, page ->
                        openPath = document.path
                        openPage = page
                    }
                }
            }
        }
    }
}

@Composable
private fun Welcome(onChoose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, alignment = Alignment.CenterVertically)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.welcome))
        Button(onChoose) { Text(stringResource(R.string.choose_folder)) }
    }
}

@Composable
private fun SearchScreen(model: SearchViewModel, onAddFolder: () -> Unit, onOpen: (Document, Int) -> Unit) {
    val text by model.text.collectAsStateWithLifecycle()
    val results by model.results.collectAsStateWithLifecycle()
    val contents by model.contents.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val recognizing by model.recognizing.collectAsStateWithLifecycle()
    val away by model.away.collectAsStateWithLifecycle()

    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { model.text.value = it },
                modifier = Modifier.weight(1f),
                label = { Text(stringResource(R.string.search)) },
                singleLine = true,
                trailingIcon = { if (text.isNotEmpty()) TextButton({ model.text.value = "" }) { Text(stringResource(R.string.clear)) } },
            )
            FoldersMenu(contents.folders, scanning = progress != null, onAddFolder, model::rescan, model::remove)
        }
        progress?.let {
            Text(
                when (val found = it.found) {
                    null -> stringResource(R.string.reading, it.read, it.total)
                    0 -> stringResource(R.string.looking)
                    else -> stringResource(if (it.read > 0) R.string.looking_found_read else R.string.looking_found, found, it.read)
                },
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            // How much there is to do is not known before all folders are through.
            if (it.found != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            else if (it.total > 0) LinearProgressIndicator({ it.read.toFloat() / it.total }, Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        recognizing?.let {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.recognizing, it.read, it.total), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(model::stopRecognizing) { Text(stringResource(R.string.stop)) }
            }
            LinearProgressIndicator({ it.read.toFloat() / it.total }, Modifier.fillMaxWidth())
        }
        if (away.isNotEmpty()) Text(stringResource(R.string.folder_away, away.joinToString { it.where() ?: it.name }), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
    }
    val found = results
    if (found == null) {
        FoldersView(contents.folders, contents.documents, onRecognize = (model::recognizeNow).takeIf { progress == null && recognizing == null }) { onOpen(it, 0) }
        return
    }
    Text(
        when {
            found.count == 0 -> stringResource(R.string.no_hits)
            found.exactCount == 0 -> stringResource(R.string.only_similar)
            else -> pluralStringResource(R.plurals.documents, found.exactCount, found.exactCount) +
                if (found.count > found.exactCount) stringResource(R.string.and_similar, found.count - found.exactCount) else ""
        },
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge,
    )
    Offers(found, model::choose)
    LazyColumn(Modifier.fillMaxSize()) {
        items(found.rows, key = { it.hit.document.path }) { row ->
            val document = row.hit.document
            Column(Modifier.fillMaxWidth().clickable { onOpen(document, row.hit.page) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(document.name, style = MaterialTheme.typography.titleMedium)
                row.excerpt?.let { Text(marked(it), style = MaterialTheme.typography.bodyMedium) }
                val date = DateFormat.getMediumDateFormat(LocalContext.current).format(Date(document.modified))
                Text(
                    if (document.pageCount == 0) date else date + " · " + stringResource(R.string.page_of, row.hit.page + 1, document.pageCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun FoldersMenu(folders: List<Folder>, scanning: Boolean, onAdd: () -> Unit, onRescan: () -> Unit, onRemove: (Folder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<Folder?>(null) }
    var licenses by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.menu)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                { Text(stringResource(R.string.add_folder)) },
                { open = false; onAdd() },
                leadingIcon = { Icon(painterResource(R.drawable.ic_add), null) },
            )
            DropdownMenuItem(
                { Text(stringResource(R.string.rescan)) },
                { open = false; onRescan() },
                leadingIcon = { Icon(painterResource(R.drawable.ic_refresh), null) },
                enabled = !scanning,
            )
            HorizontalDivider()
            for (folder in folders) DropdownMenuItem(
                {
                    Column {
                        Text(stringResource(R.string.remove_folder, folder.name))
                        folder.where()?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
                    }
                },
                { open = false; leaving = folder },
                leadingIcon = { Icon(painterResource(R.drawable.ic_close), null) },
            )
            HorizontalDivider()
            DropdownMenuItem({ Text(stringResource(R.string.licenses)) }, { open = false; licenses = true })
        }
    }
    if (licenses) Licenses { licenses = false }
    // Asked because "remove" may sound like deleting the files.
    leaving?.let { folder ->
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.remove_folder, folder.name)) },
            text = { Text(listOfNotNull(folder.where(), stringResource(R.string.remove_folder_text)).joinToString("\n\n")) },
            confirmButton = { TextButton({ leaving = null; onRemove(folder) }) { Text(stringResource(R.string.remove)) } },
            dismissButton = { TextButton({ leaving = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Words like those of the search, as the documents write them; a tap
 *  lets one count or takes it out again. */
@Composable
private fun Offers(results: Searching.Results, onChoose: (Searching.Choice) -> Unit) {
    if (results.choices.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        Text(
            stringResource(R.string.similar),
            Modifier.align(Alignment.CenterVertically),
            style = MaterialTheme.typography.labelLarge,
        )
        for (choice in results.choices.take(MAX_CHIPS)) {
            FilterChip(choice.chosen, { onChoose(choice) }, { Text("${choice.offer.shown} ${choice.offer.documents}") })
        }
    }
}

private const val MAX_CHIPS = 8

private val silences = listOf(
    Triple(Silence.WAITING, R.string.waiting, R.string.waiting_why),
    Triple(Silence.NO_TEXT, R.string.no_text, R.string.no_text_why),
    Triple(Silence.LOCKED, R.string.locked, R.string.locked_why),
    Triple(Silence.UNREADABLE, R.string.unreadable, R.string.unreadable_why),
    Triple(Silence.CLOSED, R.string.closed, R.string.closed_why),
    Triple(Silence.PARTLY, R.string.partly, R.string.partly_why),
)

/** Shown while the search field is empty: the folders, and what in them cannot be searched. */
@Composable
private fun FoldersView(folders: List<Folder>, documents: List<Document>, onRecognize: (() -> Unit)?, onOpen: (Document) -> Unit) {
    val silent = remember(documents) {
        documents.filter { it.silence != null }.sortedByDescending { it.modified }.groupBy { it.silence }
    }
    var unfolded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LazyColumn(Modifier.fillMaxSize(), rememberLazyListState()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                for (folder in folders) {
                    val count = documents.count { Paths.isUnder(it.path, folder.path) }
                    Text(folder.name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
                    // Folders of the same name are told apart by it.
                    folder.where()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
                    Text(pluralStringResource(R.plurals.documents, count, count))
                }
                val count = silent.filterKeys { it != Silence.PARTLY }.values.sumOf { it.size }
                if (count > 0) {
                    Text(
                        pluralStringResource(R.plurals.not_searchable, count, count),
                        Modifier.padding(top = 24.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(stringResource(R.string.found_by_name), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        for ((state, title, why) in silences) {
            val these = silent[state] ?: continue
            val open = state.name in unfolded
            item(key = state.name) {
                val says = stringResource(if (open) R.string.fold else R.string.unfold)
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(onClickLabel = says) { unfolded = if (open) unfolded - state.name else unfolded + state.name }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${stringResource(title)} · ${these.size}", style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(painterResource(R.drawable.ic_unfold), null, Modifier.rotate(if (open) 180f else 0f))
                }
                if (onRecognize != null && (state == Silence.WAITING || state == Silence.PARTLY && Silence.WAITING !in silent)) {
                    TextButton(onRecognize, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(R.string.recognize_now)) }
                }
                HorizontalDivider()
            }
            if (open) items(these, key = { it.path }) { document ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(document) }.padding(start = 32.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                    Text(document.name)
                    Text(
                        DateFormat.getMediumDateFormat(LocalContext.current).format(Date(document.modified)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun marked(excerpt: Excerpt) = buildAnnotatedString {
    append(excerpt.text)
    val style = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    for (mark in excerpt.marks) addStyle(style, mark.first, mark.last + 1)
}
