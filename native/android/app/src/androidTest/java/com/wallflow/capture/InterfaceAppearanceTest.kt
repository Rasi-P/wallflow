package com.wallflow.capture

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class InterfaceAppearanceTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context get() = test.targetContext

    @Test fun bundledWorkspaceUpdatesNativeSystemBarsThroughItsBridge() {
        assumeTrue(context.packageName.endsWith(".uireview") && Build.VERSION.SDK_INT >= 30)
        val workspace = start(WorkspaceActivity::class.java)
        try {
            val web = webView(workspace)
            waitFor(web, "document.querySelector('.sign-in') !== null && !!window.WallflowAndroid")
            choose(web, "dark")
            waitForCondition { context.wallflowUsesDarkTheme() }
            assertBars(workspace, false)
            choose(web, "light")
            waitForCondition { !context.wallflowUsesDarkTheme() }
            assertBars(workspace, true)
        } finally { test.runOnMainSync { workspace.finish() } }
    }

    @Test fun nativeComposerUsesTheSamePersistedTheme() {
        assumeTrue(context.packageName.endsWith(".uireview"))
        assertTrue(context.saveInterfaceTheme("dark"))
        assertFalse(context.saveInterfaceTheme("unsupported"))
        val capture = start(WidgetCaptureActivity::class.java)
        try {
            val web = webView(capture)
            waitFor(web, """document.documentElement.dataset.widgetTheme === "dark" &&
                getComputedStyle(document.querySelector('.widget-note')).color === "rgb(247, 234, 217)" """)
        } finally {
            test.runOnMainSync { capture.finish() }
            context.saveInterfaceTheme("system")
        }
    }

    @Test fun composerKeepsDoneWithinViewWhenTheAndroidKeyboardOpens() {
        assumeTrue(context.packageName.endsWith(".uireview"))
        val expiry = System.currentTimeMillis() / 1000 + 600
        val session = Session(BuildConfig.SUPABASE_URL, "fixture", "fixture", "fixture", expiry)
        val vault = Vault(context)
        vault.write("session", session.serialize())
        assertTrue(context.saveInterfaceTheme("dark"))
        val capture = start(WidgetCaptureActivity::class.java)
        try {
            val web = webView(capture)
            waitFor(web, "document.querySelector('.inline-note-title') !== null")
            val before = evaluate(web, "innerHeight").toInt()
            tap(web, ".inline-note-title")
            waitForCondition { evaluate(web, "innerHeight").toIntOrNull()?.let { it < before - 64 } == true }
            waitFor(web, """document.activeElement.matches('.inline-note-title') &&
                document.querySelector('.widget-done').getBoundingClientRect().bottom <= innerHeight""")
            tap(web, ".checklist-add input")
            waitFor(web, """document.activeElement.matches('.checklist-add input') &&
                document.querySelector('.widget-done').getBoundingClientRect().bottom <= innerHeight""")
        } finally {
            test.runOnMainSync { capture.finish() }
            context.saveInterfaceTheme("system")
            vault.write("session", "")
        }
    }

    @Test fun workspaceSearchFitsAboveTheAndroidKeyboard() {
        assumeTrue(context.packageName.endsWith(".uireview"))
        val workspace = start(WorkspaceActivity::class.java)
        try {
            val web = webView(workspace)
            waitFor(web, "document.querySelector('.sign-in') !== null && !!window.WallflowAndroid")
            choose(web, "dark")
            // Exercise the bundled workspace with its browser-storage fallback in
            // this isolated build, without provisioning an account or using a server.
            test.runOnMainSync {
                WebViewCompat.removeWebMessageListener(web, "WallflowAndroid")
                web.reload()
            }
            waitFor(web, """[...document.querySelectorAll('button')].some(button =>
                button.textContent.includes('Use this browser only'))""")
            evaluate(web, """[...document.querySelectorAll('button')].find(button =>
                button.textContent.includes('Use this browser only')).click()""")
            waitFor(web, "document.querySelector('.wallflow-app') !== null")
            val before = evaluate(web, "innerHeight").toInt()
            tap(web, "[data-tour-anchor='find']")
            waitFor(web, "document.querySelector('.search-field input') !== null")
            tap(web, ".search-field input")
            waitForCondition { evaluate(web, "innerHeight").toIntOrNull()?.let { it < before - 64 } == true }
            waitFor(web, """document.activeElement.matches('.search-field input') &&
                document.querySelector('.search-modal .modal-header').getBoundingClientRect().bottom <= innerHeight &&
                document.querySelector('.search-modal').getBoundingClientRect().bottom <= innerHeight + 1""")
        } finally {
            test.runOnMainSync { workspace.finish() }
            context.saveInterfaceTheme("system")
        }
    }

    private fun <T : Activity> start(activity: Class<T>): Activity =
        test.startActivitySync(Intent(context, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun webView(activity: Activity): WebView {
        fun find(view: View): WebView? = when (view) {
            is WebView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        var web: WebView? = null
        waitForCondition { test.runOnMainSync { web = find(activity.window.decorView) }; web != null }
        return checkNotNull(web)
    }

    private fun evaluate(web: WebView, source: String): String {
        val result = CountDownLatch(1)
        var value = ""
        test.runOnMainSync { web.evaluateJavascript(source) { value = it ?: ""; result.countDown() } }
        assertTrue(result.await(5, TimeUnit.SECONDS))
        return value
    }

    private fun waitFor(web: WebView, source: String) = waitForCondition { evaluate(web, source) == "true" }

    private fun choose(web: WebView, theme: String) {
        evaluate(web, """localStorage.setItem('wallflow:mobile-theme', '$theme');
            window.dispatchEvent(new StorageEvent('storage', {key:'wallflow:mobile-theme'}));""")
        waitFor(web, """document.documentElement.dataset.wallTheme === "$theme" """)
    }

    private fun tap(web: WebView, selector: String) {
        val escaped = JSONObject.quote(selector)
        val reported = JSONObject(evaluate(web, """(() => {
            const field = document.querySelector($escaped)
            field.scrollIntoView({block:'center'})
            const box = field.getBoundingClientRect()
            return {x:(box.left+box.width/2)*devicePixelRatio,y:(box.top+box.height/2)*devicePixelRatio}
        })()"""))
        val offset = IntArray(2)
        test.runOnMainSync { web.getLocationOnScreen(offset) }
        val time = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                offset[0] + reported.getDouble("x").toFloat(), offset[1] + reported.getDouble("y").toFloat(), 0)
            try { assertTrue(test.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

    private fun waitForCondition(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            if (condition()) return
            Thread.sleep(80)
        }
        assertTrue(condition())
    }

    private fun assertBars(activity: Activity, light: Boolean) {
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        test.runOnMainSync {
            assertEquals(if (light) mask else 0, activity.window.insetsController!!.systemBarsAppearance and mask)
        }
    }
}
