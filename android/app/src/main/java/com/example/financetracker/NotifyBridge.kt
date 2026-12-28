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

    /** Saving a file: see [FileSaver]. Returns the file's id, or "" when it can't be saved. */
    @JavascriptInterface
    fun saveFileStart(name: String?, mime: String?): String {
        if (!trusted() || name == null || mime == null) return ""
        return activity?.fileSaver?.start(name, mime) ?: ""
    }

    @JavascriptInterface
    fun saveFileAppend(id: String?, base64: String?): Boolean {
        if (!trusted() || id == null || base64 == null) return false
        return activity?.fileSaver?.append(id, base64) ?: false
    }

    /** The answer arrives in window.financeTrackerFileSaved(id, status, name). */
    @JavascriptInterface
    fun saveFileFinish(id: String?) {
        if (!trusted() || id == null) return
        activity?.fileSaver?.finish(id)
    }

    /** Android's folder picker. The answer arrives in window.financeTrackerFolder(address, name), both "" when closed. */
    @JavascriptInterface
    fun pickFolder(): Boolean {
        if (!trusted()) return false
        val saver = activity?.fileSaver ?: return false
        saver.pickFolder()
        return true
    }

    /** Like [saveFileFinish], but into a folder from [pickFolder]. */
    @JavascriptInterface
    fun saveFileFinishTo(id: String?, folder: String?) {
        if (!trusted() || id == null || folder == null) return
        activity?.fileSaver?.finish(id, folder)
    }

    /** False on Android 9 and older, where the person picks the place on Android's Save screen. */
    @JavascriptInterface
    fun savesToDownloads(): Boolean = Build.VERSION.SDK_INT >= 29

    /** Android's share menu for saved files; [ids] is a JSON array. False when they are no longer there. */
    @JavascriptInterface
    fun shareFiles(ids: String?): Boolean {
        if (!trusted() || ids == null) return false
        return activity?.fileSaver?.share(ids) ?: false
    }

    companion object {
        const val NAME = "FinanceTrackerAndroid"
        val PERMISSION = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    }
}
