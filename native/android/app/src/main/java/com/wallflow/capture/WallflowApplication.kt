package com.wallflow.capture

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.Executors

internal data class ScreenState(
    val configured: Boolean,
    val account: String? = null,
    val workspace: Workspace? = null,
    val pending: List<Capture> = emptyList(),
    val working: Boolean = false,
    val message: String = "",
)

internal enum class SignInDestination { CAPTURE, WORKSPACE }

class WallflowApplication : Application() {
    internal val apkUpdates by lazy { ApkUpdates(this) }
    internal val project = BuildConfig.SUPABASE_URL
    internal val host = BuildConfig.WEB_HOST
    private val backend by lazy { Supabase(project, BuildConfig.SUPABASE_KEY, host) }
    private val vault by lazy { Vault(this) }
    private val background = Executors.newSingleThreadExecutor()
    private val widgetRenderer = Executors.newSingleThreadExecutor()
    private val widgetRenderLock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(ScreenState) -> Unit>()
    private var state = ScreenState(false, working = true, message = "Opening WALLFLOW…")

    override fun onCreate() {
        super.onCreate()
        val network = getSystemService(ConnectivityManager::class.java)
        runCatching {
            network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private var connected = false

                override fun onCapabilitiesChanged(active: Network, capabilities: NetworkCapabilities) {
                    val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (online && !connected && CaptureWidget.hasRecentLayouts(this@WallflowApplication)) {
                        WidgetJobs.request(this@WallflowApplication)
                    }
                    connected = online
                }

                override fun onLost(network: Network) {
                    connected = false
                }
            })
        }
    }

    internal fun observe(listener: (ScreenState) -> Unit): () -> Unit {
        listeners.add(listener)
        listener(state)
        return { listeners.remove(listener) }
    }

    private fun view(next: ScreenState) = handler.post {
        state = next
        listeners.toList().forEach { it(next) }
    }

    private fun online(): Boolean {
        val network = getSystemService(ConnectivityManager::class.java)
        return network.activeNetwork != null
    }

    private fun session(): Session? = vault.read("session")?.takeIf(String::isNotEmpty)
        ?.let(Session::restore)?.takeIf { it.project == project }

    private fun fresh(session: Session, force: Boolean = false): Session {
        if (!force && session.expires > System.currentTimeMillis() / 1000 + 60) return session
        val next = try { backend.refresh(session) } catch (failure: ApiFailure) {
            if (failure.status in 400..403) throw ApiFailure(401, "expired")
            throw failure
        }
        vault.write("session", next.serialize())
        return next
    }

    private fun cachedWorkspace(session: Session): JSONObject? =
        vault.read("boards")?.takeIf(String::isNotEmpty)?.let(::JSONObject)?.takeIf {
            it.optString("project") == project && it.optString("owner") == session.owner
        }

    private fun workspace(session: Session): Workspace? =
        cachedWorkspace(session)?.let { stored ->
            val list = stored.getJSONArray("boards")
            Workspace(stored.getString("active"), (0 until list.length()).map {
                val board = list.getJSONObject(it)
                Board(board.getString("id"), board.getString("name"))
            })
        }

    private fun recent(session: Session): RecentNotes? =
        cachedWorkspace(session)?.optJSONObject("recent")?.let(RecentNotes::restore)

    private fun visibleRecent(session: Session): RecentNotes? {
        val saved = recent(session) ?: return null
        val pending = queue().filter { it.belongsTo(project, session.owner) && it.edit != null && it.failure == null }
        if (pending.isEmpty()) return saved
        val notes = saved.notes.map { item ->
            pending.filter { it.edit?.board == item.board && it.edit.id == item.id }.fold(item) { current, row ->
                val preview = JSONObject(current.note.toString())
                if (runCatching { row.edit!!.applyTo(preview, row.widgetNote!!) }.getOrDefault(false))
                    current.copy(note = preview) else current
            }
        }
        return saved.copy(notes = notes)
    }

    private fun queue(): List<Capture> {
        val list = JSONArray(vault.read("outbox") ?: "[]")
        return (0 until list.length()).map { index ->
            val row = list.getJSONObject(index)
            val items = row.getJSONArray("checklist")
            val edit = row.optJSONObject("edit")?.let(WidgetEdit::restore)
            Capture(row.getString("id"), row.getString("project"), row.getString("owner"),
                row.getString("content"), row.optString("board").takeIf(String::isNotEmpty),
                (0 until items.length()).map { items.getString(it) }, row.optString("failure").takeIf(String::isNotEmpty),
                row.optString("title"), row.optJSONObject("widgetNote")?.let { WidgetNote.read(it, allowEmpty = edit != null) }, edit)
        }
    }

    private fun saveQueue(captures: List<Capture>) {
        val rows = captures.map { row ->
            JSONObject().put("id", row.id).put("project", row.project).put("owner", row.owner)
                .put("content", row.content).put("board", row.board).put("checklist", JSONArray(row.checklist))
                .put("failure", row.failure).put("title", row.title).put("widgetNote", row.widgetNote?.serialize())
                .put("edit", row.edit?.serialize())
        }
        vault.write("outbox", JSONArray(rows).toString())
    }

    private fun clearSession() = synchronized(widgetRenderLock) {
        vault.write("session", "")
        vault.write("boards", "")
        vault.write("oauth", "")
        CaptureWidget.resetPages(this)
        CaptureWidget.render(this, null, false)
    }

    private fun paintWidgets() = synchronized(widgetRenderLock) {
        val account = session()
        CaptureWidget.render(this, account?.let(::visibleRecent), account != null)
    }

    private fun show(session: Session?, status: WidgetStatus, message: String, reportWidget: Boolean = true) {
        val pending = if (session == null) emptyList() else queue().filter { it.belongsTo(project, session.owner) }
        if (reportWidget) CaptureWidget.publish(this, status)
        view(ScreenState(backend.configured, session?.owner, session?.let(::workspace), pending,
            status == WidgetStatus.SYNCING, message))
    }

    private fun safe(action: () -> Unit) = background.execute {
        try { action() } catch (_: Exception) {
            CaptureWidget.publish(this, WidgetStatus.FAILED)
            handler.post {
                state = state.copy(configured = backend.configured, working = false, message = "WALLFLOW couldn’t complete that action. Try again.")
                listeners.toList().forEach { it(state) }
            }
        }
    }

    internal fun beginSignIn(destination: SignInDestination = SignInDestination.CAPTURE, launch: (Uri?) -> Unit) = safe {
        if (!backend.configured || session() != null) {
            handler.post { launch(null) }
            return@safe
        }
        val verifier = pkceVerifier()
        vault.write("oauth", JSONObject().put("project", project).put("host", host).put("verifier", verifier)
            .put("destination", destination.name)
            .put("created", System.currentTimeMillis()).toString())
        val url = backend.authorization(verifier)
        handler.post { launch(url) }
    }

    internal fun completeSignIn(uri: Uri, returnToWorkspace: () -> Unit = {}) = safe {
        if (!backend.configured || session() != null ||
            !acceptsLink(URI(uri.toString()), host, CALLBACK_PATH)) return@safe
        val pending = vault.read("oauth")?.takeIf(String::isNotEmpty)?.let(::JSONObject) ?: return@safe
        val age = System.currentTimeMillis() - pending.getLong("created")
        if (pending.optString("destination") == SignInDestination.WORKSPACE.name &&
            pending.optString("project") == project && pending.optString("host") == host) {
            handler.post { returnToWorkspace() }
        }
        if (age !in 0..600_000 || pending.optString("project") != project || pending.optString("host") != host) {
            vault.write("oauth", "")
            show(null, WidgetStatus.SIGN_IN, "This sign-in expired. Continue with Google to start again.")
            return@safe
        }
        val codes = uri.getQueryParameters("code")
        if (uri.getQueryParameter("error") != null || uri.getQueryParameter("error_code") != null || codes.size != 1 ||
            !codes[0].matches(Regex("[A-Za-z0-9_-]{1,2048}"))) {
            vault.write("oauth", "")
            show(null, WidgetStatus.SIGN_IN, "Sign-in was cancelled or couldn’t finish. Start again.")
            return@safe
        }
        val signedIn = try {
            backend.exchange(codes.single(), pending.getString("verifier")).also(backend::verify)
        } catch (_: WorkspaceAccessDenied) {
            show(null, WidgetStatus.SIGN_IN, "Google sign-in completed, but this account cannot open a WALLFLOW workspace.")
            return@safe
        } catch (_: Exception) {
            show(null, WidgetStatus.SIGN_IN, "Sign-in couldn’t finish. Check your connection and start again.")
            return@safe
        } finally { vault.write("oauth", "") }
        vault.write("session", signedIn.serialize())
        syncNow()
    }

    internal fun workspaceCredential(connected: Boolean, reply: (Session?, Boolean) -> Unit) = background.execute {
        var unavailable = false
        val credential = try {
            val stored = session()
            if (stored == null || !connected) stored else try {
                fresh(stored)
            } catch (failure: ApiFailure) {
                if (failure.auth) {
                    clearSession()
                    show(null, WidgetStatus.SIGN_IN, "Sign in again to open this workspace.")
                    null
                } else {
                    unavailable = true
                    stored
                }
            } catch (_: IOException) {
                unavailable = true
                stored
            }
        } catch (_: Exception) {
            unavailable = true
            null
        }
        val usable = credential?.takeIf { it.expires > System.currentTimeMillis() / 1000 }
        handler.post { reply(usable, unavailable && usable == null) }
    }

    internal fun refresh() = safe { syncNow() }

    internal fun renderWidgets(finished: () -> Unit = {}) = widgetRenderer.execute {
        try {
            paintWidgets()
        } catch (_: Exception) {
            synchronized(widgetRenderLock) { CaptureWidget.render(this, null, false) }
        } finally {
            finished()
        }
    }

    internal fun workspaceRevisionForWidget(owner: String, revision: String) = safe {
        val account = session()?.takeIf { it.owner == owner } ?: return@safe
        val cached = recent(account)?.revision?.toLongOrNull() ?: -1
        if (CaptureWidget.hasRecentLayouts(this) && (revision.toLongOrNull() ?: 0) > cached) WidgetJobs.request(this)
    }

    internal fun refreshWidgets(finished: (Boolean) -> Unit) = background.execute {
        val synced = runCatching { syncNow() }.getOrDefault(false)
        handler.post { finished(synced) }
    }

    internal fun widgetPreview(scope: String, board: String, id: String, reply: (String?, RecentNote?) -> Unit) = background.execute {
        val account = runCatching { session() }.getOrNull()
        val note = runCatching {
            account?.let(::visibleRecent)?.takeIf { it.scope == scope }?.notes?.find { it.board == board && it.id == id }
        }.getOrNull()
        handler.post { reply(account?.owner, note) }
    }

    internal fun widgetCaptureOwner(reply: (String?) -> Unit) = background.execute {
        val owner = runCatching { session()?.owner }.getOrNull()
        handler.post { reply(owner) }
    }

    private fun enqueueCapture(session: Session, body: String, board: String?, checklist: String, title: String = "") {
        val capture = Capture.create(project, session.owner, body, board, checklist, title)
        saveQueue(queue() + capture)
    }

    internal fun saveFromWidget(owner: String, note: WidgetNote, edit: WidgetEdit? = null, result: (String?) -> Unit) = safe {
        val failure = try {
            val current = session()?.takeIf { it.owner == owner }
            if (current == null) "Sign in to the same WALLFLOW account to save this note."
            else {
                saveQueue(queue() + Capture.fromWidget(project, current.owner, note, edit))
                null
            }
        } catch (_: Exception) {
            "WALLFLOW couldn’t save on this device. Try again."
        }
        handler.post { result(failure) }
        if (failure == null && !syncNow()) WidgetJobs.request(this)
    }

    internal fun save(expectedOwner: String, body: String, board: String?, checklist: String, saved: () -> Unit) = safe {
        val current = session()?.takeIf { it.owner == expectedOwner } ?: return@safe
        try { enqueueCapture(current, body, board, checklist) }
        catch (failure: IllegalArgumentException) {
            show(current, WidgetStatus.READY, failure.message.orEmpty(), reportWidget = false)
            return@safe
        }
        handler.post { saved() }
        syncNow()
    }

    internal fun change(expectedOwner: String, id: String, retry: Boolean) = safe {
        val current = session()?.takeIf { it.owner == expectedOwner } ?: return@safe
        val changes = queue().mapNotNull { entry ->
            if (entry.id != id || !entry.belongsTo(project, current.owner) || entry.failure == null) entry
            else if (retry) entry.copy(failure = null) else null
        }
        saveQueue(changes)
        syncNow()
    }

    internal fun signOut(onLocalCleared: () -> Unit = {}) = safe {
        val previous = session()
        clearSession()
        show(null, WidgetStatus.SIGN_IN, "Signed out on this device.")
        handler.post { onLocalCleared() }
        if (previous != null && online()) runCatching { backend.logout(previous) }
    }

    private fun syncNow(): Boolean {
        val storedSession = session()
        if (storedSession == null) {
            show(null, WidgetStatus.SIGN_IN, if (backend.configured) "Sign in with your WALLFLOW Google account."
                else "Configure the WALLFLOW web host and Supabase project to sign in.")
            paintWidgets()
            return true
        }
        var session: Session = storedSession
        if (!online()) {
            show(session, WidgetStatus.OFFLINE, "Offline. Captures stay on this device until WALLFLOW can reconnect.")
            paintWidgets()
            return false
        }
        var synced = false
        var message = ""
        try {
            val hasPending = queue().any { it.belongsTo(project, session.owner) && it.failure == null }
            show(session, WidgetStatus.SYNCING, "Connecting to your workspace…", reportWidget = hasPending)
            session = fresh(session)
            val boards = try { backend.workspace(session) } catch (error: ApiFailure) {
                if (error.status != 401) throw error
                session = fresh(session, force = true)
                backend.workspace(session)
            }
            val oldCache = cachedWorkspace(session)
            val cache = JSONObject().put("project", project).put("owner", session.owner)
                .put("active", boards.active).put("boards", JSONArray(boards.boards.map {
                    JSONObject().put("id", it.id).put("name", it.name)
                })).put("recent", oldCache?.optJSONObject("recent"))
            vault.write("boards", cache.toString())
            val entries = queue().toMutableList()
            for (capture in entries.toList()) {
                if (!capture.belongsTo(project, session.owner) || capture.failure != null) continue
                try {
                    session = fresh(session)
                    val remains = backend.capture(session, capture)
                    entries.remove(capture)
                    saveQueue(entries)
                    message = if (remains) "Note synced to your workspace." else "This capture was already saved and later deleted."
                    synced = true
                } catch (error: ApiFailure) {
                    if (error.retryable || error.auth) throw error
                    entries[entries.indexOf(capture)] = capture.copy(failure = error.captureMessage())
                    saveQueue(entries)
                }
            }
            val failed = entries.any { it.belongsTo(project, session.owner) && it.failure != null }
            val status = when {
                failed -> WidgetStatus.FAILED
                synced || CaptureWidget.status(this) == WidgetStatus.SAVED -> WidgetStatus.SAVED
                else -> WidgetStatus.READY
            }
            show(session, status, message.ifEmpty { if (failed) "A capture needs attention." else "Ready to capture." })
            if (CaptureWidget.hasRecentLayouts(this)) {
                val previous = cache.optJSONObject("recent")?.let(RecentNotes::restore)
                backend.readHead(session, previous?.revision)?.let { head ->
                    val snapshot = RecentNotes.fromHead(head, previous, System.currentTimeMillis())
                    vault.write("boards", cache.put("recent", snapshot.serialize()).toString())
                }
                paintWidgets()
            }
            return true
        } catch (error: ApiFailure) {
            if (error.auth) {
                clearSession()
                show(null, WidgetStatus.SIGN_IN, "Sign in again to open this workspace. Pending captures are kept for that account.")
                return true
            } else {
                show(session, WidgetStatus.OFFLINE, "Couldn’t reach workspace sync. Pending captures are safe to retry.")
            }
        } catch (_: IOException) {
            show(session, WidgetStatus.OFFLINE, "Couldn’t reach workspace sync. Pending captures are safe to retry.")
        }
        paintWidgets()
        return false
    }
}
