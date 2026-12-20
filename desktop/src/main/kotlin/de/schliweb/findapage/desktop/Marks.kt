// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import de.schliweb.findapage.core.FoldedText
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.Spot
import de.schliweb.findapage.core.places

/**
 * Where the words of [query] stand on a page: for each place in its [text]
 * as the search knows it one spot, or more when it goes over a line's end.
 */
fun marks(text: String, letters: Letters, query: SearchQuery): List<List<Spot>> {
    val origin = align(text, letters.text)
    return FoldedText(text).places(query).map { place ->
        val spots = mutableListOf<Spot>()
        for (i in place) {
            val at = origin[i] * 4
            if (at < 0) continue
            val box = Spot(letters.boxes[at], letters.boxes[at + 1], letters.boxes[at + 2], letters.boxes[at + 3])
            if (box.right <= box.left || box.bottom <= box.top) continue
            val last = spots.lastOrNull()
            if (last != null && goesOn(last, box)) {
                spots[spots.size - 1] = Spot(minOf(last.left, box.left), minOf(last.top, box.top), maxOf(last.right, box.right), maxOf(last.bottom, box.bottom))
            } else {
                spots += box
            }
        }
        spots
    }
}

/** Next to each other in a line, whichever way it runs. */
private fun goesOn(last: Spot, next: Spot): Boolean {
    val wide = minOf(last.right, next.right) - maxOf(last.left, next.left)
    val high = minOf(last.bottom, next.bottom) - maxOf(last.top, next.top)
    val across = high > 0.5f * minOf(last.bottom - last.top, next.bottom - next.top) && wide > -2 * (next.right - next.left)
    val down = wide > 0.5f * minOf(last.right - last.left, next.right - next.left) && high > -2 * (next.bottom - next.top)
    return across || down
}

/** For each character of the cleaned [text] its index in [raw], of which
 *  it is made by leaving out and by spaces; -1 for spaces. */
private fun align(text: String, raw: String): IntArray {
    var next = 0
    return IntArray(text.length) { i ->
        val c = text[i]
        if (c == ' ') return@IntArray -1
        val at = raw.indexOf(c, next)
        if (at < 0 || at - next > FAR) -1 else at.also { next = it + 1 }
    }
}

private const val FAR = 2_000
