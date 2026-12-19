package com.example.financetracker

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Runs about every 6 hours, also while the app is closed and after a restart. It sets any missing
 * reminder alarms again, picks up reminders changed on other devices (background sync), and warns
 * when the alerts handed over by the web app are about to run out.
 */
class ReminderUpkeep(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        ReminderAlarms.reschedule(context)
        // Only once the app has handed over reminders on this phone, and never while it is open.
        if (ReminderAlarms.hasList(context) && !MainActivity.inForeground) {
            ReminderHealth.recordBackgroundSync(context, BackgroundSync.run(context))
        }
        ReminderAlarms.checkStale(context)
        return Result.success()
    }

    companion object {
        private const val NAME = "reminder-upkeep"

        /** Starts the job; one already set up keeps its timing. */
        fun start(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReminderUpkeep>(6, TimeUnit.HOURS, 1, TimeUnit.HOURS).build()
            try {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } catch (_: Exception) {
            }
        }

        /** Runs the job once now, for checking it on a test device. */
        fun runNow(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    "$NAME-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ReminderUpkeep>().build()
                )
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * adb shell am broadcast -a com.example.financetracker.RUN_UPKEEP -n com.example.financetracker/.ReminderUpkeepTrigger
 * Only senders holding android.permission.DUMP (the adb shell, not other apps) can reach it.
 */
class ReminderUpkeepTrigger : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "com.example.financetracker.RUN_UPKEEP") ReminderUpkeep.runNow(context)
    }
}

/**
 * Opens the tracker in a WebView that is never shown. The page signs in with the saved session,
 * syncs, hands the latest reminders to [NotifyBridge.scheduleReminders] and then calls
 * backgroundSyncDone. If the saved sign-in no longer works, the page reports "signin" and nothing
 * else happens until the app is opened.
 */
object BackgroundSync {
    private const val URL = "https://$TRACKER_HOST/FinTracker/home/?webview=1&driveAuth=1&bgsync=1"
    private const val TIMEOUT_MS = 90_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context): String = withContext(Dispatchers.Main) {
        var view: WebView? = null
        val status = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val webView = try {
                    WebView(context.applicationContext)
                } catch (_: Exception) {
                    cont.resume("nowebview"); return@suspendCancellableCoroutine
                }
                view = webView
                // Not webView.post: a view that is never shown on screen never runs posted work.
                val main = Handler(Looper.getMainLooper())
                val bridge = NotifyBridge(context.applicationContext, null) { result ->
                    main.post { if (cont.isActive) cont.resume(result.take(40)) }
                }
                webView.settings.javaScriptEnabled = true
                webView.settings.domStorageEnabled = true
                if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    WebView.setWebContentsDebuggingEnabled(true)
                    webView.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            Log.d("FTBgSync", message.message().take(300))
                            return true
                        }
                    }
                }
                webView.addJavascriptInterface(bridge, NotifyBridge.NAME)
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) { bridge.pageUrl = url }
                    override fun doUpdateVisitedHistory(v: WebView, url: String, isReload: Boolean) { bridge.pageUrl = url }
                    override fun onPageFinished(v: WebView, url: String) { bridge.pageUrl = v.url }
                    // Stay on the tracker page: no sign-in screens or other sites in the background.
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val uri: Uri = request.url
                        return !(uri.scheme == "https" && uri.host == TRACKER_HOST &&
                            uri.path?.startsWith("/FinTracker/") == true)
                    }
                }
                webView.loadUrl(URL)
            }
        } ?: "timeout"
        view?.let { it.stopLoading(); it.destroy() }
        status
    }
}
