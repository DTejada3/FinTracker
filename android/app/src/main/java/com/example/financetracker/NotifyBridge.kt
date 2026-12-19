package com.example.financetracker

import android.Manifest
import android.net.Uri
import android.os.Build
import android.webkit.JavascriptInterface

/**
 * window.FinanceTrackerAndroid in the WebView. It answers only while the Finance Tracker page
 * itself is showing, so another site opened in the WebView can't use it.
 */
class NotifyBridge(private val activity: MainActivity) {
    @Volatile var pageUrl: String? = null

    private fun trusted(): Boolean {
        val uri = pageUrl?.let(Uri::parse) ?: return false
        return uri.scheme == "https" && uri.host == TRACKER_HOST &&
            (uri.port == -1 || uri.port == 443) && uri.path?.startsWith("/FinTracker/") == true
    }

    /** "granted", "denied", or "default" when Android can still ask. */
    @JavascriptInterface
    fun notificationPermission(): String {
        if (!trusted()) return "denied"
        return activity.notificationState()
    }

    /** Shows Android's permission prompt; the answer arrives in window.financeTrackerNotifyPermission. */
    @JavascriptInterface
    fun requestNotifications() {
        if (!trusted()) return
        activity.runOnUiThread { activity.requestNotificationPermission() }
    }

    /** A JSON array of { id, at (ms), title, body }. Replaces every alarm set before. */
    @JavascriptInterface
    fun scheduleReminders(json: String?) {
        if (!trusted() || json == null) return
        ReminderAlarms.save(activity.applicationContext, json)
    }

    companion object {
        const val NAME = "FinanceTrackerAndroid"
        val PERMISSION = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    }
}
