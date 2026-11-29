package com.wallflow.capture

import android.app.Activity
import android.content.res.Configuration
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

class WidgetCaptureActivity : Activity() {
    private val app get() = application as WallflowApplication
    private lateinit var stage: FrameLayout
    private lateinit var scrim: View
    private var web: WebView? = null
    private var owner: String? = null
    private var saving = false
    private var closing = false
    private var revealed = false
    private var bridgeReady = false
    private var target: WidgetEdit? = null
    private var stopObserving: (() -> Unit)? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::closeComposer)
        }
        val root = FrameLayout(this)
        scrim = View(this).apply {
            setBackgroundColor(0x43000000)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            alpha = 0f
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                stage.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                insets
            }
        }
        setContentView(root)
        stopObserving = app.observe { state ->
            if (owner != null && state.account != owner) {
                saving = false
                destroyEditor()
                closeComposer()
            }
        }
        openEditor()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (saving || closing) return
        setIntent(intent)
        owner = null
        target = null
        revealed = false
        bridgeReady = false
        destroyEditor()
        stage.removeAllViews()
        openEditor()
    }

    @Deprecated("Back dispatch below Android 13")
    override fun onBackPressed() = closeComposer()

    override fun onPause() {
        web?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onDestroy() {
        stopObserving?.invoke()
        destroyEditor()
        super.onDestroy()
    }

    private fun openEditor() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            unavailable("Update Android System WebView to use Quick Capture.")
            return
        }
        val resources = WidgetAssets(this)
        WebView.setWebContentsDebuggingEnabled(false)
        val editor = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            alpha = 0f
            with(settings) {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
            }
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = resources.load(request)
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && web === view) unavailable("Quick Capture couldn’t load. Close and try again.")
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (web === view) unavailable("Quick Capture stopped. Close and try again.")
                    return true
                }
            }
        }
        web = editor
        WebViewCompat.addWebMessageListener(editor, "WallflowWidget", setOf(WIDGET_ORIGIN)) { sender, message, origin, mainFrame, reply ->
            if (mainFrame && origin.isWidgetOrigin() && sender === web && sender.url == WIDGET_ENTRY) {
                receive(sender, message.data, reply)
            }
        }
        stage.addView(editor, FrameLayout.LayoutParams(-1, -1))
        editor.loadUrl(WIDGET_ENTRY)
        stage.postDelayed({
            if (!closing && !bridgeReady && web === editor) unavailable("Quick Capture couldn’t start. Close and try again.")
        }, 8_000)
    }

    private fun receive(view: WebView, raw: String?, reply: JavaScriptReplyProxy) {
        if (closing || raw.isNullOrEmpty() || raw.length > 20_000) return
        val request = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (request.optString("type")) {
            "ready" -> {
                bridgeReady = true
                stage.postDelayed({ if (!closing && web === view) reveal(view, JSONObject()) }, 350)
                val preview = intent.action == CaptureWidget.OPEN_PREVIEW
                val replyAccount = account@{ account: String?, note: RecentNote? ->
                    if (closing || web !== view) return@account
                    owner = account
                    target = note?.let { WidgetEdit(it.board, it.note) }
                    val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    reply.postMessage(JSONObject().put("type", "account").put("signedIn", account != null)
                        .put("dark", dark).put("preview", preview).put("note", note?.note ?: JSONObject.NULL).toString())
                }
                if (preview) {
                    app.widgetPreview(intent.getStringExtra("scope").orEmpty(), intent.getStringExtra("board").orEmpty(),
                        intent.getStringExtra("note").orEmpty(), replyAccount)
                } else {
                    app.widgetCaptureOwner { replyAccount(it, null) }
                }
            }
            "show" -> reveal(view, request)
            "cancel" -> closeComposer()
            "save" -> {
                val account = owner ?: return
                if (saving) return
                val original = target
                if (intent.action == CaptureWidget.OPEN_PREVIEW && original == null) return
                val note = runCatching { WidgetNote.read(request.getJSONObject("note"), allowEmpty = original != null) }.getOrNull()
                if (note == null) {
                    replyError(reply, "Check the note and task fields, then try again.")
                    return
                }
                saving = true
                app.saveFromWidget(account, note, original) { failure ->
                    if (isDestroyed) return@saveFromWidget
                    saving = false
                    if (failure == null) {
                        Toast.makeText(this, if (original == null) "Note queued for sync" else "Edit queued for sync", Toast.LENGTH_SHORT).show()
                        closeComposer()
                    } else if (web === view) replyError(reply, failure)
                }
            }
        }
    }

    private fun replyError(reply: JavaScriptReplyProxy, message: String) {
        reply.postMessage(JSONObject().put("type", "error").put("message", message).toString())
    }

    private fun reveal(view: WebView, bounds: JSONObject) {
        if (revealed) return
        revealed = true
        val source: Rect? = intent.sourceBounds
        val width = bounds.optDouble("width", 0.0)
        val height = bounds.optDouble("height", 0.0)
        val x = bounds.optDouble("x", -1.0)
        val y = bounds.optDouble("y", -1.0)
        val density = resources.displayMetrics.density
        view.scaleX = 0.93f
        view.scaleY = 0.93f
        if (source != null && source.width() > 0 && source.height() > 0 &&
            width > 0 && height > 0 && x >= 0 && y >= 0 && (x + width) * density <= view.width + 2 &&
            (y + height) * density <= view.height + 2) {
            val point = IntArray(2).also(view::getLocationOnScreen)
            view.pivotX = ((x + width / 2) * density).toFloat()
            view.pivotY = ((y + height / 2) * density).toFloat()
            view.translationX = source.exactCenterX() - (point[0] + view.pivotX)
            view.translationY = source.exactCenterY() - (point[1] + view.pivotY)
            view.scaleX = (source.width() / (width * density)).toFloat().coerceIn(0.42f, 0.94f)
            view.scaleY = (source.height() / (height * density)).toFloat().coerceIn(0.42f, 0.94f)
        }
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
            .setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        scrim.animate().alpha(1f).setDuration(180).start()
    }

    private fun unavailable(message: String) {
        destroyEditor()
        scrim.alpha = 1f
        stage.addView(Button(this).apply {
            text = "$message  Close"
            isAllCaps = false
            setOnClickListener { closeComposer() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun destroyEditor() {
        web?.let {
            web = null
            stage.removeView(it)
            it.destroy()
        }
    }

    private fun closeComposer() {
        if (saving || closing || isFinishing) return
        closing = true
        web?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        val editor = web
        if (editor == null || !revealed) {
            finishComposer()
            return
        }
        scrim.animate().alpha(0f).setDuration(130).start()
        editor.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(130).withEndAction(::finishComposer).start()
    }

    private fun finishComposer() {
        finish()
        if (Build.VERSION.SDK_INT < 34) overridePendingTransition(0, 0)
    }
}
