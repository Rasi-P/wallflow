package com.wallflow.capture

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import kotlin.math.roundToInt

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
                    val pixelBudget = (640_000 / dimensions.size).coerceAtMost(WidgetPaper.MAX_PIXELS)
                    val views = dimensions.associateWith { size -> views(context, id, size, snapshot, signedIn, pixelBudget) }
                    val remote = if (views.size == 1) views.values.first()
                    else if (Build.VERSION.SDK_INT >= 31) RemoteViews(views)
                    else RemoteViews(views.values.last(), views.values.first())
                    manager.updateAppWidget(id, remote)
                }
            }
        }

        internal fun views(context: Context, id: Int, dimensions: SizeF, snapshot: RecentNotes? = null,
                           signedIn: Boolean = false, pixelBudget: Int = WidgetPaper.MAX_PIXELS): RemoteViews {
            val layout = WidgetSize.fit(dimensions.width, dimensions.height)
            val add = PendingIntent.getActivity(context, id, captureIntent(context, id), PENDING)
            if (layout == WidgetSize.COMPACT) {
                return RemoteViews(context.packageName, R.layout.capture_widget)
                    .apply { setOnClickPendingIntent(R.id.widget_root, add) }
            }
            val recent = snapshot?.takeIf { signedIn }
            val notes = recent?.notes.orEmpty()
            val horizontal = layout == WidgetSize.HORIZONTAL
            val slots = layout.slots(dimensions.height)
            val pages = ((notes.size + slots - 1) / slots).coerceAtLeast(1)
            val page = context.getSharedPreferences(PAGES, Context.MODE_PRIVATE).getInt(id.toString(), 0).coerceIn(0, pages - 1)
            val entries = notes.drop(page * slots).take(slots)
            val refresh = broadcast(context, id, REFRESH)
            val rowCount = layout.rowCount(dimensions.height)
            val gridWidth = dimensions.width - 12f
            val gridHeight = dimensions.height - if (horizontal) 25f else 40f
            val cardWidth = gridWidth / layout.columns
            val cardHeight = gridHeight / rowCount
            return RemoteViews(context.packageName, if (horizontal) R.layout.widget_wide else R.layout.widget_recent).apply {
                setOnClickPendingIntent(R.id.widget_add, add)
                setOnClickPendingIntent(R.id.widget_refresh, refresh)
                setViewVisibility(R.id.widget_grid, if (entries.isEmpty()) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.widget_empty, if (entries.isEmpty()) View.VISIBLE else View.GONE)
                setTextViewText(R.id.widget_empty, context.getString(when {
                    !signedIn -> R.string.widget_sign_in
                    recent == null -> R.string.widget_loading
                    else -> R.string.widget_empty
                }))
                if (signedIn) setOnClickPendingIntent(R.id.widget_empty, refresh)
                removeAllViews(R.id.widget_grid)
                if (recent != null && entries.isNotEmpty()) {
                    setImageViewBitmap(R.id.widget_paper_art,
                        WidgetPaper.grid(gridWidth, gridHeight, layout.columns, rowCount, entries, pixelBudget))
                    for (index in 0 until rowCount) {
                        val row = RemoteViews(context.packageName, R.layout.widget_note_row)
                        for (column in 0 until layout.columns) {
                            val entry = entries.getOrNull(index * layout.columns + column)
                            row.addView(R.id.widget_row, if (entry == null) {
                                RemoteViews(context.packageName, R.layout.widget_note_card)
                                    .apply { setViewVisibility(R.id.widget_card, View.INVISIBLE) }
                            } else {
                                noteCard(context, id, recent.scope, entry, cardWidth, cardHeight, layout)
                            })
                        }
                        addView(R.id.widget_grid, row)
                    }
                } else {
                    setImageViewBitmap(R.id.widget_paper_art, null)
                }
                setViewVisibility(R.id.widget_pages, if (!horizontal || pages > 1) View.VISIBLE else View.GONE)
                setViewVisibility(R.id.widget_page_label, if (entries.isEmpty()) View.INVISIBLE else View.VISIBLE)
                setTextViewText(R.id.widget_page_label, context.getString(R.string.widget_page_number, page + 1, pages))
                setOnClickPendingIntent(R.id.widget_previous, if (page > 0) broadcast(context, id, PAGE, page - 1) else null)
                setOnClickPendingIntent(R.id.widget_next, if (page + 1 < pages) broadcast(context, id, PAGE, page + 1) else null)
                val arrowVisibility = if (entries.isEmpty()) View.INVISIBLE else View.VISIBLE
                setViewVisibility(R.id.widget_previous, arrowVisibility)
                setViewVisibility(R.id.widget_next, arrowVisibility)
                setInt(R.id.widget_previous, "setImageAlpha", if (page > 0) 255 else 145)
                setInt(R.id.widget_next, "setImageAlpha", if (page + 1 < pages) 255 else 145)
            }
        }

        private fun broadcast(context: Context, id: Int, action: String, page: Int = 0): PendingIntent =
            PendingIntent.getBroadcast(context, id, Intent(context, CaptureWidget::class.java).setAction(action)
                .setData(Uri.parse("wallflow-widget://action/$id/$page"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra("page", page), PENDING)

        private fun noteCard(context: Context, id: Int, scope: String, entry: RecentNote,
                             width: Float, height: Float, layout: WidgetSize): RemoteViews {
            val text = WidgetPreviewText.read(context, entry.note)
            val preview = PendingIntent.getActivity(context, id, previewIntent(context, id, scope, entry), PENDING)
            val ink = WidgetPaper.ink(entry)
            val horizontal = layout == WidgetSize.HORIZONTAL
            val titleLimit = when (layout) {
                WidgetSize.HORIZONTAL -> 11f
                WidgetSize.WIDE -> height * .205f
                else -> height * .25f
            }
            val titleSize = minOf(width * .149f, titleLimit).coerceIn(7.6f, 16f)
            val bodySize = (titleSize * .65f).coerceIn(6.2f, 11f)
            val footerSize = (titleSize * .59f).coerceIn(6f, 10f)
            val metrics = context.resources.displayMetrics
            val density = metrics.density
            fun px(dp: Float) = (dp * density).roundToInt()
            val showFooter = !horizontal && height >= 33f && text.metadata != null
            val showBody = !horizontal || height >= 34f
            val inset = if (horizontal) 6f else (width * .105f).coerceIn(6.6f, 12f)
            val lineWidth = width - inset * 2f - 2.5f
            val measure = Paint()
            val handwriting = Typeface.create(context.resources.getFont(R.font.widget_handwriting), Typeface.BOLD)
            val bodyFont = context.resources.getFont(R.font.dm_sans)
            fun fit(label: String, size: Float, minimum: Float, space: Float, font: Typeface): Float {
                if (label.isEmpty()) return size
                measure.typeface = font
                measure.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, metrics)
                return (size * (space * density / measure.measureText(label).coerceAtLeast(1f)))
                    .coerceIn(minimum.coerceAtMost(size), size)
            }
            return RemoteViews(context.packageName, R.layout.widget_note_card).apply {
                val top = if (height < 34f) 5f else if (layout == WidgetSize.WIDE) 8.5f else 10f
                setViewPadding(R.id.widget_card_content, px(inset), px(top),
                    px(inset), px(if (horizontal) 3f else 6f))
                setTextViewText(R.id.widget_note_title, text.title)
                setTextViewText(R.id.widget_note_body, text.body)
                setTextViewText(R.id.widget_note_time, text.metadata?.label.orEmpty())
                for (view in intArrayOf(R.id.widget_note_title, R.id.widget_note_body, R.id.widget_note_time)) {
                    setTextColor(view, ink)
                }
                setTextViewTextSize(R.id.widget_note_title, TypedValue.COMPLEX_UNIT_SP,
                    fit(text.title, titleSize, titleSize * .70f, lineWidth, handwriting))
                setTextViewTextSize(R.id.widget_note_body, TypedValue.COMPLEX_UNIT_SP,
                    fit(text.body, bodySize, bodySize * .81f, lineWidth, bodyFont))
                setTextViewTextSize(R.id.widget_note_time, TypedValue.COMPLEX_UNIT_SP,
                    fit(text.metadata?.label.orEmpty(), footerSize, footerSize * .78f, lineWidth - 9f, bodyFont))
                setInt(R.id.widget_note_body, "setMaxLines", if (height >= 50f && layout != WidgetSize.WIDE) 2 else 1)
                setViewVisibility(R.id.widget_note_body, if (showBody) View.VISIBLE else View.GONE)
                setTextViewCompoundDrawablesRelative(R.id.widget_note_time, text.metadata?.icon ?: 0, 0, 0, 0)
                setViewVisibility(R.id.widget_note_time, if (showFooter) View.VISIBLE else View.GONE)
                setOnClickPendingIntent(R.id.widget_card, preview)
            }
        }
    }
}
