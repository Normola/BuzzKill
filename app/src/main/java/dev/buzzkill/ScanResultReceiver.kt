package dev.buzzkill

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import dev.buzzkill.core.FilterPlan
import dev.buzzkill.core.MakerTracker
import dev.buzzkill.core.Tracker

/** Woken by the OS when a filtered scan matches or fails. Runs the trackers and alerts. */
class ScanResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store(ctx)
        if (!store.monitoring) return
        val error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        if (error != 0) return onError(ctx, store, error)

        val results = IntentCompat.getParcelableArrayListExtra(
            intent, BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java,
        ) ?: return
        val adverts = results.map { it.toAdvert() }
        val tracker = Tracker(store.devices, COOLDOWN_MS, store.rssiMin, store.lastSeen)
        val makers = MakerTracker(
            store.backgroundWatches,
            FilterPlan.cooldown(COOLDOWN_MS, store.rotationGroups, Ble.ROTATE_MS),
            store.rssiMin,
            store.makerSeen,
        )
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
        store.mergeMakerSeen(makers.lastSeen)
        events.forEach { Notifications.post(ctx, it) }
    }

    /**
     * A scan can fail after it started, and that only arrives here. Out of
     * filter slots: halve the budget and restart. Anything else: tell the user,
     * since a dead scan otherwise looks exactly like nothing being nearby.
     */
    private fun onError(ctx: Context, store: Store, error: Int) {
        if (error == ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES && Ble.shrinkBudget(store)) {
            Notifications.scanProblem(ctx, "Too many scan filters for this phone; reduced to ${store.filterBudget} and restarted")
            Ble.start(ctx, store)
            return
        }
        store.lastScanError = error
        Notifications.scanProblem(ctx, "Background scan stopped: ${Ble.describe(error)}")
    }

    companion object {
        /** Without hardware MATCH_LOST, a device unseen this long counts as gone. */
        const val COOLDOWN_MS = 10 * 60 * 1000L
    }
}
