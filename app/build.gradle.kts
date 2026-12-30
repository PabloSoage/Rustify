import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localProperties = Properties().apply {
    val propertiesFile = rootProject.file("local.properties")
    if (propertiesFile.exists()) {
        propertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.varuna.rustify"
    compileSdk {
        // 37.1: Compose 1.13 and Coil 3.7 declare it as their minimum compileSdk.
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.varuna.rustify"
        minSdk = 29
        targetSdk = 37
        versionName = "6.2.1b"
        val parsedVer = Regex("""(\d+)\.(\d+)(?:\.(\d+))?""").find(versionName ?: "")
        val computedVersionCode = parsedVer?.let {
            it.groupValues[1].toInt() * 10_000 + it.groupValues[2].toInt() * 100 +
                (it.groupValues[3].takeIf { p -> p.isNotEmpty() }?.toInt() ?: 0)
        } ?: 1
        versionCode = providers.gradleProperty("android.versionCode").orNull?.toIntOrNull() ?: computedVersionCode

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // E50 (B) — AppAuth requires this placeholder to merge its manifest; our own
        // RedirectUriReceiverActivity (tools:node="replace") uses an https App Link instead, so this
        // custom scheme is effectively unused but must be defined to satisfy the merge.
        manifestPlaceholders["appAuthRedirectScheme"] = "com.varuna.rustify"

        // Inject Google Drive OAuth credentials dynamically
        val defaultWebClientId = localProperties.getProperty("default_web_client_id", "")
        val driveAppauthClientId = localProperties.getProperty("drive_appauth_client_id", "")
        val driveAppauthClientSecret = localProperties.getProperty("drive_appauth_client_secret", "")

        resValue("string", "default_web_client_id", defaultWebClientId)
        resValue("string", "drive_appauth_client_id", driveAppauthClientId)
        resValue("string", "drive_appauth_client_secret", driveAppauthClientSecret)
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    bundle {
        language {
            @Suppress("UnstableApiUsage")
            enableSplit = false
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols.add("**/libytdlp.zip.so")
            keepDebugSymbols.add("**/libpython.zip.so")
            // trimPython's, not the library's own: the project's files come first.
            pickFirsts.add("**/libpython.zip.so")
            // cargo-ndk copies it beside the core, which has it inside already.
            excludes.add("**/librten.so")
        }
    }

    lint {
        disable += "MissingTranslation"
        disable += "OldTargetApi"
        disable += "IconDuplicates"
        abortOnError = false
    }

    buildTypes {
        debug {
            // Installs beside the release build instead of over it: a phone that has the real app,
            // signed with the release key, refuses a debug-signed APK with the same id, and wiping
            // that app to test is wiping someone's library. Things keyed by the package (the file
            // provider) follow it; the Drive sign-in redirect scheme stays the release one's.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // The release build — R8, shrunk resources — under its own id and the debug key, so it can
        // be measured on a phone that has the real app without touching it (`23` §5, against
        // Spotube). A debug build is no yardstick: unminified, debuggable, and slower to start.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".bench"
            versionNameSuffix = "-bench"
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        resValues = true
    }

    testOptions {
        unitTests {
            // The JVM unit tests reach code that logs — `AudioSourceChain` logs every provider
            // attempt, which is the line that says whether a backend was slow or hung. Without this
            // the stub `android.util.Log` throws, so the only testable code would be the code that
            // never logs, and the chain's own ordering rules would stay untested.
            isReturnDefaultValues = true
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add("src/main/jniLibs")
            // Rustify's own audio-only ffmpeg/ffprobe for yt-dlp, built by tools/ffmpeg/build.sh
            // and checked in (jniLibs above is the Rust core's build output, and is not).
            jniLibs.directories.add("src/main/ffmpeg")
            // The link with the watch, compiled into both apps.
            kotlin.directories.add("../wear/link/main")
        }
        getByName("debug") { kotlin.directories.add("../wear/link/debug") }
        getByName("release") { kotlin.directories.add("../wear/link/release") }
        maybeCreate("benchmark").kotlin.directories.add("../wear/link/release")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols.add("**/libpython.zip.so")
            excludes.add("**/librten.so")
        }
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    // Models, pure logic and NativeEngine, shared with the desktop app and iOS (docs 24/25). Same
    // packages as before the move, so no import in the app changed.
    implementation(project(":shared"))
    // The interface, shared with the desktop (docs serie-4.x/26).
    implementation(project(":sharedUi"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Home-screen widget (4.9).
    implementation(libs.androidx.glance.appwidget)
    // Glance alone would bring WorkManager 2.7.1, which crashes the minified build (see the catalog).
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // YouTubeDL Android (JunkFood02 Fork - actively maintained, yt-dlp)
    implementation(libs.youtubedl.android)
    // Its last release asks for versions of these with known vulnerabilities; they ship in the APK.
    constraints {
        implementation("com.fasterxml.jackson.core:jackson-databind:2.18.11")
        implementation("com.fasterxml.jackson.core:jackson-core:2.18.11")
        implementation("commons-io:commons-io:2.22.0")
        implementation("org.apache.commons:commons-compress:1.28.0")
        implementation("com.google.guava:guava:33.7.2-android")
    }
    // No FFmpeg AAR since 4.9: yt-dlp runs Rustify's own static audio-only build from
    // src/main/ffmpeg (tools/ffmpeg/build.sh) — 35.6 MB per ABI less in the APK.
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.profileinstaller)
    // E50 — Google Drive sync (AppData folder + REST v3).
    implementation(libs.play.services.auth)
    // The watch app's messages (watch/).
    implementation(libs.play.services.wearable)
    // E50 (B) — AppAuth browser/PKCE backend (cert-independent single client).
    implementation(libs.appauth)
    // A friend's QR code, seen by the camera and read by the core.
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.webkit)
    implementation(libs.okhttp)
    // E99 — open-source keyless map (travel playlist).
    implementation(libs.maplibre.android)
    // P — generated decoders for the engine's wire types (bridge/SpotifyModels.kt).
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.mlkit.genai.prompt)
    implementation(libs.reorderable)
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.language.id)
}

// --- YT-DLP'S PYTHON, WITHOUT WHAT NOTHING OPENS ---
//
// youtubedl-android's Python carries a static library of QuickJS (6 MB; the JavaScript engine yt-dlp
// runs is libqjs.so), Python's own tests, and the terminal and database libraries of an interactive
// one. Each phone keeps it twice: in the APK and unpacked. The entries that stay are copied as they
// are, still compressed, with the links and permissions java.util.zip would lose.
@CacheableTask
abstract class TrimPython : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val library: ConfigurableFileCollection
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val out: DirectoryProperty

    private val unused = listOf(
        "usr/lib/quickjs/",
        """usr/lib/lib(c\+\+_shared|n?cursesw?|tinfo|termcap|tic|formw?|menuw?|panelw?|readline|history|gdbm(_compat)?)\.so.*""",
        """usr/lib/python3\.\d+/lib-dynload/(_test\w*|_ctypes_test|_xxtestfuzz|xx\w+|_curses(_panel)?|readline|_g?dbm)\..*""",
        """usr/lib/python3\.\d+/(lib2to3|idlelib|tkinter|turtledemo|pydoc_data|curses|ensurepip|venv|test)/.*""",
        """usr/lib/python3\.\d+/(pydoc|doctest|turtle)\.py""",
        """.*\.(a|orig)""",
    ).map(::Regex)

    @TaskAction
    fun trim() {
        val aar = org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(library.singleFile).get()
        aar.use {
            abis.get().forEach { abi ->
                val whole = File(temporaryDir, "$abi.zip")
                aar.getInputStream(aar.getEntry("jni/$abi/libpython.zip.so")).use { from -> whole.outputStream().use(from::copyTo) }
                val slim = out.get().file("$abi/libpython.zip.so").asFile.apply { parentFile.mkdirs() }
                org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(whole).get().use { zip ->
                    org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(slim).use { to ->
                        zip.entriesInPhysicalOrder.asSequence()
                            .filter { entry -> unused.none { it.matches(entry.name) } }
                            .forEach { to.addRawArchiveEntry(it, zip.getRawInputStream(it)) }
                    }
                }
                whole.delete()
            }
        }
    }
}

