package com.wallflow.capture

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureWidgetTest {
    @Test fun remoteViewOpensOnlyTheHomeScreenComposer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val view = CaptureWidget.views(context, 7).apply(context, FrameLayout(context))
            assertEquals("Add a quick note", view.findViewById<TextView>(R.id.widget_label).text.toString())
            assertTrue(view.findViewById<View>(R.id.widget_root).hasOnClickListeners())
            val intent = CaptureWidget.captureIntent(context, 7)
            val target = ComponentName(context, WidgetCaptureActivity::class.java)
            assertEquals(target, intent.component)
            assertNull(intent.data)
            assertEquals(7, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            val activity = context.packageManager.getActivityInfo(target, 0)
            assertFalse(activity.exported)
            assertEquals("${context.packageName}.widgetcapture", activity.taskAffinity)
        }
    }
}
