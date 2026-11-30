package com.wallflow.capture

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal class ApkUpdateHttp(private val allowedOrigins: Set<String>) {
    fun manifest(url: URI): String = read(url, 30_000) { input, size ->
        if (size > MAX_UPDATE_MANIFEST_BYTES) throw UpdateFailure("The update manifest is too large.")
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_UPDATE_MANIFEST_BYTES) throw UpdateFailure("The update manifest is too large.")
            output.write(buffer, 0, count)
        }
        output.toString(Charsets.UTF_8.name())
    }

    fun <T> read(url: URI, timeoutMs: Long, canceled: () -> Boolean = { false }, consume: (InputStream, Long) -> T): T {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        fun checkDeadline() {
            if (canceled()) throw UpdateCanceled()
            if (SystemClock.elapsedRealtime() >= deadline) throw UpdateFailure("The update connection timed out. Try again.")
        }
        var current = url
        repeat(6) {
            checkDeadline()
            require(current.updateOrigin() in allowedOrigins)
            val connection = current.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 15_000
                connection.useCaches = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                when (val status = connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: throw UpdateFailure("The update server sent an invalid redirect.")
                        current = updateHttpsUrl(current.resolve(location).toString())
                    }
                    200 -> {
                        return connection.inputStream.use { stream ->
                            val bounded = object : FilterInputStream(stream) {
                                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                    checkDeadline()
                                    return super.read(bytes, offset, length)
                                }
                            }
                            consume(bounded, connection.getHeaderFieldLong("Content-Length", -1))
                        }
                    }
                    else -> throw UpdateFailure(
                        if (status == 404) "The update feed or APK is unavailable." else "The update server is unavailable. Try again.",
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
        throw UpdateFailure("The update server redirected too many times.")
    }
}
