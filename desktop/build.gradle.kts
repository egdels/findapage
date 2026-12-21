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

val licenses = rootProject.layout.projectDirectory.dir("third_party_licenses")
val notices = tasks.register<Notices>("notices") {
    val overview = licenses.file("README.md").asFile
    texts.from(overview, licenses.asFileTree.files.filter { it != overview && it.name != "SHA256SUMS" }.sortedBy { it.invariantSeparatorsPath }, rootProject.file("LICENSE"))
    version = providers.gradleProperty("desktopVersion")
    base = rootProject.layout.projectDirectory
    folder = layout.buildDirectory.dir("notices")
}
sourceSets.main { resources.srcDir(notices) }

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
    // Built by the script, unseen by Gradle.
    inputs.files(ncnnFolder.file(ncnnName))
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
    from(licenses) { into("legal") }
    from(rootProject.file("LICENSE")) { into("legal") }
    into(layout.buildDirectory.dir("parts"))
}

/**
 * JavaFX brings its system libraries inside the .jar and would unpack them
 * into the user's home at the first start. As .jmod files they become a
 * fixed part of the app's Java instead.
 */
abstract class MakeJmods : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val jars: ConfigurableFileCollection

    @get:Input
    abstract val jdk: Property<String>

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @get:Inject
    abstract val programs: ExecOperations

    @TaskAction
    fun make() {
        files.delete { delete(folder) }
        folder.get().asFile.mkdirs()
        val libraries = listOf("*.dll", "*.so", "*.dylib")
        for (jar in jars) {
            val module = Regex("javafx-([a-z]+)-.*").matchEntire(jar.name)!!.groupValues[1]
            val parts = File(temporaryDir, module)
            files.sync {
                from(archives.zipTree(jar)) {
                    include(libraries)
                    // Files of Microsoft that Java has as well: two of a name cannot go into one Java.
                    exclude("api-ms-win-*.dll", "ucrtbase.dll", "msvcp140.dll", "vcruntime140.dll", "vcruntime140_1.dll")
                    into("libs")
                }
                from(archives.zipTree(jar)) {
                    exclude(libraries + "META-INF/**")
                    into("classes")
                }
                into(parts)
            }
            val command = mutableListOf("${jdk.get()}/bin/jmod", "create", "--class-path", "$parts/classes")
            if (File(parts, "libs").isDirectory) command += listOf("--libs", "$parts/libs")
            programs.exec { commandLine(command + "${folder.get()}/javafx.$module.jmod") }
        }
    }
}

val jdkHome = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath.asFile
val jmods = tasks.register<MakeJmods>("jmods") {
    jars.from(javafx)
    jdk = jdkHome.path
    folder = layout.buildDirectory.dir("jmods")
}
val desktopVersion = providers.gradleProperty("desktopVersion").get()
val processor = if (arm) "arm64" else "x86_64"
val icon = file("packaging/icon." + if (isMac) "icns" else if (isWindows) "ico" else "png").path

fun jpackage(name: String, type: String, folder: String, more: List<String> = emptyList()) = tasks.register<Exec>(name) {
    val out = layout.buildDirectory.dir(folder)
    inputs.files(parts, jmods)
    inputs.dir("packaging")
    outputs.dir(out)
    val before = out.get().asFile
    val windows = isWindows
    doFirst {
        // There files that may not be written cannot be deleted either.
        if (windows) before.walk().forEach { it.setWritable(true) }
        before.deleteRecursively()
    }
    commandLine(
        listOf(
            "$jdkHome/bin/jpackage", "--type", type, "--name", "FindAPage", "--app-version", desktopVersion, "--vendor", "Schliweb",
            "--description", "Finds words in scanned PDFs", "--icon", icon, "--dest", before.path,
            "--input", layout.buildDirectory.dir("parts").get().asFile.path, "--main-jar", tasks.jar.get().archiveFileName.get(), "--main-class", appMain,
            "--module-path", layout.buildDirectory.dir("jmods").get().asFile.path, "--add-modules", "javafx.controls,jdk.localedata",
            // bin/java stays: the PDF reader is started with it.
            "--jlink-options", "--strip-debug --no-man-pages --no-header-files --include-locales=en,de",
        ) + javaOptions("\$APPDIR", "/").flatMap { listOf("--java-options", it) } +
            (if (isMac) listOf("--mac-package-identifier", "de.schliweb.findapage.desktop") else emptyList()) + more,
    )
}

fun javaOptions(app: String, slash: String) = listOf(
    "--enable-native-access=javafx.graphics,ALL-UNNAMED", "-Dfindapage.pdfium=$app$slash$pdfiumName",
    "-Dfindapage.ncnn.library=$app$slash$ncnnName", "-Dfindapage.models=$app${slash}paddleocr", "-Xmx1g",
)

/** The app with a small Java of its own, as a folder (macOS: an .app). */
val appImage = jpackage("appImage", "app-image", "image")

/** .dmg, .msi (needs the WiX Toolset) or .deb (needs fakeroot). */
jpackage(
    "installer", if (isMac) "dmg" else if (isWindows) "msi" else "deb", "installer",
    when {
        isMac -> emptyList()
        // The same for every version, so that a new one replaces the old one.
        isWindows -> listOf("--win-upgrade-uuid", "5E0B7C0E-8D0B-4B57-9C43-6B7B7E2A41D6", "--win-menu", "--win-menu-group", "Schliweb", "--win-per-user-install")
        else -> listOf(
            "--resource-dir", file("packaging/linux").path, "--license-file", rootProject.file("LICENSE").path,
            "--linux-package-name", "findapage", "--linux-shortcut", "--linux-app-category", "utils", "--linux-menu-group", "Office",
        )
    },
)

/** Nothing to install: unpack it anywhere and start it. */
if (isWindows) {
    // Where FindAPage.exe may not be started, its Java can be started by hand.
    val bat = tasks.register("portableBat") {
        val out = layout.buildDirectory.file("portableBat/FindAPage.bat")
        val line = "start \"\" \"%~dp0runtime\\bin\\javaw.exe\" --add-modules javafx.controls " +
            javaOptions("%~dp0app", "\\").joinToString(" ") { "\"$it\"" } + " -cp \"%~dp0app\\*\" $appMain"
        inputs.property("line", line)
        outputs.file(out)
        doLast { out.get().asFile.writeText("@echo off\r\nrem Starts FindAPage with the Java that comes with it.\r\n$line\r\n") }
    }
    tasks.register<Zip>("portable") {
        from(appImage)
        from(bat) { into("FindAPage") }
        archiveFileName = "FindAPage-$desktopVersion-windows-$processor.zip"
        destinationDirectory = layout.buildDirectory.dir("portable")
    }
} else if (!isMac) {
    tasks.register<Tar>("portable") {
        from(appImage)
        from("packaging/portable") { into("FindAPage") }
        // Else the programs inside cannot be started.
        useFileSystemPermissions()
        compression = Compression.GZIP
        archiveFileName = "FindAPage-$desktopVersion-linux-$processor.tar.gz"
        destinationDirectory = layout.buildDirectory.dir("portable")
    }
}
