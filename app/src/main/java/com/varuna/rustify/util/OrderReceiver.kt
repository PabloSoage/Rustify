package com.varuna.rustify.util

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.varuna.rustify.mcp.McpToolError
import com.varuna.rustify.mcp.Orders
import com.varuna.rustify.ui.screens.ORDERS_FROM_APPS
import com.varuna.rustify.ui.screens.ORDER_ACTION
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [Orders] from Tasker, MacroDroid and the like: the broadcast [ORDER_ACTION] to this package, with `do` (`play`, `next`,
 * `volume`…) and, for some, `value`. Off until it is allowed in Settings. One sent in order gets what the tool says back.
 */
class OrderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ORDER_ACTION) return
        if (!context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).getBoolean(ORDERS_FROM_APPS, false)) return
        val order = listOfNotNull(intent.getStringExtra("do")?.trim()?.take(32), intent.getStringExtra("value")?.take(500))
        if (order.isEmpty()) return
        val answers = isOrderedBroadcast
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                // The system gives a receiver ten seconds; the order goes on without it.
                val said = withTimeoutOrNull(8_000) { Orders.run(order).toString() }
                if (answers) pending.setResult(Activity.RESULT_OK, said, null)
            } catch (e: McpToolError) {
                android.util.Log.w("OrderReceiver", "an order could not be done: ${e.message}")
                if (answers) pending.setResult(Activity.RESULT_CANCELED, e.message, null)
            } catch (e: Exception) {
                android.util.Log.w("OrderReceiver", "an order could not be done", e)
            } finally {
                pending.finish()
            }
        }
    }
}
