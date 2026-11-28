package com.wallflow.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection

@RunWith(AndroidJUnit4::class)
class WorkspaceRegistrationTest {
    private val project = "https://project.example"
    private val session = Session(project, "owner-a", "access-fixture", "refresh-fixture", Long.MAX_VALUE)
    private val user = Response(200, """{"id":"owner-a"}""")
    private val denied = Response(403, """{"code":"42501","details":"internal denial"}""")
    private val workspace = Response(200, """"workspace-a"""")
    private val preview = Response(200, """{"id":"workspace-a","activeBoardId":"board-a","boards":[{"id":"board-a","name":"Wall"}]}""")

    @Test fun eligibleAccountKeepsItsExistingInitializationPath() {
        val (client, requests) = fixture(user, workspace)
        client.verify(session)
        assertEquals(listOf("/auth/v1/user", "/rest/v1/rpc/initialize_wallflow_workspace"), requests.map { it.path })
    }

    @Test fun registrationDerivesOwnerFromSessionAndChecksThePreview() {
        val (client, requests) = fixture(user, denied, workspace, preview)
        client.verify(session)
        assertEquals(listOf("/auth/v1/user", "/rest/v1/rpc/initialize_wallflow_workspace",
            "/rest/v1/rpc/register_wallflow_google_account", "/rest/v1/rpc/read_wallflow_workspace_preview"), requests.map { it.path })
        assertEquals(Request("/rest/v1/rpc/register_wallflow_google_account", "Bearer access-fixture", "{}"), requests[2])

        val (mismatched, _) = fixture(user, denied, Response(200, "\"workspace-b\""), preview)
        assertThrows(IOException::class.java) { mismatched.verify(session) }
    }

    @Test fun unavailableRegistrationDeniesAccessAndWrongUserNeverReachesIt() {
        val (disabled, _) = fixture(user, denied, Response(404, """{"code":"PGRST202"}"""))
        assertThrows(WorkspaceAccessDenied::class.java) { disabled.verify(session) }

        val (wrongOwner, requests) = fixture(Response(200, """{"id":"owner-b"}"""))
        assertThrows(ApiFailure::class.java) { wrongOwner.verify(session) }
        assertEquals(listOf("/auth/v1/user"), requests.map { it.path })
    }

    private data class Response(val status: Int, val body: String)
    private data class Request(val path: String, val authorization: String, val body: String)

    private fun fixture(vararg responses: Response): Pair<Supabase, List<Request>> {
        val requests = mutableListOf<Request>()
        val client = Supabase(project, "sb_publishable_fixture", "wallflow.example") { url ->
            val response = responses[requests.size]
            object : HttpURLConnection(url) {
                private val body = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getOutputStream() = body
                override fun getInputStream() = response.body.byteInputStream()
                override fun getErrorStream() = response.body.byteInputStream()
                override fun getResponseCode(): Int {
                    requests += Request(url.path, getRequestProperty("Authorization"), body.toString("UTF-8"))
                    return response.status
                }
            }
        }
        return client to requests
    }
}