val trimPython = tasks.register<TrimPython>("trimPython") {
    val youtubedl = libs.youtubedl.android.get()
    library.from(
        configurations.detachedConfiguration(dependencies.create("${youtubedl.module}:${youtubedl.version}@aar"))
            .apply { isTransitive = false }
    )
    abis.set(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
    out.set(layout.buildDirectory.dir("trimmed-python"))
}

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(trimPython, TrimPython::out) }
}

// --- RUST CORE INTEGRATION ---

// Target architectures: 64-bit phones, 32-bit ARM phones (4.7.1; yt-dlp and ffmpeg ship armeabi-v7a
// too) and x86_64 emulators/Chromebooks. 32-bit x86 is left out: no phone in use runs it.
val targets = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

// Detect the host operating system to invoke the correct executable file for Cargo
val isWindows = System.getProperty("os.name").lowercase().contains("windows")
val cargoExecutableName = if (isWindows) "cargo.exe" else "cargo"
val cargoHome = System.getenv("CARGO_HOME") ?: (System.getProperty("user.home") + "/.cargo")
val cargoPath = file("$cargoHome/bin/$cargoExecutableName")
val cargoCommand: String = if (cargoPath.exists()) cargoPath.absolutePath else cargoExecutableName

// Get the number of CPU cores for parallel compilation
val cpuCount = Runtime.getRuntime().availableProcessors()

