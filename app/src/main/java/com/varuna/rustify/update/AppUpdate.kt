package com.varuna.rustify.update

import com.varuna.rustify.platform.proxied
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app update checker.
 *
 * Queries GitHub `releases/latest` for the public Rustify repo, compares the release tag against the
 * installed [BuildConfig.versionName-equivalent], and (if newer) surfaces the release changelog plus a
 * one-tap download+install of the APK that matches the device ABI. No new SDK/library: OkHttp (already a
 * dependency) + org.json (platform). Falls back to opening the GitHub release page when no matching APK
 * asset exists or the device ABI is unknown.
 */
object AppUpdate {

    const val OWNER = UpdateVersion.DEFAULT_OWNER
    const val REPO = UpdateVersion.DEFAULT_REPO
    const val FULL_REPO = "$OWNER/$REPO"
    const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases/latest"
    private const val LATEST_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    // Newest-first list of releases, used to build a cumulative changelog covering every version
    // between the installed one and the latest (not just the newest release's notes).
    private const val RELEASES_API = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=30"

    /** Parsed, device-relevant view of the latest GitHub release. */
    data class UpdateInfo(
        val tag: String,            // e.g. "v2.11.4-beta"
        val versionName: String,    // e.g. "2.11.4" (numeric core, for display)
        val title: String,          // release name (falls back to tag)
        val body: String,           // markdown changelog
        val htmlUrl: String,        // release page (fallback / "open in browser")
        val apkUrl: String?,        // browser_download_url of the ABI-matched APK (null → no direct install)
        val apkName: String?,       // asset file name (used for the cached file)
        val apkSize: Long,          // bytes (0 if unknown)
        val apkSha256: String?      // GitHub's own hash of the asset (null → no direct install)
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .proxied()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** True when [latest] is strictly greater than [current], honoring SemVer and prereleases. */
    fun isNewer(latest: String, current: String): Boolean = UpdateVersion.isNewer(latest, current)

    fun installedVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull() ?: ""

    /** Pure name selector for the release APK matching [abis], never picking a Wear OS APK. */
    internal fun matchApkAssetName(assetNames: List<String>, abis: List<String>): String? {
        val apks = assetNames.filter { it.endsWith(".apk", ignoreCase = true) }
        for (abi in abis) {
            apks.firstOrNull { it.contains(abi, ignoreCase = true) }?.let { return it }
        }
        // Single universal APK with no ABI in the name, which is not the watch's.
        return apks.firstOrNull { name ->
            val n = name.lowercase()
            listOf("arm64-v8a", "armeabi", "x86_64", "x86", "wear").none { n.contains(it) }
        }
    }

    /** Pick the release APK asset that matches [abis] (primary ABI first), never picking a Wear OS APK. */
    internal fun matchApkAsset(assets: List<JSONObject>, abis: List<String> = Build.SUPPORTED_ABIS?.toList() ?: emptyList()): JSONObject? {
        val pickedName = matchApkAssetName(assets.mapNotNull { it.optString("name").takeIf(String::isNotBlank) }, abis)
            ?: return null
        return assets.firstOrNull { it.optString("name") == pickedName }
    }

    /** GET [url] as JSON text, throwing on a non-2xx response. */
    private fun getJson(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Rustify-Updater")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("GitHub HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    /** Releases newest-first. Unlike `releases/latest`, this also includes pre-releases. */
    private fun fetchReleases(): List<JSONObject> {
        val arr = org.json.JSONArray(getJson(RELEASES_API))
        return (0 until arr.length())
            .map { arr.getJSONObject(it) }
            .filter { !it.optBoolean("draft", false) && it.optString("tag_name").isNotBlank() }
    }

    /**
     * Join the notes of every release the user is missing into one changelog, newest first, so the
     * dialog shows everything between the installed version and the latest — not just the newest
     * release. A single missed release is rendered as-is, with no redundant header.
     */
    private fun buildCumulativeBody(releases: List<JSONObject>): String {
        if (releases.size == 1) return releases[0].optString("body").trim()
        return releases.joinToString("\n\n\n") { r ->
            val heading = r.optString("name").ifBlank { r.optString("tag_name") }
            val body = r.optString("body").trim()
            if (body.isBlank()) "## $heading" else "## $heading\n\n$body"
        }.trim()
    }

    /**
     * Fetch the newest release and return [UpdateInfo] if it is newer than the installed build, or
     * `null` when up to date. The changelog covers every release between the installed version and
     * the newest one. Throws on network/parse failure (callers decide how loud to be).
     */
    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        val installed = installedVersion(context)

        // Both endpoints, merged — neither is trustworthy on its own:
        //
        //  - `releases` is the only one that lists pre-releases and the only one that can produce a
        //    cumulative changelog, but GitHub serves it from an index that can lag or drop entries.
        //    It really happened: for a full day the list returned 20 releases topping out at
        //    v2.12.9-beta while v2.12.10-beta was published and public, so an updater reading only
        //    the list told everyone on 2.12.9 they were up to date.
        //  - `releases/latest` always has the newest published release, but hides pre-releases and
        //    carries only its own notes.
        //
        // Taking the union and sorting by version number (not by the order GitHub returns, and not
        // as text — "2.12.9" sorts above "2.12.10" alphabetically) means either source alone is
        // enough to notice a new build. Only a failure of *both* is an error.
        val listed = runCatching { fetchReleases() }.getOrDefault(emptyList())
        val newest = runCatching { JSONObject(getJson(LATEST_API)) }
            .getOrNull()?.takeIf { it.optString("tag_name").isNotBlank() }
        if (listed.isEmpty() && newest == null) error("Could not reach the GitHub releases API")

        val releases = (listOfNotNull(newest) + listed)
            .distinctBy { it.optString("tag_name") }
            .filter { UpdateVersion.parse(it.optString("tag_name")) != null }
            .sortedWith(compareByDescending { UpdateVersion.parse(it.optString("tag_name")) })

        val missed = releases.filter { isNewer(it.optString("tag_name"), installed) }
        if (missed.isEmpty()) return@withContext null

        val latest = missed.first()
        val tag = latest.optString("tag_name")

        val assetsArr = latest.optJSONArray("assets")
        val assets = ArrayList<JSONObject>()
        if (assetsArr != null) for (i in 0 until assetsArr.length()) assets.add(assetsArr.getJSONObject(i))
        val apk = matchApkAsset(assets)
        val apkName = apk?.optString("name")?.takeIf { it.isNotBlank() }
        val apkUrl = apk?.optString("browser_download_url")?.takeIf { VerifiedDownload.isTrusted(it, FULL_REPO) }
        val directSha = VerifiedDownload.sha256Of(apk?.optString("digest"))
        val fallbackSha = if (directSha == null && apkName != null) {
            val sumsUrl = assets.firstOrNull {
                it.optString("name").equals("SHA256SUMS.txt", ignoreCase = true) ||
                    it.optString("name").equals("SHA256SUMS", ignoreCase = true)
            }?.optString("browser_download_url")?.takeIf { VerifiedDownload.isTrusted(it, FULL_REPO) }
            sumsUrl?.let { url -> runCatching { getJson(url) }.getOrNull()?.let { VerifiedDownload.parseSha256Sums(it, apkName) } }
        } else null

        UpdateInfo(
            tag = tag,
            versionName = UpdateVersion.parse(tag)?.coreString ?: tag,
            title = latest.optString("name").ifBlank { tag },
            body = buildCumulativeBody(missed),
            htmlUrl = latest.optString("html_url").ifBlank { RELEASES_PAGE },
            apkUrl = apkUrl,
            apkName = apkName,
            apkSize = apk?.optLong("size") ?: 0L,
            apkSha256 = directSha ?: fallbackSha,
        )
    }

    /** Deletes the APKs older than this install: one of them is what was installed. */
    fun forgetInstalled(context: Context) {
        val old = File(context.cacheDir, "updates").listFiles() ?: return
        val since = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrNull() ?: return
        old.filter { it.lastModified() < since }.forEach { it.delete() }
    }

    /**
     * Download the release APK into `cacheDir/updates/`, reporting progress in [0f, 1f] via
     * [onProgress] (best-effort; unknown length reports -1f). Returns the downloaded file, which is the
     * one GitHub published ([VerifiedDownload]) and signed with this app's own key ([verify]).
     */
    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val url = info.apkUrl ?: error("No APK asset for this device")
            val sha256 = info.apkSha256 ?: throw VerifiedDownload.Refused("GitHub gives no SHA-256 for this file")
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clear stale downloads so cacheDir doesn't accumulate old APKs.
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            val out = File(dir, VerifiedDownload.safeName(info.apkName, "rustify-update.apk"))
            VerifiedDownload.fetch(url, sha256, info.apkSize, out, allowedRepo = FULL_REPO, onProgress = onProgress)
            try {
                verify(context, out)
            } catch (e: Exception) {
                out.delete()
                throw e
            }
            out
        }

