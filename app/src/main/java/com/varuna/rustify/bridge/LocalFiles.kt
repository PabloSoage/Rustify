package com.varuna.rustify.bridge

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * A `local:` track's file as a path for the core, which knows nothing of Android's documents: a copy
 * is worked on, and what was written goes back over the song. If going back fails half way, the song
 * is put as it was.
 */
object LocalFiles {
    suspend fun with(context: Context, trackId: String, writes: Boolean, block: suspend (path: String) -> Unit) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(trackId.removePrefix("local:"))
        if (!writes) {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("cannot open $uri")
            return@withContext pfd.use { block("/proc/self/fd/${it.fd}") }
        }
        val before = File.createTempFile("tags", ".before", context.cacheDir)
        val after = File.createTempFile("tags", ".after", context.cacheDir)
        var restored = true
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot read $uri")
            input.use { from -> before.outputStream().use { from.copyTo(it) } }
            before.copyTo(after, overwrite = true)
            block(after.path)
            withContext(NonCancellable) {
                try {
                    put(context, after, uri)
                } catch (e: SecurityException) {
                    // Refused before a byte was written: the folder was given only to be read.
                    throw e
                } catch (e: Exception) {
                    restored = false
                    put(context, before, uri)
                    restored = true
                    throw e
                }
            }
        } finally {
            after.delete()
            // The only whole copy there is, if neither write went through.
            if (restored) before.delete()
        }
    }

    private fun put(context: Context, file: File, uri: Uri) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt") ?: throw IOException("cannot write $uri")
        pfd.use { fd ->
            java.io.FileOutputStream(fd.fileDescriptor).use { out ->
                file.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
        }
    }
}
