// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/DesktopUpdate.kt
package com.varuna.rustify.ui

import com.varuna.rustify.platform.proxied
import com.varuna.rustify.platform.AppDirs
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.varuna.rustify.update.UpdateVersion
import com.varuna.rustify.update.VerifiedDownload
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's update check (`app/.../update/AppUpdate.kt`) for the desktop: the same two GitHub
 * endpoints, merged for the same reason, and the same numeric comparison. The package for this
 * computer is known by the names the release workflow gives them
 * (`Rustify-<version>-<os>-<arch>.msi`, `rustify-<version>-linux-x86_64.deb`, …), downloaded to the
 * user's Downloads and checked against GitHub's SHA-256 ([VerifiedDownload]). What installs it is the
 * system, once the user says so ([open]); this program never replaces itself.
 *
 * A release counts only if it carries a package for this computer: the APKs are often published on
 * their own, and "update available" with nothing to install would be noise.
 */
object DesktopUpdate {
    const val OWNER = UpdateVersion.DEFAULT_OWNER
    const val REPO = UpdateVersion.DEFAULT_REPO
    const val FULL_REPO = "$OWNER/$REPO"
    const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases/latest"
    private const val LATEST_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private const val RELEASES_API = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=30"

    /** A published release, as much of it as the check reads. */
    data class Release(
        val tag: String,
        val title: String,
        val body: String,
        val htmlUrl: String,
        val assets: List<String>,
        /** What of [assets] can be downloaded and checked, by name. */
        val files: Map<String, Package> = emptyMap(),
    )

    /** A package's address and what GitHub says it hashes to. */
    data class Package(val url: String, val sha256: String, val size: Long)

