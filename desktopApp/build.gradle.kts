// Rustify for Windows, Linux and macOS (docs 24 §2–§5, 25).
//
// Compose Multiplatform on a JVM, over the same core as the APK through the same JNI bridges, with
// the core's own audio engine (`desktop-audio`) instead of Media3. Opt-in from settings.gradle.kts:
//
//   ./gradlew -Prustify.desktop=true :desktopApp:run
//   ./gradlew -Prustify.desktop=true :desktopApp:packageDistributionForCurrentOS
//
// Packages, one host per format (jpackage cannot cross-build): Windows → .msi and .exe, Linux → .deb,
// .rpm and AppImage, macOS → .dmg. Each carries the core and the sign-in window (desktopApp/login)
// built for the host it was made on.

import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    jvm()

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":shared"))
            implementation(project(":sharedUi"))
            // Since Compose Multiplatform 1.13 these carry the native binaries of every desktop OS
            // (packaging drops the others), so `compose.desktop.currentOs` is no longer needed.
            implementation(libs.compose.ui)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            // The player's icons (skip, pause, repeat...): the same Material set the phone draws.
            implementation(libs.compose.material.icons.extended)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// --- THE ICONS IT DRAWS, NOT ALL OF THEM ---------------------------------------------------------
//
// Material's extended set is 11,000 icons in 38 MB, a third of every package, and Rustify draws under a
// hundred. The phone's R8 drops the rest by itself; here the library is rewritten with the icons the
// project's own classes name, and takes the whole one's place when the app runs or is packaged.
@CacheableTask
abstract class TrimIcons : DefaultTask() {
    @get:InputFiles @get:Classpath abstract val library: ConfigurableFileCollection
    @get:InputFiles @get:Classpath abstract val users: ConfigurableFileCollection
    @get:OutputFile abstract val out: RegularFileProperty

    @TaskAction
    fun trim() {
        val icon = Regex("androidx/compose/material/icons/[a-z]+/(?:[a-z]+/)?\\w+Kt")
        val used = HashSet<String>()
        fun read(classFile: ByteArray) = icon.findAll(String(classFile, Charsets.ISO_8859_1)).forEach { used += it.value + ".class" }
        users.files.forEach { file ->
            if (file.isDirectory) file.walk().filter { it.extension == "class" }.forEach { read(it.readBytes()) }
            else if (file.exists()) ZipFile(file).use { jar ->
                jar.entries().asSequence().filter { it.name.endsWith(".class") }.forEach { read(jar.getInputStream(it).readBytes()) }
            }
        }
        val written = HashSet<String>()
        ZipOutputStream(out.get().asFile.outputStream()).use { to ->
            library.files.forEach { file ->
                ZipFile(file).use { jar ->
                    jar.entries().asSequence().filter { it.name.endsWith(".class") }.forEach { entry ->
                        if (icon.matches(entry.name.removeSuffix(".class")) && entry.name !in used) return@forEach
                        if (!written.add(entry.name)) return@forEach
                        to.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                        jar.getInputStream(entry).use { it.copyTo(to) }
                        to.closeEntry()
                    }
                }
            }
        }
        // One missing is a window with nothing in it, and only when it opens.
        val missing = used + "androidx/compose/material/icons/Icons.class" - written
        check(used.isNotEmpty() && missing.isEmpty()) { "Icons the app draws and the package would lack: $missing" }
        logger.lifecycle("${used.size} icons kept")
    }
}

val iconsLibrary = libs.compose.material.icons.extended.get()
val trimIcons = tasks.register<TrimIcons>("trimIcons") {
    library.from(
        configurations.detachedConfiguration(
            // The common ones, and what they all stand on, are in -core.
            *listOf(iconsLibrary.name, iconsLibrary.name.replace("-extended", "-core")).map {
                dependencies.create("${iconsLibrary.group}:$it-desktop:${iconsLibrary.version}")
            }.toTypedArray()
        ).apply { isTransitive = false }
    )
    users.from(kotlin.jvm().compilations["main"].output.classesDirs)
    users.from(configurations.named("jvmCompileClasspath").map { classpath ->
        classpath.incoming.artifactView { componentFilter { it is ProjectComponentIdentifier } }.files
    })
    out.set(layout.buildDirectory.file("icons/material-icons-used.jar"))
}
configurations.named("jvmRuntimeClasspath") {
    exclude(group = iconsLibrary.group, module = iconsLibrary.name)
    exclude(group = iconsLibrary.group, module = "${iconsLibrary.name}-desktop")
}
dependencies { "jvmMainRuntimeOnly"(files(trimIcons)) }

// --- THE CORE, BUILT FOR THIS HOST ---------------------------------------------------------------
//
// cargo with `desktop-audio` into its own target directory (the Android ABIs keep theirs), then the
// library is copied where Compose puts per-OS resources: `<root>/<os>-<arch>/`. At run time the app
// finds it through the `compose.application.resources.dir` property (desktop/CoreLoader.kt).

