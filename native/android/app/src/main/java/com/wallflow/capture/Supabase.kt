package com.wallflow.capture

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class Board(val id: String, val name: String)
internal data class Workspace(val active: String, val boards: List<Board>)

internal data class Session(
    val project: String, val owner: String, val access: String, val refresh: String, val expires: Long,
) {
    fun serialize() = JSONObject().put("project", project).put("owner", owner).put("access", access)
        .put("refresh", refresh).put("expires", expires).toString()

    companion object {
        fun restore(value: String) = JSONObject(value).let {
            Session(it.getString("project"), it.getString("owner"), it.getString("access"),
                it.getString("refresh"), it.getLong("expires"))
        }
    }
}

internal class WorkspaceAccessDenied : Exception()

internal class ApiFailure(
    val status: Int, val detail: String, val code: String = detail,
    val reusedOperation: Boolean = false,
) : Exception() {
    val retryable get() = status == 429 || status >= 500
    val auth get() = status == 401 || status == 403 || code == "42501"
    fun captureMessage() = when (detail) {
        "board_full" -> "This board has 60 active notes. Archive a note and retry."
        "board_unavailable" -> "The selected board is unavailable."
        "capture_conflict" -> "This capture request ID was already used."
        "note_edit_conflict" -> "This note changed on another device. Review the current note before editing again."
        "note_removed" -> "This note was deleted or archived before the edit could sync."
        else -> "WALLFLOW couldn’t sync this capture."
    }
}

