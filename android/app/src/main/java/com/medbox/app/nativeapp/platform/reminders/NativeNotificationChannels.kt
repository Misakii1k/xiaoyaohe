package com.medbox.app.nativeapp.platform.reminders

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.medbox.app.AlarmContractBridge
import com.medbox.app.R

/**
 * Enforces strict separation between high-priority medication alarms and silent system/update notices:
 * - Medication alarms: `medication_alarm_v2` / `medication_strong_v3` (IMPORTANCE_HIGH)
 * - Inventory notices: `inventory_normal_v1` (IMPORTANCE_DEFAULT, silent vibration/lights off, no intake buttons)
 * - App update notices: `app_update_channel` (IMPORTANCE_LOW = 2, silent, no vibration, no banner, no intake buttons,
 *   NEVER posted as external system banner while app is in foreground).
 */
object NativeNotificationChannels {
    const val CHANNEL_ALARM = AlarmContractBridge.CHANNEL_ALARM
    const val CHANNEL_STRONG = AlarmContractBridge.CHANNEL_STRONG
    const val CHANNEL_INVENTORY = "inventory_normal_v1"
    const val CHANNEL_APP_UPDATE = "app_update_channel"

    const val UPDATE_NOTIFICATION_ID = 0x5550 // "UP"
    const val INVENTORY_NOTIFICATION_ID = 0x494E // "IN"

    fun ensureAllChannels(context: Context) {
        AlarmContractBridge.ensureAlarmChannels(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val inventory = NotificationChannel(
            CHANNEL_INVENTORY,
            "药量与常规提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "低库存与药品临期常规提醒"
            enableVibration(false)
            enableLights(false)
            setSound(null, null)
        }

        val update = NotificationChannel(
            CHANNEL_APP_UPDATE,
            "应用更新与系统消息",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "静默轻提醒，无声无振动不弹出顶部横幅"
            enableVibration(false)
            enableLights(false)
            setSound(null, null)
            setShowBadge(false)
        }

        manager.createNotificationChannel(inventory)
        manager.createNotificationChannel(update)
    }

    /**
     * Posts a strictly silent low-priority update notice ONLY when the app is NOT active in foreground.
     * Returns `true` if posted externally, `false` if suppressed due to foreground DND rule.
     */
    fun postSilentUpdateNotification(
        context: Context,
        title: String,
        body: String,
        contentIntent: PendingIntent?,
        isAppInForeground: Boolean
    ): Boolean {
        ensureAllChannels(context)
        // Foreground DND contract: never disturb active foreground users with system banners.
        if (isAppInForeground) return false
        if (!AlarmContractBridge.areNotificationsEnabled(context)) return false

        val notification = NotificationCompat.Builder(context, CHANNEL_APP_UPDATE)
            .setSmallIcon(R.drawable.ic_stat_medbox)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setOngoing(false)
            .setDefaults(0)
            .setSound(null)
            .setVibrate(null)
            .apply {
                if (contentIntent != null) setContentIntent(contentIntent)
            }
            .build()

        context.getSystemService(NotificationManager::class.java)
            ?.notify(UPDATE_NOTIFICATION_ID, notification)
        return true
    }

    fun cancelUpdateNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(UPDATE_NOTIFICATION_ID)
    }
}
