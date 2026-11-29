package com.wallflow.capture

import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject
import java.util.Date

internal data class WidgetPreviewText(val title: String, val body: String, val metadata: Metadata?) {
    data class Metadata(val icon: Int, val label: String)

    companion object {
        private val whitespace = Regex("\\s+")
        private val symbols = Regex("\\[\\[sketch:[a-z-]+\\]\\]")

        fun read(context: Context, note: JSONObject): WidgetPreviewText {
            val checklist = note.optJSONArray("checklist")?.objects()?.toList().orEmpty()
            val firstItem = checklist.firstOrNull { !it.optBoolean("done") } ?: checklist.firstOrNull()
            val checklistLine = firstItem?.let {
                val mark = if (it.optBoolean("done")) "☑" else "□"
                "$mark ${plain(it.optString("text"))}"
            }.orEmpty()
            val title = plain(note.optString("title")).ifBlank { context.getString(R.string.widget_untitled) }
            val body = plain(note.optString("body")).ifBlank { checklistLine }
            return WidgetPreviewText(title, body, metadata(context, note, checklist))
        }

        private fun metadata(context: Context, note: JSONObject, checklist: List<JSONObject>): Metadata? {
            val reminder = note.optJSONObject("reminder")?.optLong("at")
            val zone = ZoneId.systemDefault()
            val reminderDate = reminder?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            val due = note.optString("dueDate").takeIf(String::isNotBlank)?.let {
                runCatching { LocalDate.parse(it) }.getOrNull()
            }
            if (due != null && due != reminderDate) return Metadata(R.drawable.widget_home_calendar, day(context, due, zone))
            if (reminder != null && reminderDate != null) {
                val time = DateFormat.getTimeFormat(context).format(Date(reminder))
                val label = context.getString(R.string.widget_due_time, day(context, reminderDate, zone), time)
                return Metadata(if (due == null) R.drawable.widget_home_reminder else R.drawable.widget_home_calendar, label)
            }
            val priority = when (note.optString("priority")) {
                "high" -> R.string.widget_priority_high
                "medium" -> R.string.widget_priority_medium
                "low" -> R.string.widget_priority_low
                else -> null
            }
            if (priority != null) return Metadata(R.drawable.widget_home_priority, context.getString(priority))
            if (checklist.isEmpty()) return null
            val done = checklist.count { it.optBoolean("done") }
            return Metadata(R.drawable.widget_home_checklist, context.getString(R.string.widget_checklist_progress, done, checklist.size))
        }

        private fun day(context: Context, date: LocalDate, zone: ZoneId): String {
            val today = LocalDate.now(zone)
            return when (date) {
                today -> context.getString(R.string.widget_today)
                today.plusDays(1) -> context.getString(R.string.widget_tomorrow)
                else -> date.format(DateTimeFormatter.ofPattern("MMM d", context.resources.configuration.locales[0]))
            }
        }

        private fun plain(text: String) = text.replace(symbols, "✦").replace(whitespace, " ").trim()
    }
}
