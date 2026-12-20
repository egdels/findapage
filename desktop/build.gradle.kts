// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

import java.net.URI
import java.security.MessageDigest

// The app for computers: JavaFX, and PDFium in a process of its own.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val system = System.getProperty("os.name").lowercase()
val isMac = "mac" in system
val isWindows = "win" in system && !isMac
val arm = System.getProperty("os.arch") in listOf("aarch64", "arm64")
val javafxPlatform = (if (isMac) "mac" else if (isWindows) "win" else "linux") + if (arm) "-aarch64" else ""

kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors.set(true) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    for (module in listOf("base", "graphics", "controls")) {
        implementation("org.openjfx:javafx-$module:${libs.versions.javafx.get()}:$javafxPlatform@jar")
    }
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}

/** PDFium without JavaScript, one fixed version, checked before it is unpacked. */
abstract class FetchPdfium : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val platform: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun fetch() {
        val archive = File(temporaryDir, "pdfium.tgz")
        URI("https://github.com/bblanchon/pdfium-binaries/releases/download/chromium%2F${version.get()}/pdfium-${platform.get()}.tgz")
            .toURL().openStream().use { from -> archive.outputStream().use { from.copyTo(it) } }
        val found = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        if (found != sha256.get()) throw GradleException("pdfium.tgz is not the expected file: $found")
        files.sync {
            from(archives.tarTree(archive)) { include("lib/*.dylib", "lib/*.so", "bin/*.dll") }
            eachFile { path = name }
            includeEmptyDirs = false
            into(folder)
        }
    }
}

val pdfiumPlatform = (if (isMac) "mac" else if (isWindows) "win" else "linux") + if (arm) "-arm64" else "-x64"
val fetchPdfium = tasks.register<FetchPdfium>("fetchPdfium") {
    version = "8206"
    platform = pdfiumPlatform
    sha256 = mapOf(
        "mac-arm64" to "ff8b91a67548f723170700a4b6ca68d4facf40c12996b503f33b7a8b440fbc45",
        "mac-x64" to "db2e919b147fb3135ee7a8c4ee6266facf0639c29c15f4b057b13d57a0101122",
        "linux-x64" to "d9a0530e58ba813240eb699ad47c1c699e4dd6f967941b4a76ca1e9e61f38d89",
        "linux-arm64" to "f45c3e58b3d1a478533ac19fd8a508e19c6bb847a98de6b320c0e51b14628971",
        "win-x64" to "6b24b1d1247e2471ef90042546ec8500bffc3d6948b03c367bc148e87dd45489",
    ).getValue(pdfiumPlatform)
    folder = layout.buildDirectory.dir("pdfium")
}
val pdfiumName = if (isMac) "libpdfium.dylib" else if (isWindows) "pdfium.dll" else "libpdfium.so"
val pdfium = layout.buildDirectory.file("pdfium/$pdfiumName").get().asFile.path

val ncnnFolder = layout.projectDirectory.dir("native/$pdfiumPlatform")
val ncnnName = if (isMac) "libfindapage_ncnn.dylib" else if (isWindows) "findapage_ncnn.dll" else "libfindapage_ncnn.so"
val models = rootProject.layout.projectDirectory.dir("app/src/main/assets/paddleocr")

/** The text recognition is built by a script, from the layers the models need. */
val checkNcnn = tasks.register("checkNcnn") {
    val layers = rootProject.layout.projectDirectory.file("native/layers.config").asFile
    val stamp = ncnnFolder.file("ncnn.stamp").asFile
    doLast {
        val lines = layers.readLines().map { it.trimEnd() }.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        val want = MessageDigest.getInstance("SHA-256").digest(lines.joinToString("") { "$it " }.toByteArray()).joinToString("") { "%02x".format(it) }
        if (want != stamp.takeIf { it.exists() }?.readText()?.trim()) {
            throw GradleException("libfindapage_ncnn is not built from the current native/layers.config: run scripts/build_ncnn.sh desktop")
        }
    }
}
val properties = mapOf(
    "findapage.pdfium" to pdfium,
    "findapage.ncnn.library" to ncnnFolder.file(ncnnName).asFile.path,
    "findapage.models" to models.asFile.path,
)

val javafx = configurations.runtimeClasspath.map { all -> all.filter { it.name.startsWith("javafx-") } }
val others = configurations.runtimeClasspath.map { all -> all.filter { !it.name.startsWith("javafx-") } }
val appMain = "de.schliweb.findapage.desktop.MainKt"
val javafxOptions = listOf("--add-modules", "javafx.controls", "--enable-native-access=javafx.graphics,ALL-UNNAMED")

tasks.register<JavaExec>("run") {
    dependsOn(fetchPdfium, checkNcnn)
    mainClass = appMain
    classpath = sourceSets.main.get().output + files(others)
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    jvmArgumentProviders.add(ModulePath(files(javafx)))
    jvmArgs(javafxOptions)
    systemProperties(properties)
    providers.gradleProperty("data").orNull?.let { jvmArgs("-Dfindapage.data=$it") }
}

class ModulePath(@get:Classpath val jars: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("--module-path", jars.asPath)
}

tasks.test {
    useJUnit()
    dependsOn(fetchPdfium, checkNcnn)
    systemProperties(properties)
    // -Ptrial=FOLDER walks through the window, unseen, and puts pictures there.
    providers.gradleProperty("trial").orNull?.let {
        systemProperty("trial", it)
        outputs.upToDateWhen { false }
    }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

/** Everything the app consists of, for jpackage. */
val parts = tasks.register<Sync>("parts") {
    dependsOn(checkNcnn)
    from(tasks.jar, others, fetchPdfium)
    from(ncnnFolder) { include(ncnnName) }
    from(models) { into("paddleocr") }
    into(layout.buildDirectory.dir("parts"))
}

/** The app with a small Java of its own, as a folder (macOS: an .app). */
tasks.register<Exec>("appImage") {
    val out = layout.buildDirectory.dir("image")
    inputs.files(parts, javafx)
    inputs.dir("packaging")
    outputs.dir(out)
    val jdk = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath.asFile
    val before = out.get().asFile
    doFirst { before.deleteRecursively() }
    val arguments = mutableListOf(
        "$jdk/bin/jpackage", "--type", "app-image", "--name", "FindAPage",
        "--app-version", providers.gradleProperty("desktopVersion").get(), "--vendor", "Schliweb", "--dest", before.path,
        "--input", layout.buildDirectory.dir("parts").get().asFile.path, "--main-jar", tasks.jar.get().archiveFileName.get(), "--main-class", appMain,
        "--module-path", files(javafx).asPath, "--add-modules", "javafx.controls,jdk.localedata",
        // bin/java stays: the PDF reader is started with it.
        "--jlink-options", "--strip-debug --no-man-pages --no-header-files --include-locales=en,de",
        "--java-options", "--enable-native-access=javafx.graphics,ALL-UNNAMED", "--java-options", "-Dfindapage.pdfium=\$APPDIR/$pdfiumName",
        "--java-options", "-Dfindapage.ncnn.library=\$APPDIR/$ncnnName", "--java-options", "-Dfindapage.models=\$APPDIR/paddleocr",
        "--java-options", "-Xmx1g",
    )
    if (isMac) arguments += listOf("--mac-package-identifier", "de.schliweb.findapage.desktop", "--icon", file("packaging/icon.icns").path)
    commandLine(arguments)
}
