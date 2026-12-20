// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.SearchIndex
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.TextFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface Shown {
    class Page(val page: PdfPages.Page, val index: Int) : Shown
    data object Failed : Shown
}

/** One page of a document with the words of the search marked. */
@Composable
fun PageScreen(document: Document, texts: TextFiles, index: Int, search: SearchQuery, onPage: (Int) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val pages = remember(document.uri) { PdfPages(context.applicationContext, Uri.parse(document.uri)) }
    DisposableEffect(pages) { onDispose { pages.close() } }
    val shown by produceState<Shown?>(null, pages, index, search, document.place) {
        value = orNull { pages.page(index, { texts.page(document, index) }, { texts.words(document, index) }, search) }?.let { Shown.Page(it, index) } ?: Shown.Failed
    }
    val hits by produceState(emptyList<Int>(), document.place, search) {
        value = withContext(Dispatchers.Default) { orNull { SearchIndex(listOf(document), texts).hitPages(document, search) }.orEmpty() }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text(stringResource(R.string.back)) }
            Text(document.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            IconButton({ share(context, document) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (val now = shown) {
                null -> {}
                // Another app may ask for the password or be less strict.
                Shown.Failed -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(if (document.state == State.LOCKED) R.string.locked_page else R.string.cannot_open))
                    TextButton({ openElsewhere(context, document) }) { Text(stringResource(R.string.open_elsewhere)) }
                }
                is Shown.Page -> ZoomablePage(
                    now.page,
                    stringResource(R.string.page, now.index + 1),
                    { part, width, height -> orNull { pages.part(now.index, part, width, height) } },
                    Modifier.fillMaxSize(),
                )
            }
        }
        (shown as? Shown.Page)?.let { now ->
            if (hits.size > 1 || hits.isNotEmpty() && index !in hits) {
                val at = hits.indexOf(index)
                Turn(
                    if (at >= 0) stringResource(R.string.hit_of, at + 1, hits.size) else pluralStringResource(R.plurals.hit_pages, hits.size, hits.size),
                    R.string.previous_hit to hits.lastOrNull { it < index },
                    R.string.next_hit to hits.firstOrNull { it > index },
                    onPage,
                )
            }
            Turn(
                stringResource(R.string.page_of, index + 1, now.page.count),
                R.string.previous to (index - 1).takeIf { it >= 0 },
                R.string.next to (index + 1).takeIf { it < now.page.count },
                onPage,
            )
        }
    }
}

/** A line with a way back and one ahead, each to a page or to none. */
@Composable
private fun Turn(text: String, back: Pair<Int, Int?>, ahead: Pair<Int, Int?>, onPage: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextButton({ back.second?.let(onPage) }, enabled = back.second != null) { Text(stringResource(back.first)) }
        Text(text)
        TextButton({ ahead.second?.let(onPage) }, enabled = ahead.second != null) { Text(stringResource(ahead.first)) }
    }
}

private fun share(context: Context, document: Document) {
    val uri = Uri.parse(document.uri)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
    send.clipData = ClipData.newRawUri(null, uri)
    hand(context, send)
}

private fun openElsewhere(context: Context, document: Document) =
    hand(context, Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(document.uri), "application/pdf"))

/** The other app may read this one file, and only that. */
private fun hand(context: Context, intent: Intent) = try {
    context.startActivity(Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
} catch (_: RuntimeException) {
    // The access to the folder was taken back.
    Toast.makeText(context, R.string.cannot_open, Toast.LENGTH_LONG).show()
}

private suspend fun <T> orNull(get: suspend () -> T): T? = try {
    get()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
