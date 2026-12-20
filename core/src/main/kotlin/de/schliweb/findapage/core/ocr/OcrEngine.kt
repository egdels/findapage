// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.core.ocr

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A float tensor, row-major. */
class Tensor(val data: FloatArray, val shape: LongArray)

/** A network with one input whose first output is what we need. */
fun interface OcrModel {
    fun run(input: Tensor): Tensor
}

/** The networks; with more than one reader in [OcrEngine] called from several threads at once. */
interface OcrModels {
    val detector: OcrModel
    val recognizer: OcrModel
    val vocab: Vocab
}

/** An image as the engine needs it; the app backs it with a Bitmap. Scales with bilinear filtering. */
interface PageImage {
    val width: Int
    val height: Int

    fun scaled(width: Int, height: Int): PageImage

    /** All pixels as ARGB, row by row. */
    fun argb(): IntArray

    /** This image drawn with [affine] (2 x 3, row-major) on a [width] x [height] canvas filled with [background] (ARGB). */
    fun render(width: Int, height: Int, affine: DoubleArray, background: Int): PageImage
}

/**
 * PaddleOCR v5 on the picture of a page: text boxes from the detector at
 * up to [detectionMaxSide] pixels, each cropped along its tilt, read by
 * the recogniser and split into words, then put into reading order
 * (columns, lines). With [readers] > 1 that many boxes are read at once.
 *
 * Taken over from Sheet, cut down to Latin script: one recogniser, no
 * choice of script, no vertical columns.
 */
class OcrEngine(private val models: OcrModels, private val detectionMaxSide: Int, readers: Int = 1) : AutoCloseable {
    private val pool: ExecutorService? = if (readers > 1) {
        Executors.newFixedThreadPool(readers) { r -> Thread(r, "ocr-reader").apply { isDaemon = true } }
    } else {
        null
    }

