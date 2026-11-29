package dev.buzzkill

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.buzzkill.core.Event

object Notifications {
    private const val CHANNEL = "detections"

    fun ensureChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Device detections", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    fun post(ctx: Context, event: Event) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val (title, text) = when (event) {
            is Event.Detected -> "Detected: ${event.label}" to "${event.address}  RSSI ${event.rssi} dBm"
            is Event.Lost -> "Out of range: ${event.label}" to "No longer advertising nearby"
            is Event.MakerNearby -> "Nearby: ${event.label} device" to
                "Company ID 0x%04X  ·  %s  RSSI %d dBm".format(event.companyId, event.address, event.rssi)
        }
        val id = when (event) {
            is Event.MakerNearby -> "maker:${event.companyId}".hashCode()
            else -> event.label.hashCode()
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }
}
