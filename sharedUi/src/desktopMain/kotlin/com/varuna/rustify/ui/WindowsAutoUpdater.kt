// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/WindowsAutoUpdater.kt
package com.varuna.rustify.ui

import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.update.UpdateVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Installs an update by itself on Windows, and opens Rustify again. A program cannot replace itself
 * while it runs, so a small script written here (nothing downloaded is ever run as a script) waits for
 * this process to end and then:
 *
 * - `.msi`: hands it to Windows Installer, which upgrades the installed copy or leaves it as it was.
 * - `-portable.zip`, for a portable copy: it is unpacked beside the folder and the two change places.
 *   `data` and `cache` move to the new one, and back if anything fails.
 *
 * A setup `.exe` is opened for the person to run, as before: its switches are not Windows Installer's.
 */
object WindowsAutoUpdater {
    private const val TAG = "WindowsAutoUpdater"
    private const val PREF_PENDING_TARGET = "update_pending_target_version"
    private const val PREF_PENDING_FROM = "update_pending_from_version"
    private const val ERROR_FILE = "last_update_error.txt"
    private const val HELPER_SCRIPT = "apply-update.ps1"

    sealed interface PostUpdateOutcome {
        data class Succeeded(val fromVersion: String, val toVersion: String) : PostUpdateOutcome
        data class Failed(val targetVersion: String, val detail: String) : PostUpdateOutcome
    }

    fun isWindows(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
        osName.lowercase().contains("win")

    /** What a portable copy keeps beside its program, and an update must not lose. */
    private val KEPT = listOf("data", "cache")

    /**
     * Where the package and the script wait. Not in a portable copy's own folder: Windows does not move
     * a folder that a running program works in.
     */
    fun updatesDir(): File =
        (if (AppDirs.portable) File(System.getProperty("java.io.tmpdir"), "rustify-update") else File(AppDirs.cache, "updates")).apply { mkdirs() }

    /** True when this verified package can be applied automatically on Windows. */
    fun canAutoInstall(
        file: File,
        osName: String = System.getProperty("os.name").orEmpty(),
        launcherPath: String? = System.getProperty("jpackage.app-path"),
        portableRoot: File? = AppDirs.portableRoot,
    ): Boolean {
        if (!isWindows(osName) || launcherPath.isNullOrBlank()) return false
        val name = file.name.lowercase()
        return name.endsWith(".msi") ||
            (name.endsWith("-portable.zip") && portableRoot != null)
    }

    /**
     * Checks whether a previous auto-update attempt succeeded or rolled back / failed, then clears
     * the pending markers so the notification is shown once.
     */
    fun consumePostUpdateOutcome(
        installedVersion: String,
        prefs: KeyValueStore,
        updatesFolder: File = updatesDir(),
    ): PostUpdateOutcome? {
        val target = prefs.getString(PREF_PENDING_TARGET)?.takeIf { it.isNotBlank() } ?: return null
        val from = prefs.getString(PREF_PENDING_FROM).orEmpty()
        prefs.remove(PREF_PENDING_TARGET)
        prefs.remove(PREF_PENDING_FROM)

        val errFile = File(updatesFolder, ERROR_FILE)
        val recordedError = errFile.takeIf { it.isFile }?.runCatching { readText().trim() }?.getOrNull()
        runCatching { errFile.delete() }

        val targetParsed = UpdateVersion.parse(target)
        val installedParsed = UpdateVersion.parse(installedVersion)
        val reachedTarget = targetParsed != null && installedParsed != null && installedParsed >= targetParsed
        return when {
            reachedTarget -> PostUpdateOutcome.Succeeded(fromVersion = from, toVersion = installedVersion)
            !recordedError.isNullOrBlank() -> PostUpdateOutcome.Failed(targetVersion = target, detail = recordedError)
            else -> PostUpdateOutcome.Failed(targetVersion = target, detail = "Update did not complete (installed: $installedVersion)")
        }
    }

    /**
     * Stages the update, spawns the detached Windows updater helper, and triggers a clean app exit
     * via [onQuit] so the single-instance lock and executable handle are released before install.
     */
    suspend fun launchAutoInstall(
        verifiedFile: File,
        targetVersion: String,
        installedVersion: String,
        prefs: KeyValueStore,
        onQuit: () -> Unit,
    ) = withContext(Dispatchers.IO) {
        val updatesFolder = updatesDir()
        val canonicalUpdates = updatesFolder.canonicalFile
        val canonicalFile = verifiedFile.canonicalFile
        if (!canonicalFile.isFile || !canonicalFile.path.startsWith(canonicalUpdates.path + File.separator)) {
            throw IOException("Refused to install update outside verified cache folder")
        }
        val launcher = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }
            ?: throw IOException("Cannot locate Rustify launcher path")
        val pid = ProcessHandle.current().pid()
        val errorFile = File(updatesFolder, ERROR_FILE).apply { delete() }
        val logFile = File(updatesFolder, "install.log")
        val scriptFile = File(updatesFolder, HELPER_SCRIPT)

        val script = when {
            canonicalFile.name.endsWith(".msi", ignoreCase = true) ->
                buildMsiScript(pid, canonicalFile, launcher, logFile, errorFile)
            canonicalFile.name.endsWith("-portable.zip", ignoreCase = true) -> {
                val root = AppDirs.portableRoot ?: throw IOException("Portable root not found")
                val staging = File(root.parentFile, "${root.name}.update-staging")
                extractZipSafely(canonicalFile, staging)
                val extractedRoot = resolvePortablePayloadDir(staging)
                buildPortableSwapScript(pid, root, extractedRoot, staging, launcher, errorFile)
            }
            else -> throw IOException("Unsupported Windows update package: ${canonicalFile.name}")
        }

        // With its mark: Windows PowerShell reads a file without one in the system's old code page, and
        // a user called José would have no such folder.
        scriptFile.writeText("\uFEFF" + script, Charsets.UTF_8)
        prefs.putString(PREF_PENDING_TARGET, targetVersion)
        prefs.putString(PREF_PENDING_FROM, installedVersion)

        val ps = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
            .takeIf { it.isFile }?.absolutePath ?: "powershell.exe"
        ProcessBuilder(
            ps,
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-WindowStyle", "Hidden",
            "-File", scriptFile.absolutePath,
        )
            .directory(updatesFolder)
            .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

        Log.i(TAG, "Launched detached Windows updater for $targetVersion (pid=$pid)")
        withContext(Dispatchers.Main) { onQuit() }
    }

