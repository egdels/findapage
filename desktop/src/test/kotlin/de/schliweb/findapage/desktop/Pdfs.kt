// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.nio.file.Files
import java.nio.file.Path

/** Writes small PDFs with invented text, a list of lines for each page. */
object Pdfs {
    fun write(to: Path, vararg pages: List<String>, rotate: Int = 0, padding: Int = 0): Path {
        val objects = mutableListOf<ByteArray>()
        fun add(text: String) = objects.add(text.toByteArray(Charsets.ISO_8859_1)).let { objects.size }
        add("<< /Type /Catalog /Pages 2 0 R >>")
        add("<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${4 + 2 * it} 0 R" }}] >>")
        add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        for ((i, lines) in pages.withIndex()) {
            add("<< /Type /Page /Parent 2 0 R /Rotate $rotate /MediaBox [0 0 595 842] /Resources << /Font << /F 3 0 R >> >> /Contents ${5 + 2 * i} 0 R >>")
            val text = "BT /F 12 Tf 16 TL 70 750 Td " + lines.joinToString(" ") { "(" + it.replace("(", "\\(").replace(")", "\\)") + ") Tj T*" } + " ET"
            add("<< /Length ${text.length} >>\nstream\n$text\nendstream")
        }
        if (padding > 0) objects.add("<< /Length $padding >>\nstream\n".toByteArray() + ByteArray(padding) { 'x'.code.toByte() } + "\nendstream".toByteArray())
        val out = java.io.ByteArrayOutputStream()
        out.write("%PDF-1.7\n".toByteArray())
        val places = objects.mapIndexed { i, bytes ->
            out.size().also {
                out.write("${i + 1} 0 obj\n".toByteArray())
                out.write(bytes)
                out.write("\nendobj\n".toByteArray())
            }
        }
        val table = out.size()
        out.write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n".toByteArray())
        for (place in places) out.write("%010d 00000 n \n".format(place).toByteArray())
        out.write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n".toByteArray())
        Files.createDirectories(to.parent)
        return Files.write(to, out.toByteArray())
    }
}
