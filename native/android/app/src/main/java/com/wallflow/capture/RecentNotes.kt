package com.wallflow.capture

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal data class RecentNote(val board: String, val note: JSONObject, val time: Long) {
    val id: String get() = note.getString("id")
    fun serialize() = JSONObject().put("board", board).put("note", note).put("time", time)
}

internal data class RecentNotes(
    val scope: String,
    val revision: String,
    val notes: List<RecentNote>,
    private val index: JSONObject,
) {
    fun serialize() = JSONObject().put("scope", scope).put("revision", revision)
        .put("notes", JSONArray(notes.map(RecentNote::serialize))).put("index", index)

    companion object {
        private const val LIMIT = 24

        fun restore(json: JSONObject) = RecentNotes(json.getString("scope"), json.getString("revision"),
            json.getJSONArray("notes").objects().map {
                RecentNote(it.getString("board"), it.getJSONObject("note"), it.optLong("time"))
            }.toList(), json.getJSONObject("index"))

        fun fromHead(head: JSONObject, previous: RecentNotes?, now: Long): RecentNotes {
            val workspace = head.getJSONObject("workspace")
            val boards = workspace.getJSONObject("boards")
            val order = workspace.getJSONArray("boardOrder")
            val active = workspace.getString("activeBoardId")
            val boardIds = (0 until order.length()).map(order::getString)
            val next = JSONObject()
            val digest = MessageDigest.getInstance("SHA-256")
            val notes = (listOf(active) + boardIds.filterNot { it == active }).asSequence().flatMap { board ->
                val rows = boards.getJSONObject(board).getJSONObject("document").getJSONArray("notes")
                (rows.length() - 1 downTo 0).asSequence().map(rows::getJSONObject)
                    .filterNot { it.optBoolean("archived") }.map { note ->
                        val key = JSONArray(listOf(board, note.getString("id"))).toString()
                        val display = JSONObject(note.toString()).apply {
                            remove("position")
                            remove("rotation")
                            remove("size")
                            remove("sectionId")
                        }
                        val hash = java.util.Base64.getEncoder().encodeToString(digest.digest(display.toString().toByteArray()))
                        val before = previous?.index?.optJSONArray(key)
                        val time = when {
                            before?.optString(0) == hash -> before.optLong(1)
                            previous != null -> now
                            else -> 0L
                        }
                        next.put(key, JSONArray(listOf(hash, time)))
                        RecentNote(board, note, time)
                    }
            }.sortedByDescending(RecentNote::time).take(LIMIT).toList()
            return RecentNotes(previous?.scope ?: UUID.randomUUID().toString(), head.getString("revision"), notes, next)
        }
    }
}

internal fun JSONArray.objects() = (0 until length()).asSequence().map(::getJSONObject)

internal fun JSONObject.findWorkspaceNote(board: String, id: String) =
    getJSONObject("boards").optJSONObject(board)?.getJSONObject("document")?.getJSONArray("notes")
        ?.objects()?.firstOrNull { it.optString("id") == id && !it.optBoolean("archived") }