    /** Extracts [zipFile] into [destDir] while strictly blocking Zip-Slip path traversal entries. */
    internal fun extractZipSafely(zipFile: File, destDir: File) {
        if (destDir.exists()) destDir.deleteRecursively()
        if (!destDir.mkdirs()) throw IOException("Could not create staging directory")
        val canonicalDest = destDir.canonicalPath + File.separator
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val outFile = File(destDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalDest)) {
                    destDir.deleteRecursively()
                    throw IOException("Refused unsafe ZIP entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }

    /** Portable ZIPs wrap a top-level `Rustify/` folder; unwrap it when present. */
    internal fun resolvePortablePayloadDir(stagingDir: File): File {
        val children = stagingDir.listFiles().orEmpty()
        return if (children.size == 1 && children[0].isDirectory) children[0] else stagingDir
    }

    /** PowerShell takes the curly quotes for quotes too, and a folder may have one in its name. */
    private fun psQuote(value: String): String = "'" + value.replace(Regex("['\u2018-\u201B]")) { it.value + it.value } + "'"

    /** Waits for Rustify to end. If it does not, nothing is touched: it is still running. */
    private fun waitForExit(pid: Long, errorFile: File) = """
        |${'$'}ErrorActionPreference = 'Stop'
        |${'$'}errPath = ${psQuote(errorFile.absolutePath)}
        |function Write-UpdateError(${'$'}text) { [IO.File]::WriteAllText(${'$'}errPath, ${'$'}text) }
        |for (${'$'}i = 0; ${'$'}i -lt 120; ${'$'}i++) {
        |    if (-not (Get-Process -Id $pid -ErrorAction SilentlyContinue)) { break }
        |    Start-Sleep -Milliseconds 500
        |}
        |if (Get-Process -Id $pid -ErrorAction SilentlyContinue) { Write-UpdateError 'Rustify did not close'; exit 1 }
    """.trimMargin()

    internal fun buildMsiScript(pid: Long, msi: File, launcher: String, logFile: File, errorFile: File): String {
        // One string with its own quotes: Start-Process joins a list with spaces and quotes nothing.
        val arguments = "/i \"${msi.absolutePath}\" /passive /norestart /l*v \"${logFile.absolutePath}\""
        return waitForExit(pid, errorFile) + "\n" + """
            |try {
            |    ${'$'}proc = Start-Process -FilePath 'msiexec.exe' -ArgumentList ${psQuote(arguments)} -Wait -PassThru
            |    if (${'$'}proc.ExitCode -ne 0 -and ${'$'}proc.ExitCode -ne 3010) {
            |        Write-UpdateError ('Windows Installer: ' + ${'$'}proc.ExitCode)
            |    }
            |} catch { Write-UpdateError ${'$'}_.Exception.Message }
            |${'$'}launcher = ${psQuote(launcher)}
            |if (Test-Path -LiteralPath ${'$'}launcher) { Start-Process -FilePath ${'$'}launcher }
        """.trimMargin()
    }

    internal fun buildPortableSwapScript(
        pid: Long,
        portableRoot: File,
        payloadDir: File,
        stagingDir: File,
        launcher: String,
        errorFile: File,
    ): String {
        val backup = File(portableRoot.parentFile, "${portableRoot.name}.backup")
        val kept = KEPT.joinToString(", ") { psQuote(it) }
        return waitForExit(pid, errorFile) + "\n" + """
            |${'$'}root = ${psQuote(portableRoot.absolutePath)}
            |${'$'}payload = ${psQuote(payloadDir.absolutePath)}
            |${'$'}staging = ${psQuote(stagingDir.absolutePath)}
            |${'$'}backup = ${psQuote(backup.absolutePath)}
            |${'$'}launcher = ${psQuote(launcher)}
            |# What Rustify had open (its browser windows, an antivirus) can take a moment to let go.
            |function Move-Patiently(${'$'}from, ${'$'}to) {
            |    for (${'$'}try = 0; ; ${'$'}try++) {
            |        try { Move-Item -LiteralPath ${'$'}from -Destination ${'$'}to; return }
            |        catch { if (${'$'}try -ge 20) { throw }; Start-Sleep -Milliseconds 500 }
            |    }
            |}
            |${'$'}swapped = ${'$'}false
            |${'$'}moved = @()
            |try {
            |    if (Test-Path -LiteralPath ${'$'}backup) {
            |        # Left by an update that could not be undone: the person's music and settings are in it.
            |        foreach (${'$'}name in $kept) {
            |            if (Test-Path -LiteralPath (Join-Path ${'$'}backup ${'$'}name)) { throw "There is an earlier copy in ${'$'}backup" }
            |        }
            |        Remove-Item -LiteralPath ${'$'}backup -Recurse -Force
            |    }
            |    Move-Patiently ${'$'}root ${'$'}backup
            |    ${'$'}swapped = ${'$'}true
            |    Move-Patiently ${'$'}payload ${'$'}root
            |    if (-not (Test-Path -LiteralPath ${'$'}launcher)) { throw 'The new version has no program' }
            |    foreach (${'$'}name in $kept) {
            |        ${'$'}old = Join-Path ${'$'}backup ${'$'}name
            |        if (-not (Test-Path -LiteralPath ${'$'}old)) { continue }
            |        ${'$'}new = Join-Path ${'$'}root ${'$'}name
            |        if (Test-Path -LiteralPath ${'$'}new) { Remove-Item -LiteralPath ${'$'}new -Recurse -Force }
            |        Move-Patiently ${'$'}old ${'$'}new
            |        ${'$'}moved += ${'$'}name
            |    }
            |    ${'$'}marker = Join-Path ${'$'}root 'portable'
            |    if (-not (Test-Path -LiteralPath ${'$'}marker)) { New-Item -ItemType File -Path ${'$'}marker | Out-Null }
            |    Start-Process -FilePath ${'$'}launcher
            |    Remove-Item -LiteralPath ${'$'}backup -Recurse -Force -ErrorAction SilentlyContinue
            |} catch {
            |    Write-UpdateError ${'$'}_.Exception.Message
            |    if (${'$'}swapped) {
            |        # What was moved goes back first, and only then is the new folder removed.
            |        foreach (${'$'}name in ${'$'}moved) { Move-Patiently (Join-Path ${'$'}root ${'$'}name) (Join-Path ${'$'}backup ${'$'}name) }
            |        if (Test-Path -LiteralPath ${'$'}root) { Remove-Item -LiteralPath ${'$'}root -Recurse -Force }
            |        Move-Patiently ${'$'}backup ${'$'}root
            |    }
            |    if (Test-Path -LiteralPath ${'$'}launcher) { Start-Process -FilePath ${'$'}launcher }
            |}
            |Remove-Item -LiteralPath ${'$'}staging -Recurse -Force -ErrorAction SilentlyContinue
        """.trimMargin()
    }
}
