package dev.buzzkill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.ParcelUuid
import dev.buzzkill.core.Advert
import dev.buzzkill.core.Device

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
 */
object Ble {
    const val ACTION_RESULT = "dev.buzzkill.SCAN_RESULT"

    private fun scanner(ctx: Context) =
        ctx.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, ScanResultReceiver::class.java).setAction(ACTION_RESULT),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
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

    /** True when the chip can report FIRST_MATCH / MATCH_LOST itself. */
    fun hardwareLost(ctx: Context) =
        ctx.getSystemService(BluetoothManager::class.java).adapter?.isOffloadedFilteringSupported == true

    @SuppressLint("MissingPermission")
    fun start(ctx: Context, devices: List<Device>): Boolean {
        val scanner = scanner(ctx) ?: return false
        if (devices.isEmpty()) return false
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setReportDelay(0)
            .apply {
                if (hardwareLost(ctx)) {
                    setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH or ScanSettings.CALLBACK_TYPE_MATCH_LOST)
                    setMatchMode(ScanSettings.MATCH_MODE_STICKY)
                    setNumOfMatches(ScanSettings.MATCH_NUM_FEW_ADVERTISEMENT)
                }
            }
            .build()
        scanner.stopScan(pendingIntent(ctx))
        return scanner.startScan(filtersFor(devices), settings, pendingIntent(ctx)) == 0
    }

    @SuppressLint("MissingPermission")
    fun stop(ctx: Context) {
        scanner(ctx)?.stopScan(pendingIntent(ctx))
    }
}