internal class Supabase(
    private val project: String,
    private val key: String,
    private val host: String,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    val configured = project.isNotEmpty() && key.startsWith("sb_publishable_") && host.isNotEmpty()

    fun authorization(verifier: String): Uri = Uri.parse("$project/auth/v1/authorize").buildUpon()
        .appendQueryParameter("provider", "google")
        .appendQueryParameter("prompt", "select_account")
        .appendQueryParameter("redirect_to", "https://$host$CALLBACK_PATH")
        .appendQueryParameter("code_challenge", pkceChallenge(verifier))
        .appendQueryParameter("code_challenge_method", "s256").build()

    fun exchange(code: String, verifier: String) = token("pkce", JSONObject()
        .put("auth_code", code).put("code_verifier", verifier))

    fun refresh(session: Session): Session {
        val next = token("refresh_token", JSONObject().put("refresh_token", session.refresh))
        if (next.owner != session.owner) throw ApiFailure(401, "wrong_owner")
        return next
    }

    private fun token(grant: String, body: JSONObject): Session {
        val value = request("/auth/v1/token?grant_type=$grant", data = body) as JSONObject
        val type = value.getString("token_type")
        if (!type.equals("bearer", ignoreCase = true)) throw IOException("Invalid session response")
        val lifetime = value.getLong("expires_in")
        val access = value.getString("access_token")
        val refresh = value.getString("refresh_token")
        if (lifetime <= 0 || access.isBlank() || refresh.isBlank()) throw IOException("Invalid session response")
        return Session(project, value.getJSONObject("user").getString("id"), access, refresh,
            System.currentTimeMillis() / 1000 + lifetime)
    }

    fun verify(session: Session) {
        val user = request("/auth/v1/user", session) as JSONObject
        if (user.optString("id") != session.owner) throw ApiFailure(401, "wrong_owner")
        try {
            val id = rpc("initialize_wallflow_workspace", session) as? String
            if (id.isNullOrBlank()) throw IOException("Workspace is unavailable")
        } catch (error: ApiFailure) {
            if (error.code != "42501") throw error
            val registeredId = try {
                request("/rest/v1/rpc/register_wallflow_google_account", session, JSONObject()) as? String
            } catch (registrationError: ApiFailure) {
                if (registrationError.code == "42501" || registrationError.code == "PGRST202") throw WorkspaceAccessDenied()
                throw registrationError
            }
            if (registeredId.isNullOrBlank()) throw IOException("Workspace registration could not be verified")
            workspace(session, registeredId)
        }
    }

    fun workspace(session: Session, expectedId: String? = null): Workspace {
        val value = rpc("read_wallflow_workspace_preview", session) as? JSONObject
            ?: throw ApiFailure(403, "workspace_unavailable")
        if (expectedId != null && value.optString("id") != expectedId) throw IOException("Workspace could not be verified")
        val array = value.getJSONArray("boards")
        val boards = (0 until array.length()).map {
            val board = array.getJSONObject(it)
            Board(board.getString("id"), board.getString("name"))
        }
        val active = value.getString("activeBoardId")
        if (boards.none { it.id == active }) throw IOException("Invalid board response")
        return Workspace(active, boards)
    }

    fun capture(session: Session, note: Capture): Boolean {
        check(note.belongsTo(project, session.owner))
        if (note.edit != null) {
            completeEdit(session, note)
            return true
        }
        val data = JSONObject().put("operation_id", note.id).put("content", note.captureContent)
            .put("board_id", note.board ?: JSONObject.NULL)
        if (note.checklist.isNotEmpty()) data.put("checklist", JSONArray(note.checklist))
        val receipt = rpc("quick_capture_wallflow_note", session, data) as JSONObject
        val id = receipt.getString("noteId")
        if (id.isBlank() || !receipt.getString("revision").matches(Regex("[0-9]+")) ||
            !receipt.has("note") || (!receipt.isNull("note") && receipt.getJSONObject("note").getString("id") != id)) {
            throw IOException("Invalid receipt")
        }
        if (receipt.isNull("note")) return false
        if (note.title.isNotEmpty() || note.widgetNote != null) completeCapture(session, note, id)
        return true
    }

    fun readHead(session: Session, knownRevision: String? = null): JSONObject? =
        rpc("read_wallflow_workspace", session, JSONObject().put("known_revision", knownRevision ?: JSONObject.NULL))
            as? JSONObject

    private fun completeEdit(session: Session, capture: Capture) {
        val edit = checkNotNull(capture.edit)
        val draft = checkNotNull(capture.widgetNote)
        repeat(3) {
            val head = readHead(session) ?: throw IOException("Workspace could not be read")
            val document = head.getJSONObject("workspace")
            val note = document.findWorkspaceNote(edit.board, edit.id) ?: throw ApiFailure(404, "note_removed")
            if (!edit.applyTo(note, draft)) return
            if (commitNote(session, head, capture.id)) return
        }
        throw IOException("Workspace changed while saving the note edit")
    }

    private fun completeCapture(session: Session, capture: Capture, noteId: String) {
        repeat(3) {
            val head = readHead(session) ?: throw IOException("Workspace could not be read")
            val document = head.getJSONObject("workspace")
            val boards = document.getJSONObject("boards")
            val note = boards.keys().asSequence().flatMap { board ->
                val notes = boards.getJSONObject(board).getJSONObject("document").getJSONArray("notes")
                (0 until notes.length()).asSequence().map { index -> notes.getJSONObject(index) }
            }.firstOrNull { it.optString("id") == noteId } ?: return
            if (capture.widgetNote != null) {
                if (!capture.widgetNote.applyTo(note)) return
            } else {
                // Keep any title or body the user edited while the capture was syncing.
                if (note.optString("title").isNotEmpty()) return
                note.put("title", capture.title)
                if (capture.usesTitleAsContent && note.optString("body") == capture.captureContent) note.put("body", "")
            }
            if (commitNote(session, head, capture.titleOperationId)) return
        }
        throw IOException("Workspace changed while finishing the capture")
    }

    private fun commitNote(session: Session, head: JSONObject, operation: String): Boolean {
        val result = try {
            rpc("commit_wallflow_workspace", session, JSONObject().put("operation_id", operation)
                .put("expected_revision", head.getString("revision")).put("next_document", head.getJSONObject("workspace"))
                .put("removed_boards", JSONArray())) as? JSONObject
        } catch (failure: ApiFailure) {
            if (failure.reusedOperation) return true
            throw failure
        } ?: throw IOException("Workspace edit could not be verified")
        if (result.optBoolean("conflict")) return false
        if (!result.optString("revision").matches(Regex("[0-9]+"))) throw IOException("Invalid workspace edit receipt")
        return true
    }

    fun logout(session: Session) { request("/auth/v1/logout?scope=local", session, JSONObject()) }

    private fun rpc(name: String, session: Session, body: JSONObject = JSONObject()): Any? =
        request("/rest/v1/rpc/$name", session, body.put("expected_owner_id", session.owner))

    private fun request(path: String, session: Session? = null, data: JSONObject? = null): Any? {
        check(configured && (session == null || session.project == project))
        val connection = connect(URL(project + path))
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.useCaches = false
            connection.setRequestProperty("apikey", key)
            connection.setRequestProperty("Accept", "application/json")
            if (session != null) connection.setRequestProperty("Authorization", "Bearer ${session.access}")
            if (data != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(data.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                val error = runCatching { JSONObject(connection.errorStream?.use { it.let { stream ->
                    val buffer = ByteArray(16_384)
                    val count = stream.read(buffer)
                    if (count > 0) buffer.copyOf(count) else ByteArray(0)
                } }
                    ?.toString(Charsets.UTF_8).orEmpty()) }.getOrNull()
                val errorCode = error?.optString("code").orEmpty()
                throw ApiFailure(
                    code, error?.optString("details")?.takeIf { it.isNotEmpty() } ?: errorCode, errorCode,
                    reusedOperation = errorCode == "23505" && error?.optString("message") == "This operation ID was already used.",
                )
            }
            if (code == 204) return null
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val output = java.io.ByteArrayOutputStream()
                var size = input.read(buffer)
                while (size >= 0) {
                    if (output.size() + size > 8_000_000) throw IOException("Response too large")
                    output.write(buffer, 0, size)
                    size = input.read(buffer)
                }
                output.toByteArray()
            }
            return JSONTokener(bytes.toString(Charsets.UTF_8)).nextValue()
        } finally { connection.disconnect() }
    }
}
