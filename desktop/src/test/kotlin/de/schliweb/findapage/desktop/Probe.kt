// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path

/** Tries what the PDF process must not be able to do. */
fun main(arguments: Array<String>) {
    fun can(what: () -> Unit) = if (runCatching(what).isSuccess) "yes" else "no"
    val (file, other) = arguments.takeLast(3).map { Path.of(it) }
    if (System.getProperty("os.name") == "Linux") LinuxSandbox.enter(readable(arguments[0]))
    print("read " + can { Files.readString(file) })
    print(", write " + can { Files.writeString(other, "x") })
    print(", net " + can { Socket().use { it.connect(InetSocketAddress("127.0.0.1", arguments.last().toInt()), 2000) } })
    print(", delete " + can { Files.delete(file) })
    print(", run " + can { ProcessBuilder(if (File.separatorChar == '/') "/bin/ls" else "C:\\Windows\\System32\\whoami.exe").start().waitFor() })
}