    /** A newer release with a package for this computer. */
    data class UpdateInfo(
        val tag: String,
        val title: String,
        /** Every missed release's notes, newest first. */
        val body: String,
        val htmlUrl: String,
        /** The file to download from the page, for this system and architecture. */
        val asset: String?,
        /** [asset]'s address and hash; without them the release page is the way. */
        val file: Package? = null,
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .proxied()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * The newest release past [installed] with a package for this computer, or `null` when there is
     * none. An unknown [installed] (a run from Gradle) answers the newest release there is. Throws
     * when neither endpoint answers.
     */
    suspend fun check(installed: String): UpdateInfo? = withContext(Dispatchers.IO) {
        val listed = runCatching { JSONArray(getJson(RELEASES_API)).let { array -> (0 until array.length()).map { array.getJSONObject(it) } } }
            .getOrDefault(emptyList())
        val newest = runCatching { JSONObject(getJson(LATEST_API)) }.getOrNull()
        if (listed.isEmpty() && newest == null) error("Could not reach the GitHub releases API")
        val releases = (listOfNotNull(newest) + listed).mapNotNull { release(it) }
        val found = pick(releases, installed, platformName(), packagePreference())
        // Whoever keeps this copy brings the new one: here it is only told.
        if (AppDirs.fromStore) found?.copy(asset = null, file = null) else found
    }

    private fun getJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Rustify-Updater")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub HTTP ${response.code}")
            return response.body.string()
        }
    }

    private fun release(json: JSONObject): Release? {
        if (json.optBoolean("draft", false)) return null
        val tag = json.optString("tag_name").takeIf { it.isNotBlank() } ?: return null
        val assets = json.optJSONArray("assets")
        val found = if (assets == null) emptyList() else (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
        val sumsAsset = found.firstOrNull { it.optString("name").equals("SHA256SUMS.txt", ignoreCase = true) || it.optString("name").equals("SHA256SUMS", ignoreCase = true) }
        val sumsText by lazy {
            val url = sumsAsset?.optString("browser_download_url")?.takeIf { VerifiedDownload.isTrusted(it, FULL_REPO) }
                ?: return@lazy null
            runCatching { getText(url) }.getOrNull()
        }
        return Release(
            tag = tag,
            title = json.optString("name").ifBlank { tag },
            body = json.optString("body").trim(),
            htmlUrl = json.optString("html_url").ifBlank { RELEASES_PAGE },
            assets = found.mapNotNull { it.optString("name").takeIf { name -> name.isNotBlank() } },
            files = found.mapNotNull { asset ->
                val name = asset.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val url = asset.optString("browser_download_url").takeIf { VerifiedDownload.isTrusted(it, FULL_REPO) } ?: return@mapNotNull null
                val sha256 = VerifiedDownload.sha256Of(asset.optString("digest"))
                    ?: sumsText?.let { VerifiedDownload.parseSha256Sums(it, name) }
                    ?: return@mapNotNull null
                name to Package(url, sha256, asset.optLong("size"))
            }.toMap(),
        )
    }

    private fun getText(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Rustify-Updater")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub HTTP ${response.code}")
            return response.body.string()
        }
    }

    /**
     * The decision, apart from the network: [releases] in any order and with repeats, [platform] as
     * the workflow names it (`windows-x86_64`; `null` when this computer has no name there, and then
     * any release counts), [preference] the package endings in the order to offer them.
     */
    fun pick(releases: List<Release>, installed: String, platform: String?, preference: List<String>): UpdateInfo? {
        val sorted = releases
            .distinctBy { it.tag }
            .filter { UpdateVersion.parse(it.tag) != null }
            .sortedWith(compareByDescending { UpdateVersion.parse(it.tag) })
        val missed = if (UpdateVersion.parse(installed) == null) sorted.take(1) else sorted.filter { isNewer(it.tag, installed) }
        val latest = missed.firstOrNull { platform == null || packageFor(it.assets, platform, preference) != null } ?: return null
        val notes = missed.dropWhile { it !== latest }
        val asset = platform?.let { packageFor(latest.assets, it, preference) }
        return UpdateInfo(
            tag = latest.tag,
            title = latest.title,
            body = if (notes.size == 1) latest.body else notes.joinToString("\n\n\n") { r ->
                if (r.body.isBlank()) "## ${r.title}" else "## ${r.title}\n\n${r.body}"
            }.trim(),
            htmlUrl = latest.htmlUrl,
            asset = asset,
            file = asset?.let { latest.files[it] },
        )
    }

    /** Downloads [info]'s verified package into the app's update cache folder (clearing stale files first). */
    suspend fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val file = info.file ?: error("No package to download")
        val folder = if (WindowsAutoUpdater.isWindows()) {
            WindowsAutoUpdater.updatesDir().also { dir ->
                dir.listFiles()?.forEach { old ->
                    if (old.isFile && (old.name.endsWith(".msi", true) || old.name.endsWith(".exe", true) || old.name.endsWith(".zip", true) || old.name.endsWith(".part", true))) {
                        runCatching { old.delete() }
                    }
                }
            }
        } else {
            val downloads = File(System.getProperty("user.home").orEmpty(), "Downloads")
            if (downloads.isDirectory) downloads else File(AppDirs.cache, "updates").apply { mkdirs() }
        }
        val target = File(folder, VerifiedDownload.safeName(info.asset, "rustify-update"))
        VerifiedDownload.fetch(file.url, file.sha256, file.size, target, allowedRepo = FULL_REPO, onProgress = onProgress)
        target
    }

    /** What the system can install by opening it; the rest (portable, AppImage) is shown in its folder. */
    fun isInstaller(file: File): Boolean =
        listOf(".msi", ".exe", ".dmg", ".deb", ".rpm").any { file.name.endsWith(it, ignoreCase = true) }

    /** Hands [file] to the system: its installer, or its folder when there is none to open. False if it would not. */
    suspend fun open(file: File): Boolean = withContext(Dispatchers.IO) {
        val desktop = runCatching { java.awt.Desktop.getDesktop() }.getOrNull() ?: return@withContext false
        (isInstaller(file) && runCatching { desktop.open(file) }.isSuccess) || runCatching { desktop.open(file.parentFile) }.isSuccess
    }

    /** This computer as the release workflow names it, or `null` when it builds nothing for it. */
    fun platformName(
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): String? {
        val os = osName.lowercase()
        val arm = osArch.lowercase().let { it == "aarch64" || it == "arm64" }
        val x64 = osArch.lowercase().let { it == "amd64" || it == "x86_64" || it == "x64" }
        return when {
            os.contains("win") -> if (x64) "windows-x86_64" else null
            os.contains("mac") -> if (arm) "macos-arm64" else if (x64) "macos-x86_64" else null
            os.contains("linux") -> if (arm) "linux-aarch64" else if (x64) "linux-x86_64" else null
            else -> null
        }
    }

    /** How this copy was installed, as the package endings to offer, best first. */
    private fun packagePreference(): List<String> {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val portable = listOf("-portable.zip", "-portable.tar.gz")
        return when {
            AppDirs.portable -> portable
            os.contains("win") -> listOf(".msi", "-setup.exe")
            os.contains("mac") -> listOf(".dmg")
            !System.getenv("APPIMAGE").isNullOrBlank() -> listOf(".AppImage")
            // A system with rpm and no dpkg (Fedora, openSUSE) installed the .rpm.
            !File("/usr/bin/dpkg").exists() && File("/usr/bin/rpm").exists() -> listOf(".rpm", ".AppImage")
            else -> listOf(".deb", ".rpm", ".AppImage")
        }
    }

    /** The package in [assets] for [platform], the first ending of [preference] that has one. */
    fun packageFor(assets: List<String>, platform: String, preference: List<String>): String? {
        val mine = assets.filter { it.contains("-$platform.") || it.contains("-$platform-") }
        return preference.firstNotNullOfOrNull { ending -> mine.firstOrNull { it.endsWith(ending, ignoreCase = true) } }
    }

    /** `[major, minor, patch]` from "v5.0.0b", "v2.11.4-beta" or "5.1"; empty when there is no number. */
    fun parseVersion(s: String): List<Int> =
        UpdateVersion.parse(s)?.let { listOf(it.major, it.minor, it.patch) } ?: emptyList()

    /** True when [latest] is strictly greater than [current], honoring SemVer and prereleases. */
    fun isNewer(latest: String, current: String): Boolean = UpdateVersion.isNewer(latest, current)

    /** The release notes as plain text: comments gone, heading marks and emphasis dropped. */
    fun plainNotes(markdown: String): String {
        var text = markdown
        while (true) {
            val open = text.indexOf("<!--")
            if (open < 0) break
            val close = text.indexOf("-->", open + 4)
            text = if (close < 0) text.substring(0, open) else text.substring(0, open) + text.substring(close + 3)
        }
        return text.lineSequence()
            .map { line -> line.trimEnd().trimStart('#').let { if (it.length < line.trimEnd().length) it.trimStart() else it } }
            .map { it.replace("**", "").replace("`", "") }
            .joinToString("\n")
            .replace("\n\n\n", "\n\n")
            .trim()
    }
}
