package com.wallflow.capture

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

class CaptureWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED, REFRESH -> {
                WidgetJobs.maintain(context)
                WidgetJobs.request(context)
                redraw(context)
            }
            PAGE -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
                if (id !in installed(context)) return
                val prefs = context.getSharedPreferences(PAGES, Context.MODE_PRIVATE)
                val page = intent.getIntExtra("page", 0).coerceIn(0, 11)
                prefs.edit().putInt(id.toString(), page).apply()
                redraw(context)
            }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetJobs.maintain(context)
        if (hasRecentLayouts(context)) WidgetJobs.request(context)
        redraw(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        WidgetJobs.maintain(context)
        if (sizes(options).any { WidgetSize.fit(it.width, it.height).columns > 0 }) WidgetJobs.request(context)
        redraw(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val editor = context.getSharedPreferences(PAGES, Context.MODE_PRIVATE).edit()
        for (id in ids) editor.remove(id.toString())
        editor.apply()
        WidgetJobs.maintain(context)
    }

    private fun redraw(context: Context) {
        val pending = goAsync()
        (context.applicationContext as WallflowApplication).renderWidgets { pending?.finish() }
    }

    companion object {
        internal const val OPEN_CAPTURE = "com.wallflow.capture.OPEN_CAPTURE"
        internal const val OPEN_PREVIEW = "com.wallflow.capture.WIDGET_PREVIEW"
        private const val REFRESH = "com.wallflow.capture.WIDGET_REFRESH"
        private const val PAGE = "com.wallflow.capture.WIDGET_PAGE"
        private const val PREFERENCES = "wallflow-widget-status"
        private const val PAGES = "wallflow-widget-pages"
        private const val PENDING = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        internal fun captureIntent(context: Context, id: Int) = Intent(context, WidgetCaptureActivity::class.java)
            .setAction("com.wallflow.capture.WIDGET_NOTE")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

        internal fun previewIntent(context: Context, id: Int, scope: String, note: RecentNote) =
            captureIntent(context, id).setAction(OPEN_PREVIEW)
                .setData(Uri.Builder().scheme("wallflow-widget").authority("note").appendPath(id.toString())
                    .appendPath(scope).appendPath(note.board).appendPath(note.id).build())
                .putExtra("scope", scope).putExtra("board", note.board).putExtra("note", note.id)

        internal fun status(context: Context): WidgetStatus {
            val label = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString("status", null)
            return WidgetStatus.entries.find { it.name == label } ?: WidgetStatus.SIGN_IN
        }

        internal fun publish(context: Context, status: WidgetStatus) {
            val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            if (prefs.getString("status", null) != status.name) prefs.edit().putString("status", status.name).apply()
        }

        internal fun resetPages(context: Context) {
            context.getSharedPreferences(PAGES, Context.MODE_PRIVATE).edit().clear().apply()
        }

        private fun installed(context: Context) = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, CaptureWidget::class.java))

        internal fun hasRecentLayouts(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return installed(context).any { id ->
                sizes(manager.getAppWidgetOptions(id)).any { WidgetSize.fit(it.width, it.height).columns > 0 }
            }
        }

        internal fun sizes(options: Bundle): List<SizeF> {
            val exact = when {
                Build.VERSION.SDK_INT >= 33 ->
                    options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                Build.VERSION.SDK_INT >= 31 -> {
                    @Suppress("DEPRECATION")
                    options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                }
                else -> null
            }
            if (!exact.isNullOrEmpty()) {
                val available = exact.filter { it.width > 0 && it.height > 0 }.distinct().take(16)
                if (available.isNotEmpty()) return available
            }
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 140
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: 145
            val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).coerceAtLeast(minWidth)
            val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).coerceAtLeast(minHeight)
            return listOf(SizeF(minWidth.toFloat(), maxHeight.toFloat()), SizeF(maxWidth.toFloat(), minHeight.toFloat())).distinct()
        }

        internal fun render(context: Context, snapshot: RecentNotes?, signedIn: Boolean) {
            val manager = AppWidgetManager.getInstance(context)
            for (id in installed(context)) {
                runCatching {
                    val dimensions = sizes(manager.getAppWidgetOptions(id))
                    val views = dimensions.associateWith { size -> views(context, id, size, snapshot, signedIn) }
                    val remote = if (views.size == 1) views.values.first()
                    else if (Build.VERSION.SDK_INT >= 31) RemoteViews(views)
                    else RemoteViews(views.values.last(), views.values.first())
                    manager.updateAppWidget(id, remote)
                }
            }
        }

        internal fun views(context: Context, id: Int, dimensions: SizeF, snapshot: RecentNotes? = null, signedIn: Boolean = false): RemoteViews {
            val layout = WidgetSize.fit(dimensions.width, dimensions.height)
            val add = PendingIntent.getActivity(context, id, captureIntent(context, id), PENDING)
            if (layout.columns == 0) {
                return RemoteViews(context.packageName, if (layout == WidgetSize.SMALL) R.layout.capture_widget else R.layout.widget_wide)
                    .apply { setOnClickPendingIntent(R.id.widget_root, add) }
            }
            val notes = snapshot?.notes.orEmpty()
            val slots = layout.slots(dimensions.height)
            val pages = ((notes.size + slots - 1) / slots).coerceAtLeast(1)
            val page = context.getSharedPreferences(PAGES, Context.MODE_PRIVATE).getInt(id.toString(), 0).coerceIn(0, pages - 1)
            val entries = notes.drop(page * slots).take(slots)
            val refresh = broadcast(context, id, REFRESH)
            val rowCount = slots / layout.columns
            val available = (dimensions.height - 45 - if (pages > 1) 19 else 0) / rowCount
            return RemoteViews(context.packageName, R.layout.widget_recent).apply {
                setOnClickPendingIntent(R.id.widget_add, add)
                setOnClickPendingIntent(R.id.widget_refresh, refresh)
                setViewVisibility(R.id.widget_refresh, if (layout == WidgetSize.LARGE) View.VISIBLE else View.GONE)
                setViewVisibility(R.id.widget_grid, if (entries.isEmpty()) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.widget_empty, if (entries.isEmpty()) View.VISIBLE else View.GONE)
                setTextViewText(R.id.widget_empty, context.getString(when {
                    !signedIn -> R.string.widget_sign_in
                    snapshot == null -> R.string.widget_loading
                    else -> R.string.widget_empty
                }))
                if (signedIn) setOnClickPendingIntent(R.id.widget_empty, refresh)
                removeAllViews(R.id.widget_grid)
                for (index in 0 until rowCount) {
                    val row = RemoteViews(context.packageName, R.layout.widget_note_row)
                    for (entry in entries.drop(index * layout.columns).take(layout.columns)) {
                        row.addView(R.id.widget_row, noteCard(context, id, checkNotNull(snapshot).scope, entry, layout, available))
                    }
                    if (layout == WidgetSize.LARGE && entries.size == index * layout.columns + 1) {
                        row.addView(R.id.widget_row, RemoteViews(context.packageName, R.layout.widget_note_card)
                            .apply { setViewVisibility(R.id.widget_card, View.INVISIBLE) })
                    }
                    addView(R.id.widget_grid, row)
                }
                setViewVisibility(R.id.widget_pages, if (pages > 1) View.VISIBLE else View.GONE)
                if (pages > 1) {
                    val marker = if (pages <= 4) (0 until pages).joinToString("  ") { if (it == page) "●" else "○" }
                        else "${page + 1} / $pages"
                    setTextViewText(R.id.widget_page_label, marker)
                    if (page > 0) setOnClickPendingIntent(R.id.widget_previous, broadcast(context, id, PAGE, page - 1))
                    if (page + 1 < pages) setOnClickPendingIntent(R.id.widget_next, broadcast(context, id, PAGE, page + 1))
                    setViewVisibility(R.id.widget_previous, if (page > 0) View.VISIBLE else View.INVISIBLE)
                    setViewVisibility(R.id.widget_next, if (page + 1 < pages) View.VISIBLE else View.INVISIBLE)
                }
            }
        }

        private fun broadcast(context: Context, id: Int, action: String, page: Int = 0): PendingIntent =
            PendingIntent.getBroadcast(context, id, Intent(context, CaptureWidget::class.java).setAction(action)
                .setData(Uri.parse("wallflow-widget://action/$id/$page"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra("page", page), PENDING)

        private fun noteCard(context: Context, id: Int, scope: String, entry: RecentNote, size: WidgetSize, available: Float): RemoteViews {
            val note = entry.note
            val checklist = note.optJSONArray("checklist")?.objects()?.take(3)?.joinToString("  ") {
                (if (it.optBoolean("done")) "☑ " else "☐ ") + it.optString("text")
            }.orEmpty()
            val title = plain(note.optString("title")).ifBlank { context.getString(R.string.widget_untitled) }
            val body = plain(note.optString("body")).ifBlank { plain(checklist) }
            val since = if (entry.time <= 0) context.getString(R.string.widget_on_wall)
                else DateUtils.getRelativeTimeSpanString(entry.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            val preview = PendingIntent.getActivity(context, id, previewIntent(context, id, scope, entry), PENDING)
            return RemoteViews(context.packageName, R.layout.widget_note_card).apply {
                setInt(R.id.widget_card, "setBackgroundResource", paper(note.optString("color")))
                setTextViewText(R.id.widget_note_title, title)
                setTextViewText(R.id.widget_note_body, body)
                setTextViewText(R.id.widget_note_time, since)
                setInt(R.id.widget_note_body, "setMaxLines", if (available >= 66) 2 else 1)
                setViewVisibility(R.id.widget_note_time, if (size == WidgetSize.LARGE || available >= 58) View.VISIBLE else View.GONE)
                if (available < 39) {
                    if (size == WidgetSize.LARGE) setTextViewText(R.id.widget_note_body,
                        if (body.isBlank()) since else "$since · $body")
                    setViewVisibility(R.id.widget_note_time, View.GONE)
                }
                setOnClickPendingIntent(R.id.widget_card, preview)
            }
        }

        private val whitespace = Regex("\\s+")
        private val symbols = Regex("\\[\\[sketch:[a-z-]+\\]\\]")
        private fun plain(text: String) = text.replace(symbols, "✦").replace(whitespace, " ").trim()

        private fun paper(color: String) = when (color) {
            "pink" -> R.drawable.widget_card_pink
            "green" -> R.drawable.widget_card_green
            "blue" -> R.drawable.widget_card_blue
            "violet" -> R.drawable.widget_card_violet
            "mint" -> R.drawable.widget_card_mint
            "white" -> R.drawable.widget_card_white
            "grey" -> R.drawable.widget_card_grey
            "cream" -> R.drawable.widget_card_cream
            else -> R.drawable.widget_card_yellow
        }
    }
}