    /**
     * Refuses an APK that is not this app signed with this app's key. Android's installer would refuse it
     * too, but only as an update: with another package name it would install as a new app, and the user
     * would have been told it was Rustify.
     */
    private fun verify(context: Context, apk: File) {
        val pm = context.packageManager
        val found = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw VerifiedDownload.Refused("The download is not an APK")
        val mine = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (found.packageName != context.packageName) {
            throw VerifiedDownload.Refused("The download is another app (${found.packageName})")
        }
        val ours = signers(mine)
        if (ours.isEmpty() || signers(found) != ours) throw VerifiedDownload.Refused("The download is not signed with Rustify's key")
    }

    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()

    /** An app able to handle a package-archive VIEW intent (system installer, Install With Options, SAI…). */
    data class Installer(val label: String, val packageName: String, val activityName: String)

    private fun installIntent(uri: Uri): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun apkUri(context: Context, apk: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)

    /**
     * Every app that can install [apk] (system PackageInstaller + any Shizuku/adb-based installer such as
     * "Install With Options" or SAI). Requires the package-archive `<queries>` entry on Android 11+.
     */
    fun listInstallers(context: Context, apk: File): List<Installer> {
        val pm = context.packageManager
        val intent = installIntent(apkUri(context, apk))
        return runCatching {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    Installer(ri.loadLabel(pm).toString(), ai.packageName, ai.name)
                }
                // Stable order, and never list ourselves.
                .filter { it.packageName != context.packageName }
                .distinctBy { it.packageName }
        }.getOrDefault(emptyList())
    }

    /** Install [apk] with a specific installer (chosen in-app). Grants it read access to the content URI. */
    fun installWith(context: Context, apk: File, installer: Installer) {
        val uri = apkUri(context, apk)
        runCatching {
            context.grantUriPermission(installer.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val intent = installIntent(uri).setPackage(installer.packageName)
        context.startActivity(intent)
    }

    /** True when the OS will let us launch a package-install intent without a detour to Settings. */
    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Send the user to the per-app "install unknown apps" screen. */
    fun requestInstallPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData("package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /**
     * Fire the system package installer for [apk]. Uses a chooser so the user can pick the stock
     * "Package installer" or any other installer they have (e.g. a Shizuku-based "Install with options").
     */
    fun install(context: Context, apk: File) {
        val view = installIntent(apkUri(context, apk))
        val chooser = Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    /** Open the release page in a browser (fallback when no direct-install APK is available). */
    fun openReleasePage(context: Context, info: UpdateInfo) {
        val intent = Intent(Intent.ACTION_VIEW, info.htmlUrl.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
