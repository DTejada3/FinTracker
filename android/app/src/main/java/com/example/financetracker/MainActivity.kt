package com.example.financetracker

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.financetracker.ui.theme.FinanceTrackerTheme
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import org.json.JSONObject

internal const val TRACKER_HOST = "dtejada3.github.io"
private const val TRACKER_URL = "https://$TRACKER_HOST/FinTracker/home/?webview=1&driveAuth=1"
private const val HANDLE_WEB_BACK =
    "typeof window.financeTrackerBack === 'function' && window.financeTrackerBack()"

private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
private val AUTH_REQUEST_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
private data class DriveAuthRequest(val view: WebView, val id: String)

private fun isTrackerPage(url: String?): Boolean {
    val uri = url?.let(Uri::parse) ?: return false
    return uri.scheme == "https" && uri.host == TRACKER_HOST &&
        (uri.port == -1 || uri.port == 443) && uri.path == "/FinTracker/home/" &&
        uri.getQueryParameter("driveAuth") == "1"
}

// Schemes the WebView handles itself; every other scheme (fb:, mailto:, tel:, intent:...) belongs to another app.
private val WEBVIEW_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript", "file")

private fun onTrackerSite(url: String?): Boolean {
    val uri = url?.let(Uri::parse) ?: return false
    return uri.scheme == "https" && uri.host == TRACKER_HOST && uri.path?.startsWith("/FinTracker/") == true
}

/** Opens a link outside the app: in the app that handles it, else the browser. False when nothing can open it. */
internal fun openExternally(activity: Activity, uri: Uri): Boolean {
    val intent = try {
        if (uri.scheme.equals("intent", ignoreCase = true)) {
            // Only the target and data are kept, never a specific component, so a page can't open private screens.
            val parsed = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            val target = Intent(Intent.ACTION_VIEW, parsed.data).apply { parsed.getPackage()?.let { setPackage(it) } }
            if (target.data == null) {
                val fallback = parsed.getStringExtra("browser_fallback_url")?.let(Uri::parse)
                if (fallback?.scheme == "https" || fallback?.scheme == "http") Intent(Intent.ACTION_VIEW, fallback) else return false
            } else target
        } else Intent(Intent.ACTION_VIEW, uri)
    } catch (_: Exception) { return false }
    intent.addCategory(Intent.CATEGORY_BROWSABLE)
    intent.component = null
    intent.selector = null
    return try { activity.startActivity(intent); true } catch (_: Exception) {
        // An intent: link whose app isn't installed can still name a web page to open instead.
        val fallback = if (uri.scheme.equals("intent", ignoreCase = true)) try {
            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")?.let(Uri::parse)
        } catch (_: Exception) { null } else null
        if (fallback != null && (fallback.scheme == "https" || fallback.scheme == "http")) try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, fallback).addCategory(Intent.CATEGORY_BROWSABLE)); true
        } catch (_: Exception) { false } else false
    }
}

class MainActivity : ComponentActivity() {
    var webView: WebView? = null
    val bridge by lazy { NotifyBridge(this, this) }
    // Registered before the activity starts, as Android requires for result launchers.
    val pictureChooser = PictureChooser(this)
    val fileSaver = FileSaver(this, { folder, name ->
        webView?.evaluateJavascript("window.financeTrackerFolder?.(${JSONObject.quote(folder)}, ${JSONObject.quote(name)})", null)
    }) { id, status, name ->
        webView?.evaluateJavascript(
            "window.financeTrackerFileSaved?.(${JSONObject.quote(id)}, ${JSONObject.quote(status)}, ${JSONObject.quote(name)})", null
        )
    }
    private var pendingOpenView: String? = null
    private var pageReady = false

