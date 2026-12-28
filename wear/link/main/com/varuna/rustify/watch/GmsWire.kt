package com.varuna.rustify.watch

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * [WatchWire] over Google's Data Layer, by Bluetooth or Wi-Fi as it finds best. It only joins two apps of the same name
 * and signature. This folder is compiled into both, the phone's and the watch's.
 */
internal class GmsWire(context: Context, private val other: String) : WatchWire {
    private val app = context.applicationContext

    private fun <T> await(task: Task<T>): T = Tasks.await(task, 20, TimeUnit.SECONDS)

    private suspend fun <T> quietly(what: String, or: T, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            // No Google services, no watch, or it is out of reach: ordinary for most.
            Log.i(TAG, "$what: ${e.message}")
            or
        }
    }

    override suspend fun others(): List<String> = quietly("others", emptyList()) {
        await(Wearable.getCapabilityClient(app).getCapability(other, CapabilityClient.FILTER_REACHABLE)).nodes
            .sortedByDescending { it.isNearby }.map { it.id }
    }

    override suspend fun say(to: String, path: String, body: ByteArray): Boolean = quietly("say $path", false) {
        await(Wearable.getMessageClient(app).sendMessage(to, path, body))
        true
    }

    override suspend fun stream(to: String, path: String, write: (OutputStream) -> Unit): Boolean = quietly("stream $path", false) {
        val client = Wearable.getChannelClient(app)
        val channel = await(client.openChannel(to, path))
        // The side that reads closes the channel, once it has it all.
        await(client.getOutputStream(channel)).use(write)
        true
    }

    private companion object { const val TAG = "WatchWire" }
}

/** A watch joined to this phone; [ready] when Rustify is on it. */
data class NearWatch(val name: String, val ready: Boolean)

internal suspend fun watchesNear(context: Context, capability: String): List<NearWatch> = withContext(Dispatchers.IO) {
    runCatching {
        val with = Tasks.await(Wearable.getCapabilityClient(context).getCapability(capability, CapabilityClient.FILTER_ALL), 10, TimeUnit.SECONDS)
            .nodes.mapTo(HashSet()) { it.id }
        Tasks.await(Wearable.getNodeClient(context).connectedNodes, 10, TimeUnit.SECONDS).map { NearWatch(it.displayName, it.id in with) }
    }.getOrDefault(emptyList())
}

/** Woken by the system with what the other side says, the app open or not. */
class WatchService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) =
        WatchSide.of(this).heard(event.sourceNodeId, event.path, event.data)

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (!channel.path.startsWith(WatchPaths.ROOT)) return
        val client = Wearable.getChannelClient(applicationContext)
        val ears = WatchSide.of(this)
        Thread({
            try {
                Tasks.await(client.getInputStream(channel)).use { ears.stream(channel.nodeId, channel.path, it) }
            } catch (e: Exception) {
                Log.w("WatchWire", "a stream was lost", e)
            } finally {
                client.close(channel)
            }
        }, "watch-stream").start()
    }
}
