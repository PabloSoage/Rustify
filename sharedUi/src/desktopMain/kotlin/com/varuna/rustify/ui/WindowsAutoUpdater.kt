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
 * Safe, atomic Windows auto-updater that never overwrites a running executable and never executes
 * downloaded scripts:
 *
 * - `.msi`: spawns a locally generated PowerShell helper that waits for our PID to exit, runs
 *   `msiexec /i <msi> /passive /norestart` (Windows Installer handles atomic upgrade via `upgradeUuid`
 *   with automatic native rollback on failure, keeping `%APPDATA%\Rustify` and Credential Manager
 *   untouched), and relaunches `Rustify.exe`.
 * - `-setup.exe`: waits for PID exit, runs the verified installer silently (`/SILENT /NORESTART`),
 *   and relaunches `Rustify.exe`.
 * - `-portable.zip` (when `AppDirs.portable`): safely extracts with Zip-Slip protection into a
 *   staging folder, waits for PID exit, preserves `data/` and `portable`, atomically swaps
 *   `<root>` -> `<root>.bak` and `<root>.staging` -> `<root>`, relaunches `Rustify.exe`, and
 *   automatically rolls back `<root>.bak` -> `<root>` if anything fails.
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

    fun updatesDir(): File = File(AppDirs.cache, "updates").apply { mkdirs() }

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
            name.endsWith(".exe") ||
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
            canonicalFile.name.endsWith(".exe", ignoreCase = true) ->
                buildExeScript(pid, canonicalFile, launcher, errorFile)
            canonicalFile.name.endsWith("-portable.zip", ignoreCase = true) -> {
                val root = AppDirs.portableRoot ?: throw IOException("Portable root not found")
                val staging = File(root.parentFile, "${root.name}.update-staging")
                extractZipSafely(canonicalFile, staging)
                val extractedRoot = resolvePortablePayloadDir(staging)
                buildPortableSwapScript(pid, root, extractedRoot, staging, launcher, errorFile)
            }
            else -> throw IOException("Unsupported Windows update package: ${canonicalFile.name}")
        }

        scriptFile.writeText(script, Charsets.UTF_8)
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

    private fun psQuote(value: String): String = "'" + value.replace("'", "''") + "'"

    internal fun buildMsiScript(
        pid: Long,
        msi: File,
        launcher: String,
        logFile: File,
        errorFile: File,
    ): String = """
        |${'$'}ErrorActionPreference = 'Stop'
        |${'$'}targetPid = $pid
        |${'$'}msiPath = ${psQuote(msi.absolutePath)}
        |${'$'}logPath = ${psQuote(logFile.absolutePath)}
        |${'$'}errPath = ${psQuote(errorFile.absolutePath)}
        |${'$'}launcher = ${psQuote(launcher)}
        |for (${'$'}i = 0; ${'$'}i -lt 60; ${'$'}i++) {
        |    if (-not (Get-Process -Id ${'$'}targetPid -ErrorAction SilentlyContinue)) { break }
        |    Start-Sleep -Milliseconds 500
        |}
        |Start-Sleep -Milliseconds 500
        |try {
        |    ${'$'}proc = Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/i', ${'$'}msiPath, '/passive', '/norestart', '/l*v', ${'$'}logPath) -Wait -PassThru
        |    if (${'$'}proc.ExitCode -ne 0 -and ${'$'}proc.ExitCode -ne 3010) {
        |        Set-Content -Path ${'$'}errPath -Value ("Windows Installer exited with code " + ${'$'}proc.ExitCode) -Encoding UTF8
        |    }
        |} catch {
        |    Set-Content -Path ${'$'}errPath -Value ${'$'}_.Exception.Message -Encoding UTF8
        |}
        |if (Test-Path -LiteralPath ${'$'}launcher) {
        |    Start-Process -FilePath ${'$'}launcher
        |}
    """.trimMargin()

    internal fun buildExeScript(
        pid: Long,
        exe: File,
        launcher: String,
        errorFile: File,
    ): String = """
        |${'$'}ErrorActionPreference = 'Stop'
        |${'$'}targetPid = $pid
        |${'$'}exePath = ${psQuote(exe.absolutePath)}
        |${'$'}errPath = ${psQuote(errorFile.absolutePath)}
        |${'$'}launcher = ${psQuote(launcher)}
        |for (${'$'}i = 0; ${'$'}i -lt 60; ${'$'}i++) {
        |    if (-not (Get-Process -Id ${'$'}targetPid -ErrorAction SilentlyContinue)) { break }
        |    Start-Sleep -Milliseconds 500
        |}
        |Start-Sleep -Milliseconds 500
        |try {
        |    ${'$'}proc = Start-Process -FilePath ${'$'}exePath -ArgumentList @('/SILENT', '/NORESTART', '/CLOSEAPPLICATIONS') -Wait -PassThru
        |    if (${'$'}proc.ExitCode -ne 0 -and ${'$'}proc.ExitCode -ne 3010) {
        |        Set-Content -Path ${'$'}errPath -Value ("Installer exited with code " + ${'$'}proc.ExitCode) -Encoding UTF8
        |    }
        |} catch {
        |    Set-Content -Path ${'$'}errPath -Value ${'$'}_.Exception.Message -Encoding UTF8
        |}
        |if (Test-Path -LiteralPath ${'$'}launcher) {
        |    Start-Process -FilePath ${'$'}launcher
        |}
    """.trimMargin()

    internal fun buildPortableSwapScript(
        pid: Long,
        portableRoot: File,
        payloadDir: File,
        stagingDir: File,
        launcher: String,
        errorFile: File,
    ): String {
        val backupDir = File(portableRoot.parentFile, "${portableRoot.name}.backup")
        return """
            |${'$'}ErrorActionPreference = 'Stop'
            |${'$'}targetPid = $pid
            |${'$'}root = ${psQuote(portableRoot.absolutePath)}
            |${'$'}payload = ${psQuote(payloadDir.absolutePath)}
            |${'$'}staging = ${psQuote(stagingDir.absolutePath)}
            |${'$'}backup = ${psQuote(backupDir.absolutePath)}
            |${'$'}errPath = ${psQuote(errorFile.absolutePath)}
            |${'$'}launcher = ${psQuote(launcher)}
            |for (${'$'}i = 0; ${'$'}i -lt 60; ${'$'}i++) {
            |    if (-not (Get-Process -Id ${'$'}targetPid -ErrorAction SilentlyContinue)) { break }
            |    Start-Sleep -Milliseconds 500
            |}
            |Start-Sleep -Milliseconds 500
            |${'$'}swapped = ${'$'}false
            |try {
            |    if (Test-Path -LiteralPath ${'$'}backup) { Remove-Item -LiteralPath ${'$'}backup -Recurse -Force }
            |    Move-Item -LiteralPath ${'$'}root -Destination ${'$'}backup
            |    ${'$'}swapped = ${'$'}true
            |    Move-Item -LiteralPath ${'$'}payload -Destination ${'$'}root
            |    # Preserve portable user data and marker without overwriting user state.
            |    ${'$'}oldData = Join-Path ${'$'}backup 'data'
            |    ${'$'}newData = Join-Path ${'$'}root 'data'
            |    if (Test-Path -LiteralPath ${'$'}oldData) {
            |        if (Test-Path -LiteralPath ${'$'}newData) { Remove-Item -LiteralPath ${'$'}newData -Recurse -Force }
            |        Move-Item -LiteralPath ${'$'}oldData -Destination ${'$'}newData
            |    }
            |    ${'$'}marker = Join-Path ${'$'}root 'portable'
            |    if (-not (Test-Path -LiteralPath ${'$'}marker)) { New-Item -ItemType File -Path ${'$'}marker -Force | Out-Null }
            |    if (-not (Test-Path -LiteralPath ${'$'}launcher)) { throw 'Updated launcher missing after swap' }
            |    Start-Process -FilePath ${'$'}launcher
            |    Remove-Item -LiteralPath ${'$'}backup -Recurse -Force -ErrorAction SilentlyContinue
            |    Remove-Item -LiteralPath ${'$'}staging -Recurse -Force -ErrorAction SilentlyContinue
            |} catch {
            |    Set-Content -Path ${'$'}errPath -Value ${'$'}_.Exception.Message -Encoding UTF8
            |    if (${'$'}swapped -and (Test-Path -LiteralPath ${'$'}backup)) {
            |        if (Test-Path -LiteralPath ${'$'}root) { Remove-Item -LiteralPath ${'$'}root -Recurse -Force -ErrorAction SilentlyContinue }
            |        Move-Item -LiteralPath ${'$'}backup -Destination ${'$'}root -ErrorAction SilentlyContinue
            |    }
            |    if (Test-Path -LiteralPath ${'$'}launcher) { Start-Process -FilePath ${'$'}launcher }
            |}
        """.trimMargin()
    }
}
