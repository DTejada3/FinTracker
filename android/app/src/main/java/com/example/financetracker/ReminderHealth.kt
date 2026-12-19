package com.example.financetracker

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import org.json.JSONObject

/**
 * What can keep a reminder from showing while the app is closed, for the Reminder delivery
 * checklist on the Reminders tab (window.FinanceTrackerAndroid.deliveryStatus()).
 */
object ReminderHealth {
    private const val PREFS = "reminder_health"

    /** "ok", "low" (alerts arrive silently, without popping up) or "off". */
    fun channelState(context: Context): String {
        if (Build.VERSION.SDK_INT < 26) return "ok"
        val channel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(ReminderAlarms.CHANNEL_ID) ?: return "ok"
        return when {
            channel.importance == NotificationManager.IMPORTANCE_NONE -> "off"
            channel.importance < NotificationManager.IMPORTANCE_HIGH -> "low"
            else -> "ok"
        }
    }

    /** Android's battery optimization leaves the app alone. */
    fun batteryUnrestricted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val power = context.getSystemService(PowerManager::class.java) ?: return true
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** The person set the app to "Restricted" in its battery settings (Android 9+). */
    fun backgroundRestricted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
    }

    fun exactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() != false
    }

    fun recordBackgroundSync(context: Context, status: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("syncAt", System.currentTimeMillis()).putString("syncStatus", status).apply()
    }

    fun status(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return JSONObject()
            .put("notifications", ReminderAlarms.canNotify(context))
            .put("channel", channelState(context))
            .put("battery", batteryUnrestricted(context))
            .put("restricted", backgroundRestricted(context))
            .put("exact", exactAlarms(context))
            .put("brand", Build.MANUFACTURER.orEmpty())
            .put("alarms", ReminderAlarms.scheduledCount(context))
            .put("syncAt", prefs.getLong("syncAt", 0L))
            .put("syncStatus", prefs.getString("syncStatus", "") ?: "")
            .toString()
    }
}
