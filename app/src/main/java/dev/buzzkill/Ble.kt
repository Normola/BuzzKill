package dev.buzzkill

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.ParcelUuid
import android.os.SystemClock
import dev.buzzkill.core.Advert
import dev.buzzkill.core.Device
import dev.buzzkill.core.FilterPlan
import dev.buzzkill.core.Watch

fun ScanResult.toAdvert(): Advert {
    val rec = scanRecord
    val mfr = rec?.manufacturerSpecificData
    return Advert(
        address = device.address,
        name = rec?.deviceName,
        rssi = rssi,
        serviceUuids = rec?.serviceUuids?.map { it.uuid.toString() } ?: emptyList(),
        manufacturerIds = mfr?.let { m -> (0 until m.size()).map(m::keyAt) } ?: emptyList(),
    )
}

/**
 * Background scanning that costs almost no battery.
 *
 * The scan runs with SCAN_MODE_LOW_POWER and hardware filters, and results come
 * back through a PendingIntent. The Bluetooth chip does the matching, the app
 * process can stay dead, and Android wakes ScanResultReceiver only on a match.
 * Android stops unfiltered scans when the screen is off, so filters are required.
 *
 * The chip has a limited number of filter slots ([Store.filterBudget]). Enrolled
 * devices always get theirs; watched manufacturers (one filter per company ID)
 * are split into groups that fit in the rest, and an alarm rotates through the
 * groups every [ROTATE_MS]. When the chip reports it is out of slots, the
 * budget is halved and the scan restarted.
 */
object Ble {
    const val ACTION_RESULT = "dev.buzzkill.SCAN_RESULT"
    /** Time each watch group gets before the next one is loaded. */
    const val ROTATE_MS = 3 * 60 * 1000L
    /** Batch window for software-only chips when manufacturers are watched. */
    private const val BATCH_MS = 15_000L

    const val NO_ADAPTER = -1
    const val NOTHING_TO_SCAN = -2

