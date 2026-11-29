package dev.buzzkill

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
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
import dev.buzzkill.core.CompanyDirectory
import dev.buzzkill.core.Device
import dev.buzzkill.core.match

/**
 * Two lists: enrolled lab devices, and a short foreground scan used to enrol
 * new ones. Enrolment is always a deliberate tap on a device in front of you.
 * Manufacturer alerts are set up on the Manufacturers screen.
 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var activeBtn: Button
    private lateinit var budgetBtn: Button
    private lateinit var enrolledAdapter: ArrayAdapter<String>
    private lateinit var scanAdapter: ArrayAdapter<String>
    private val seen = linkedMapOf<String, Advert>()
    private val handler = Handler(Looper.getMainLooper())
    private var companies: CompanyDirectory? = null
    /** Watched manufacturers, read once per foreground scan. */
    private var watchList: List<dev.buzzkill.core.Watch> = emptyList()

    /** Maker shown next to a device, from the downloaded registries if present. */
    private fun maker(a: Advert) = companies?.makerOf(a)?.name?.let { "  · $it" } ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notifications.ensureChannel(this)

        status = TextView(this).apply { setPadding(0, 0, 0, 24) }
        toggle = Button(this).apply { setOnClickListener { toggleMonitoring() } }
        activeBtn = Button(this).apply { setOnClickListener { toggleActive() } }
        budgetBtn = Button(this).apply { setOnClickListener { cycleBudget() } }
        val scanBtn = Button(this).apply { text = "Scan 10 s to enrol"; setOnClickListener { foregroundScan() } }
        val companiesBtn = Button(this).apply {
            text = "Manufacturers"
            setOnClickListener { startActivity(Intent(this@MainActivity, CompaniesActivity::class.java)) }
        }
        val rulesBtn = Button(this).apply {
            text = "Watch rules"
            setOnClickListener { startActivity(Intent(this@MainActivity, RulesActivity::class.java)) }
        }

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
            addView(LinearLayout(this@MainActivity).apply {
                addView(activeBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(budgetBtn, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(LinearLayout(this@MainActivity).apply {
                addView(companiesBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(rulesBtn, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(TextView(this@MainActivity).apply { text = "Enrolled (long-press to remove)" })
            addView(enrolledList, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(scanBtn)
            addView(TextView(this@MainActivity).apply { text = "Nearby (tap to enrol)" })
            addView(scanList, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        requestPermissions()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        CompanyRepo.load(this) { companies = it; refresh() }
    }

    private fun refresh() {
        enrolledAdapter.clear()
        enrolledAdapter.addAll(store.devices.map { d ->
            "${d.label}  ${d.address}  ${d.name ?: ""}" + maker(Advert(d.address, d.name, 0, d.serviceUuids, d.manufacturerIds))
        })
        toggle.text = if (store.monitoring) "Stop background monitoring" else "Start background monitoring"
        activeBtn.text = if (ActiveScanService.running) "Stop active scan" else "Active scan (more battery)"
        budgetBtn.text = "Filter slots: ${store.filterBudget}"
        status.text = buildString {
            val plan = Ble.plan(store)
            val bg = store.backgroundWatches.size
            append(if (store.monitoring) "Background: ${store.devices.size} device(s), $bg watch(es)" else "Background: idle")
            append("  ·  RSSI floor ${store.rssiMin} dBm")
            append("\nFilters: ${plan.filterCount} of ${store.filterBudget} (${plan.deviceFilters} for devices)")
            if (plan.groups.size > 1) {
                append("\nMakers rotate in ${plan.groups.size} groups, ${Ble.ROTATE_MS / 60_000} min each (on group ${plan.index + 1})")
            }
            val activeOnly = store.watches.size - bg
            if (activeOnly > 0) append("\n$activeOnly name-prefix rule(s) only work in the active scan")
            if (ActiveScanService.running) append("\nActive scan: all ${store.watches.size} watch(es), screen on only")
            if (!Ble.hardwareLost(this@MainActivity)) append("\nNo hardware lost-detection: out-of-range alerts are delayed")
            if (store.lastScanError != 0) {
                val at = java.text.DateFormat.getDateTimeInstance().format(store.lastScanErrorAt)
                append("\nLast scan error ($at): ${Ble.describe(store.lastScanError)}")
            }
        }
    }

    private fun toggleMonitoring() {
        if (store.monitoring) {
            Ble.stop(this); store.monitoring = false
        } else {
            store.lastScanError = 0
            val code = Ble.start(this, store)
            if (code == 0) store.monitoring = true else toast("Could not start: ${Ble.describe(code)}")
        }
        refresh()
    }

    private fun toggleActive() {
        if (ActiveScanService.running) ActiveScanService.stop(this)
        else if (store.watches.isEmpty()) return toast("Set a manufacturer alert or add a watch rule first")
        else ActiveScanService.start(this)
        handler.postDelayed({ refresh() }, 300)
    }

    /** Manual override for the filter budget; it also shrinks itself on "out of slots" errors. */
    private fun cycleBudget() {
        val steps = listOf(4, 8, 12, 16, 24, 32)
        store.filterBudget = steps.firstOrNull { it > store.filterBudget } ?: steps.first()
        Ble.restartIfMonitoring(this, store)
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
                val tag = (if (enrolled.match(a) != null) "  [enrolled]" else "") +
                    (if (watchList.any { it.matches(a) }) "  [watched maker]" else "")
                "${a.address}  ${a.rssi} dBm  ${a.name ?: "(no name)"}${maker(a)}$tag"
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun foregroundScan() {
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
            ?: return toast("Bluetooth is off")
        seen.clear(); scanAdapter.clear()
        watchList = store.watches
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        handler.postDelayed({ scanner.stopScan(callback) }, 10_000)
    }

    private fun promptEnroll(a: Advert) {
        val input = EditText(this).apply { hint = "Label, e.g. lab-01" }
        AlertDialog.Builder(this)
            .setTitle("Enrol ${a.address}?")
            .setMessage("Name: ${a.name}\nMaker: ${companies?.makerOf(a)?.name ?: "unknown"}\nUUIDs: ${a.serviceUuids}\nMfr IDs: ${a.manufacturerIds}")
            .setView(input)
            .setPositiveButton("Enrol") { _, _ ->
                val label = input.text.toString().trim()
                if (label.isEmpty() || store.devices.any { it.label == label }) return@setPositiveButton toast("Label empty or taken")
                store.devices = store.devices + Device(label, a.address, a.name, a.serviceUuids, a.manufacturerIds)
                Ble.restartIfMonitoring(this, store)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(d: Device) {
        AlertDialog.Builder(this).setTitle("Remove ${d.label}?")
            .setPositiveButton("Remove") { _, _ ->
                store.devices = store.devices - d
                Ble.restartIfMonitoring(this, store)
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
