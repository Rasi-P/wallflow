package com.wallflow.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

@RunWith(AndroidJUnit4::class)
class WidgetCaptureSyncTest {
    private val project = "https://project.example"
    private val session = Session(project, "owner-a", "access-fixture", "refresh-fixture", Long.MAX_VALUE)
    private val receipt = """{"revision":"1","noteId":"note-a","note":{"id":"note-a"}}"""

    @Test fun titleOnlyRetriesWorkspaceConflictWithoutRepeatingNoteCreation() {
        val capture = Capture.create(project, session.owner, "", "board-a", "", "Title")
        val (client, requests) = fixture(receipt, workspace("1"), """{"conflict":true}""", workspace("2"), """{"revision":"3"}""")

        assertTrue(client.capture(session, capture))
        assertEquals(listOf("quick_capture_wallflow_note", "read_wallflow_workspace", "commit_wallflow_workspace",
            "read_wallflow_workspace", "commit_wallflow_workspace"), requests.map { it.first })
        assertTrue(requests.all { it.second.getString("expected_owner_id") == session.owner })
        assertEquals(capture.id, requests.first().second.getString("operation_id"))
        assertEquals("Title", requests.first().second.getString("content"))
        for ((index, revision) in listOf(2 to "1", 4 to "2")) {
            val edit = requests[index].second
            assertEquals(capture.titleOperationId, edit.getString("operation_id"))
            assertEquals(revision, edit.getString("expected_revision"))
            val note = edit.getJSONObject("next_document").getJSONObject("boards").getJSONObject("board-a")
                .getJSONObject("document").getJSONArray("notes").getJSONObject(0)
            assertEquals("Title", note.getString("title"))
            assertEquals("", note.getString("body"))
        }
    }

    @Test fun deletedReceiptsAndTitlesEditedElsewhereArePreserved() {
        val capture = Capture.create(project, session.owner, "Description", null, "Check me", "Title")
        val (deleted, deletedRequests) = fixture("""{"revision":"2","noteId":"note-a","note":null}""")
        assertFalse(deleted.capture(session, capture))
        assertEquals(listOf("quick_capture_wallflow_note"), deletedRequests.map { it.first })

        val (edited, editedRequests) = fixture(receipt, workspace("2", "Changed on the web"))
        assertTrue(edited.capture(session, capture))
        assertEquals(2, editedRequests.size)
        assertEquals("Description", editedRequests.first().second.getString("content"))
        assertEquals("Check me", editedRequests.first().second.getJSONArray("checklist").getString(0))
    }

    @Test fun exactDuplicateEditReceiptIsHandledWithoutSwallowingOtherConflicts() {
        val capture = Capture.create(project, session.owner, "Description", null, "", "Title")
        val (replayed, requests) = fixture(receipt, workspace("2"),
            """{"code":"23505","message":"This operation ID was already used."}""")
        assertTrue(replayed.capture(session, capture))
        assertEquals(capture.titleOperationId, requests.last().second.getString("operation_id"))

        val (failed, _) = fixture(receipt, workspace("2"), """{"code":"23505","message":"Board ID is unavailable."}""")
        assertThrows(ApiFailure::class.java) { failed.capture(session, capture) }
    }

    @Test fun structuredDraftSurvivesOutboxSerializationAndRevisionConflict() {
        val draft = WidgetNote.read(JSONObject("""{
            "title":"📌 Take notes","body":" Description ✨ ","priority":"high","dueDate":"2030-02-03",
            "completed":true,"doodle":"sparkles","inlineSketches":true,
            "reminder":{"id":"12a0376a-1aa9-41a0-affc-e7f5c1fd6700","at":1896264000000},
            "checklist":[{"id":"b42629f4-d7c5-4c39-8361-9605c0877bf8","text":"Read notes","done":true}]
        }"""))
        val queued = Capture.fromWidget(project, session.owner, draft)
        val capture = queued.copy(widgetNote = WidgetNote.read(JSONObject(draft.serialize().toString())))
        val seed = """{"id":"note-a","title":"","body":"Description ✨",
            "checklist":[{"id":"server-id","text":"Read notes","done":false}]}"""
        val (client, requests) = fixture(
            receipt, workspaceWithNote("1", seed), """{"conflict":true}""",
            workspaceWithNote("2", seed), """{"revision":"3"}""",
        )

        assertTrue(client.capture(session, capture))
        assertEquals(queued.id, requests[0].second.getString("operation_id"))
        assertEquals("Description ✨", requests[0].second.getString("content"))
        assertEquals("Read notes", requests[0].second.getJSONArray("checklist").getString(0))
        for (index in listOf(2, 4)) {
            val edit = requests[index].second
            assertEquals(queued.titleOperationId, edit.getString("operation_id"))
            val note = edit.getJSONObject("next_document").getJSONObject("boards").getJSONObject("board-a")
                .getJSONObject("document").getJSONArray("notes").getJSONObject(0)
            assertEquals("📌 Take notes", note.getString("title"))
            assertEquals(" Description ✨ ", note.getString("body"))
            assertEquals("2030-02-03", note.getString("dueDate"))
            assertEquals("sparkles", note.getString("doodle"))
            assertEquals("high", note.getString("priority"))
            assertTrue(note.getBoolean("completed"))
            assertTrue(note.getBoolean("inlineSketches"))
            assertEquals(1896264000000L, note.getJSONObject("reminder").getLong("at"))
            assertTrue(note.getJSONArray("checklist").getJSONObject(0).getBoolean("done"))
            assertFalse(capture.widgetNote!!.applyTo(note))
        }
    }

