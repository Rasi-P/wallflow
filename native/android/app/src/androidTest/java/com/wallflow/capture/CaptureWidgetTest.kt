package com.wallflow.capture

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureWidgetTest {
    @Test fun remoteViewOpensOnlyTheHomeScreenComposer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val view = CaptureWidget.views(context, 7, SizeF(73f, 68f)).apply(context, FrameLayout(context))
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

    @Test fun recentLayoutsRenderCardsAndOpenPrivatePreview() {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        val notes = List(5) { index ->
            RecentNote("board", JSONObject().put("id", "note-$index").put("title", "Note $index").put("body", "Content"), 0)
        }
        val directory = RecentNotes("scope", "2", notes, JSONObject())
        test.runOnMainSync {
            val standard = CaptureWidget.views(context, 701, SizeF(150f, 152f), directory, true).apply(context, FrameLayout(context))
            val first = standard.findViewById<View>(R.id.widget_card)
            assertTrue(first.hasOnClickListeners())
            assertEquals("Note 0", first.findViewById<TextView>(R.id.widget_note_title).text.toString())
            assertEquals(View.VISIBLE, standard.findViewById<View>(R.id.widget_refresh).visibility)
            assertEquals("1 of 2", standard.findViewById<TextView>(R.id.widget_page_label).text.toString())

            val large = CaptureWidget.views(context, 702, SizeF(300f, 300f), directory, true).apply(context, FrameLayout(context))
            assertEquals(View.VISIBLE, large.findViewById<View>(R.id.widget_refresh).visibility)
            assertFalse(large.findViewById<View>(R.id.widget_next).hasOnClickListeners())
            val signedOut = CaptureWidget.views(context, 702, SizeF(300f, 152f), directory, false).apply(context, FrameLayout(context))
            assertNull(signedOut.findViewById<View>(R.id.widget_card))
        }
        val open = CaptureWidget.previewIntent(context, 702, "scope", notes.first())
        assertEquals(WidgetCaptureActivity::class.java.name, open.component?.className)
        assertEquals(CaptureWidget.OPEN_PREVIEW, open.action)
        assertEquals("scope", open.getStringExtra("scope"))
        assertEquals("note-0", open.getStringExtra("note"))
        assertFalse(open.toUri(Intent.URI_INTENT_SCHEME).contains("Content"))
    }
}