val hostOs: String = System.getProperty("os.name").lowercase().let {
    when {
        it.contains("win") -> "windows"
        it.contains("mac") -> "macos"
        else -> "linux"
    }
}
val hostArch: String = System.getProperty("os.arch").lowercase().let {
    if (it == "aarch64" || it == "arm64") "arm64" else "x64"
}
val coreLibraryName: String = when (hostOs) {
    "windows" -> "core_engine.dll"
    "macos" -> "libcore_engine.dylib"
    else -> "libcore_engine.so"
}
// The app's versionName ("5.0.0b") as jpackage accepts it ("5.0.0"). Read from app/build.gradle.kts
// rather than repeated here, where it was once written by hand and stayed behind.
val appPackageVersion: String = run {
    val appBuild = rootProject.file("app/build.gradle.kts").readText()
    val name = Regex("""versionName\s*=\s*"([^"]+)"""").find(appBuild)?.groupValues?.get(1)
    name?.let { Regex("""^\d+\.\d+\.\d+""").find(it)?.value }
        ?: error("app/build.gradle.kts has no versionName of the form MAJOR.MINOR.PATCH…")
}

val coreTargetDir = rootProject.file("core_engine/target/desktop")
val cargoCommand: String = run {
    val exe = if (hostOs == "windows") "cargo.exe" else "cargo"
    val home = System.getenv("CARGO_HOME") ?: (System.getProperty("user.home") + "/.cargo")
    val installed = file("$home/bin/$exe")
    if (installed.exists()) installed.absolutePath else exe
}

val buildRustCoreDesktop = tasks.register<Exec>("buildRustCoreDesktop") {
    group = "rust"
    description = "Builds core_engine for this host with the desktop audio engine and media controls"
    workingDir = rootProject.file("core_engine")
    environment("CARGO_TARGET_DIR", coreTargetDir.absolutePath)
    commandLine(cargoCommand, "build", "--release", "--lib", "--features", "desktop-audio,media-controls,secure-store,window-style,hotkeys")
    inputs.dir(rootProject.file("core_engine/src"))
    inputs.file(rootProject.file("core_engine/Cargo.toml"))
    outputs.file(File(coreTargetDir, "release/$coreLibraryName"))
}

// --- THE SIGN-IN WINDOW, BUILT FOR THIS HOST -----------------------------------------------------
//
// rustify-login (desktopApp/login): the Spotify login page in the system's own webview, in a process
// of its own, answering the `sp_dc` cookie on standard output (DesktopAppShell.SignIn). It ships next
// to the core, in the same per-OS resources. A failed cargo build fails the desktop build; only
// `-Prustify.loginHelper=false` leaves it out, and then the app offers the pasted cookie alone.
// On Linux it builds against libwebkit2gtk-4.1-dev and libgtk-3-dev.

val loginHelperEnabled: Boolean =
    providers.gradleProperty("rustify.loginHelper").map { it.toBoolean() }.getOrElse(true)
val loginHelperName: String = if (hostOs == "windows") "rustify-login.exe" else "rustify-login"
val loginTargetDir: File = layout.buildDirectory.dir("login-target").get().asFile

val buildLoginHelper = tasks.register<Exec>("buildLoginHelper") {
    group = "rust"
    description = "Builds rustify-login, the Spotify sign-in window over the system's webview"
    enabled = loginHelperEnabled
    workingDir = project.file("login")
    environment("CARGO_TARGET_DIR", loginTargetDir.absolutePath)
    commandLine(cargoCommand, "build", "--release")
    inputs.dir(project.file("login/src"))
    inputs.file(project.file("login/Cargo.toml"))
    outputs.file(File(loginTargetDir, "release/$loginHelperName"))
}

val coreResources = layout.buildDirectory.dir("core-resources")

val copyRustCoreDesktop = tasks.register<Copy>("copyRustCoreDesktop") {
    group = "rust"
    dependsOn(buildRustCoreDesktop)
    from(File(coreTargetDir, "release/$coreLibraryName"))
    if (loginHelperEnabled) {
        dependsOn(buildLoginHelper)
        // Executable whatever the copy started from; the app also checks before running it.
        from(File(loginTargetDir, "release/$loginHelperName")) {
            filePermissions { unix("rwxr-xr-x") }
        }
    }
    into(coreResources.map { it.dir("$hostOs-$hostArch") })
}

// The Java that goes in the package, when it is not the one that builds: 25 on Linux and macOS, whose archive of the app's
// classes still holds after the folder moves (tools/desktop/class-archive.sh). Windows stays on 21: with no screen (a remote
// session left open) 25 and 27 cannot make a window, and there the archive writes itself.
val shippedJdk: String? = System.getenv("RUSTIFY_RUNTIME_JDK")?.ifBlank { null }

// Newer Javas warn when a library loads native code nobody allowed. An archive is only used with the options it was written with.
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

compose.desktop {
    application {
        shippedJdk?.let {
            javaHome = it
            jvmArgs(nativeAccess)
        }
        mainClass = "com.varuna.rustify.desktop.MainKt"
        // Java's own choice for a PC is a server's: a heap that starts at 1/64 of the machine's memory
        // and a collector with a thread per core. Measured on a 32-thread PC with 64 GB (docs 37): 990 MB
        // taken by an app that keeps under 100 MB of objects, 399 with these and the archive below.
        // Only the JVM's quick compiler: a frame of a scrolling list takes the same (0.96 ms against 0.89),
        // and compiling everything a second time cost two to four times the processor while the app warmed up.
        // Java's own 2D is not what draws here, and on Windows it opened a second graphics driver (45 MB). Of what
        // Skia keeps on the card, 96 MB instead of 256; and a ceiling, as Java's own is a quarter of the PC.
        jvmArgs(
            "-XX:+UseSerialGC", "-Xms48m", "-Xmx1g", "-XX:TieredStopAtLevel=1", "-XX:MinHeapFreeRatio=15", "-XX:MaxHeapFreeRatio=30",
            "-Dsun.java2d.d3d=false", "-Dskiko.gpu.resourceCacheLimit=${96 * 1024 * 1024}",
        )
        // The app's own classes, read once: written by Java when Rustify is first closed, and again after an update.
        // 22 MB less and a second of processor less at every start. Only where the app's folder is the user's to
        // write, which an installed one on Linux is not, and a Mac's is signed.
        if (hostOs == "windows") jvmArgs("-XX:+AutoCreateSharedArchive", "-XX:SharedArchiveFile=\$APPDIR/rustify.jsa")

        nativeDistributions {
            // Per host, because jpackage only builds for the system it runs on, and because asking a
            // Mac for AppImage too makes packageDmg read packageAppImage's output undeclared (CI).
            when (hostOs) {
                "windows" -> targetFormats(TargetFormat.Msi, TargetFormat.Exe)
                "macos" -> targetFormats(TargetFormat.Dmg)
                // No TargetFormat.AppImage: since Compose 1.13 packageAppImage writes over the folder
                // createDistributable makes, without the app's resources, and every Linux package of
                // 5.8.1 to 5.8.3 left without the core (#4). The .AppImage file never needed it:
                // tools/desktop/make-appimage.sh wraps createDistributable's folder.
                else -> targetFormats(TargetFormat.Deb, TargetFormat.Rpm)
            }
            packageName = "Rustify"
            // jpackage wants MAJOR.MINOR.PATCH with numbers only (an MSI refuses "5.0.0b"): the
            // app's versionName without the beta letter, read from the app's build so the desktop's
            // version (and so its update check) moves with every release instead of being pinned.
            packageVersion = appPackageVersion
            description = "Music player over your Spotify library, with the audio from a backend you choose"
            vendor = "Pablo Soage Rodas"
            copyright = "Copyright (C) 2026 Pablo Soage Rodas. GPL-3.0."
            licenseFile.set(rootProject.file("LICENSE"))
            appResourcesRootDir.set(coreResources)
            // What jlink keeps besides the modules Compose already needs: Preferences backs the
            // settings (PreferencesStore). Check with ./gradlew :desktopApp:suggestRuntimeModules.
            // java.net.http: the covers (ui/RemoteImage.kt) are fetched with the JDK's client.
            // jdk.httpserver: the loopback MCP endpoint for AI agents (DesktopMcp, docs serie-4.x/34).
            modules("java.prefs", "java.net.http", "jdk.httpserver")

            windows {
                menuGroup = "Rustify"
                // Fixed for ever: it is how an installed Rustify recognises a newer one as an upgrade.
                upgradeUuid = "2D8650AB-0888-4F10-BFCE-958AA45D56C9"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // The phone's launcher icon (app/src/main/res/playstore-icon.png), in each system's format.
                iconFile.set(project.file("icons/rustify.ico"))
                // rustify:// is not written by the MSI: this DSL has no URL schemes and jpackage only
                // associates file extensions. The app registers it for the user at first run, under
                // HKCU\Software\Classes\rustify (sharedUi's UrlScheme).
            }
            linux {
                packageName = "rustify"
                appCategory = "AudioVideo"
                shortcut = true
                iconFile.set(project.file("icons/rustify.png"))
                // Nor by the .deb/.rpm: jpackage's .desktop template has no MimeType and no %u, and the
                // resource folder that could replace it is cleared by Compose before each package. The
                // app adds its own hidden handler entry at first run (UrlScheme); the AppImage's entry
                // declares the scheme itself (tools/desktop/make-appimage.sh).
            }
            macOS {
                bundleID = "com.varuna.rustify.desktop"
                iconFile.set(project.file("icons/rustify.icns"))
                // Unsigned until there is an Apple developer account (docs 24 §5): Gatekeeper will ask.
                // rustify:// opens this app; the link arrives through Desktop.setOpenURIHandler
                // (sharedUi's DesktopLinks), not as an argument.
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSMicrophoneUsageDescription</key>
                        <string>Rustify listens to tell you what song is playing around you.</string>
                        <key>CFBundleURLTypes</key>
                        <array>
                            <dict>
                                <key>CFBundleURLName</key>
                                <string>com.varuna.rustify.desktop</string>
                                <key>CFBundleURLSchemes</key>
                                <array>
                                    <string>rustify</string>
                                </array>
                            </dict>
                        </array>
                    """.trimIndent()
                }
            }
        }
    }
}

// Every task that reads the app's resources needs the core (and, through the same copy, the sign-in
// window) in them first: `run`, the distributable and every package. Matched by name because Compose
// creates them after this script runs.
tasks.matching { it.name == "prepareAppResources" || it.name == "run" || it.name.startsWith("package") || it.name.startsWith("createDistributable") }
    .configureEach { dependsOn(copyRustCoreDesktop) }

// The JDK's own classes, already parsed, for the JVM to map at start: every JDK ships this archive and
// jlink leaves it out. The image has no `java` to write it with, so the JDK's is lent for the while.
tasks.matching { it.name == "createRuntimeImage" }.configureEach {
    val jdk = File(compose.desktop.application.javaHome)
    val image = layout.buildDirectory.dir("compose/tmp/main/runtime")
    val java = if (hostOs == "windows") "bin/java.exe" else "bin/java"
    val with = listOfNotNull(nativeAccess.takeIf { shippedJdk != null })
    // The JDK's classes compressed, 55 MB to 25 installed; the archive below holds the ones a start needs.
    (this as org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask).freeArgs.addAll("--compress", "zip-6")
    doLast {
        // What a C program links against to embed a JVM.
        image.get().file("lib/jvm.lib").asFile.delete()
        val lent = image.get().file(java).asFile
        check(!lent.exists()) { "The runtime image has a java of its own now: use it" }
        jdk.resolve(java).copyTo(lent)
        try {
            lent.setExecutable(true)
            val result = ProcessBuilder(listOf(lent.absolutePath) + with + "-Xshare:dump")
                .redirectErrorStream(true)
                .redirectOutput(File(temporaryDir, "cds.log"))
                .start().waitFor()
            check(result == 0) { "Could not write the class archive: ${File(temporaryDir, "cds.log")}" }
        } finally {
            lent.delete()
        }
    }
}

// jpackage converts JVM startup options using the Windows process code page.
// Set it before the JVM sees the classpath, including for the installer image.
if (hostOs == "windows") {
    val patchLauncher = rootProject.file("tools/desktop/windows-utf8.ps1")
    val launcher = layout.buildDirectory.file("compose/binaries/main/app/Rustify/Rustify.exe")
    tasks.matching { it.name == "createDistributable" }.configureEach {
        inputs.file(patchLauncher)
        doLast {
            val result = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", patchLauncher.absolutePath, launcher.get().asFile.absolutePath
            ).inheritIO().start().waitFor()
            check(result == 0) { "Failed to enable UTF-8 in the Windows launcher" }
        }
    }
}

if (shippedJdk != null) {
    val writeArchive = rootProject.file("tools/desktop/class-archive.sh")
    val folder = layout.buildDirectory.dir("compose/binaries/main/app")
    tasks.matching { it.name == "createDistributable" }.configureEach {
        inputs.file(writeArchive)
        doLast {
            val result = ProcessBuilder("bash", writeArchive.absolutePath, folder.get().asFile.absolutePath).inheritIO().start().waitFor()
            check(result == 0) { "Could not write the archive of the app's classes" }
        }
    }
    // dpkg and rpm keep the jars' date by SOURCE_DATE_EPOCH; a .dmg has to be told.
    val dates = rootProject.file("tools/desktop/dmg-dates.sh")
    val images = layout.buildDirectory.dir("compose/binaries/main/dmg")
    if (System.getenv("SOURCE_DATE_EPOCH") != null) tasks.matching { it.name == "packageDmg" }.configureEach {
        inputs.file(dates)
        doLast {
            images.get().asFile.listFiles { file -> file.extension == "dmg" }.orEmpty().forEach { dmg ->
                val result = ProcessBuilder("bash", dates.absolutePath, dmg.absolutePath).inheritIO().start().waitFor()
                check(result == 0) { "Could not date the files of $dmg" }
            }
        }
    }
}
