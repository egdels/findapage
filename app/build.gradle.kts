// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// versionCode derived from the version in gradle.properties:
// "1.0.0" -> 10000, "1.2.3" -> 10203.
val appVersion = providers.gradleProperty("appVersion").get()
val versionParts = appVersion.split('.').map { it.toInt() }

android {
    namespace = "de.schliweb.findapage"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.schliweb.findapage"
        // The system reads the text of a PDF itself from Android 15 on.
        minSdk = 35
        targetSdk = 37
        versionCode = versionParts[0] * 10000 + versionParts[1] * 100 + versionParts[2]
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // The release build with the debug key and measurements in the
        // log: times of a debuggable build say nothing.
        create("trial") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        disable += setOf("UseKtx", "ObsoleteSdkInt")
    }
}

// The libraries in src/main/jniLibs are stamped by scripts/build_ncnn.sh with
// the list of layers they were built with. With one missing the app would
// crash while loading a model, so a stale or missing stamp fails the build.
val checkNcnn = tasks.register("checkNcnn") {
    val layers = rootProject.layout.projectDirectory.file("native/layers.config").asFile
    val stamp = layout.projectDirectory.file("libs/ncnn.stamp").asFile
    doLast {
        val lines = layers.readLines().map { it.trimEnd() }.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        val text = lines.joinToString("") { "$it " }
        val want = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        if (want != stamp.takeIf { it.exists() }?.readText()?.trim()) {
            throw GradleException("libfindapage_ncnn is not built from the current native/layers.config: run scripts/build_ncnn.sh")
        }
    }
}
tasks.named("preBuild") { dependsOn(checkNcnn) }

/** The licence texts in one file, for "Licenses" in the app. */
abstract class Notices : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val texts: ConfigurableFileCollection

    @get:Input
    abstract val version: Property<String>

    @get:Internal
    abstract val base: DirectoryProperty

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @TaskAction
    fun make() {
        val root = base.get().asFile
        val heading = "FindAPage ${version.get()}\nCopyright (C) 2026 Christian Kierdorf\n\n" +
            "Free software under the GNU General Public License, version 3 or later, without any warranty. " +
            "The source: https://github.com/egdels/findapage\n\nBelow: what FindAPage contains of others and their licences, then the GPL.\n"
        val text = texts.joinToString("", heading) { "\n\n==== ${it.relativeTo(root).invariantSeparatorsPath} ====\n\n" + it.readText().trim() + "\n" }
        folder.file("licenses.txt").get().asFile.writeText(text)
    }
}

val notices = tasks.register<Notices>("notices") {
    val licenses = rootProject.layout.projectDirectory.dir("third_party_licenses")
    texts.from(listOf("README.md", "Apache-2.0.txt", "ncnn/LICENSE.txt", "paddleocr/README.md").map(licenses::file), rootProject.file("LICENSE"))
    version = appVersion
    base = rootProject.layout.projectDirectory
    folder = layout.buildDirectory.dir("notices")
}
androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(notices, Notices::folder) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // The one that comes with it does not run on the newest Android.
    androidTestImplementation(libs.espresso.core)
}
