package dev.buzzkill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.buzzkill.core.MakerTracker
import dev.buzzkill.core.Watch

/**
 * Active mode: an unfiltered scan in a foreground service that sees every BLE
 * advert and matches all watched manufacturers in code, including IEEE OUI
 * entries that hardware filters can't express. No filter-slot limit, but it
 * costs real battery, and Android pauses unfiltered scans while the screen is
 * off (it resumes them when the screen comes back on).
 *
 * Only manufacturer watches are handled here; enrolled devices stay with the
 * background scan. Sightings are merged into the same store the background
 * receiver uses, so the two never alert twice for the same maker.
 */
class ActiveScanService : Service() {
    private lateinit var store: Store
    private val handler = Handler(Looper.getMainLooper())
    private var watches: List<Watch> = emptyList()
    private var makers: MakerTracker? = null
    /** Address → last time a matching advert was seen, for the notification count. */
    private val matching = HashMap<String, Long>()
    private var scanning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RELOAD -> {
                if (scanning) { load(); updateNotification() } else stopSelf()
                return START_NOT_STICKY
            }
        }
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ACTIVE_ID, notification(), type)
        } catch (e: RuntimeException) {
            // Android 14+ refuses a connected-device service without Bluetooth permissions.
            Notifications.scanProblem(this, "Active scan couldn't start: ${e.message}")
            stopSelf(); return START_NOT_STICKY
        }
        running = true
        load()
        startScan()
        handler.removeCallbacks(tick); handler.postDelayed(tick, TICK_MS)
        handler.removeCallbacks(restart); handler.postDelayed(restart, RESTART_MS)
        return START_NOT_STICKY
    }

    private fun load() {
        persist()
        watches = store.watches
        makers = MakerTracker(watches, ScanResultReceiver.COOLDOWN_MS, store.rssiMin, store.makerSeen)
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) = handle(listOf(result))
        override fun onBatchScanResults(results: MutableList<ScanResult>) = handle(results)
        override fun onScanFailed(errorCode: Int) {
            Notifications.scanProblem(this@ActiveScanService, "Active scan stopped: ${Ble.describe(errorCode)}")
            stopSelf()
        }
    }

    private fun handle(results: List<ScanResult>) {
        val m = makers ?: return
        val now = System.currentTimeMillis()
        val adverts = results.map { it.toAdvert() }
        adverts.filter { a -> watches.any { it.matches(a) } }.forEach { matching[it.address] = now }
        m.onFound(adverts, now).forEach { Notifications.post(this, it) }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
        if (scanner == null) {
            Notifications.scanProblem(this, "Active scan: ${Ble.describe(Ble.NO_ADAPTER)}")
            stopSelf(); return
        }
        if (scanning) scanner.stopScan(callback)
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), callback)
        scanning = true
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner?.stopScan(callback)
        scanning = false
    }

    /** Saves sightings (merged with the background receiver's) and refreshes the notification. */
    private val tick = object : Runnable {
        override fun run() {
            persist()
            updateNotification()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Android downgrades scans that run over 30 minutes; restarting resets that. */
    private val restart = object : Runnable {
        override fun run() {
            startScan()
            handler.postDelayed(this, RESTART_MS)
        }
    }

    private fun persist() {
        val m = makers ?: return
        val merged = store.mergeMakerSeen(m.lastSeen)
        m.lastSeen.putAll(merged)
    }

    private fun notification() = Notifications.active(this, summary(), PendingIntent.getService(
        this, 0, Intent(this, ActiveScanService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
    ))

    private fun summary(): String {
        val cutoff = System.currentTimeMillis() - IN_RANGE_MS
        matching.values.removeAll { it < cutoff }
        return "Watching ${watches.size} maker(s) · ${matching.size} matching device(s) in the last 2 min"
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        if (Notifications.canPost(this)) NotificationManagerCompat.from(this).notify(Notifications.ACTIVE_ID, notification())
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopScan()
        persist()
        running = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "dev.buzzkill.ACTIVE_STOP"
        const val ACTION_RELOAD = "dev.buzzkill.ACTIVE_RELOAD"
        private const val TICK_MS = 10_000L
        private const val RESTART_MS = 25 * 60 * 1000L
        private const val IN_RANGE_MS = 2 * 60 * 1000L

        /** In-process flag: it dies with the service's process, so it can't go stale. */
        @Volatile var running = false
            private set

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, ActiveScanService::class.java))
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ActiveScanService::class.java)) }

        /** Picks up changed watches; does nothing if the service isn't running. */
        fun reloadIfRunning(ctx: Context) {
            if (running) ctx.startService(Intent(ctx, ActiveScanService::class.java).setAction(ACTION_RELOAD))
        }
    }
}
