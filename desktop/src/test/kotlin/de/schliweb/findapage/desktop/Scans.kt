// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import javax.imageio.ImageIO

/** Writes PDFs whose pages are pictures only, like those of a scanner. */
object Scans {
    fun write(to: Path, pages: List<List<String>>, turn: Int = 0, blur: Int = 1, noise: Int = 0, size: Float = 30f): Path {
        val random = Random(5)
        val pictures = pages.map { lines ->
            val image = BufferedImage(1654, 2339, BufferedImage.TYPE_BYTE_GRAY)
            val g = image.createGraphics()
            g.color = java.awt.Color(244, 244, 244)
            g.fillRect(0, 0, image.width, image.height)
            g.color = java.awt.Color(35, 35, 35)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.font = java.awt.Font("Serif", java.awt.Font.PLAIN, 1).deriveFont(size)
            for ((i, line) in lines.withIndex()) g.drawString(line, 190f, 240f + i * size * 1.45f)
            g.dispose()
            val soft = if (blur <= 1) image else ConvolveOp(Kernel(blur, blur, FloatArray(blur * blur) { 1f / (blur * blur) }), ConvolveOp.EDGE_NO_OP, null).filter(image, null)
            if (noise > 0) for (y in 0 until soft.height) for (x in 0 until soft.width) {
                soft.raster.setSample(x, y, 0, (soft.raster.getSample(x, y, 0) + random.nextGaussian() * noise).toInt().coerceIn(0, 255))
            }
            ByteArrayOutputStream().also { ImageIO.write(soft, "jpg", it) }.toByteArray()
        }
        val out = ByteArrayOutputStream()
        val places = mutableListOf<Int>()
        fun add(text: String, data: ByteArray? = null) {
            places += out.size()
            out.write("${places.size} 0 obj\n$text\n".toByteArray())
            if (data != null) {
                out.write("stream\n".toByteArray())
                out.write(data)
                out.write("\nendstream\n".toByteArray())
            }
            out.write("endobj\n".toByteArray())
        }
        out.write("%PDF-1.7\n".toByteArray())
        add("<< /Type /Catalog /Pages 2 0 R >>")
        add("<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${3 + 3 * it} 0 R" }}] >>")
        val draw = "595 0 0 842 0 0 cm /I Do"
        for ((i, picture) in pictures.withIndex()) {
            add("<< /Type /Page /Parent 2 0 R /Rotate $turn /MediaBox [0 0 595 842] /Resources << /XObject << /I ${5 + 3 * i} 0 R >> >> /Contents ${4 + 3 * i} 0 R >>")
            add("<< /Length ${draw.length} >>", draw.toByteArray())
            add("<< /Type /XObject /Subtype /Image /Width 1654 /Height 2339 /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /DCTDecode /Length ${picture.size} >>", picture)
        }
        val table = out.size()
        out.write("xref\n0 ${places.size + 1}\n0000000000 65535 f \n".toByteArray())
        for (place in places) out.write("%010d 00000 n \n".format(place).toByteArray())
        out.write("trailer\n<< /Size ${places.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n".toByteArray())
        Files.createDirectories(to.parent)
        return Files.write(to, out.toByteArray())
    }

    private val WORDS = ("Rechnung Versicherung Grundsteuer Bescheid Musterhausen Jahresabrechnung Zählerstand Überweisung Straße Kündigung Vertrag Konto Betrag Finanzamt " +
        "Waschmaschine Garantie Lindenweg Beispiel gemäß fällig zuständig größer Wohnung Nebenkosten Zahnarzt Gemeinde Unterlagen Schreiben Frist Widerspruch").split(" ")

    /** A page full of invented text. */
    fun page(seed: Int, lines: Int = 45): List<String> = Random(seed.toLong()).let { random ->
        List(lines) { if (it % 9 == 8) "" else List(7) { WORDS[random.nextInt(WORDS.size)] }.joinToString(" ") + if (it % 4 == 0) " ${random.nextInt(9000) + 1000},50 Euro" else "" }
    }
}
