package com.wallflow.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant

class ApkUpdateContractTest {
    private val packageName = "com.wallflow.capture"
    private val signer = "1".repeat(64)
    private val apk = "fixture apk bytes".toByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(apk).updateHex()
    private val update = ApkUpdateManifest(
        "1.7.1", 11, 9, updateHttpsUrl("https://github.com/release.apk"),
        digest, apk.size.toLong(), emptyList(), Instant.EPOCH, "",
    )

    @Test fun comparesVersionCodeAndNeverOffersADowngrade() {
        assertTrue(update.newerThan(10))
        assertFalse(update.newerThan(11))
        assertFalse(update.newerThan(12))
    }

    @Test fun rejectsInsecureOrAmbiguousUrls() {
        listOf("http://example.org/file", "https://a@github.com/file", "https://github.com/file#part",
            "https://github.com:123456/file", "https:///file", "https://", "file:///file").forEach {
            assertThrows(IllegalArgumentException::class.java) { updateHttpsUrl(it) }
        }
        assertEquals("example.org:443", updateHttpsUrl("https://EXAMPLE.ORG/file").updateOrigin())
        assertTrue("release-assets.githubusercontent.com:443" in updateDownloadOrigins(updateHttpsUrl("https://github.com/feed")))
        assertFalse("github.com:8443" in updateDownloadOrigins(updateHttpsUrl("https://github.com/feed")))
    }

    @Test fun acceptsOnlyMatchingPackageExpectedCodeAndExactSigner() {
        val installed = ApkIdentity(packageName, 10, setOf(signer))
        val archive = ApkIdentity(packageName, 11, setOf(signer))
        validateApkIdentity(installed, archive, update, signer)
        listOf(null, archive.copy(packageName = "com.example.other"), archive.copy(code = 10),
            archive.copy(code = 12), archive.copy(signers = setOf("2".repeat(64))),
            archive.copy(signers = setOf(signer, "2".repeat(64))), archive.copy(signers = emptySet())).forEach {
            assertThrows(UpdateFailure::class.java) { validateApkIdentity(installed, it, update, signer) }
        }
        assertThrows(UpdateFailure::class.java) { validateApkIdentity(installed.copy(code = 11), archive, update, signer) }
        assertThrows(UpdateFailure::class.java) {
            validateApkIdentity(installed.copy(signers = setOf("2".repeat(64))), archive, update, signer)
        }
    }

    @Test fun streamsAndReportsVerifiedBytesAndRejectsCorruption() {
        val progress = mutableListOf<Long>()
        val output = ByteArrayOutputStream()
        transferApk(apk.inputStream(), output, apk.size.toLong(), digest, progress = progress::add)
        assertEquals(apk.size.toLong(), progress.last())
        assertArrayEquals(apk, output.toByteArray())
        assertThrows(UpdateIntegrityFailure::class.java) {
            transferApk(apk.inputStream(), ByteArrayOutputStream(), apk.size.toLong(), "0".repeat(64))
        }
        assertThrows(UpdateIntegrityFailure::class.java) {
            transferApk(apk.inputStream(), ByteArrayOutputStream(), 1, digest)
        }
    }

    @Test fun shortReadAndDroppedConnectionCanBeRetriedFromZero() {
        val disconnected = object : InputStream() {
            private val input = ByteArrayInputStream(apk, 0, 2)
            override fun read(): Int = input.read().takeIf { it >= 0 } ?: throw IOException("Interrupted")
        }
        assertThrows(IOException::class.java) {
            transferApk(disconnected, ByteArrayOutputStream(), apk.size.toLong(), digest)
        }
        assertThrows(EOFException::class.java) {
            transferApk(apk.copyOf(2).inputStream(), ByteArrayOutputStream(), apk.size.toLong(), digest)
        }
        val retry = ByteArrayOutputStream()
        transferApk(apk.inputStream(), retry, apk.size.toLong(), digest)
        assertArrayEquals(apk, retry.toByteArray())
    }

    @Test fun reservesSpaceForTheDownloadAndInstallationCopy() {
        val size = 12 * 1024 * 1024L
        val available = 28 * 1024 * 1024L
        requireUpdateStorage(available, size, copies = 1)
        assertThrows(UpdateFailure::class.java) { requireUpdateStorage(available, size, copies = 2) }
    }

    @Test fun cancelAfterProgressStopsBeforeAnyBytesCanBeAccepted() {
        var canceled = false
        assertThrows(UpdateCanceled::class.java) {
            transferApk(apk.inputStream(), ByteArrayOutputStream(), apk.size.toLong(), digest,
                canceled = { canceled }, progress = { canceled = true })
        }
    }
}
