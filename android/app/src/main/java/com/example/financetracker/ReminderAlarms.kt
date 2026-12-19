package com.example.financetracker

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reminder alerts handed over by the web app (window.FinanceTrackerAndroid.scheduleReminders).
 * Each alert gets an Android alarm, so its notification shows at the right time even when the
 * app is closed. The list is kept so alarms can be set again after a restart or an app update.
 */
object ReminderAlarms {
    const val CHANNEL_ID = "reminders"
    const val ACTION_REMINDER = "com.example.financetracker.REMINDER"
    const val EXTRA_TITLE = "title"
    const val EXTRA_BODY = "body"
    const val EXTRA_OPEN_VIEW = "openView"
    private const val PREFS = "reminder_alarms"
    private const val KEY_LIST = "list"
    private const val KEY_IDS = "ids"
    private const val MAX_ALERTS = 300
    // Alerts missed while the phone was off still show after a restart, up to 2 days late.
    private const val CATCH_UP_MS = 2 * 24 * 60 * 60 * 1000L

    private data class Alert(val id: String, val at: Long, val title: String, val body: String)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Reminders you set in Finance Tracker" }
        )
    }

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** Replaces the saved list with [json] from the web app and sets its alarms. */
    fun save(context: Context, json: String) {
        if (json.length > 400_000) return
        val alerts = parse(json) ?: return
        prefs(context).edit().putString(KEY_LIST, json).apply()
        schedule(context, alerts)
    }

    /**
     * Sets the saved alarms again, e.g. after a restart. An alert whose time passed while its alarm
     * couldn't go off (the phone was off) shows now, if it is less than 2 days late.
     */
    fun reschedule(context: Context) {
        val alerts = parse(prefs(context).getString(KEY_LIST, null) ?: return) ?: return
        val now = System.currentTimeMillis()
        alerts.filter { it.at <= now && it.at > now - CATCH_UP_MS }.forEach { show(context, it.id, it.title, it.body) }
        val upcoming = alerts.filter { it.at > now }
        if (upcoming.size != alerts.size) store(context, upcoming)
        schedule(context, upcoming)
    }

    /** Drops an alert that has gone off, so a restart doesn't show it again. */
    fun forget(context: Context, id: String) {
        val alerts = parse(prefs(context).getString(KEY_LIST, null) ?: return) ?: return
        val rest = alerts.filter { it.id != id }
        if (rest.size != alerts.size) store(context, rest)
    }

    private fun store(context: Context, alerts: List<Alert>) {
        val array = JSONArray()
        alerts.forEach { array.put(JSONObject().put("id", it.id).put("at", it.at).put("title", it.title).put("body", it.body)) }
        prefs(context).edit().putString(KEY_LIST, array.toString()).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun parse(json: String): List<Alert>? = try {
        val array = JSONArray(json)
        (0 until minOf(array.length(), MAX_ALERTS)).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").take(200)
            val at = o.optLong("at", 0L)
            if (id.isEmpty() || at <= 0L) null
            else Alert(id, at, o.optString("title").take(200).ifBlank { "Reminder" }, o.optString("body").take(1000))
        }
    } catch (_: Exception) {
        null
    }

    // The data URI makes each alert's PendingIntent unique, so it can be found again to cancel.
    private fun intentFor(context: Context, id: String) = Intent(context, ReminderReceiver::class.java)
        .setAction(ACTION_REMINDER)
        .setData(Uri.parse("fintracker-reminder://alert/" + Uri.encode(id)))

    private fun schedule(context: Context, alerts: List<Alert>) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        prefs(context).getStringSet(KEY_IDS, emptySet())?.forEach { id ->
            alarms.cancel(PendingIntent.getBroadcast(context, 0, intentFor(context, id), flags))
        }
        val now = System.currentTimeMillis()
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        val ids = mutableSetOf<String>()
        alerts.filter { it.at > now }.forEach { a ->
            val pending = PendingIntent.getBroadcast(
                context, 0,
                intentFor(context, a.id).putExtra(EXTRA_TITLE, a.title).putExtra(EXTRA_BODY, a.body),
                flags
            )
            try {
                if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.at, pending)
                else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.at, pending)
                ids.add(a.id)
            } catch (_: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.at, pending)
                ids.add(a.id)
            }
        }
        prefs(context).edit().putStringSet(KEY_IDS, ids).apply()
    }

    fun show(context: Context, id: String, title: String, body: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_VIEW, "reminders")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(
            context, id.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id.hashCode(), notification)
        } catch (_: SecurityException) {
        }
    }
}

/** Shows a reminder when its alarm goes off. Not exported: only this app's alarms reach it. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderAlarms.ACTION_REMINDER) return
        val id = intent.data?.lastPathSegment ?: return
        ReminderAlarms.show(
            context, id,
            intent.getStringExtra(ReminderAlarms.EXTRA_TITLE) ?: "Reminder",
            intent.getStringExtra(ReminderAlarms.EXTRA_BODY) ?: ""
        )
        ReminderAlarms.forget(context, id)
    }
}

/** Sets the alarms again after a restart, an app update or a clock change (system broadcasts only). */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> ReminderAlarms.reschedule(context)
        }
    }
}