    @Test fun reminderOnlyDraftClearsProvisionalBodyAndKeepsConcurrentChanges() {
        val draft = WidgetNote.read(JSONObject("""{"title":"","body":"","priority":"high",
            "reminder":{"id":"12a0376a-1aa9-41a0-affc-e7f5c1fd6700","at":1896264000000}}"""))
        val seed = JSONObject().put("body", draft.seedBody)
        assertTrue(draft.applyTo(seed))
        assertEquals("", seed.getString("body"))
        assertTrue(seed.has("reminder"))

        val edited = JSONObject().put("body", "Changed on the wall").put("priority", "low")
        assertTrue(draft.applyTo(edited))
        assertEquals("Changed on the wall", edited.getString("body"))
        assertEquals("low", edited.getString("priority"))
    }

    @Test fun cachedNotesKeepRecencyAndDropRemovedOrArchivedNotes() {
        fun head(revision: String, notes: String) = JSONObject("""{
          "revision":"$revision","workspace":{"activeBoardId":"board-a","boardOrder":["board-a"],"boards":{"board-a":{"document":{"notes":[$notes]}}}}
        }""")
        val first = RecentNotes.fromHead(head("1", """{"id":"older","title":"Before"},{"id":"newer","title":"Newer"}"""), null, 100)
        assertEquals(listOf("newer", "older"), first.notes.map(RecentNote::id))
        assertEquals(listOf(0L, 0L), first.notes.map(RecentNote::time))

        val edited = RecentNotes.fromHead(head("2", """{"id":"older","title":"Edited"},{"id":"newer","title":"Newer"}"""), first, 200)
        assertEquals(listOf("older", "newer"), edited.notes.map(RecentNote::id))
        assertEquals(listOf(200L, 0L), edited.notes.map(RecentNote::time))
        val offline = RecentNotes.restore(JSONObject(edited.serialize().toString()))
        assertEquals(edited.scope, offline.scope)
        val renamed = RecentNotes.fromHead(head("3", """{"id":"older","title":"Edited","archived":true},{"id":"third","title":"New"}"""), offline, 300)
        assertEquals(listOf("third"), renamed.notes.map(RecentNote::id))
        assertEquals(300L, renamed.notes.single().time)
        assertNotEquals(renamed.scope, RecentNotes.fromHead(head("3", ""), null, 300).scope)
    }

    @Test fun overlayEditCommitsExistingIdentityAndPreservesOtherChanges() {
        val original = JSONObject("""{"id":"note-a","title":"Original","body":"Body","completed":false,"position":[1,2]}""")
        val edit = WidgetEdit("board-a", original)
        val draft = WidgetNote.read(JSONObject("""{"title":"Edited","body":"Body"}"""), allowEmpty = true)
        val operation = Capture.fromWidget(project, session.owner, draft, edit)
        val current = """{"id":"note-a","title":"Original","body":"External edit","completed":true,"position":[5,6]}"""
        val (client, requests) = fixture(workspaceWithNote("2", current), """{"conflict":true}""",
            workspaceWithNote("3", current), """{"revision":"4"}""")
        assertTrue(client.capture(session, operation))
        assertEquals(listOf("read_wallflow_workspace", "commit_wallflow_workspace",
            "read_wallflow_workspace", "commit_wallflow_workspace"), requests.map { it.first })
        for (index in listOf(1, 3)) {
            val commit = requests[index].second
            assertEquals(operation.id, commit.getString("operation_id"))
            val updated = commit.getJSONObject("next_document").findWorkspaceNote("board-a", "note-a")!!
            assertEquals("Edited", updated.getString("title"))
            assertEquals("External edit", updated.getString("body"))
            assertEquals("[5,6]", updated.getJSONArray("position").toString())
            assertTrue(updated.getBoolean("completed"))
        }
    }

    @Test fun overlayEditRejectsAConcurrentSameFieldChangeAndNeverRecreatesDeletedNotes() {
        val draft = WidgetNote.read(JSONObject("""{"title":"Mine","body":"Body"}"""))
        val base = JSONObject("""{"id":"note-a","title":"Base","body":"Body"}""")
        val edit = WidgetEdit("board-a", base)
        assertEquals("note_edit_conflict", assertThrows(ApiFailure::class.java) {
            edit.applyTo(JSONObject("""{"id":"note-a","title":"Different","body":"Body"}"""), draft)
        }.detail)
        val (deleted, requests) = fixture(workspaceWithNote("9", """{"id":"another","title":"Other","body":""}"""))
        assertEquals("note_removed", assertThrows(ApiFailure::class.java) {
            deleted.capture(session, Capture.fromWidget(project, session.owner, draft, edit))
        }.detail)
        assertEquals(listOf("read_wallflow_workspace"), requests.map { it.first })
    }

    private fun workspaceWithNote(revision: String, note: String) =
        """{"revision":"$revision","workspace":{"boards":{"board-a":{"document":{"notes":[$note]}}}}}"""

    private fun workspace(revision: String, title: String = "") =
        workspaceWithNote(revision, """{"id":"note-a","title":"$title","body":"Title"}""")

    private fun fixture(vararg responses: String): Pair<Supabase, List<Pair<String, JSONObject>>> {
        val requests = mutableListOf<Pair<String, JSONObject>>()
        val client = Supabase(project, "sb_publishable_fixture", "wallflow.example") { url ->
            val response = responses[requests.size]
            object : HttpURLConnection(url) {
                private val body = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getOutputStream() = body
                override fun getInputStream() = response.byteInputStream()
                override fun getErrorStream() = response.byteInputStream()
                override fun getResponseCode(): Int {
                    requests += url.path.substringAfterLast('/') to JSONObject(body.toString("UTF-8"))
                    return if (JSONObject(response).has("code")) 409 else 200
                }
            }
        }
        return client to requests
    }
}