    private val notificationPrompt =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { reportNotificationState() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ReminderAlarms.ensureChannel(this)
        ReminderUpkeep.start(this)
        fileSaver.clearOld()
        pendingOpenView = openViewOf(intent)
        setContent {
            FinanceTrackerTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    FinanceWebApp(
                        activity = this,
                        onExit = { finish() },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }

    override fun onStart() { super.onStart(); inForeground = true }
    override fun onStop() { super.onStop(); inForeground = false }

    override fun onResume() {
        super.onResume()
        // Back from Android's settings: set alarms the right way and refresh the checklist.
        ReminderAlarms.reschedule(this, catchUp = false)
        webView?.evaluateJavascript("window.financeTrackerDeliveryChanged?.()", null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openViewOf(intent)?.let { pendingOpenView = it; if (pageReady) flushOpenView() }
    }

    private fun openViewOf(intent: Intent?) =
        intent?.getStringExtra(ReminderAlarms.EXTRA_OPEN_VIEW)?.takeIf { it == "reminders" }

    /** Called when the tracker page has loaded; opens the view a tapped notification asked for. */
    fun onTrackerPageReady() { pageReady = true; flushOpenView() }
    fun onPageLeft() { pageReady = false }

    private fun flushOpenView() {
        val view = pendingOpenView ?: return
        pendingOpenView = null
        // The page finishes starting up just after it loads, so wait a moment before switching view.
        webView?.postDelayed({
            webView?.evaluateJavascript("window.financeTrackerOpen?.(\"$view\")", null)
        }, 1200)
    }

    private val notifyPrefs get() = getSharedPreferences("notify", MODE_PRIVATE)

    /** "granted", "denied", or "default" when Android can still show its prompt. */
    fun notificationState(): String {
        if (ReminderAlarms.canNotify(this)) return "granted"
        val permission = NotifyBridge.PERMISSION ?: return "denied"
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) return "denied"
        if (!notifyPrefs.getBoolean("asked", false)) return "default"
        return if (shouldShowRequestPermissionRationale(permission)) "default" else "denied"
    }

    fun requestNotificationPermission() {
        val permission = NotifyBridge.PERMISSION
        when {
            ReminderAlarms.canNotify(this) -> reportNotificationState()
            permission != null && notificationState() == "default" -> {
                notifyPrefs.edit().putBoolean("asked", true).apply()
                notificationPrompt.launch(permission)
            }
            else -> {
                // Android won't ask again: open this app's notification settings instead.
                try {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                } catch (_: Exception) {
                }
                reportNotificationState()
            }
        }
    }

    private fun reportNotificationState() {
        val state = notificationState()
        if (state == "granted") ReminderAlarms.reschedule(this)
        webView?.evaluateJavascript("window.financeTrackerNotifyPermission?.(\"$state\")", null)
        // Right after notifications are allowed, ask once to lift battery limits on reminders.
        if (state == "granted" && !notifyPrefs.getBoolean("askedBattery", false) &&
            !ReminderHealth.batteryUnrestricted(this)
        ) {
            notifyPrefs.edit().putBoolean("askedBattery", true).apply()
            requestBatteryExemption()
        }
    }

    /** Opens the Android screen for one Reminder delivery checklist item. */
    fun fixDelivery(kind: String) {
        when (kind) {
            "notifications" -> requestNotificationPermission()
            "channel" -> openSettings(
                if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, ReminderAlarms.CHANNEL_ID)
                else null
            )
            "battery" -> requestBatteryExemption()
            "exact" -> openSettings(
                if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
                else null
            )
            else -> openSettings(null)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        // A "Restricted" app stays restricted after this prompt, so send the person to its settings.
        if (Build.VERSION.SDK_INT < 23 || ReminderHealth.backgroundRestricted(this)) return openSettings(null)
        if (ReminderHealth.batteryUnrestricted(this)) return
        openSettings(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    /** Starts [intent], or this app's settings page when there is none or it can't open. */
    private fun openSettings(intent: Intent?) {
        val appPage = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        try {
            startActivity(intent ?: appPage)
        } catch (_: Exception) {
            try { startActivity(appPage) } catch (_: Exception) { }
        }
    }

    companion object {
        /** The app is on screen; background sync waits until it isn't. */
        @Volatile var inForeground = false
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FinanceWebApp(activity: MainActivity, onExit: () -> Unit, modifier: Modifier = Modifier) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var checkingBack by remember { mutableStateOf(false) }
    var showExitDialog by remember { mutableStateOf(false) }

    var pendingDriveAuth by remember { mutableStateOf<DriveAuthRequest?>(null) }

    fun finishDriveAuth(token: String?, error: String? = null) {
        val request = pendingDriveAuth ?: return
        pendingDriveAuth = null
        if (webView !== request.view || !isTrackerPage(request.view.url)) return
        val tokenJson = token?.let(JSONObject::quote) ?: "null"
        val errorJson = error?.let(JSONObject::quote) ?: "null"
        val idJson = JSONObject.quote(request.id)
        request.view.evaluateJavascript(
            "window.financeTrackerDriveToken?.($idJson, $tokenJson, $errorJson)", null
        )
    }

    fun useDriveToken(result: AuthorizationResult) {
        val token = result.accessToken
        if (token.isNullOrEmpty() || DRIVE_SCOPE !in result.grantedScopes) {
            finishDriveAuth(null, "Google Drive access was not granted.")
        } else finishDriveAuth(token)
    }

    val driveAuthorization = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val request = pendingDriveAuth
        if (request != null) {
            val data = activityResult.data
            if (activityResult.resultCode != Activity.RESULT_OK || data == null) {
                finishDriveAuth(null, "Google sign-in was canceled.")
            } else {
                try {
                    useDriveToken(Identity.getAuthorizationClient(request.view.context)
                        .getAuthorizationResultFromIntent(data))
                } catch (_: Exception) {
                    finishDriveAuth(null, "Google sign-in could not be completed.")
                }
            }
        }
    }

    BackHandler(enabled = !showExitDialog) {
        if (checkingBack) return@BackHandler
        val view = webView
        fun goBackOrConfirmExit() {
            if (view?.canGoBack() == true) view.goBack() else showExitDialog = true
        }

        val url = view?.url?.let(Uri::parse)
        if (view != null && url?.scheme == "https" && url.host == TRACKER_HOST &&
            url.path?.startsWith("/FinTracker/") == true
        ) {
            checkingBack = true
            view.evaluateJavascript(HANDLE_WEB_BACK) { handled ->
                checkingBack = false
                if (webView === view && handled != "true") goBackOrConfirmExit()
            }
        } else {
            goBackOrConfirmExit()
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize().imePadding(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    WebView.setWebContentsDebuggingEnabled(true)
                }
                addJavascriptInterface(activity.bridge, NotifyBridge.NAME)
                webChromeClient = object : WebChromeClient() {
                    override fun onShowFileChooser(
                        view: WebView, filePathCallback: ValueCallback<Array<Uri>>, params: FileChooserParams
                    ): Boolean {
                        if (!isTrackerPage(view.url)) { filePathCallback.onReceiveValue(null); return true }
                        return activity.pictureChooser.show(filePathCallback, params)
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        activity.bridge.pageUrl = url
                        activity.onPageLeft()
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        activity.bridge.pageUrl = url
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        activity.bridge.pageUrl = view.url
                        if (isTrackerPage(url) && isTrackerPage(view.url)) {
                            view.evaluateJavascript("window.financeTrackerDriveReady?.()", null)
                            activity.onTrackerPageReady()
                        }
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val uri = request.url
                        val scheme = uri.scheme?.lowercase()
                        if (scheme != "fintracker-auth") {
                            // Links to other sites and apps open outside, so the tracker stays on screen behind them.
                            if (scheme !in WEBVIEW_SCHEMES) {
                                if (!openExternally(activity, uri) && request.isForMainFrame && request.hasGesture()) {
                                    android.widget.Toast.makeText(view.context, "No app can open this link.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                                return true
                            }
                            if ((scheme == "http" || scheme == "https") && uri.host != TRACKER_HOST &&
                                request.isForMainFrame && onTrackerSite(view.url)
                            ) {
                                if (!openExternally(activity, uri)) {
                                    android.widget.Toast.makeText(view.context, "No browser can open this link.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                                return true
                            }
                            return false
                        }
                        val id = uri.lastPathSegment
                        if (!request.isForMainFrame || !request.hasGesture() || !isTrackerPage(view.url) ||
                            uri.host != "authorize" || id == null || !AUTH_REQUEST_ID.matches(id) ||
                            pendingDriveAuth != null
                        ) return true

                        pendingDriveAuth = DriveAuthRequest(view, id)
                        val authorization = AuthorizationRequest.builder()
                            .setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
                            .build()
                        Identity.getAuthorizationClient(view.context).authorize(authorization)
                            .addOnSuccessListener { result ->
                                if (result.hasResolution()) {
                                    val intent = result.pendingIntent
                                    if (intent == null) finishDriveAuth(null, "Google sign-in could not start.")
                                    else try {
                                        driveAuthorization.launch(IntentSenderRequest.Builder(intent).build())
                                    } catch (_: Exception) {
                                        finishDriveAuth(null, "Google sign-in could not start.")
                                    }
                                } else useDriveToken(result)
                            }
                            .addOnFailureListener {
                                finishDriveAuth(null, "Google sign-in could not start. Check the app’s Google Cloud configuration.")
                            }
                        return true
                    }
                }
                webView = this
                activity.webView = this
                loadUrl(TRACKER_URL)
            }
        },
        onRelease = { view ->
            if (webView === view) webView = null
            if (activity.webView === view) activity.webView = null
            view.destroy()
        }
    )

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Leave Finance Tracker?") },
            text = { Text("Any unsaved entry will be lost.") },
            confirmButton = { TextButton(onClick = onExit) { Text("Exit") } },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) { Text("Stay") }
            }
        )
    }
}

