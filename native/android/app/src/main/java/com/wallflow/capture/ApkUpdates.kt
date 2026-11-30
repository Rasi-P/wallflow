package com.wallflow.capture

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** All state transitions run on the main thread. Network and APK work run on a separate executor. */
internal class ApkUpdates(private val context: Context) {
    private val packageManager = context.packageManager
    private val installer = packageManager.packageInstaller
    private val packageName = context.packageName
    private val trustedSigner = BuildConfig.WALLFLOW_UPDATE_CERT_SHA256
    private val feed = runCatching { updateHttpsUrl(BuildConfig.WALLFLOW_UPDATE_MANIFEST_URL) }.getOrNull()
    private val origins = feed?.let(::updateDownloadOrigins).orEmpty()
    private val installedInfo = packageManager.getPackageInfo(packageName, signingFlags)
    private val installed = installedInfo.identity()
    private val configured = feed != null && installed.signers == setOf(trustedSigner) &&
        (BuildConfig.DEBUG || packageName == APK_UPDATE_PACKAGE)

    private val prefs = context.getSharedPreferences("wallflow_apk_updates", Context.MODE_PRIVATE)
    private val directory = File(context.cacheDir, "apk-updates")
    private val verified = File(directory, "verified.apk")
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val observers = mutableSetOf<(JSONObject) -> Unit>()
    private val source = "$feed|$trustedSigner|$packageName"
    private var checkedAt = 0L
    private var manifest: ApkUpdateManifest? = null
    private var ready: ApkUpdateManifest? = null
    private var phase = if (configured) "idle" else "disabled"
    private var message: String? = null
    private var prompt = false
    private var bytes = 0L
    private var download: AtomicBoolean? = null
    private var sessionId = -1
    private var sessionAction: String? = null
    private var confirmation: Intent? = null
    private var confirmationWasLaunched = false
    private var launchConfirmation: ((Intent) -> Boolean)? = null

    init {
        if (prefs.getString("source", null) == source) {
            checkedAt = prefs.getLong("checkedAt", 0)
            val age = System.currentTimeMillis() - checkedAt
            if (configured && age in 0..CACHE_VALID_MS) {
                manifest = cachedManifest("manifest")
                if (manifest != null) phase = if (candidate() == null) "current" else "available"
            }
            if (configured) {
                ready = cachedManifest("verified")?.takeIf { it.newerThan(installed.code) && verified.length() == it.size }
                if (ready != null) phase = "ready"
                sessionId = prefs.getInt("sessionId", -1)
                sessionAction = prefs.getString("sessionAction", null)
                if (sessionId >= 0 && sessionAction != null && installer.getSessionInfo(sessionId) != null) phase = "installing"
                else clearSession()
            }
        } else {
            val previous = prefs.getInt("sessionId", -1)
            if (previous >= 0) abandon(previous)
            prefs.edit().clear().putString("source", source).apply()
        }
        if (ready == null) verified.delete()
        directory.listFiles()?.filter { it.name.endsWith(".part.apk") }?.forEach(File::delete)
    }

    private fun cachedManifest(key: String): ApkUpdateManifest? = prefs.getString(key, null)?.let {
        runCatching { ApkUpdateManifest.parse(it, packageName, origins) }.getOrNull()
    }

    private fun candidate() = manifest?.takeIf {
        it.newerThan(installed.code) && System.currentTimeMillis() - checkedAt in 0..CACHE_VALID_MS
    }
    private fun target() = ready ?: candidate()
    private fun eligiblePrompt() = candidate()?.let {
        it.code != prefs.getLong("laterCode", -1) || System.currentTimeMillis() >= prefs.getLong("laterUntil", 0)
    } == true

    fun snapshot() = JSONObject().put("status", phase)
        .put("installedVersion", installedInfo.versionName ?: installed.code.toString())
        .put("latestVersion", (manifest ?: ready)?.version ?: JSONObject.NULL)
        .put("updateVersion", target()?.version ?: JSONObject.NULL)
        .put("releaseNotes", JSONArray(target()?.notes.orEmpty()))
        .put("size", target()?.size ?: 0L)
        .put("bytes", bytes)
        .put("lastChecked", checkedAt)
        .put("permission", packageManager.canRequestPackageInstalls())
        .put("canInstall", ready != null && (phase != "installing" || confirmation != null ||
            sessionId >= 0 && launchConfirmation == null && !confirmationWasLaunched))
        .put("prompt", prompt)
        .put("message", message ?: JSONObject.NULL)

    fun observe(observer: (JSONObject) -> Unit): () -> Unit {
        observers += observer
        observer(snapshot())
        return { observers -= observer }
    }

    private fun publish() = observers.toList().forEach { it(snapshot()) }

