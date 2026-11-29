package dev.buzzkill

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import dev.buzzkill.core.Advert
import dev.buzzkill.core.Device
import dev.buzzkill.core.match

/**
 * Two lists: enrolled lab devices, and a short foreground scan used to enrol
 * new ones. Enrolment is always a deliberate tap on a device in front of you.
 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var enrolledAdapter: ArrayAdapter<String>
    private lateinit var scanAdapter: ArrayAdapter<String>
    private val seen = linkedMapOf<String, Advert>()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notifications.ensureChannel(this)

        status = TextView(this).apply { setPadding(0, 0, 0, 24) }
        toggle = Button(this).apply { setOnClickListener { toggleMonitoring() } }
        val scanBtn = Button(this).apply { text = "Scan 10 s to enrol"; setOnClickListener { foregroundScan() } }

        enrolledAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1)
        scanAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1)
        val enrolledList = ListView(this).apply {
            adapter = enrolledAdapter
            setOnItemLongClickListener { _, _, pos, _ -> confirmRemove(store.devices[pos]); true }
        }
        val scanList = ListView(this).apply {
            adapter = scanAdapter
            setOnItemClickListener { _, _, pos, _ -> promptEnroll(seen.values.elementAt(pos)) }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            addView(status); addView(toggle)
            addView(TextView(this@MainActivity).apply { text = "Enrolled (long-press to remove)" })
            addView(enrolledList, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(scanBtn)
            addView(TextView(this@MainActivity).apply { text = "Nearby (tap to enrol)" })
            addView(scanList, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        requestPermissions()
        refresh()
    }

    private fun refresh() {
        enrolledAdapter.clear()
        enrolledAdapter.addAll(store.devices.map { "${it.label}  ${it.address}  ${it.name ?: ""}" })
        toggle.text = if (store.monitoring) "Stop background monitoring" else "Start background monitoring"
        status.text = buildString {
            append(if (store.monitoring) "Monitoring ${store.devices.size} device(s)" else "Idle")
            append("  ·  RSSI floor ${store.rssiMin} dBm")
            if (!Ble.hardwareLost(this@MainActivity)) append("\nNo hardware lost-detection: out-of-range alerts are delayed")
        }
    }

    private fun toggleMonitoring() {
        if (store.monitoring) {
            Ble.stop(this); store.monitoring = false
        } else if (Ble.start(this, store.devices)) {
            store.monitoring = true
        } else {
            toast("Could not start: enrol a device and check Bluetooth and permissions")
        }
        refresh()
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            seen[result.device.address] = result.toAdvert()
            val enrolled = store.devices
            scanAdapter.clear()
            scanAdapter.addAll(seen.values.sortedByDescending { it.rssi }.also {
                seen.clear(); it.forEach { a -> seen[a.address] = a }
            }.map { a ->
                val tag = if (enrolled.match(a) != null) "  [enrolled]" else ""
                "${a.address}  ${a.rssi} dBm  ${a.name ?: "(no name)"}$tag"
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun foregroundScan() {
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
            ?: return toast("Bluetooth is off")
        seen.clear(); scanAdapter.clear()
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        handler.postDelayed({ scanner.stopScan(callback) }, 10_000)
    }

    private fun promptEnroll(a: Advert) {
        val input = EditText(this).apply { hint = "Label, e.g. lab-01" }
        AlertDialog.Builder(this)
            .setTitle("Enrol ${a.address}?")
            .setMessage("Name: ${a.name}\nUUIDs: ${a.serviceUuids}\nMfr IDs: ${a.manufacturerIds}")
            .setView(input)
            .setPositiveButton("Enrol") { _, _ ->
                val label = input.text.toString().trim()
                if (label.isEmpty() || store.devices.any { it.label == label }) return@setPositiveButton toast("Label empty or taken")
                store.devices = store.devices + Device(label, a.address, a.name, a.serviceUuids, a.manufacturerIds)
                if (store.monitoring) Ble.start(this, store.devices)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(d: Device) {
        AlertDialog.Builder(this).setTitle("Remove ${d.label}?")
            .setPositiveButton("Remove") { _, _ ->
                store.devices = store.devices - d
                if (store.monitoring) { if (store.devices.isEmpty()) { Ble.stop(this); store.monitoring = false } else Ble.start(this, store.devices) }
                refresh()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun requestPermissions() {
        val perms = when {
            Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        // Android 10-11 grant background location separately, after foreground location.
        if (Build.VERSION.SDK_INT in 29..30 &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
