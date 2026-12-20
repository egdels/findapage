// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import de.schliweb.findapage.core.ocr.PageImage

/** The intermediate bitmaps are short-lived and left to the garbage collector. Taken over from Sheet. */
class BitmapPageImage(private val bitmap: Bitmap) : PageImage {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    override fun scaled(width: Int, height: Int): PageImage = BitmapPageImage(Bitmap.createScaledBitmap(bitmap, width, height, true))

    override fun argb(): IntArray = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }

    override fun render(width: Int, height: Int, affine: DoubleArray, background: Int): PageImage {
        val matrix = Matrix().apply { setValues(FloatArray(9) { if (it < 6) affine[it].toFloat() else if (it == 8) 1f else 0f }) }
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(background)
            drawBitmap(bitmap, matrix, PAINT)
        }
        return BitmapPageImage(out)
    }

    private companion object {
        val PAINT = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    }
}
