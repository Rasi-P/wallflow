package com.wallflow.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApkUpdateManifestTest {
    private val allowedOrigins = setOf("github.com:443")
    private fun manifest() = JSONObject()
        .put("appId", APK_UPDATE_PACKAGE)
        .put("latestVersion", "1.7.1")
        .put("versionCode", 11)
        .put("minimumSupportedVersionCode", 9)
        .put("apkUrl", "https://github.com/releases/v1.7.1/wallflow.apk")
        .put("sha256", "AB".repeat(32))
        .put("fileSize", 4_321)
        .put("releaseNotes", JSONArray(listOf("Release notes")))
        .put("publishedAt", "2026-11-30T00:00:00Z")

    private fun parse(document: JSONObject) = ApkUpdateManifest.parse(document.toString(), APK_UPDATE_PACKAGE, allowedOrigins)

    @Test fun validatesManifestAndOffersOnlyNewerCode() {
        val parsed = parse(manifest())
        assertTrue(parsed.newerThan(10))
        assertFalse(parsed.newerThan(11))
        assertEquals("ab".repeat(32), parsed.sha256)
        assertEquals(listOf("Release notes"), parsed.notes)
        assertEquals(parsed.publishedAt, parse(manifest().put("publishedAt", "2026-11-30T00:00:00+00:00")).publishedAt)
    }

    @Test fun rejectsMalformedOrCrossPackageManifests() {
        val invalid = listOf(
            "appId" to "com.example.wrong",
            "latestVersion" to "April release",
            "versionCode" to 0,
            "versionCode" to "11",
            "versionCode" to 11.5,
            "minimumSupportedVersionCode" to 12,
            "apkUrl" to "http://github.com/test.apk",
            "apkUrl" to "https://untrusted.example/test.apk",
            "apkUrl" to "https://github.com:8443/test.apk",
            "sha256" to "acc123",
            "fileSize" to 0,
            "fileSize" to (MAX_UPDATE_APK_BYTES + 1),
            "releaseNotes" to JSONArray(listOf(1)),
            "publishedAt" to "tomorrow",
        )
        invalid.forEach { (field, value) ->
            assertTrue("Accepted invalid field: $field", runCatching { parse(manifest().put(field, value)) }.isFailure)
        }
        val missing = manifest().apply { remove("sha256") }
        assertTrue(runCatching { parse(missing) }.isFailure)
    }
}