    private fun adapter(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java).adapter
    private fun scanner(ctx: Context) = adapter(ctx)?.bluetoothLeScanner

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, ScanResultReceiver::class.java).setAction(ACTION_RESULT),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    private fun rotateIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 1, Intent(ctx, RotateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** One filter per address, plus name+UUID filters to survive address rotation. */
    fun filtersFor(devices: List<Device>): List<ScanFilter> = devices.flatMap { d ->
        buildList {
            add(ScanFilter.Builder().setDeviceAddress(d.address.uppercase()).build())
            if (d.name != null) {
                d.serviceUuids.forEach { u ->
                    add(ScanFilter.Builder().setDeviceName(d.name)
                        .setServiceUuid(ParcelUuid.fromString(u)).build())
                }
                d.manufacturerIds.forEach { id ->
                    add(ScanFilter.Builder().setDeviceName(d.name)
                        .setManufacturerData(id, byteArrayOf(), byteArrayOf()).build())
                }
            }
        }
    }

    /**
     * One filter per watch: any manufacturer data with that company ID, or that
     * advertised service UUID. Name prefixes can't be hardware filters (Android
     * only matches whole names) and are left to the active scan.
     */
    fun watchFilters(watches: List<Watch>): List<ScanFilter> = watches.mapNotNull { w ->
        w.companyId?.let { ScanFilter.Builder().setManufacturerData(it, byteArrayOf(), byteArrayOf()).build() }
            ?: w.serviceUuid?.let { ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(it)).build() }
    }

    /** True when the chip can report FIRST_MATCH / MATCH_LOST itself. */
    fun hardwareLost(ctx: Context) = adapter(ctx)?.isOffloadedFilteringSupported == true

    /** What the background scan would load right now. */
    data class Plan(val deviceFilters: Int, val groups: List<List<Watch>>, val index: Int) {
        val current: List<Watch> get() = groups[index]
        val filterCount: Int get() = deviceFilters + current.size
    }

    fun plan(store: Store): Plan {
        val deviceFilters = filtersFor(store.devices).size
        val groups = FilterPlan.groups(store.backgroundWatches, store.filterBudget, deviceFilters)
        return Plan(deviceFilters, groups, store.rotationIndex.mod(groups.size))
    }

    /**
     * Starts (or restarts) the background scan with the current watch group.
     * Returns 0 or a ScanCallback.SCAN_FAILED_* code, [NO_ADAPTER] or [NOTHING_TO_SCAN].
     */
    @SuppressLint("MissingPermission")
    fun start(ctx: Context, store: Store): Int {
        val scanner = scanner(ctx) ?: return NO_ADAPTER
        val devices = store.devices
        if (devices.isEmpty() && store.backgroundWatches.isEmpty()) return NOTHING_TO_SCAN
        var code: Int
        var plan: Plan
        do {
            plan = plan(store)
            store.rotationGroups = plan.groups.size
            scanner.stopScan(pendingIntent(ctx))
            code = scanner.startScan(
                filtersFor(devices) + watchFilters(plan.current), settings(ctx, plan.current.isNotEmpty()), pendingIntent(ctx),
            )
        } while (code == ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES && shrinkBudget(store, plan))
        if (code != 0) store.lastScanError = code
        scheduleRotation(ctx, plan.groups.size > 1)
        return code
    }

    /** Halves the filter budget after the chip ran out of slots. False when it can't shrink further. */
    fun shrinkBudget(store: Store, plan: Plan = plan(store)): Boolean {
        val next = FilterPlan.shrink(store.filterBudget, plan.deviceFilters) ?: return false
        store.filterBudget = next
        return true
    }

    private fun settings(ctx: Context, watching: Boolean): ScanSettings {
        val batching = adapter(ctx)?.isOffloadedScanBatchingSupported == true
        return ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setReportDelay(0)
            .apply {
                if (hardwareLost(ctx)) {
                    setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH or ScanSettings.CALLBACK_TYPE_MATCH_LOST)
                    setMatchMode(ScanSettings.MATCH_MODE_STICKY)
                    setNumOfMatches(ScanSettings.MATCH_NUM_FEW_ADVERTISEMENT)
                } else if (watching && batching) {
                    // Without FIRST_MATCH every advert from a common maker (Apple,
                    // Samsung, ...) would wake the app; let the chip batch them.
                    setReportDelay(BATCH_MS)
                }
            }
            .build()
    }

    /**
     * Inexact alarm, allowed while idle. In Doze Android fires these at most
     * every ~9 minutes or so, so rotation slows down when the phone is idle.
     */
    private fun scheduleRotation(ctx: Context, on: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        if (on) am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ROTATE_MS, rotateIntent(ctx))
        else am.cancel(rotateIntent(ctx))
    }

    /**
     * Restarts the scan after the enrolled devices or watches change: stops it
     * when there is nothing left to watch, and does nothing when monitoring is off.
     */
    fun restartIfMonitoring(ctx: Context, store: Store) {
        if (!store.monitoring) return
        if (start(ctx, store) == NOTHING_TO_SCAN) { stop(ctx); store.monitoring = false }
    }

    @SuppressLint("MissingPermission")
    fun stop(ctx: Context) {
        scanner(ctx)?.stopScan(pendingIntent(ctx))
        scheduleRotation(ctx, false)
    }

    fun describe(code: Int): String = when (code) {
        0 -> "OK"
        NO_ADAPTER -> "Bluetooth is off or unavailable"
        NOTHING_TO_SCAN -> "Nothing to scan: enrol a device, set a manufacturer alert, or add a company ID / service UUID rule"
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "Scan already started (1)"
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "Bluetooth stack refused the app (2); try toggling Bluetooth"
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "Internal Bluetooth error (3)"
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "This phone doesn't support these scan settings (4)"
        ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "Out of hardware filter slots (5)"
        6 -> "Scanning too frequently (6); Android allows 5 scan starts per 30 s"
        else -> "Scan error $code"
    }
}

/** Moves the background scan to the next watch group. */
class RotateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store(ctx)
        if (!store.monitoring) return
        store.rotationIndex = store.rotationIndex + 1
        Ble.start(ctx, store)
    }
}