// Dynamically register an individual Gradle 'Exec' task for each specified architecture
targets.forEach { target ->
    tasks.register<Exec>("buildRustCore_${target}") {
        group = "rust"
        description = "Compiles the Rust core_engine for $target architecture via cargo-ndk"
        workingDir = file("../core_engine")

        // Retrieve the NDK path from Android components
        val androidComponents = project.extensions.getByType<com.android.build.api.variant.ApplicationAndroidComponentsExtension>()
        val ndkDir = androidComponents.sdkComponents.ndkDirectory.get().asFile
        val sdkDir = androidComponents.sdkComponents.sdkDirectory.get().asFile

        // Bindgen and cargo-ndk on Windows often fail if the NDK path contains spaces (e.g., in the user profile).
        // To fix this universally, we create a Junction (symlink) in the build directory (which usually has no spaces).
        val isWindows = System.getProperty("os.name").lowercase().contains("windows")
        val noSpaceNdkDir = file("${project.layout.buildDirectory.get().asFile.absolutePath}/ndk_link")
        val needsJunction = isWindows && ndkDir.absolutePath.contains(" ")
        val effectiveNdkDir = if (needsJunction) noSpaceNdkDir else ndkDir

        // Set the environment variables required by cargo-ndk
        environment("ANDROID_NDK_HOME", effectiveNdkDir.absolutePath)
        environment("ANDROID_HOME", sdkDir.absolutePath)
        // One target directory per ABI. With the configuration cache Gradle already starts the three
        // tasks together, but cargo locks a shared target directory, so they used to queue behind
        // each other: ~60 s each after a one-file change (crate + fat LTO, mostly one thread), three
        // minutes in all on a 32-thread machine that sat idle.
        environment("CARGO_TARGET_DIR", file("../core_engine/target/ndk-$target").absolutePath)

        // Find libclang statically to avoid I/O during Gradle's configuration phase (supports Configuration Cache)
        val hostTag = if (isWindows) "windows-x86_64" else if (System.getProperty("os.name").lowercase().contains("mac")) "darwin-x86_64" else "linux-x86_64"
        val clangDir = if (isWindows) {
            file("${effectiveNdkDir.absolutePath}/toolchains/llvm/prebuilt/$hostTag/bin")
        } else {
            listOf("lib64", "lib")
                .map { file("${effectiveNdkDir.absolutePath}/toolchains/llvm/prebuilt/$hostTag/$it") }
                .firstOrNull { it.exists() }
                ?: file("${effectiveNdkDir.absolutePath}/toolchains/llvm/prebuilt/$hostTag/lib64")
        }

        environment("LIBCLANG_PATH", System.getenv("LIBCLANG_PATH")?.takeIf { it.isNotBlank() } ?: clangDir.absolutePath)
        if (isWindows) {
            // On Windows, libclang.dll depends on other DLLs in the same folder. We append it to PATH.
            val currentPath = System.getenv("PATH") ?: ""
            environment("PATH", "${clangDir.absolutePath};$currentPath")
        }

        doFirst {
            // Create the symlink right before the task executes (fully supports Configuration Cache)
            if (needsJunction && !noSpaceNdkDir.exists()) {
                noSpaceNdkDir.parentFile.mkdirs()
                Runtime.getRuntime().exec(arrayOf("cmd", "/c", "mklink", "/J", noSpaceNdkDir.absolutePath, ndkDir.absolutePath)).waitFor()
            }
        }

        inputs.dir("../core_engine/src")
        inputs.files("../core_engine/Cargo.toml", "../core_engine/Cargo.lock", "../core_engine/.cargo/config.toml")
        outputs.dir("src/main/jniLibs/$target")

        // Execute the cargo-ndk command with explicit job parallelism and specific architecture target
        commandLine(
            cargoCommand, "ndk",
            "-t", target,
            "-o", "../app/src/main/jniLibs",
            "build", "--release",
            "-j", cpuCount.toString() // Use all available CPU cores for compilation
        )
    }
}

// Orchestrator task that triggers the compilation of all defined Rust architectures in parallel
tasks.register("buildRustCoreAll") {
    group = "rust"
    description = "Compiles the Rust core_engine for all supported Android ABIs (in parallel)"

    // Each architecture task will run in parallel with others
    dependsOn(targets.map { "buildRustCore_${it}" })
}

// Hook into the Android build lifecycle to automate Rust compilation
// This intercepts the package generation phase right before Android merges the native JNI libraries
tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("JniLibFolders")) {
        dependsOn("buildRustCoreAll")
    }
}





