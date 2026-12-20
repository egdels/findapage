// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.FoldedText
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.TextFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private sealed interface Shown {
    /** The page, and where the words are, as parts of its width and height. */
    class Page(val bitmap: Bitmap, val count: Int, val marks: List<RectF>) : Shown
    data object Failed : Shown
}

/** One page of a document with the words of the search marked. */
@Composable
fun PageScreen(document: Document, texts: TextFiles, index: Int, search: SearchQuery, onPage: (Int) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val shown by produceState<Shown?>(null, document.uri, index, search) {
        value = withContext(Dispatchers.IO) { render(context, document, texts, index, search) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text(stringResource(R.string.back)) }
            Text(document.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (val now = shown) {
                null -> {}
                Shown.Failed -> Text(stringResource(R.string.cannot_open))
                is Shown.Page -> Image(
                    now.bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.page, index + 1),
                    modifier = Modifier.drawWithContent {
                        drawContent()
                        for (mark in now.marks) drawRect(
                            androidx.compose.ui.graphics.Color(0xFFFFE066),
                            Offset(mark.left * size.width, mark.top * size.height),
                            Size(mark.width() * size.width, mark.height() * size.height),
                            blendMode = BlendMode.Multiply,
                        )
                    },
                )
            }
        }
        (shown as? Shown.Page)?.let { now ->
            Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton({ onPage(index - 1) }, enabled = index > 0) { Text(stringResource(R.string.previous)) }
                Text(stringResource(R.string.page_of, index + 1, now.count))
                TextButton({ onPage(index + 1) }, enabled = index < now.count - 1) { Text(stringResource(R.string.next)) }
            }
        }
    }
}

private fun render(context: Context, document: Document, texts: TextFiles, index: Int, search: SearchQuery): Shown = try {
    context.contentResolver.openFileDescriptor(Uri.parse(document.uri), "r")!!.use { descriptor ->
        PdfRenderer(descriptor).use { pdf ->
            pdf.openPage(index).use { page ->
                val scale = WIDTH.toFloat() / page.width
                val height = (page.height * scale).toInt().coerceIn(1, MAX_HEIGHT)
                val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val marks = spellings(texts.page(document, index), search)
                    .flatMap { word -> page.searchText(word).flatMap { it.bounds }.map { tall(it, word.length) } }
                    .map { RectF(it.left / page.width, it.top / page.height, it.right / page.width, it.bottom / page.height) }
                Shown.Page(bitmap, pdf.pageCount, marks)
            }
        }
    }
} catch (_: IOException) {
    Shown.Failed
} catch (_: RuntimeException) {
    Shown.Failed
}

/** The invisible text of a scan has a font without shapes (MakeACopy,
 *  Tesseract): the system gives such a word the right place and width but
 *  no height, a line along its foot. The height follows from the letters'
 *  width then. */
private fun tall(bounds: RectF, letters: Int): RectF {
    if (bounds.height() > FLAT) return bounds
    val letter = bounds.width() / letters
    return RectF(bounds.left, bounds.bottom - 1.9f * letter, bounds.right, bounds.bottom + 0.5f * letter)
}

/** The words as this page writes them: the system's search knows nothing
 *  of "strasse" for "Straße". */
private fun spellings(page: String, search: SearchQuery): Set<String> {
    val text = FoldedText(page)
    return search.words.flatMapTo(LinkedHashSet()) { word ->
        buildList {
            var at = text.folded.indexOf(word)
            while (at >= 0) {
                add(page.substring(text.original(at, at + word.length)).lowercase())
                at = text.folded.indexOf(word, at + word.length)
            }
        }
    }
}

/** In points; smaller than any writing. */
private const val FLAT = 2f
private const val WIDTH = 1440
private const val MAX_HEIGHT = 6000
