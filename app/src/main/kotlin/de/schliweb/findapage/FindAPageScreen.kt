// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.Excerpt
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import java.util.Date

@Composable
fun FindAPageScreen(model: SearchViewModel) {
    val loaded by model.loaded.collectAsStateWithLifecycle()
    val contents by model.contents.collectAsStateWithLifecycle()
    var openPath by rememberSaveable { mutableStateOf<String?>(null) }
    var openPage by rememberSaveable { mutableStateOf(0) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(model::choose) }
    val open = contents.documents.firstOrNull { it.path == openPath }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            when {
                !loaded -> {}
                contents.folder == null -> Welcome { pick.launch(null) }
                open != null -> {
                    BackHandler { openPath = null }
                    val results by model.results.collectAsStateWithLifecycle()
                    PageScreen(open, openPage, results?.query ?: SearchQuery(""), onPage = { openPage = it }, onBack = { openPath = null })
                }
                else -> SearchScreen(model, onChangeFolder = { pick.launch(null) }) { document, page ->
                    openPath = document.path
                    openPage = page
                }
            }
        }
    }
}

@Composable
private fun Welcome(onChoose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, alignment = androidx.compose.ui.Alignment.CenterVertically)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.welcome))
        Button(onChoose) { Text(stringResource(R.string.choose_folder)) }
    }
}

@Composable
private fun SearchScreen(model: SearchViewModel, onChangeFolder: () -> Unit, onOpen: (Document, Int) -> Unit) {
    val text by model.text.collectAsStateWithLifecycle()
    val results by model.results.collectAsStateWithLifecycle()
    val contents by model.contents.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val away by model.folderAway.collectAsStateWithLifecycle()

    Column(Modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { model.text.value = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.search)) },
            singleLine = true,
            trailingIcon = { if (text.isNotEmpty()) TextButton({ model.text.value = "" }) { Text(stringResource(R.string.clear)) } },
        )
        progress?.let {
            Text(
                if (it.total == 0) stringResource(R.string.looking) else stringResource(R.string.reading, it.read, it.total),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            if (it.total > 0) LinearProgressIndicator({ it.read.toFloat() / it.total }, Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        if (away) Text(stringResource(R.string.folder_away), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
    }
    val found = results
    if (found == null) {
        FolderView(contents.folder?.name.orEmpty(), contents.documents, scanning = progress != null, model::rescan, onChangeFolder)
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
                    if (document.pages.isEmpty()) date else date + " · " + stringResource(R.string.page_of, row.hit.page + 1, document.pages.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
        }
    }
}

/** Words like those of the search, as the documents write them; a tap
 *  lets one count or takes it out again. */
@Composable
private fun Offers(results: SearchViewModel.Results, onChoose: (SearchViewModel.Choice) -> Unit) {
    if (results.choices.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        Text(
            stringResource(R.string.similar),
            Modifier.align(androidx.compose.ui.Alignment.CenterVertically),
            style = MaterialTheme.typography.labelLarge,
        )
        for (choice in results.choices.take(MAX_CHIPS)) {
            FilterChip(choice.chosen, { onChoose(choice) }, { Text("${choice.offer.shown} ${choice.offer.documents}") })
        }
    }
}

private const val MAX_CHIPS = 8

/** Shown while the search field is empty: the folder, and what in it cannot be searched. */
@Composable
private fun FolderView(name: String, documents: List<Document>, scanning: Boolean, onRescan: () -> Unit, onChangeFolder: () -> Unit) {
    val silent = documents.filter { it.state != State.SEARCHABLE }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Text(name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(pluralStringResource(R.plurals.documents, documents.size, documents.size))
            Row {
                TextButton(onRescan, enabled = !scanning) { Text(stringResource(R.string.rescan)) }
                TextButton(onChangeFolder, enabled = !scanning) { Text(stringResource(R.string.change_folder)) }
            }
            if (silent.isNotEmpty()) Text(
                pluralStringResource(R.plurals.not_searchable, silent.size, silent.size),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        items(silent, key = { it.path }) { document ->
            val why = when (document.state) {
                State.NO_TEXT -> R.string.no_text
                State.LOCKED -> R.string.locked
                else -> R.string.unreadable
            }
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(document.name)
                Text(stringResource(why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