    /**
     * [f] for 0 until [count], results in index order; on the readers when
     * there are several, handed out by descending [cost] so that no long
     * line is left for the end on a slow core.
     */
    private fun <T> inParallel(count: Int, cost: (Int) -> Double = { 0.0 }, f: (Int) -> T): List<T> {
        val p = pool ?: return List(count, f)
        val futures = arrayOfNulls<Future<T>>(count)
        for (i in (0 until count).sortedByDescending(cost)) futures[i] = p.submit(Callable { f(i) })
        return futures.map { future ->
            try {
                future!!.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }

    /** Stops the reader threads; the models are the caller's to close. */
    override fun close() {
        pool?.shutdown()
    }

    /** The lines of a page, in the coordinates of the page turned clockwise by [degrees], [width] x [height] pixels. */
    class Upright(val degrees: Int, val width: Int, val height: Int, val lines: List<OcrLine>)

    /**
     * Sets [page] upright and reads it. Text lines run along the page, so
     * mostly tall boxes mean a page lying on its side; whether it is also
     * upside down is up to the recogniser, which reads its longest lines
     * both ways round and is clearly surer of the right one.
     */
    fun recognize(page: PageImage, side: Int = detectionMaxSide): Upright {
        val boxes = detect(page, side)
        val elongated = boxes.map { it.bounds }.filter { max(it.width, it.height) >= ELONGATED * min(it.width, it.height) }
        val tall = elongated.count { it.height > it.width }
        if (tall < MIN_LINES || tall <= 2 * (elongated.size - tall)) return judge(page, boxes, 0, side)
        val turned = page.turned(90)
        return judge(turned, detect(turned, side), 90, side)
    }

    /** [upright] (the page turned by [turn]) or the other way round. */
    private fun judge(upright: PageImage, boxes: List<TextBox>, turn: Int, side: Int): Upright {
        val lines = longestLines(boxes)
        if (lines.size < MIN_LINES) return read(upright, boxes, turn, emptyMap())
        val probes = inParallel(lines.size) { k ->
            val probe = probeCrop(straighten(upright, boxes[lines[k]].quad))
            Triple(probe, read(probe.image), read(probe.image.turned(180)))
        }
        if (mean(probes.map { it.third }) <= mean(probes.map { it.second }) + FLIP_MARGIN) {
            val done = lines.indices.filter { probes[it].first.whole }.associate { k -> lines[k] to Crop(probes[k].first.image, probes[k].second) }
            return read(upright, boxes, turn, done)
        }
        val flipped = upright.turned(180)
        return read(flipped, detect(flipped, side), (turn + 180) % 360, emptyMap())
    }

    private class Crop(val image: PageImage, val reading: Reading)

    private fun read(page: PageImage, boxes: List<TextBox>, degrees: Int, done: Map<Int, Crop>): Upright {
        val read = inParallel(boxes.size, { boxes[it].bounds.let { b -> b.width / max(1.0, b.height) } }) { i -> recognizeBox(page, boxes[i].quad, done[i]) }
        // Reading order: column by column where the page has columns, then line by line.
        val bounds = boxes.map { it.bounds }
        val segments = ColumnLayout.segments(bounds).ifEmpty { listOf(bounds.indices.toList()) }
        val lines = segments.flatMap { segment -> Lines.group(segment.map { bounds[it] }).map { row -> OcrLine(row.flatMap { read[segment[it]] }) } }
        return Upright(degrees, page.width, page.height, lines.filter { it.words.isNotEmpty() })
    }

    /** What the orientation is judged on: a line's crop, or its leading part when it is long ([whole] = false). */
    private class ProbeCrop(val image: PageImage, val whole: Boolean)

    /**
     * Whether the page is upside down shows in the first [PROBE_WIDTH]
     * pixels (at the recogniser's height, ~30 letters) as well as in the
     * whole line, so a longer line is cut there, at the lightest column of
     * the last quarter so that no letter is cut through.
     */
    private fun probeCrop(crop: PageImage): ProbeCrop {
        val scaledW = crop.width * REC_HEIGHT.toDouble() / max(1, crop.height)
        if (scaledW <= PROBE_WIDTH) return ProbeCrop(crop, true)
        val maxW = (crop.width * PROBE_WIDTH / scaledW).toInt().coerceIn(1, crop.width)
        val from = maxW * 3 / 4
        val window = crop.render(maxW - from, crop.height, doubleArrayOf(1.0, 0.0, -from.toDouble(), 0.0, 1.0, 0.0), WHITE).argb()
        val windowW = maxW - from
        var cut = maxW
        var lightest = -1L
        for (x in 0 until windowW) {
            var ink = 0L
            for (y in 0 until crop.height) {
                val p = window[y * windowW + x]
                ink += 3 * 255 - ((p shr 16) and 0xFF) - ((p shr 8) and 0xFF) - (p and 0xFF)
            }
            if (lightest < 0 || ink < lightest) {
                lightest = ink
                cut = from + x
            }
        }
        return ProbeCrop(crop.render(max(1, cut), crop.height, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), WHITE), false)
    }

    /** The longest text boxes running along the page, by index: what the script and the orientation are judged on. */
    private fun longestLines(boxes: List<TextBox>): List<Int> = boxes.indices.filter { i -> boxes[i].quad.bounds().let { it.width >= ELONGATED * it.height } }
        .sortedByDescending { boxes[it].quad.bounds().width }.take(ORIENTATION_LINES)

    /** Text boxes in page coordinates, clamped to the page. */
    private fun detect(page: PageImage, side: Int): List<TextBox> {
        val lb = DetLetterbox.of(page.width, page.height, side)
        val argb = page.render(lb.width, lb.height, doubleArrayOf(lb.scale, 0.0, lb.padX, 0.0, lb.scale, lb.padY), BLACK).argb()
        val out = models.detector.run(Tensor(bgrNormalized(argb), longArrayOf(1, 3, lb.height.toLong(), lb.width.toLong())))
        val mapH = out.shape[out.shape.size - 2].toInt()
        val mapW = out.shape[out.shape.size - 1].toInt()
        return DbPostprocess.process(out.data, mapW, mapH).map { tb ->
            TextBox(
                tb.quad.map { p ->
                    Point(((p.x - lb.padX) / lb.scale).coerceIn(0.0, page.width - 1.0), ((p.y - lb.padY) / lb.scale).coerceIn(0.0, page.height - 1.0))
                },
                tb.score,
            )
        }
    }

    private class Reading(val decoded: CtcDecoder.Decoded, val scaledWidth: Int, val paddedWidth: Int) {
        /** The confidence, less when far fewer characters were read than the line's width holds. */
        val sureness: Double get() = decoded.confidence * min(1.0, decoded.text.length * PROBE_PX_PER_CHAR / max(1.0, scaledWidth.toDouble()))
    }

    /** The words in [quad]. */
    private fun recognizeBox(page: PageImage, quad: Quad, done: Crop?): List<OcrWord> {
        val crop = done?.image ?: straighten(page, quad)
        val reading = done?.reading ?: read(crop)
        val d = reading.decoded
        if (d.text.isBlank()) return emptyList()
        return WordSplitter.split(quad, crop.argb(), crop.width, crop.height, d.text, d.confidence, WordSplitter.Geometry(d.frameCount, reading.scaledWidth, reading.paddedWidth, d.charFrames))
            ?: wordsFromTokens(quad, reading)
    }

    /**
     * The inside of [quad] as an upright image on white: top-left to (0, 0),
     * top-right along the x axis, bottom-left along the y axis.
     */
    private fun straighten(page: PageImage, quad: Quad): PageImage {
        val tl = quad.topLeft
        val w = hypot(quad.topRight.x - tl.x, quad.topRight.y - tl.y)
        val h = hypot(quad.bottomLeft.x - tl.x, quad.bottomLeft.y - tl.y)
        val cropW = max(1, w.roundToInt())
        val cropH = max(1, h.roundToInt())
        // Unit vectors along the top and the left edge; x' = (p - tl) . a * sx, y' = (p - tl) . b * sy.
        val ax = (quad.topRight.x - tl.x) / max(w, 1e-9)
        val ay = (quad.topRight.y - tl.y) / max(w, 1e-9)
        val bx = (quad.bottomLeft.x - tl.x) / max(h, 1e-9)
        val by = (quad.bottomLeft.y - tl.y) / max(h, 1e-9)
        val sx = cropW / max(w, 1e-9)
        val sy = cropH / max(h, 1e-9)
        val affine = doubleArrayOf(ax * sx, ay * sx, -(tl.x * ax + tl.y * ay) * sx, bx * sy, by * sy, -(tl.x * bx + tl.y * by) * sy)
        return page.render(cropW, cropH, affine, WHITE)
    }

    /** One recogniser pass: the crop scaled to [REC_HEIGHT], padded white to a multiple of [REC_STRIDE]. */
    private fun read(crop: PageImage): Reading {
        val scaledW = max(REC_MIN_WIDTH, (crop.width * REC_HEIGHT.toDouble() / max(1, crop.height)).roundToInt())
        val paddedW = max(REC_STRIDE, (scaledW + REC_STRIDE - 1) / REC_STRIDE * REC_STRIDE)
        // Halve first while more than twice too tall: bilinear scaling samples only 2 x 2 pixels
        // and would lose the thin strokes of small glyphs.
        var source = crop
        while (source.height > 2 * REC_HEIGHT && source.width >= 2) source = source.scaled(max(1, source.width / 2), max(1, source.height / 2))
        val sx = scaledW.toDouble() / max(1, source.width)
        val sy = REC_HEIGHT.toDouble() / max(1, source.height)
        val argb = source.render(paddedW, REC_HEIGHT, doubleArrayOf(sx, 0.0, 0.0, 0.0, sy, 0.0), WHITE).argb()
        val out = models.recognizer.run(Tensor(rgbNormalized(argb), longArrayOf(1, 3, REC_HEIGHT.toLong(), paddedW.toLong())))
        val frames = out.shape[out.shape.size - 2].toInt()
        return Reading(CtcDecoder.decode(out.data, frames, models.vocab), scaledW, paddedW)
    }

    /** Words from the CTC tokens (split at recognised spaces), boxes from their frames; the whole box as one word otherwise. */
    private fun wordsFromTokens(quad: Quad, r: Reading): List<OcrWord> {
        val d = r.decoded
        if (d.tokens.size < 2 || d.frameCount <= 0) {
            val t = d.tokens.singleOrNull()
            return listOf(OcrWord(t?.text ?: d.text, quad.bounds(), t?.confidence ?: d.confidence))
        }
        return d.tokens.map { tok ->
            val uStart = tok.frameStart.toDouble() * r.paddedWidth / d.frameCount / r.scaledWidth
            val uEnd = (tok.frameEnd + 1).toDouble() * r.paddedWidth / d.frameCount / r.scaledWidth
            OcrWord(tok.text, quad.strip(uStart, max(uEnd, uStart + 1e-3)), tok.confidence)
        }
    }

    companion object {
        private const val ORIENTATION_LINES = 6
        private const val PROBE_WIDTH = 640
        private const val PROBE_PX_PER_CHAR = 100.0
        private const val MIN_LINES = 3
        private const val ELONGATED = 2.0
        private const val FLIP_MARGIN = 0.05

        private fun mean(r: List<Reading>): Double = if (r.isEmpty()) 0.0 else r.sumOf { it.sureness } / r.size
        private const val REC_HEIGHT = 48
        private const val REC_STRIDE = 8
        private const val REC_MIN_WIDTH = 16
        private const val BLACK = 0xFF000000.toInt()
        internal const val WHITE = 0xFFFFFFFF.toInt()

        // ImageNet mean and std, applied in BGR order as PaddleOCR's detector expects.
        private val MEAN_BGR = floatArrayOf(0.406f * 255f, 0.456f * 255f, 0.485f * 255f)
        private val STD_BGR = floatArrayOf(0.225f * 255f, 0.224f * 255f, 0.229f * 255f)

        internal fun bgrNormalized(argb: IntArray): FloatArray {
            val n = argb.size
            val out = FloatArray(3 * n)
            // Locals, not the companion's arrays, in the loop: on a mid-range phone (compiled) the array reads
            // made a 1248 x 1760 input cost 400 ms, 80 ms with them hoisted (one detector pass is 850 ms).
            val m0 = MEAN_BGR[0]
            val m1 = MEAN_BGR[1]
            val m2 = MEAN_BGR[2]
            val s0 = STD_BGR[0]
            val s1 = STD_BGR[1]
            val s2 = STD_BGR[2]
            for (i in 0 until n) {
                val p = argb[i]
                out[i] = ((p and 0xFF) - m0) / s0
                out[n + i] = (((p shr 8) and 0xFF) - m1) / s1
                out[2 * n + i] = (((p shr 16) and 0xFF) - m2) / s2
            }
            return out
        }

        /** RGB in [-1, 1], what the recogniser expects. */
        internal fun rgbNormalized(argb: IntArray): FloatArray {
            val n = argb.size
            val out = FloatArray(3 * n)
            for (i in 0 until n) {
                val p = argb[i]
                out[i] = ((p shr 16) and 0xFF) / 127.5f - 1f
                out[n + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
                out[2 * n + i] = (p and 0xFF) / 127.5f - 1f
            }
            return out
        }
    }
}

/** This image turned clockwise by [degrees] (a multiple of 90). */
fun PageImage.turned(degrees: Int): PageImage {
    val w = width.toDouble()
    val h = height.toDouble()
    return when (((degrees % 360) + 360) % 360) {
        0 -> this
        90 -> render(height, width, doubleArrayOf(0.0, -1.0, h, 1.0, 0.0, 0.0), OcrEngine.WHITE)
        180 -> render(width, height, doubleArrayOf(-1.0, 0.0, w, 0.0, -1.0, h), OcrEngine.WHITE)
        270 -> render(height, width, doubleArrayOf(0.0, 1.0, 0.0, -1.0, 0.0, w), OcrEngine.WHITE)
        else -> throw IllegalArgumentException("not a quarter turn: $degrees")
    }
}

/**
 * The detector's input: the page scaled to fit [maxSide] (never enlarged),
 * padded black and centred on a canvas whose sides are multiples of 32.
 */
class DetLetterbox private constructor(val width: Int, val height: Int, val scale: Double, val padX: Double, val padY: Double) {
    companion object {
        private const val STRIDE = 32

        fun of(srcW: Int, srcH: Int, maxSide: Int): DetLetterbox {
            val side = max(STRIDE, maxSide / STRIDE * STRIDE)
            val scale = min(1.0, side.toDouble() / max(srcW, srcH))
            fun ceilStride(v: Int) = (v + STRIDE - 1) / STRIDE * STRIDE
            val w = ceilStride(max(STRIDE, (srcW * scale).roundToInt()))
            val h = ceilStride(max(STRIDE, (srcH * scale).roundToInt()))
            return DetLetterbox(w, h, scale, (w - srcW * scale) / 2.0, (h - srcH * scale) / 2.0)
        }
    }
}
