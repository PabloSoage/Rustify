// shared/src/jvmCommonMain/kotlin/com/varuna/rustify/update/VerifiedDownload.kt
package com.varuna.rustify.update

import com.varuna.rustify.platform.proxied
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * A release's file, downloaded for the updaters of the phone and the desktop: from GitHub and nowhere
 * else, over HTTPS at every hop, and kept only if its SHA-256 is the one GitHub's API gives for it.
 *
 * That says the file is the one published. Who published it is another question, and on Android the APK's
 * own signature answers it (`AppUpdate.verify`); the desktop's packages carry none.
 */
object VerifiedDownload {
    /** The releases' own host and the two GitHub sends a download on to. */
    private val HOSTS = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

    /** A file that is not the one that was published, or that came from somewhere else. */
    class Refused(message: String) : IOException(message)

    fun isTrusted(url: String, allowedRepo: String? = null): Boolean =
        url.toHttpUrlOrNull()?.let { isTrusted(it, allowedRepo) } == true

    private fun isTrusted(url: HttpUrl, allowedRepo: String? = null): Boolean {
        if (!url.isHttps || url.host !in HOSTS || url.port != 443) return false
        if (allowedRepo != null && url.host == "github.com") {
            val expectedPrefix = "/${allowedRepo.trim('/')}/releases/download/"
            if (!url.encodedPath.startsWith(expectedPrefix, ignoreCase = true)) return false
        }
        return true
    }

    /** The hex of GitHub's `"digest": "sha256:…"`, or null when it is anything else. */
    fun sha256Of(digest: String?): String? = digest?.trim()?.lowercase()
        ?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        ?.takeIf { hex -> hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' } }

    /**
     * Looks up [assetName]'s 64-char hex SHA-256 in a standard `SHA256SUMS` file (`<hex>  <file>`).
     * Used as a verified fallback when the GitHub API omits an asset's `digest` field.
     */
    fun parseSha256Sums(sumsText: String, assetName: String): String? {
        val target = safeName(assetName, "")
        if (target.isEmpty()) return null
        for (rawLine in sumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) continue
            val hex = parts[0].lowercase()
            if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' }) continue
            val file = parts[1].trim().removePrefix("*").substringAfterLast('/').substringAfterLast('\\')
            if (file.equals(target, ignoreCase = true)) return hex
        }
        return null
    }

    /** [name] as a plain file name: what the API says never picks the folder. */
    fun safeName(name: String?, fallback: String): String =
        name?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.map { if (it.isLetterOrDigit() || it in "._-+") it else '_' }?.joinToString("")
            ?.trimStart('.')?.takeIf { it.isNotBlank() } ?: fallback

    private val client by lazy {
        OkHttpClient.Builder()
            .proxied()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            // On the network side, so it sees every hop of a redirect and not only the first.
            .addNetworkInterceptor(Interceptor { chain ->
                val url = chain.request().url
                if (!isTrusted(url)) throw Refused("The download was sent to ${url.host}")
                chain.proceed(chain.request())
            })
            .build()
    }

    /**
     * Downloads [url] into [target], which exists only once it is whole and [sha256] is right. [onProgress]
     * gets 0..1, or -1 when the size is not known. Blocks: call it from an IO thread.
     */
    fun fetch(
        url: String,
        sha256: String,
        size: Long,
        target: File,
        allowedRepo: String? = null,
        onProgress: (Float) -> Unit,
    ) {
        if (!isTrusted(url, allowedRepo)) throw Refused("Not a trusted GitHub release address")
        val part = File(target.parentFile, target.name + ".part")
        try {
            val request = Request.Builder().url(url).header("User-Agent", "Rustify-Updater").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download HTTP ${response.code}")
                val total = response.body.contentLength().takeIf { it > 0 } ?: size
                val found = response.body.byteStream().use { input -> part.outputStream().use { copy(input, it, total, onProgress) } }
                if (!found.equals(sha256, ignoreCase = true)) throw Refused("The file is not the one published (SHA-256 differs)")
            }
            target.delete()
            if (!part.renameTo(target)) throw IOException("Could not write ${target.name}")
        } finally {
            part.delete()
        }
    }

    /** Copies [input] to [output]; the SHA-256 of what went through. */
    internal fun copy(input: java.io.InputStream, output: java.io.OutputStream, total: Long, onProgress: (Float) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            done += read
            onProgress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
