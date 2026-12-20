// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private sealed interface Shown {
    class Page(val page: PdfPages.Page) : Shown
    data object Failed : Shown
}

/** The pages of a document side by side, the words of the search marked,
 *  and over them a few buttons that a tap puts away. */
@Composable
fun PageScreen(document: Document, texts: TextFiles, index: Int, search: SearchQuery, onPage: (Int) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val pages = remember(document.uri) { PdfPages(context.applicationContext, Uri.parse(document.uri)) }
    DisposableEffect(pages) { onDispose { pages.close() } }
    val readable = document.state == State.SEARCHABLE || document.state == State.NO_TEXT
    if (readable) DarkSystemBarIcons()

    /** The page of every hit. */
    val hits by produceState(emptyList<Int>(), document.place, search) {
        value = withContext(Dispatchers.Default) { orNull { SearchIndex(listOf(document), texts).hitPages(document, search) }.orEmpty() }
    }
    var count by remember(pages) { mutableIntStateOf(maxOf(1, document.pageCount, index + 1)) }
    val pager = rememberPagerState(index) { count }
    val scope = rememberCoroutineScope()

    /** Which hit of its page is the current one. */
    var onItsPage by rememberSaveable { mutableIntStateOf(0) }
    /** A page that is on its way here, and the hit there. */
    var jump by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val here = pager.settledPage
    val current = hits.indexOf(here).takeIf { it >= 0 }?.let { it + onItsPage }
    fun go(hit: Int) {
        val page = hits[hit]
        val offset = hit - hits.indexOf(page)
        if (page == here) onItsPage = offset else scope.launch {
            jump = page to offset
            if (abs(page - here) == 1) pager.animateScrollToPage(page) else pager.scrollToPage(page)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            // Turned by hand: the first hit there.
            onItsPage = jump?.takeIf { it.first == page }?.second ?: 0
            jump = null
            onPage(page)
        }
    }

    var buttons by rememberSaveable { mutableStateOf(true) }
    var grown by remember { mutableStateOf(false) }
    val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val free = WindowInsets.safeDrawing.asPaddingValues()
    val above = free.calculateTopPadding() + if (wide) 8.dp else 72.dp
    val below = free.calculateBottomPadding() + if (wide || hits.isEmpty()) 8.dp else 88.dp

    Box(Modifier.fillMaxSize().background(if (readable) Color.White else MaterialTheme.colorScheme.surface)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !grown, key = { it }) { number ->
            val shown by produceState<Shown?>(null, pages, number, search, document.place) {
                value = orNull { pages.page(number, { texts.page(document, number) }, { texts.words(document, number) }, search) }?.let(Shown::Page) ?: Shown.Failed
            }
            LaunchedEffect(shown) { (shown as? Shown.Page)?.let { count = maxOf(count, it.page.count) } }
            when (val now = shown) {
                null -> {}
                Shown.Failed -> Failure(document, readable)
                is Shown.Page -> ZoomablePage(
                    now.page,
                    stringResource(R.string.page, number + 1),
                    { part, width, height -> orNull { pages.part(number, part, width, height) } },
                    Modifier.fillMaxSize(),
                    current = onItsPage.takeIf { number == here && current != null },
                    above = above,
                    below = below,
                    onGrown = { grown = it },
                    onTap = { buttons = !buttons },
                )
            }
        }
        LaunchedEffect(here) { grown = false }
        // A grown or scrolled page does not run through the clock.
        if (readable) Box(Modifier.fillMaxWidth().height(free.calculateTopPadding()).background(Color.White.copy(alpha = 0.9f)))
        AnimatedVisibility(buttons || !readable, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
                val place = stringResource(R.string.page_of, here + 1, count)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Floating { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } }
                    if (wide) Spacer(Modifier.weight(1f)) else Floating(Modifier.weight(1f)) { Title(document.name, place) }
                    Floating { IconButton({ share(context, document) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share)) } }
                }
                if (wide) Floating(Modifier.align(Alignment.BottomStart)) { Text(place, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge) }
                if (hits.isNotEmpty()) {
                    val previous = if (current != null) current - 1 else hits.indexOfLast { it < here }
                    val next = if (current != null) current + 1 else hits.indexOfFirst { it > here }
                    val back = @Composable { Step(R.drawable.ic_left, R.string.previous_hit, wide, previous.takeIf { it in hits.indices }, ::go) }
                    val ahead = @Composable { Step(R.drawable.ic_right, R.string.next_hit, wide, next.takeIf { it in hits.indices }, ::go) }
                    if (wide) {
                        Floating(Modifier.align(Alignment.BottomEnd)) {
                            Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                back()
                                Text(if (current != null) "${current + 1} / ${hits.size}" else "${hits.size}", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                                ahead()
                            }
                        }
                    } else {
                        Floating(Modifier.align(Alignment.BottomCenter)) {
                            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                back()
                                Text(
                                    if (current != null) stringResource(R.string.hit_of, current + 1, hits.size) else pluralStringResource(R.plurals.hits, hits.size, hits.size),
                                    Modifier.padding(horizontal = 8.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                ahead()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(name: String, place: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelLarge)
        Text(place, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Floating(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Surface(modifier, RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 4.dp, content = content)

/** To another hit, or to none. */
@Composable
private fun Step(icon: Int, says: Int, upright: Boolean, hit: Int?, go: (Int) -> Unit) =
    FilledTonalIconButton({ hit?.let(go) }, enabled = hit != null) {
        Icon(painterResource(icon), stringResource(says), if (upright) Modifier.rotate(90f) else Modifier)
    }

@Composable
private fun Failure(document: Document, onPaper: Boolean) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(
            stringResource(if (document.state == State.LOCKED) R.string.locked_page else R.string.cannot_open),
            color = if (onPaper) Color.Black else MaterialTheme.colorScheme.onSurface,
        )
        // Another app may ask for the password or be less strict.
        Button({ openElsewhere(context, document) }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.open_elsewhere)) }
    }
}

/** Clock and battery stand on the white page, in the dark design too. */
@Composable
private fun DarkSystemBarIcons() {
    val activity = LocalActivity.current ?: return
    val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    val dark = isSystemInDarkTheme()
    DisposableEffect(activity, dark) {
        val bars = activity.window.insetsController
        bars?.setSystemBarsAppearance(light, light)
        onDispose { bars?.setSystemBarsAppearance(if (dark) 0 else light, light) }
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
