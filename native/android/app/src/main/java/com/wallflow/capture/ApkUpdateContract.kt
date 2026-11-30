package com.wallflow.capture

import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

internal const val MAX_UPDATE_MANIFEST_BYTES = 32 * 1024L
internal const val MAX_UPDATE_APK_BYTES = 256 * 1024 * 1024L
internal const val APK_UPDATE_PACKAGE = "com.wallflow.capture"
private val fingerprint = Regex("[0-9a-fA-F]{64}")
private val githubDownloadOrigins = setOf(
    "github.com:443", "release-assets.githubusercontent.com:443", "objects.githubusercontent.com:443",
    "github-releases.githubusercontent.com:443",
)

internal fun updateHttpsUrl(value: String): URI {
    val uri = runCatching { URI(value) }.getOrNull()
    require(value.length in 1..4096 && uri?.scheme == "https" && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65_535))
    return requireNotNull(uri)
}

internal fun URI.updateOrigin(): String = "${host.lowercase(Locale.ROOT)}:${if (port == -1) 443 else port}"

internal fun updateDownloadOrigins(feed: URI): Set<String> = githubDownloadOrigins + feed.updateOrigin()

internal data class ApkUpdateManifest(
    val version: String,
    val code: Long,
    val minimumCode: Long,
    val apk: URI,
    val sha256: String,
    val size: Long,
    val notes: List<String>,
    val publishedAt: Instant,
    val source: String,
) {
    fun newerThan(installedCode: Long) = code > installedCode

    companion object {
        fun parse(source: String, packageName: String, allowedOrigins: Set<String>): ApkUpdateManifest {
            require(source.toByteArray(Charsets.UTF_8).size <= MAX_UPDATE_MANIFEST_BYTES)
            val json = JSONObject(source)
            fun string(key: String) = (json.get(key) as? String) ?: throw IllegalArgumentException(key)
            fun integer(key: String): Long = when (val value = json.get(key)) {
                is Int -> value.toLong()
                is Long -> value
                else -> throw IllegalArgumentException(key)
            }
            require(string("appId") == packageName)
            val version = string("latestVersion")
            require(version.matches(Regex("[0-9]+(\\.[0-9]+){1,3}([+-][A-Za-z0-9.-]+)?")) && version.length <= 48)
            val code = integer("versionCode")
            val minimum = integer("minimumSupportedVersionCode")
            require(code in 1..2_100_000_000L && minimum in 1..code)
            val url = updateHttpsUrl(string("apkUrl"))
            require(url.updateOrigin() in allowedOrigins)
            val checksum = string("sha256")
            require(checksum.matches(fingerprint))
            val size = integer("fileSize")
            require(size in 1..MAX_UPDATE_APK_BYTES)
            val list = json.getJSONArray("releaseNotes")
            require(list.length() in 0..12)
            val notes = List(list.length()) { index ->
                val note = list.get(index) as? String ?: throw IllegalArgumentException("releaseNotes")
                require(note.isNotBlank() && note.length <= 400)
                note
            }
            return ApkUpdateManifest(
                version, code, minimum, url, checksum.lowercase(Locale.ROOT), size, notes,
                OffsetDateTime.parse(string("publishedAt")).toInstant(), source,
            )
        }
    }
}

internal data class ApkIdentity(val packageName: String, val code: Long, val signers: Set<String>)

internal fun validateApkIdentity(
    installed: ApkIdentity,
    archive: ApkIdentity?,
    manifest: ApkUpdateManifest,
    trustedSigner: String,
) {
    if (archive?.packageName != installed.packageName || archive.code != manifest.code || !manifest.newerThan(installed.code)) {
        throw UpdateFailure("The APK is for a different app or version.")
    }
    if (!trustedSigner.matches(fingerprint) || archive.signers != setOf(trustedSigner) ||
        installed.signers != setOf(trustedSigner)) {
        throw UpdateFailure("The APK signing certificate does not match this WALLFLOW installation.")
    }
}

internal open class UpdateFailure(val display: String) : IOException(display)
internal class UpdateIntegrityFailure(message: String) : UpdateFailure(message)
internal class UpdateCanceled : IOException()

internal fun requireUpdateStorage(freeBytes: Long, apkSize: Long, copies: Int) {
    val reservedBytes = 16 * 1024 * 1024L
    if (freeBytes < apkSize * copies + reservedBytes) {
        throw UpdateFailure("There isn’t enough free storage for this update.")
    }
}

internal fun ByteArray.updateHex() = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

internal fun transferApk(
    input: InputStream,
    output: OutputStream,
    size: Long,
    sha256: String,
    canceled: () -> Boolean = { false },
    progress: (Long) -> Unit = {},
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var bytes = 0L
    while (true) {
        if (canceled()) throw UpdateCanceled()
        val count = input.read(buffer)
        if (count < 0) break
        bytes += count
        if (bytes > size) throw UpdateIntegrityFailure("The download is larger than the official APK.")
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        progress(bytes)
    }
    if (canceled()) throw UpdateCanceled()
    if (bytes != size) throw EOFException("Incomplete APK")
    if (digest.digest().updateHex() != sha256) throw UpdateIntegrityFailure("The downloaded APK failed its integrity check.")
}
