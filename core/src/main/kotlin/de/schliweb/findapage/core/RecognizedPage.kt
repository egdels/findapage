// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core

import de.schliweb.findapage.core.ocr.OcrEngine

/** A part of a page, in parts of its width and height. */
data class Spot(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Where the characters from [start] until [end] of a page's text stand. */
data class Placed(val start: Int, val end: Int, val spot: Spot)

/** The text read off the picture of a page, put together as [cleanPageText] does, and where it stands. */
class RecognizedPage(val text: String, val words: List<Placed>) {
    companion object {
        fun of(read: OcrEngine.Upright): RecognizedPage {
            val text = StringBuilder()
            val words = mutableListOf<Placed>()
            for (line in read.lines) {
                // A word cut at the line's end goes on without hyphen and space.
                val first = line.words.firstOrNull { cleanPageText(it.text).isNotEmpty() } ?: continue
                val joined = cleanPageText(text.toString().takeLast(TAIL) + "\n" + cleanPageText(first.text))
                val cut = text.isNotEmpty() && text.last() in "-\u2010" && !joined.contains("- ") && !joined.contains("\u2010 ")
                if (cut) {
                    text.setLength(text.length - 1)
                    words[words.size - 1] = words.last().copy(end = text.length)
                }
                var glued = cut
                for (word in line.words) {
                    val clean = cleanPageText(word.text)
                    if (clean.isEmpty()) continue
                    if (text.isNotEmpty() && !glued) text.append(' ')
                    glued = false
                    val start = text.length
                    text.append(clean)
                    words += Placed(start, text.length, spot(word.box.left / read.width, word.box.top / read.height, word.box.right / read.width, word.box.bottom / read.height, read.degrees))
                }
            }
            return RecognizedPage(text.toString(), words)
        }

        /** From the page turned clockwise by [degrees] back to the page as it lies. */
        private fun spot(l: Double, t: Double, r: Double, b: Double, degrees: Int): Spot {
            fun of(l: Double, t: Double, r: Double, b: Double) = Spot(l.toFloat().coerceIn(0f, 1f), t.toFloat().coerceIn(0f, 1f), r.toFloat().coerceIn(0f, 1f), b.toFloat().coerceIn(0f, 1f))
            return when (degrees) {
                90 -> of(t, 1 - r, b, 1 - l)
                180 -> of(1 - r, 1 - b, 1 - l, 1 - t)
                270 -> of(1 - b, l, 1 - t, r)
                else -> of(l, t, r, b)
            }
        }

        private const val TAIL = 60
    }
}

/** Where the words of [query] stand on a page that was read off its picture. */
fun spots(text: String, words: List<Placed>, query: SearchQuery): List<Spot> {
    val folded = FoldedText(text)
    return query.words.flatMap { word ->
        buildList {
            var at = folded.folded.indexOf(word)
            while (at >= 0) {
                val found = folded.original(at, at + word.length)
                for (placed in words) {
                    val from = maxOf(found.first, placed.start)
                    val to = minOf(found.last + 1, placed.end)
                    if (from >= to) continue
                    // Letters are taken to be equally wide; on a page lying on its side this is along the wrong edge, so the whole word.
                    val spot = placed.spot
                    val size = (placed.end - placed.start).toFloat()
                    val lying = spot.bottom - spot.top > spot.right - spot.left && size > 2
                    if (lying) add(spot) else add(
                        spot.copy(
                            left = spot.left + (spot.right - spot.left) * (from - placed.start) / size,
                            right = spot.left + (spot.right - spot.left) * (to - placed.start) / size,
                        ),
                    )
                }
                at = folded.folded.indexOf(word, at + word.length)
            }
        }
    }
}
