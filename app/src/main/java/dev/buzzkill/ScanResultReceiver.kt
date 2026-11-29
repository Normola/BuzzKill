package dev.buzzkill

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import dev.buzzkill.core.MakerTracker
import dev.buzzkill.core.Tracker

/** Woken by the OS when a filtered scan matches. Runs the tracker and alerts. */
class ScanResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store(ctx)
        if (!store.monitoring) return
        if (intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0) != 0) return

        val results = IntentCompat.getParcelableArrayListExtra(
            intent, BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java,
        ) ?: return
        val adverts = results.map { it.toAdvert() }
        val tracker = Tracker(store.devices, COOLDOWN_MS, store.rssiMin, store.lastSeen)
        val makers = MakerTracker(store.watches, COOLDOWN_MS, store.rssiMin, store.makerSeen).also { it.prune() }
        val now = System.currentTimeMillis()

        val callback = intent.getIntExtra(BluetoothLeScanner.EXTRA_CALLBACK_TYPE, ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        val events = if (callback and ScanSettings.CALLBACK_TYPE_MATCH_LOST != 0) {
            makers.onLost(adverts, now)
            tracker.onLost(adverts)
        } else {
            // With FIRST_MATCH the chip reports each device once, so a quiet
            // device is still present: only time out devices on software-only chips.
            val expired = if (Ble.hardwareLost(ctx)) emptyList() else tracker.expire(now)
            expired + tracker.onFound(adverts, now) + makers.onFound(adverts, now)
        }
        store.lastSeen = tracker.lastSeen
        store.makerSeen = makers.lastSeen
        events.forEach { Notifications.post(ctx, it) }
    }

    companion object {
        /** Without hardware MATCH_LOST, a device unseen this long counts as gone. */
        const val COOLDOWN_MS = 10 * 60 * 1000L
    }
}
