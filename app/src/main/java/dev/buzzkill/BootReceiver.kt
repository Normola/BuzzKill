package dev.buzzkill

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** PendingIntent scans do not survive a reboot or app update, so restart them. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store(ctx)
        if (store.monitoring) Ble.start(ctx, store.devices)
    }
}
