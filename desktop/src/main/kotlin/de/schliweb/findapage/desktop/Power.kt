// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Whether the computer runs on its battery. When it does not say so, it does not. */
fun onBattery(): Boolean {
    System.getProperty("findapage.battery")?.let { return it == "true" }
    return try {
        if (File("/usr/bin/pmset").canExecute()) {
            val process = ProcessBuilder("/usr/bin/pmset", "-g", "batt").redirectErrorStream(true).start()
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return false
            }
            "Battery Power" in process.inputStream.bufferedReader().readText()
        } else {
            val supplies = File("/sys/class/power_supply").listFiles().orEmpty()
            fun of(supply: File, name: String) = File(supply, name).takeIf { it.canRead() }?.readText()?.trim()
            supplies.any { of(it, "type") == "Battery" && of(it, "status") == "Discharging" && of(it, "scope") != "Device" }
        }
    } catch (_: IOException) {
        false
    }
}
