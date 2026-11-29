package com.wallflow.capture

import android.app.job.JobScheduler
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetReviewTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context get() = test.targetContext

    @Test fun rendersAllLauncherSizesFromEncryptedCache() {
        isolatedPackage()
        val snapshot = seedCache()
        val sizes = listOf(
            Triple("1x1", SizeF(74f, 74f), 0),
            Triple("2x1", SizeF(164f, 74f), 2),
            Triple("2x2", SizeF(170f, 158f), 4),
            Triple("4x2", SizeF(345f, 158f), 6),
            Triple("4x4", SizeF(345f, 342f), 8),
        )
        val directory = File(context.cacheDir, "widget-review").apply { mkdirs() }
        val density = context.resources.displayMetrics.density
        test.runOnMainSync {
            for ((index, fixture) in sizes.withIndex()) {
                val (name, size, count) = fixture
                val host = AppWidgetHostView(context)
                host.updateAppWidget(CaptureWidget.views(context, 7200 + index, size, snapshot, true))
                host.setPadding(0, 0, 0, 0)
                val width = (size.width * density).roundToInt()
                val height = (size.height * density).roundToInt()
                host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                host.layout(0, 0, width, height)
                if (count == 0) {
                    assertTrue(host.findViewById<View>(R.id.widget_root).hasOnClickListeners())
                    assertEquals("Add a quick note", host.findViewById<TextView>(R.id.widget_label).text.toString())
                } else {
                    val grid = host.findViewById<LinearLayout>(R.id.widget_grid)
                    assertEquals(count, (0 until grid.childCount).sumOf { (grid.getChildAt(it) as LinearLayout).childCount })
                    assertEquals(snapshot.notes.first().note.getString("title"),
                        host.findViewById<TextView>(R.id.widget_note_title).text.toString())
                    assertTrue(host.findViewById<View>(R.id.widget_refresh).hasOnClickListeners())
                    assertTrue(host.findViewById<View>(R.id.widget_add).hasOnClickListeners())
                    assertTrue(host.findViewById<View>(R.id.widget_card).hasOnClickListeners())
                    assertTrue(host.findViewById<View>(R.id.widget_next).hasOnClickListeners())
                    val description = host.findViewById<TextView>(R.id.widget_note_body)
                    assertTrue("$name description fits in the tile", description.height >= description.layout.getLineBottom(0))
                    if (name == "2x2") {
                        assertEquals(0, host.findViewById<TextView>(R.id.widget_note_title).layout.getEllipsisCount(0))
                        assertEquals(0, host.findViewById<TextView>(R.id.widget_note_time).layout.getEllipsisCount(0))
                    }
                }
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                host.draw(Canvas(image))
                File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertPreview(snapshot, "fixture-owner", snapshot.notes.first().id)
        Vault(context).write("session", session("different-fixture-owner").serialize())
        assertPreview(snapshot, "different-fixture-owner", null)
    }

    @Test fun installedProviderReceivesRefreshAndPaginationActions() {
        isolatedPackage()
        val snapshot = seedCache()
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 7116)
        val id = host.allocateAppWidgetId()
        val size = SizeF(170f, 158f)
        val provider = ComponentName(context, CaptureWidget::class.java)
        val options = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, size.width.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, size.height.toInt())
        }
        try {
            test.uiAutomation.adoptShellPermissionIdentity("android.permission.BIND_APPWIDGET")
            try {
                assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider, options))
            } finally {
                test.uiAutomation.dropShellPermissionIdentity()
            }
            assertTrue(manager.getAppWidgetIds(provider).contains(id))
            val scheduler = context.getSystemService(JobScheduler::class.java)
            scheduler.cancel(4140)
            test.runOnMainSync {
                val view = CaptureWidget.views(context, id, size, snapshot, true).apply(context, null)
                assertTrue(view.findViewById<View>(R.id.widget_refresh).performClick())
                assertTrue(view.findViewById<View>(R.id.widget_next).performClick())
            }
            val pages = context.getSharedPreferences("wallflow-widget-pages", Context.MODE_PRIVATE)
            val deadline = System.currentTimeMillis() + 5_000L
            while (pages.getInt(id.toString(), 0) != 1 && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(1, pages.getInt(id.toString(), 0))
            assertNotNull(scheduler.getPendingJob(4140))
            test.runOnMainSync {
                val view = CaptureWidget.views(context, id, size, snapshot, true).apply(context, null)
                assertEquals("2 of 3", view.findViewById<TextView>(R.id.widget_page_label).text.toString())
                assertEquals(snapshot.notes[4].note.getString("title"),
                    view.findViewById<TextView>(R.id.widget_note_title).text.toString())
                assertTrue(view.findViewById<View>(R.id.widget_previous).performClick())
            }
        } finally {
            host.deleteAppWidgetId(id)
        }
    }

    @Test fun noteAndPlusOpenThePrivateOverlays() {
        isolatedPackage()
        val snapshot = seedCache()
        val home = test.startActivitySync(Intent(context, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            for ((button, action) in listOf(R.id.widget_card to CaptureWidget.OPEN_PREVIEW,
                R.id.widget_add to CaptureWidget.captureIntent(context, 7340).action)) {
                val monitor = test.addMonitor(WidgetCaptureActivity::class.java.name, null, false)
                test.runOnMainSync {
                    val view = CaptureWidget.views(home, 7340, SizeF(170f, 158f), snapshot, true).apply(home, null)
                    home.setContentView(view)
                    assertTrue(view.findViewById<View>(button).performClick())
                }
                val opened = test.waitForMonitorWithTimeout(monitor, 5_000L)
                assertNotNull(opened)
                assertEquals(action, opened.intent.action)
                if (button == R.id.widget_card) {
                    assertEquals(snapshot.scope, opened.intent.getStringExtra("scope"))
                    assertEquals(snapshot.notes[0].id, opened.intent.getStringExtra("note"))
                }
                test.runOnMainSync { opened.finish() }
                test.waitForIdleSync()
            }
        } finally {
            test.runOnMainSync { home.finish() }
        }
    }

    private fun isolatedPackage() {
        assumeTrue(context.packageName == "com.wallflow.capture.widgetreview" && BuildConfig.SUPABASE_URL.isBlank())
    }

    private fun session(owner: String) = Session(BuildConfig.SUPABASE_URL, owner, "local-fixture", "local-fixture",
        System.currentTimeMillis() / 1000 + 3600)

    private fun seedCache(): RecentNotes {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val reminder = today.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        fun note(id: Int, title: String, body: String, color: String) = JSONObject().put("id", "fixture-$id")
            .put("title", title).put("body", body).put("color", color)
        fun task(text: String) = JSONArray().put(JSONObject().put("id", "fixture-item").put("text", text).put("done", false))
        val notes = listOf(
            note(0, "ydgfjbjwhmfb", "Quick notes ✍", "blue").put("dueDate", today.toString())
                .put("reminder", JSONObject().put("id", "fixture-reminder").put("at", reminder)),
            note(1, "inn gas", "A priority note", "violet").put("priority", "high"),
            note(2, "qewdo", "", "yellow").put("dueDate", today.plusDays(1).toString()).put("checklist", task("Plan next steps")),
            note(3, "one day", "", "cream").put("dueDate", LocalDate.of(today.year, 12, 3).toString()).put("checklist", task("Complete the draft")),
            note(4, "Reading list", "A few pages tonight", "mint"),
            note(5, "Sketch ideas", "Try two versions", "pink"),
            note(6, "Workshop", "", "white").put("checklist", task("Bring paper")),
            note(7, "Spring plans", "Choose a weekend", "green"),
            note(8, "Build notes", "Review the checklist", "grey"),
            note(9, "For later", "Pick up on Friday", "cream"),
        )
        val board = "fixture-board"
        val head = JSONObject().put("revision", "2").put("workspace", JSONObject()
            .put("activeBoardId", board).put("boardOrder", JSONArray().put(board))
            .put("boards", JSONObject().put(board, JSONObject().put("document", JSONObject().put("notes", JSONArray(notes.reversed()))))))
        val snapshot = RecentNotes.fromHead(head, null, System.currentTimeMillis())
        val vault = Vault(context)
        vault.write("session", session("fixture-owner").serialize())
        vault.write("boards", JSONObject().put("project", BuildConfig.SUPABASE_URL).put("owner", "fixture-owner")
            .put("active", board).put("boards", JSONArray().put(JSONObject().put("id", board).put("name", "Fixture wall")))
            .put("recent", snapshot.serialize()).toString())
        return RecentNotes.restore(JSONObject(checkNotNull(vault.read("boards"))).getJSONObject("recent"))
    }

    private fun assertPreview(snapshot: RecentNotes, expectedOwner: String, expectedId: String?) {
        val ready = CountDownLatch(1)
        val note = snapshot.notes.first()
        var result: Pair<String?, String?>? = null
        (context.applicationContext as WallflowApplication).widgetPreview(snapshot.scope, note.board, note.id) { owner, found ->
            result = owner to found?.id
            ready.countDown()
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        assertEquals(expectedOwner to expectedId, result)
    }
}
