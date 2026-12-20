// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.samples

import de.schliweb.findapage.core.Document
import de.schliweb.findapage.core.PreparedText
import de.schliweb.findapage.core.SearchIndex
import de.schliweb.findapage.core.SearchQuery
import de.schliweb.findapage.core.State
import de.schliweb.findapage.core.TextFiles
import de.schliweb.findapage.core.cleanPageText
import de.schliweb.findapage.core.folded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.io.EOFException
import java.nio.file.Files
import kotlin.random.Random

private fun line(what: String, value: Any) = println(what.padEnd(46) + value)

private fun spread(values: List<Number>): String {
    if (values.isEmpty()) return "-"
    val v = values.map { it.toDouble() }.sorted()
    fun at(p: Double) = "%.1f".format(v[((v.size - 1) * p).toInt()])
    return "middle ${at(0.5)}  90 % ${at(0.9)}  most ${at(1.0)}"
}

/** Takes what pdftext.swift writes and prints numbers about it and about
 *  the search in it. Never a name, a word or a text: the documents may be
 *  anybody's letters. */
fun main(): Unit = runBlocking(Dispatchers.Default) {
    val input = DataInputStream(System.`in`.buffered(1 shl 20))
    val directory = Files.createTempDirectory("measure").toFile()
    Runtime.getRuntime().addShutdownHook(Thread { directory.deleteRecursively() })
    val texts = TextFiles(directory, 1)
    val documents = mutableListOf<Document>()
    val lengths = mutableListOf<List<Int>>()
    val byWord = HashMap<String, Int>()
    while (true) {
        val state = try { input.readInt() } catch (_: EOFException) { break }
        val size = input.readInt()
        val pages = List(input.readInt()) { cleanPageText(String(input.readNBytes(input.readInt()))) }
        val name = "${documents.size}"
        documents += Document("", name, size.toLong(), 0, State.entries[state], pages.size, texts.add(PreparedText(name, pages)))
        lengths += pages.map { it.length }
        pages.flatMapTo(HashSet()) { it.folded().split(Regex("[^\\p{L}\\p{N}]+")) }.forEach { byWord.merge(it, 1, Int::plus) }
    }
    line("documents", documents.size)
    for (state in State.entries) line("  $state", documents.count { it.state == state })
    val pages = lengths.flatten()
    line("pages", pages.size)
    line("  without text", pages.count { it == 0 })
    line("  with less than 50 characters", pages.count { it in 1 until 50 })
    line("characters, millions", "%.1f".format(pages.sumOf { it.toLong() } / 1e6))
    line("characters per document, thousands", spread(lengths.filterIndexed { i, _ -> documents[i].state == State.SEARCHABLE }.map { it.sum() / 1000.0 }))
    val bySize = lengths.map { d -> d.sumOf { it.toLong() } }.sortedDescending()
    line("share of the text in the largest 5 %", "%.0f %%".format(100.0 * bySize.take(bySize.size / 20).sum() / bySize.sum()))

    // As after a start of the app, when only the files are there.
    val index = SearchIndex(documents, TextFiles(directory, 1, documents))
    var start = System.nanoTime()
    index.offers(SearchQuery("anything"))
    line("different words", index.vocabularySize)
    line("  collected in ms", (System.nanoTime() - start) / 1_000_000)

    val known = byWord.filter { (w, n) -> n >= 2 && w.length in 5..20 && w.all { it.isLetter() } }.keys.sorted()
    line("words of 5 to 20 letters in 2 or more", known.size)
    val random = Random(1)
    val sample = known.shuffled(random).take(300)
    index.search(SearchQuery("warm up")).size

    suspend fun timed(words: List<String>, run: suspend (SearchQuery) -> Unit) = words.map { w ->
        start = System.nanoTime(); run(SearchQuery(w)); (System.nanoTime() - start) / 1e6
    }
    line("search, ms", spread(timed(sample) { index.search(it) }))
    line("offers for a right word, ms", spread(timed(sample) { index.offers(it) }))
    line("offers for a right word", spread(sample.map { index.offers(SearchQuery(it)).size }))

    var first = 0; var offered = 0; var silent = 0; var alreadyWord = 0
    val counts = mutableListOf<Int>()
    for (word in sample) {
        val typo = typo(word, random)
        if (index.search(SearchQuery(typo)).isNotEmpty()) { alreadyWord++; continue }
        val offers = index.offers(SearchQuery(typo)).map { it.word }
        counts += offers.size
        // An offer inside the word finds it as well.
        val at = offers.indexOfFirst { it in word }
        if (at == 0) first++
        if (at >= 0) offered++
        if (offers.isEmpty()) silent++
    }
    val asked = sample.size - alreadyWord
    line("one mistake per word, asked", asked)
    line("  the right word offered first", "%.0f %%".format(100.0 * first / asked))
    line("  offered at all", "%.0f %%".format(100.0 * offered / asked))
    line("  nothing offered", "%.0f %%".format(100.0 * silent / asked))
    line("  offers", spread(counts))
    byWord.clear()
    lengths.clear()
    System.gc()
    line("memory in MB", Runtime.getRuntime().run { (totalMemory() - freeMemory()) / 1_000_000 })
    println(index.size)
}

private fun typo(word: String, random: Random): String {
    val i = random.nextInt(1, word.length - 1)
    return when (random.nextInt(4)) {
        0 -> word.removeRange(i, i + 1)
        1 -> word.substring(0, i) + word[i] + word.substring(i)
        2 -> word.substring(0, i) + word[i + 1] + word[i] + word.substring(i + 2)
        else -> word.replaceRange(i, i + 1, ('a' + random.nextInt(26)).toString())
    }
}
