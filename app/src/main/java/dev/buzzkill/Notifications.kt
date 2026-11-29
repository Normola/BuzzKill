package dev.buzzkill

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.buzzkill.core.Event

object Notifications {
    private const val CHANNEL = "detections"
    private const val PROBLEMS = "problems"
    const val ACTIVE = "active"
    const val ACTIVE_ID = 1
    private const val PROBLEM_ID = 2

    fun ensureChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(CHANNEL, "Device detections", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(PROBLEMS, "Scan problems", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(ACTIVE, "Active scan", NotificationManager.IMPORTANCE_LOW),
        ))
    }

    fun canPost(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    fun post(ctx: Context, event: Event) {
        if (!canPost(ctx)) return
        ensureChannel(ctx)
        val (title, text) = when (event) {
            is Event.Detected -> "Detected: ${event.label}" to "${event.address}  RSSI ${event.rssi} dBm"
            is Event.Lost -> "Out of range: ${event.label}" to "No longer advertising nearby"
            is Event.MakerNearby -> "Nearby: ${event.label} device" to
                "${event.key}  ·  ${event.address}  RSSI ${event.rssi} dBm"
        }
        val id = when (event) {
            is Event.MakerNearby -> "maker:${event.key}".hashCode()
            else -> event.label.hashCode()
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    /** Scan failures, so a dead scan doesn't look like an empty room. */
    fun scanProblem(ctx: Context, text: String) {
        if (!canPost(ctx)) return
        ensureChannel(ctx)
        val n = NotificationCompat.Builder(ctx, PROBLEMS)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("BuzzKill scan problem")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(PROBLEM_ID, n)
    }

    /** The ongoing notification a foreground service must show. */
    fun active(ctx: Context, text: String, stop: PendingIntent): Notification {
        ensureChannel(ctx)
        return NotificationCompat.Builder(ctx, ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Active scan running")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(0, "Stop", stop)
            .build()
    }
}