    private fun state(next: String, detail: String? = null) {
        phase = next
        message = detail
        publish()
    }

    fun check(manual: Boolean) {
        val url = feed ?: return
        if (!configured || phase in setOf("checking", "downloading", "verifying", "installing")) return
        if (ready != null) return
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("lastAttempt", 0) in 0 until RETRY_CHECK_MS) {
            if (eligiblePrompt()) { prompt = true; publish() }
            return
        }
        if (!manual && now - checkedAt in 0 until REFRESH_MS && manifest != null) {
            if (eligiblePrompt()) { prompt = true; publish() }
            return
        }
        prefs.edit().putLong("lastAttempt", now).apply()
        state("checking")
        worker.execute {
            val result = runCatching {
                val raw = ApkUpdateHttp(origins).manifest(url)
                runCatching { ApkUpdateManifest.parse(raw, packageName, origins) }
                    .getOrElse { throw UpdateFailure("The update manifest is invalid.") }
            }
            main.post {
                result.fold(onSuccess = {
                    checkedAt = System.currentTimeMillis()
                    manifest = it
                    prefs.edit().putString("manifest", it.source).putLong("checkedAt", checkedAt).apply()
                    prompt = candidate() != null && (manual || eligiblePrompt())
                    state(if (candidate() == null) "current" else "available")
                }, onFailure = {
                    if (!manual && eligiblePrompt()) prompt = true
                    state(if (manual) "error" else if (candidate() != null) "available" else "idle",
                        if (manual) failureMessage(it, "Couldn’t check for updates. Try again when you’re online.") else null)
                })
            }
        }
    }

    fun later() {
        target()?.let {
            prefs.edit().putLong("laterCode", it.code)
                .putLong("laterUntil", System.currentTimeMillis() + REMIND_MS).apply()
        }
        prompt = false
        publish()
    }

    fun startDownload() {
        val update = candidate() ?: return
        if (!configured || ready != null || phase in setOf("checking", "downloading", "verifying", "installing")) return
        val canceled = AtomicBoolean()
        download = canceled
        bytes = 0L
        state("downloading")
        worker.execute {
            val result = runCatching { download(update, canceled) }
            main.post {
                download = null
                result.fold(onSuccess = {
                    if (canceled.get()) {
                        verified.delete()
                        state("canceled", "Download canceled.")
                    } else {
                        ready = update
                        prefs.edit().putString("verified", update.source).apply()
                        state("ready")
                    }
                }, onFailure = {
                    if (it is UpdateCanceled || canceled.get()) state("canceled", "Download canceled.")
                    else state("error", failureMessage(it, "The APK download didn’t finish. Check your connection and try again."))
                })
            }
        }
    }

    private fun download(update: ApkUpdateManifest, canceled: AtomicBoolean) {
        if (!directory.isDirectory && !directory.mkdirs()) throw UpdateFailure("WALLFLOW couldn’t prepare space for the APK.")
        requireUpdateStorage(directory.usableSpace, update.size, copies = 2)
        val temporary = File.createTempFile("update-", ".part.apk", directory)
        try {
            var lastReported = 0L
            ApkUpdateHttp(origins).read(update.apk, DOWNLOAD_TIMEOUT_MS, canceled::get) { input, size ->
                if (size >= 0 && size != update.size) throw UpdateFailure("The download size doesn’t match the official APK.")
                temporary.outputStream().use { output ->
                    transferApk(input, output, update.size, update.sha256, canceled::get) { count ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReported >= 200 || count == update.size) {
                            lastReported = now
                            main.post { if (download === canceled) { bytes = count; publish() } }
                        }
                    }
                }
            }
            main.post { if (download === canceled) state("verifying") }
            validateApkIdentity(installed, packageManager.getPackageArchiveInfo(temporary.path, signingFlags)?.identity(), update, trustedSigner)
            if (canceled.get()) throw UpdateCanceled()
            if (!temporary.renameTo(verified)) throw UpdateFailure("WALLFLOW couldn’t save the verified APK.")
        } finally {
            temporary.delete()
        }
    }

    fun cancel() {
        when (phase) {
            "downloading", "verifying" -> if (download?.compareAndSet(false, true) == true) state(phase, "Canceling…")
            "ready", "canceled", "error" -> {
                dropReady()
                state("canceled", "Update canceled.")
            }
        }
    }

    fun onResume() {
        if (ready != null || sessionId >= 0) publish()
    }

    fun startInstall(showConfirmation: (Intent) -> Boolean) {
        if (!configured) return
        if (confirmation != null) {
            showPendingConfirmation(showConfirmation)
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            publish()
            return
        }
        val update = ready ?: return
        if (phase == "installing" && sessionId < 0) return // A session is currently being staged.
        if (phase !in setOf("ready", "canceled", "error", "installing")) return
        if (sessionId >= 0) {
            if (launchConfirmation != null || confirmationWasLaunched) return
            // A process restart lost the unlaunched confirmation. Restage on an explicit retry.
            abandon(sessionId)
            clearSession()
        }
        launchConfirmation = showConfirmation
        state("installing")
        worker.execute {
            val result = runCatching { stage(update) }
            main.post {
                result.fold(onSuccess = ::commit, onFailure = {
                    launchConfirmation = null
                    if (it is UpdateIntegrityFailure) dropReady()
                    state("error", failureMessage(it, "Android couldn’t prepare the update. Try again."))
                })
            }
        }
    }

    private fun stage(update: ApkUpdateManifest): Int {
        if (verified.length() != update.size) throw UpdateIntegrityFailure("The verified download was removed. Download it again.")
        requireUpdateStorage(directory.usableSpace, update.size, copies = 1)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageName)
            setSize(update.size)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                verified.inputStream().use { input ->
                    session.openWrite("base.apk", 0, update.size).use { output ->
                        // Verify the exact payload written to the installer again before commit.
                        transferApk(input, output, update.size, update.sha256)
                        session.fsync(output)
                    }
                }
            }
            return id
        } catch (failure: Exception) {
            abandon(id)
            throw failure
        }
    }

    private fun commit(id: Int) {
        val action = "$packageName.APK_INSTALL_RESULT.${UUID.randomUUID()}"
        sessionId = id
        sessionAction = action
        val stored = prefs.edit().putInt("sessionId", id).putString("sessionAction", action).commit()
        val callback = Intent(context, ApkUpdateInstallReceiver::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        try {
            check(stored)
            val sender = PendingIntent.getBroadcast(context, id, callback, flags).intentSender
            installer.openSession(id).use { it.commit(sender) }
            publish()
        } catch (_: Exception) {
            abandon(id)
            clearSession()
            state("error", "Android couldn’t open the installation screen. Try again.")
        }
    }

    @Suppress("DEPRECATION")
    fun receiveInstallStatus(intent: Intent) {
        if (sessionAction == null || intent.action != sessionAction || sessionId < 0 ||
            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (confirmationWasLaunched) return
            confirmation = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            val launch = launchConfirmation
            launchConfirmation = null
            when {
                confirmation == null -> {
                    abandon(sessionId)
                    clearSession()
                    state("error", "Android didn’t provide an installation confirmation. Try again.")
                }
                launch != null -> showPendingConfirmation(launch)
                else -> publish()
            }
            return
        }
        clearSession()
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                dropReady()
                prompt = false
                state("current", "WALLFLOW was updated.")
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> state("canceled", "Installation canceled. The current version is still installed.")
            PackageInstaller.STATUS_FAILURE_STORAGE -> state("error", "There isn’t enough free storage for this update.")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> state("error", "Android blocked this installation. Check WALLFLOW’s install permission or device settings.")
            else -> state("error", "Android rejected the update. The current version is still installed.")
        }
    }

    private fun showPendingConfirmation(show: (Intent) -> Boolean) {
        val intent = confirmation ?: return
        if (show(intent)) {
            confirmation = null
            confirmationWasLaunched = true
        }
        publish()
    }

    private fun clearSession() {
        sessionId = -1
        sessionAction = null
        confirmation = null
        launchConfirmation = null
        confirmationWasLaunched = false
        prefs.edit().remove("sessionId").remove("sessionAction").apply()
    }

    private fun abandon(id: Int) { runCatching { installer.abandonSession(id) } }

    private fun dropReady() {
        ready = null
        verified.delete()
        prefs.edit().remove("verified").apply()
    }

    private fun failureMessage(error: Throwable, fallback: String) = (error as? UpdateFailure)?.display ?: fallback

    private companion object {
        const val REFRESH_MS = 6 * 60 * 60 * 1000L
        const val RETRY_CHECK_MS = 15 * 60 * 1000L
        const val CACHE_VALID_MS = 7 * 24 * 60 * 60 * 1000L
        const val REMIND_MS = 3 * 24 * 60 * 60 * 1000L
        const val DOWNLOAD_TIMEOUT_MS = 15 * 60 * 1000L
    }
}

@Suppress("DEPRECATION")
private val signingFlags get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): ApkIdentity {
    val signatures = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
    return ApkIdentity(packageName, code, signatures.orEmpty().mapTo(mutableSetOf()) {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).updateHex()
    })
}

class ApkUpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as WallflowApplication).apkUpdates.receiveInstallStatus(intent)
    }
}
