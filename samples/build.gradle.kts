// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

// Makes invented letters as PDFs for trying the app; not part of it.
// PdfWriter and GlyphlessFont are unchanged copies from MakeACopy
// (Apache-2.0), so the files are built like the ones it writes.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

application { mainClass = "de.schliweb.findapage.samples.MainKt" }

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
}

// swift samples/pdftext.swift FOLDER | samples/build/install/samples/bin/measure
tasks.register<CreateStartScripts>("measureScripts") {
    applicationName = "measure"
    mainClass = "de.schliweb.findapage.samples.MeasureKt"
    classpath = tasks.startScripts.get().classpath
    outputDir = layout.buildDirectory.dir("measureScripts").get().asFile
}

distributions.main { contents { from(tasks.named("measureScripts")) { into("bin") } } }
