// Rustify on a terminal, for Windows, Linux and macOS: the desktop's core, player and services, drawn with characters
// (docs serie-6.x/03 T). Opt-in with the desktop app, whose core it uses:
//
//   ./gradlew -Prustify.desktop=true :terminalApp:terminalPackage
//
// leaves in build/terminal/rustify-tui a folder with its own Java and a `rustify-tui` to run.

import org.apache.tools.ant.filters.ReplaceTokens

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
    jvm()

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":shared"))
            implementation(project(":sharedUi"))
            implementation(libs.mosaic.runtime)
            implementation(libs.mosaic.tty)
            implementation(libs.compose.components.resources)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.ktor.client.core)
            implementation(libs.coil.compose)
            implementation(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies { implementation(kotlin("test")) }
    }
}

val windows = System.getProperty("os.name").startsWith("Windows")
val home = layout.buildDirectory.dir("terminal/rustify-tui")
val version = Regex("""versionName\s*=\s*"([^"]+)"""").find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]
val java21 = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }

/** Java's own pieces, as few as it needs. */
abstract class TerminalRuntime @Inject constructor(private val exec: ExecOperations, private val files: FileSystemOperations) : DefaultTask() {
    @get:Input abstract val jdk: Property<String>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun link() {
        // jlink wants to make the folder itself.
        files.delete { delete(out) }
        exec.exec {
            commandLine(
                File(jdk.get(), "bin/jlink").path, "--output", out.get().asFile.path, "--compress", "zip-6",
                "--no-header-files", "--no-man-pages", "--strip-debug", "--generate-cds-archive", "--add-modules",
                "java.base,java.desktop,java.logging,java.management,java.net.http,java.prefs,java.sql,jdk.crypto.ec,jdk.httpserver,jdk.unsupported",
            )
        }
    }
}
val terminalRuntime = tasks.register<TerminalRuntime>("terminalRuntime") {
    jdk.set(java21.map { it.metadata.installationPath.asFile.path })
    out.set(home.map { it.dir("runtime") })
}

tasks.register<Sync>("terminalPackage") {
    group = "distribution"
    description = "The terminal Rustify for this system, in a folder"
    dependsOn(terminalRuntime, ":desktopApp:buildRustCoreDesktop")
    into(home)
    preserve { include("runtime/**") }
    into("lib") {
        from(tasks.named("jvmJar"), configurations.named("jvmRuntimeClasspath"))
        // JetBrains' `runtime-desktop-1.13.0.jar` is an empty one that points to Google's, of the same name.
        eachFile { if ("androidx." in file.path) name = "androidx-$name" }
        duplicatesStrategy = DuplicatesStrategy.FAIL
        // What draws a window: none is opened.
        exclude("skiko-awt-runtime-*", "material-icons-*")
    }
    into("core") {
        from(rootProject.file("core_engine/target/desktop/release")) { include("core_engine.dll", "libcore_engine.so", "libcore_engine.dylib") }
    }
    from("package") {
        filePermissions { unix("755") }
        filter<ReplaceTokens>("tokens" to mapOf("version" to version))
        if (windows) include("*.cmd") else exclude("*.cmd")
    }
    from(rootProject.file("LICENSE"))
}
