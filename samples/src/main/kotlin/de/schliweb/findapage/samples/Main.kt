// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.samples

import de.schliweb.makeacopy.utils.export.ScanWriter
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import java.util.stream.IntStream
import kotlin.random.Random

// 200 dpi, black and white, as a scanning app saves a letter.
private const val WIDTH = 1654
private const val HEIGHT = 2339

private val SENDERS = listOf(
    "Stadtwerke Musterhausen", "Nordlicht Energie", "Versicherung Alter Hafen", "Hausverwaltung Grünfeld",
    "Gemeinde Beispielstedt", "Zahnarztpraxis Dr. Muster", "Autohaus Straßenfuchs", "Möbelhaus Eichenblatt",
    "Telefonwerk Süd", "Sparbank Musterland", "Café Señorita", "Fahrradladen Kettenglück",
)
private val KINDS = listOf(
    "Stromrechnung", "Rechnung", "Nebenkostenabrechnung", "Zahlungserinnerung", "Versicherungsschein",
    "Gehaltsabrechnung", "Mietvertrag", "Arztbrief", "Garantieschein", "Steuerbescheid", "Kontoauszug", "Kündigungsbestätigung",
)
private val SENTENCES = listOf(
    "vielen Dank für Ihren Auftrag und das entgegengebrachte Vertrauen.",
    "Bitte überweisen Sie den offenen Betrag innerhalb von vierzehn Tagen auf das unten genannte Konto.",
    "Die Jahresabrechnung berücksichtigt Ihre Abschlagszahlungen und den gemessenen Verbrauch.",
    "Sollten Sie Fragen haben, erreichen Sie unseren Kundendienst werktags von acht bis siebzehn Uhr.",
    "Der Zählerstand wurde durch den Netzbetreiber abgelesen und maschinell übertragen.",
    "Bewahren Sie dieses Schreiben bitte für Ihre Unterlagen und das Finanzamt auf.",
    "Die Waschmaschine wurde geprüft, die Garantieverlängerung gilt für weitere vierundzwanzig Monate.",
    "Änderungen der Geschäftsbedingungen treten zum Beginn des folgenden Quartals in Kraft.",
    "Für die Grundstücksgröße gilt der Eintrag im Grundbuch der zuständigen Gemeinde.",
    "Der Kündigungstermin richtet sich nach der vereinbarten Mindestlaufzeit des Vertrages.",
    "Eine Haftpflichtversicherung besteht, die Schadensmeldung ist unverzüglich einzureichen.",
    "Die Umsatzsteuer ist im Gesamtbetrag enthalten und auf der folgenden Seite aufgeschlüsselt.",
)

/** Breaks [text] into lines of at most [width] characters, cutting long words as a letter does. */
private fun wrap(text: String, width: Int): List<String> {
    val lines = mutableListOf<String>()
    var line = ""
    for (word in text.split(' ')) {
        val space = if (line.isEmpty()) 0 else 1
        if (line.length + space + word.length <= width) {
            line += " ".repeat(space) + word
            continue
        }
        val room = width - line.length - space - 1
        if (room >= 5 && word.length - room >= 5 && word.all { it.isLetter() }) {
            lines += line + " ".repeat(space) + word.take(room) + "-"
            line = word.drop(room)
        } else {
            lines += line
            line = word
        }
    }
    return lines + line
}

private fun letter(file: File, number: Int, random: Random, withText: Boolean) {
    val kind = KINDS.random(random)
    val sender = SENDERS.random(random)
    val pageCount = listOf(1, 1, 1, 2, 2, 3, 4, 8).random(random)
    val id = "VG-%06d".format(number)
    file.outputStream().buffered().use { stream ->
        val writer = ScanWriter(stream)
        repeat(pageCount) { page ->
            val text = buildList {
                if (page == 0) addAll(listOf(sender, "Musterweg ${random.nextInt(1, 200)}, 12345 Beispielstadt", "", "$kind", "Vorgang $id", "", "Guten Tag,"))
                else addAll(listOf("$kind $id", "Seite ${page + 1} von $pageCount", ""))
                while (size < 44) {
                    addAll(wrap(List(4) { SENTENCES.random(random) }.joinToString(" "), 74))
                    add("Betrag: %d,%02d Euro".format(random.nextInt(5, 3000), random.nextInt(100)))
                }
            }
            val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_BINARY)
            val g = image.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, WIDTH, HEIGHT)
            g.color = Color.BLACK
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF)
            g.font = Font(Font.SERIF, Font.PLAIN, 34)
            val lines = mutableListOf<ScanWriter.Line>()
            text.forEachIndexed { index, line ->
                if (line.isNotEmpty()) {
                    val y = 180f + index * 45f
                    g.drawString(line, 170f, y)
                    if (withText) lines += ScanWriter.Line(line, 170f, y, 30f, g.fontMetrics.stringWidth(line).toFloat())
                }
            }
            g.dispose()
            writer.page((image.raster.dataBuffer as DataBufferByte).data, WIDTH, HEIGHT, lines)
        }
        writer.finish()
    }
}

/** Arguments: folder, how many. Every 25th letter is a scan without text. */
fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val folder = File(args[0])
    val count = args[1].toInt()
    val start = 1_700_000_000_000L
    IntStream.rangeClosed(1, count).parallel().forEach { number ->
        val random = Random(number)
        val year = File(folder, "Ordner %02d".format(number % 12))
        year.mkdirs()
        val file = File(year, "Scan_%05d.pdf".format(number))
        letter(file, number, random, withText = number % 25 != 0)
        file.setLastModified(start + number * 3_600_000L)
    }
    // Files that must not stop a scan.
    val broken = File(folder, "Kaputt").apply { mkdirs() }
    val good = File(folder, "Ordner 01/Scan_00001.pdf").readBytes()
    File(broken, "leer.pdf").writeBytes(ByteArray(0))
    File(broken, "abgeschnitten.pdf").writeBytes(good.copyOf(good.size / 2))
    File(broken, "kein-pdf.pdf").writeText("Das ist kein PDF.")
    File(broken, "zufall.pdf").writeBytes("%PDF-1.7\n".toByteArray() + Random(7).nextBytes(50_000))
    println("$count letters in $folder")
}
