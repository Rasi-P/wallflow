package com.wallflow.capture

import org.json.JSONArray
import org.json.JSONObject

internal class WidgetEdit(
    val board: String,
    val base: JSONObject,
) {
    val id: String get() = base.getString("id")

    fun serialize() = JSONObject().put("board", board).put("base", base)

    // Merge only the editor's changed fields. Spatial and board state belongs to the wall.
    fun applyTo(current: JSONObject, draft: WidgetNote): Boolean {
        val proposed = draft.serialize()
        val changes = editable.filterNot { sameJson(base.field(it), proposed.field(it)) }
            .filterNot { sameJson(current.field(it), proposed.field(it)) }
        if (changes.any { !sameJson(current.field(it), base.field(it)) }) {
            throw ApiFailure(409, "note_edit_conflict")
        }
        for (key in changes) {
            val value = proposed.opt(key)
            if (value == null) current.remove(key) else current.put(key, value)
        }
        return changes.isNotEmpty()
    }

    companion object {
        private val editable = listOf("title", "body", "priority", "dueDate", "completed", "reminder", "checklist", "doodle", "inlineSketches")
        fun restore(value: JSONObject) = WidgetEdit(value.getString("board"), value.getJSONObject("base"))
    }
}

private fun JSONObject.field(name: String): Any? = when (name) {
    "completed", "inlineSketches" -> true.takeIf { optBoolean(name) }
    "checklist" -> optJSONArray(name)?.takeIf { it.length() > 0 }
    else -> opt(name)?.takeUnless { it == JSONObject.NULL }
}

private fun sameJson(a: Any?, b: Any?): Boolean = when {
    a is JSONObject && b is JSONObject -> a.length() == b.length() &&
        a.keys().asSequence().all { b.has(it) && sameJson(a.opt(it), b.opt(it)) }
    a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { sameJson(a.opt(it), b.opt(it)) }
    a is Number && b is Number -> a.toDouble() == b.toDouble()
    else -> a == b
}
