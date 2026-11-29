package com.wallflow.capture

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal class WidgetNote private constructor(
    val title: String,
    val body: String,
    val fields: JSONObject,
    val checklist: List<String>,
) {
    // The existing Quick Capture RPC needs text or a checklist. A metadata-only note
    // uses a temporary body until the revision-checked edit saves the complete note.
    val seedBody: String = body.captureTrim().ifEmpty {
        if (checklist.isNotEmpty()) "" else title.captureTrim().ifEmpty { "Quick note" }
    }

    fun serialize(): JSONObject = JSONObject(fields.toString()).put("title", title).put("body", body)

    fun applyTo(note: JSONObject): Boolean {
        var changed = false
        fun update(key: String, value: Any) {
            note.put(key, value)
            changed = true
        }
        if (title.isNotEmpty() && note.optString("title").isEmpty()) update("title", title)
        val currentBody = note.optString("body")
        if (currentBody == seedBody && currentBody != body) update("body", body)
        for (name in fields.keys()) {
            if (name != "checklist" && note.isNull(name)) update(name, fields.get(name))
        }
        fields.optJSONArray("checklist")?.let { wanted ->
            val current = note.optJSONArray("checklist")
            val seedStillPresent = (current?.length() ?: 0) == checklist.size && checklist.indices.all { index ->
                val item = current!!.getJSONObject(index)
                item.getString("text") == checklist[index] && !item.getBoolean("done") && item.isNull("plannedOn")
            }
            val idsAlreadySet = current != null && current.length() == wanted.length() && (0 until wanted.length()).all {
                current.getJSONObject(it).getString("id") == wanted.getJSONObject(it).getString("id")
            }
            if (seedStillPresent && !idsAlreadySet) update("checklist", wanted)
        }
        return changed
    }

    companion object {
        fun read(source: JSONObject, allowEmpty: Boolean = false): WidgetNote {
            val title = source.text("title", 72)
            val body = source.text("body", 240)
            val fields = JSONObject()
            if (source.has("priority")) {
                val priority = source.text("priority", 6)
                require(priority in setOf("low", "medium", "high"))
                fields.put("priority", priority)
            }
            if (source.has("dueDate")) fields.put("dueDate", source.day("dueDate"))
            for (flag in listOf("completed", "inlineSketches")) {
                if (source.has(flag)) {
                    require(source.get(flag) == true)
                    fields.put(flag, true)
                }
            }
            if (source.has("doodle")) {
                val doodle = source.text("doodle", 30)
                require(doodle.matches(Regex("[a-z]+(?:-[a-z]+)*")))
                fields.put("doodle", doodle)
            }
            if (source.has("reminder")) {
                val reminder = source.getJSONObject("reminder")
                val at = reminder.get("at")
                require(at is Number && at.toDouble() == at.toLong().toDouble() &&
                    at.toLong() in -62135596800000L..253402300799999L)
                fields.put("reminder", JSONObject().put("id", reminder.uuid("id")).put("at", at.toLong()))
            }
            val checklist = mutableListOf<String>()
            if (source.has("checklist")) {
                val items = source.getJSONArray("checklist")
                require(items.length() in 1..24)
                val ids = mutableSetOf<String>()
                val saved = JSONArray()
                for (index in 0 until items.length()) {
                    val item = items.getJSONObject(index)
                    val id = item.uuid("id")
                    val text = item.text("text", 120)
                    val done = item.get("done")
                    require(ids.add(id) && done is Boolean)
                    val row = JSONObject().put("id", id).put("text", text).put("done", done)
                    if (item.has("plannedOn")) row.put("plannedOn", item.day("plannedOn"))
                    saved.put(row)
                    text.captureTrim().takeIf(String::isNotEmpty)?.let(checklist::add)
                }
                fields.put("checklist", saved)
            }
            require(allowEmpty || title.isNotBlank() || body.isNotBlank() || fields.length() > 0)
            return WidgetNote(title, body, fields, checklist)
        }
    }
}

private fun JSONObject.text(key: String, limit: Int): String {
    val value = get(key)
    require(value is String && value.length <= limit && '\u0000' !in value)
    return value
}

private fun JSONObject.uuid(key: String) = text(key, 100).also { require(it.isNotBlank()) }

private fun JSONObject.day(key: String) = text(key, 10).also {
    require(it.length == 10 && LocalDate.parse(it).year in 1..9999)
}

// Match trim_legacy_text so the seed and the server's provisional body compare exactly.
private fun String.captureTrim() = trim {
    it in '\u0009'..'\u000d' || it in '\u001c'..'\u0020' || it in '\u2000'..'\u200a' ||
        it in "\u0085\u00a0\u1680\u2028\u2029\u202f\u205f\u3000"
}
