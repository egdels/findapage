// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

import de.schliweb.findapage.core.RecognizedPage
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Pixels for each point of a page that is to be read: A4 at 200 dpi, or
 *  300 when [fine], smaller pages as large as that, long receipts and
 *  posters with bounds. */
fun readingScale(width: Double, height: Double, fine: Boolean = false): Double {
    val more = if (fine) 1.5 else 1.0
    return min(more * max(LONG_SIDE / max(width, height), DPI / 72), sqrt(MAX_PIXELS / (width * height)))
}

/**
 * Reads the [picture] of a page. When that brings less than two lines of
 * letters although the page is not blank, the writing may be too small:
 * then the page is looked at once more, larger ([fine]) and closer.
 */
fun OcrEngine.read(picture: PageImage, fine: () -> PageImage?): RecognizedPage {
    if (picture.isBlank()) return RecognizedPage("", emptyList())
    val first = RecognizedPage.of(recognize(picture))
    if (first.text.count(Char::isLetterOrDigit) >= LITTLE) return first
    val second = RecognizedPage.of(recognize(fine() ?: return first, NcnnModels.FINE_SIDE))
    return if (second.text.length > first.text.length) second else first
}

/** The back of a sheet, or an empty one: nothing that stands out from the paper. */
fun PageImage.isBlank(): Boolean {
    var darkest = 255
    var brightest = 0
    for (pixel in scaled(max(1, width / 8), max(1, height / 8)).argb()) {
        val green = pixel shr 8 and 0xFF
        darkest = min(darkest, green)
        brightest = max(brightest, green)
    }
    return brightest - darkest < BLANK
}

/** The detector and the Latin recogniser of PP-OCRv5 in NCNN. */
class NcnnModels(private val detectorNet: NcnnNet, private val recognizerNet: NcnnNet, override val vocab: Vocab) : OcrModels, AutoCloseable {
    override val detector = OcrModel { input ->
        // One page at a time: at [FINE_SIDE] each takes several hundred megabytes.
        val out = synchronized(detectorNet) { detectorNet.run(input) }
        Tensor(out.data, longArrayOf(1, 1, out.height.toLong(), out.width.toLong()))
    }
    override val recognizer = OcrModel { input ->
        val out = recognizerNet.run(input)
        Tensor(out.data, longArrayOf(1, out.height.toLong(), out.width.toLong()))
    }

    private fun NcnnNet.run(input: Tensor) = run(input.data, input.shape[1].toInt(), input.shape[2].toInt(), input.shape[3].toInt())

    override fun close() {
        detectorNet.close()
        recognizerNet.close()
    }

    companion object {
        const val DIRECTORY = "paddleocr"
        const val DETECTOR = "det"
        const val RECOGNIZER = "latin_PP-OCRv5_mobile_rec"
        const val VOCAB = "${RECOGNIZER}_dict.txt"

        /** For phones: half the memory of [FINE_SIDE]. Finds writing from
         *  8 points on; of footnotes with 5 to 6 points one word in twenty is lost. */
        const val DETECTION_SIDE = 960

        /** Finds writing from 5 points on and most of that with 4. */
        const val FINE_SIDE = 1920

        /** Goes up when pages would be read better than before. */
        const val VERSION = 2
    }
}

/** An image in memory, for where there is no Bitmap. */
class ArgbImage(override val width: Int, override val height: Int, private val pixels: IntArray) : PageImage {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height)
    }

    override fun argb(): IntArray = pixels

    override fun scaled(width: Int, height: Int): PageImage =
        render(width, height, doubleArrayOf(width.toDouble() / this.width, 0.0, 0.0, 0.0, height.toDouble() / this.height, 0.0), OcrEngine.WHITE)

    override fun render(width: Int, height: Int, affine: DoubleArray, background: Int): PageImage {
        val (a, b, c, d, e, f) = affine
        val size = a * e - b * d
        // Back from the canvas to this image, between the middles of pixels.
        val xx = e / size
        val xy = -b / size
        val yx = -d / size
        val yy = a / size
        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val px = x + 0.5 - c
                val py = y + 0.5 - f
                val sx = xx * px + xy * py
                val sy = yx * px + yy * py
                out[y * width + x] = if (sx < 0 || sy < 0 || sx >= this.width || sy >= this.height) background else sample(sx - 0.5, sy - 0.5)
            }
        }
        return ArgbImage(width, height, out)
    }

    /** Bilinear; beyond the edge its last pixels go on. */
    private fun sample(x: Double, y: Double): Int {
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val right = ((x - left) * 256).toInt()
        val below = ((y - top) * 256).toInt()
        val x0 = max(left, 0)
        val x1 = min(left + 1, width - 1)
        val y0 = max(top, 0) * width
        val y1 = min(top + 1, height - 1) * width
        val p00 = pixels[y0 + x0]
        val p01 = pixels[y0 + x1]
        val p10 = pixels[y1 + x0]
        val p11 = pixels[y1 + x1]
        fun mix(shift: Int): Int {
            fun of(p: Int) = p shr shift and 0xFF
            val upper = of(p00) * (256 - right) + of(p01) * right
            val lower = of(p10) * (256 - right) + of(p11) * right
            return (upper * (256 - below) + lower * below + 32768) shr 16
        }
        return 0xFF shl 24 or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}

private operator fun DoubleArray.component6() = this[5]

private const val BLANK = 8
private const val LITTLE = 100
private const val DPI = 200.0
private const val LONG_SIDE = 2339.0
private const val MAX_PIXELS = 9_000_000.0
