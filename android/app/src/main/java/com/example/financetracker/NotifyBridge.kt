package com.example.financetracker

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.webkit.JavascriptInterface

/**
 * window.FinanceTrackerAndroid in the WebView. It answers only while the Finance Tracker page
 * itself is showing, so another site opened in the WebView can't use it. [activity] is null in the
 * hidden background-sync WebView, where nothing can be shown on screen.
 */
class NotifyBridge(
    context: Context,
    private val activity: MainActivity?,
    private val onBackgroundSyncDone: ((String) -> Unit)? = null
) {
    private val appContext = context.applicationContext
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
        return activity?.notificationState() ?: if (ReminderAlarms.canNotify(appContext)) "granted" else "denied"
    }

    /** Shows Android's permission prompt; the answer arrives in window.financeTrackerNotifyPermission. */
    @JavascriptInterface
    fun requestNotifications() {
        if (!trusted()) return
        activity?.runOnUiThread { activity.requestNotificationPermission() }
    }

    /** A JSON array of { id, at (ms), title, body }. Replaces every alarm set before. */
    @JavascriptInterface
    fun scheduleReminders(json: String?) {
        if (!trusted() || json == null) return
        ReminderAlarms.save(appContext, json)
    }

    /** JSON for the Reminder delivery checklist; see [ReminderHealth.status]. */
    @JavascriptInterface
    fun deliveryStatus(): String {
        if (!trusted()) return "{}"
        return ReminderHealth.status(appContext)
    }

    /**
     * Opens the Android screen that fixes one checklist item: notifications, channel, battery,
     * exact or app (the app's own settings page). The page hears window.financeTrackerDeliveryChanged
     * when the person comes back.
     */
    @JavascriptInterface
    fun fixDelivery(kind: String?) {
        if (!trusted() || kind == null) return
        activity?.runOnUiThread { activity.fixDelivery(kind) }
    }

    /** The hidden background-sync page has finished; [status] is ok, offline, signin, failed and so on. */
    @JavascriptInterface
    fun backgroundSyncDone(status: String?) {
        if (!trusted()) return
        onBackgroundSyncDone?.invoke(status ?: "done")
    }

    companion object {
        const val NAME = "FinanceTrackerAndroid"
        val PERMISSION = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    }
}
