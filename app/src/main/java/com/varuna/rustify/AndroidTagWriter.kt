package com.varuna.rustify

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.varuna.rustify.ui.TagWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun rememberAndroidTagWriter(): TagWriter? {
    val activity = LocalActivity.current ?: return null
    val adapter = remember(activity) { NfcAdapter.getDefaultAdapter(activity) } ?: return null
    return remember(activity) { AndroidTagWriter(activity, adapter) }
}

private class AndroidTagWriter(private val activity: android.app.Activity, private val adapter: NfcAdapter) : TagWriter {
    override suspend fun write(link: String): TagWriter.Outcome {
        if (!adapter.isEnabled) return TagWriter.Outcome.OFF
        // The second record brings the phone here with the app closed, and to its page in the shop without it.
        val message = NdefMessage(arrayOf(NdefRecord.createUri(link), NdefRecord.createApplicationRecord(activity.packageName)))
        val found = CompletableDeferred<Tag>()
        adapter.enableReaderMode(activity, { found.complete(it) }, KINDS, null)
        return try {
            val tag = found.await()
            withContext(Dispatchers.IO) { put(tag, message) }
        } finally {
            if (!activity.isDestroyed) adapter.disableReaderMode(activity)
        }
    }

    private fun put(tag: Tag, message: NdefMessage): TagWriter.Outcome = try {
        val ready = Ndef.get(tag)
        when {
            ready != null -> ready.use {
                it.connect()
                when {
                    !it.isWritable -> TagWriter.Outcome.READ_ONLY
                    it.maxSize < message.byteArrayLength -> TagWriter.Outcome.TOO_SMALL
                    else -> { it.writeNdefMessage(message); TagWriter.Outcome.WRITTEN }
                }
            }
            else -> NdefFormatable.get(tag)?.use { it.connect(); it.format(message); TagWriter.Outcome.WRITTEN } ?: TagWriter.Outcome.FAILED
        }
    } catch (e: Exception) {
        Log.w("TagWriter", "a tag could not be written", e)
        TagWriter.Outcome.FAILED
    }

    private companion object {
        const val KINDS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
    }
}
