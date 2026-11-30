package com.wallflow.capture

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class WorkspaceActivity : Activity() {
    private val app get() = application as WallflowApplication
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private lateinit var root: FrameLayout
    private lateinit var splash: LinearLayout
    private var web: WebView? = null
    private var page: JavaScriptReplyProxy? = null
    private var stopObservingUpdates: (() -> Unit)? = null
    private var resumed = false
    private val checkForUpdate = Runnable { if (resumed) app.apkUpdates.check(manual = false) }
    private var stopObserving: (() -> Unit)? = null
    private var seenOwner: String? = null
    private var pageOwner: String? = null
    private var lastAuthMessage = ""
    private var signingIn = false
    private var backId = 0
    private var requestedBack: Int? = null
    private var online = false
    private var importing: Pair<Int, (Boolean, Any) -> Unit>? = null
    private var exporting: Pair<String, (Boolean) -> Unit>? = null
    private var permissionReply: ((Boolean, Any) -> Unit)? = null

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { connectivityChanged() }
        override fun onLost(network: Network) { connectivityChanged() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val background = workspaceBackground()
        root = FrameLayout(this).apply { setBackgroundColor(background) }
        splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(26), dp(24), dp(26), dp(24))
            setBackgroundColor(background)
        }
        root.addView(splash, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        setWindowInsets()
        applyWorkspaceTheme()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::goBack)
        }
        openWorkspace()
    }

    override fun onStart() {
        super.onStart()
        stopObserving = app.observe { state ->
            if (seenOwner != state.account) {
                if (seenOwner != null) notifications.cancelAll()
                seenOwner = state.account
                if (pageOwner != state.account) pageOwner = null
                event("session-changed") { put("owner", state.account ?: JSONObject.NULL) }
            }
            if (state.account != null) signingIn = false
            if (signingIn && state.account == null && state.message != lastAuthMessage && state.message.contains("sign-in", ignoreCase = true)) {
                signingIn = false
                Toast.makeText(this, state.message, Toast.LENGTH_LONG).show()
            }
            lastAuthMessage = state.message
        }
        runCatching { connectivity.registerDefaultNetworkCallback(network) }
        connectivityChanged()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        web?.onResume()
        if (stopObservingUpdates != null) app.apkUpdates.onResume()
        root.postDelayed(checkForUpdate, 2_500)
        event("resume")
        sendPermission()
    }

    override fun onPause() {
        resumed = false
        root.removeCallbacks(checkForUpdate)
        web?.onPause()
        super.onPause()
    }

    override fun onStop() {
        stopObserving?.invoke()
        stopObserving = null
        runCatching { connectivity.unregisterNetworkCallback(network) }
        super.onStop()
    }

    override fun onDestroy() {
        stopObservingUpdates?.invoke()
        importing = null
        permissionReply = null
        exporting = null
        destroyWorkspace()
        super.onDestroy()
    }

    @Deprecated("Android versions below API 33 use this callback.")
    override fun onBackPressed() = goBack()

    private fun setWindowInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                insets
            }
            root.requestApplyInsets()
        } else root.fitsSystemWindows = true
    }

    private fun workspaceBackground() = Color.parseColor(if (wallflowUsesDarkTheme()) "#24201D" else "#F4F0E8")

    private fun applyWorkspaceTheme() {
        val dark = wallflowUsesDarkTheme()
        val background = workspaceBackground()
        root.setBackgroundColor(background)
        splash.setBackgroundColor(background)
        web?.setBackgroundColor(background)
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            window.statusBarColor = background
            @Suppress("DEPRECATION")
            window.navigationBarColor = background
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun displaySplash(message: String, failed: Boolean = false) {
        splash.removeAllViews()
        val dark = wallflowUsesDarkTheme()
        fun TextView.splashInk() {
            if (dark) setTextColor(Color.parseColor("#F5EDE6"))
            else if (systemUsesDarkTheme()) setTextColor(Color.parseColor("#3F4139"))
        }
        splash.addView(TextView(this).apply { text = "WALLFLOW"; textSize = 29f; gravity = Gravity.CENTER; splashInk() })
        splash.addView(TextView(this).apply {
            text = message
            textSize = 16f
            gravity = Gravity.CENTER
            splashInk()
            setPadding(0, dp(12), 0, dp(18))
        })
        if (failed) {
            splash.addView(Button(this).apply { text = "Retry"; setOnClickListener { openWorkspace() } })
            splash.addView(Button(this).apply { text = "Quick Capture"; setOnClickListener { openCapture() } })
        } else splash.addView(ProgressBar(this).apply { contentDescription = "Loading workspace" })
        splash.visibility = View.VISIBLE
    }

    private fun openWorkspace() {
        destroyWorkspace()
        if (app.project.isBlank() || app.host.isBlank()) {
            displaySplash("This build needs the WALLFLOW website and Supabase project to sign in.", failed = true)
            return
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            displaySplash("Update Android System WebView to open the 3D workspace.", failed = true)
            return
        }
        displaySplash("Opening your wall…")
        val resources = WorkspaceAssets(this, app.project)
        WebView.setWebContentsDebuggingEnabled(false)
        val view = WebView(this)
        view.setBackgroundColor(workspaceBackground())
        web = view
        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.setNetworkAvailable(internetAvailable())
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = resources.load(request)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (request.isForMainFrame && uri.isWorkspacePage()) return false
                if (request.isForMainFrame && request.hasGesture() && uri.scheme == "https" && !uri.isWorkspaceOrigin()) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                }
                return true
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && web === view) displaySplash("WALLFLOW couldn’t load the workspace.", failed = true)
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (web === view) {
                    destroyWorkspace()
                    displaySplash("The workspace stopped rendering. Reopen it to recover your saved edits.", failed = true)
                }
                return true
            }
        }
        view.webChromeClient = WebChromeClient()
        WebViewCompat.addWebMessageListener(view, "WallflowAndroid", setOf(WORKSPACE_ORIGIN)) { sender, message, origin, mainFrame, reply ->
            if (mainFrame && origin.isWorkspaceOrigin() && sender === web) receive(sender, message.data, reply)
        }
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        view.loadUrl(WORKSPACE_ENTRY)
        root.postDelayed({
            if (web === view && page == null && splash.visibility == View.VISIBLE) {
                displaySplash("WALLFLOW couldn’t start the workspace.", failed = true)
            }
        }, 15_000)
    }

    private fun receive(sender: WebView, raw: String?, proxy: JavaScriptReplyProxy) {
        if (raw.isNullOrEmpty() || raw.length > MAX_EXPORT * 2) return
        val request = runCatching { JSONObject(raw) }.getOrNull() ?: return
        page = proxy
        val id = request.optInt("id")
        val reply: (Boolean, Any) -> Unit = { ok, value ->
            if (id > 0 && web === sender) {
                post(proxy, JSONObject().put("type", "reply").put("id", id).put("ok", ok).put("value", value))
            }
        }
        when (request.optString("type")) {
            "appearance" -> if (saveInterfaceTheme(request.optString("preference"))) applyWorkspaceTheme()
            "ready" -> { splash.visibility = View.GONE; sendPermission(); reply(true, JSONObject.NULL) }
            "session" -> app.workspaceCredential(internetAvailable()) { session, unavailable ->
                if (web === sender) pageOwner = session?.owner
                val value = if (session == null) JSONObject.NULL else JSONObject()
                    .put("project", session.project).put("owner", session.owner)
                    .put("accessToken", session.access).put("expiresAt", session.expires)
                reply(!unavailable, value)
            }
            "sign-in" -> app.beginSignIn(SignInDestination.WORKSPACE) { uri ->
                val launched = uri != null && !isFinishing && runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }.isSuccess
                signingIn = launched
                reply(launched, JSONObject.NULL)
            }
            "sign-out" -> app.signOut { reply(true, JSONObject.NULL) }
            "capture" -> { openCapture(); reply(true, JSONObject.NULL) }
            "workspace-revision" -> {
                val revision = request.optString("revision")
                val owner = pageOwner
                if (owner != null && revision.matches(Regex("[0-9]{1,19}"))) app.workspaceRevisionForWidget(owner, revision)
            }
            "back-result" -> if (requestedBack == id) {
                requestedBack = null
                if (!request.optBoolean("handled")) leaveWorkspace()
            }
            "export" -> saveBackup(request) { reply(it, JSONObject.NULL) }
            "import" -> openBackup(request.optInt("limit"), reply)
            "update-state" -> {
                if (stopObservingUpdates == null) {
                    stopObservingUpdates = app.apkUpdates.observe { state -> event("apk-update") { put("state", state) } }
                }
                reply(true, app.apkUpdates.snapshot())
            }
            "update-check" -> { app.apkUpdates.check(manual = true); reply(true, JSONObject.NULL) }
            "update-later" -> { app.apkUpdates.later(); reply(true, JSONObject.NULL) }
            "update-download" -> { if (resumed) app.apkUpdates.startDownload(); reply(resumed, JSONObject.NULL) }
            "update-cancel" -> { app.apkUpdates.cancel(); reply(true, JSONObject.NULL) }
            "update-install" -> {
                if (resumed) app.apkUpdates.startInstall { intent ->
                    resumed && !isFinishing && !isDestroyed && runCatching { startActivity(intent) }.isSuccess
                }
                reply(resumed, JSONObject.NULL)
            }
            "update-permission" -> {
                val allowed = resumed && runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
                }.isSuccess
                reply(allowed, JSONObject.NULL)
            }
            "request-notifications" -> requestNotifications(reply)
            "notification" -> showNotification(request.optString("tag"), request.optString("title"))
            else -> reply(false, JSONObject.NULL)
        }
    }

    private fun openCapture() = startActivity(Intent(this, CaptureActivity::class.java).setAction(CaptureWidget.OPEN_CAPTURE))

    private fun post(proxy: JavaScriptReplyProxy, message: JSONObject) {
        runCatching { proxy.postMessage(message.toString()) }
    }

    private fun event(type: String, data: JSONObject.() -> Unit = {}) {
        page?.let { post(it, JSONObject().put("type", type).apply(data)) }
    }

    private fun goBack() {
        if (requestedBack != null) return
        if (page == null) return leaveWorkspace()
        val id = --backId
        requestedBack = id
        event("back") { put("id", id) }
        root.postDelayed({
            if (requestedBack == id) { requestedBack = null; leaveWorkspace() }
        }, 350)
    }

    private fun leaveWorkspace() {
        if (web?.canGoBack() == true) web?.goBack() else finish()
    }

    private fun internetAvailable(): Boolean = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    private fun connectivityChanged() = runOnUiThread {
        val connected = internetAvailable()
        web?.setNetworkAvailable(connected)
        if (connected && !online) {
            event("verify-session")
            app.refresh()
        }
        online = connected
    }

    private fun destroyWorkspace() {
        page = null
        pageOwner = null
        requestedBack = null
        web?.let { view -> root.removeView(view); view.destroy() }
        web = null
    }

    private fun launchDocument(intent: Intent, code: Int) = runCatching { startActivityForResult(intent, code) }.isSuccess

    private fun openBackup(limit: Int, reply: (Boolean, Any) -> Unit) {
        if (importing != null || limit !in 1..MAX_EXPORT) return reply(false, JSONObject.NULL)
        importing = limit to reply
        if (!launchDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream")), OPEN_FILE)) {
            importing = null
            reply(false, JSONObject.NULL)
        }
    }

    private fun readBackup(uri: Uri, limit: Int): String? = contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var size = input.read(buffer)
        while (size >= 0) {
            if (output.size() + size > limit) return null
            output.write(buffer, 0, size)
            size = input.read(buffer)
        }
        output.toString("UTF-8")
    }

    private fun saveBackup(request: JSONObject, reply: (Boolean) -> Unit) {
        val filename = request.optString("filename")
        val content = request.optString("text")
        if (exporting != null || !filename.matches(Regex("wallflow-[A-Za-z0-9-]{1,80}\\.json")) || content.length > MAX_EXPORT) {
            return reply(false)
        }
        exporting = content to reply
        if (!launchDocument(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, filename), SAVE_FILE)) {
            exporting = null
            reply(false)
        }
    }

    @Deprecated("Uses the system document picker on all supported Android versions.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" }
        if (requestCode == OPEN_FILE) {
            val (limit, reply) = importing ?: return
            importing = null
            if (uri == null) return reply(resultCode == RESULT_CANCELED, JSONObject.NULL)
            Thread {
                val text = runCatching { readBackup(uri, limit) }.getOrNull()
                runOnUiThread { reply(text != null, text ?: JSONObject.NULL) }
            }.start()
        }
        if (requestCode == SAVE_FILE) {
            val (content, reply) = exporting ?: return
            exporting = null
            if (uri == null) return reply(resultCode == RESULT_CANCELED)
            Thread {
                val saved = runCatching { contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) } != null }.getOrDefault(false)
                runOnUiThread { reply(saved) }
            }.start()
        }
    }

    private fun permission(): String {
        if (notifications.areNotificationsEnabled()) return "granted"
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notification-permission-asked", false)) return "default"
        return "denied"
    }

    private fun sendPermission() = event("permission") { put("permission", permission()) }

    private fun requestNotifications(reply: (Boolean, Any) -> Unit) {
        if (Build.VERSION.SDK_INT < 33 || permission() != "default") return reply(true, permission())
        if (permissionReply != null) return reply(false, JSONObject.NULL)
        permissionReply = reply
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION)
    }

    @Deprecated("Uses the platform notification permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != NOTIFICATION_PERMISSION) return
        if (results.isNotEmpty()) getPreferences(MODE_PRIVATE).edit().putBoolean("notification-permission-asked", true).apply()
        sendPermission()
        permissionReply?.invoke(true, permission())
        permissionReply = null
    }

    private fun showNotification(tag: String, title: String) {
        if (permission() != "granted" || tag.length !in 1..240 || pageOwner == null) return
        notifications.createNotificationChannel(NotificationChannel(REMINDERS, "Workspace reminders", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = PendingIntent.getActivity(this, 0, open(this), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, REMINDERS).setSmallIcon(R.drawable.wallflow_reminder)
            .setContentTitle(title.take(100)).setContentText("A reminder from your WALLFLOW wall.")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(launch).build()
        runCatching { notifications.notify(tag, 1, notification) }
    }

    companion object {
        private const val MAX_EXPORT = 9_000_000
        private const val OPEN_FILE = 40
        private const val SAVE_FILE = 41
        private const val NOTIFICATION_PERMISSION = 42
        private const val REMINDERS = "wallflow-reminders"

        fun open(context: Context) = Intent(context, WorkspaceActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
