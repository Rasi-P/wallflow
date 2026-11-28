package com.wallflow.capture

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceOriginTest {
    @Test fun onlyBundledWorkspacePagesQualifyForNativeNavigation() {
        assertTrue(Uri.parse(WORKSPACE_ENTRY).isWorkspacePage())
        assertTrue(Uri.parse("$WORKSPACE_ORIGIN/sign-in").isWorkspacePage())
        for (url in listOf("http://appassets.androidplatform.net/app/", "https://appassets.androidplatform.net.evil.test/app/",
            "https://user@appassets.androidplatform.net/app/", "$WORKSPACE_ORIGIN:443/app/", "$WORKSPACE_ENTRY?untrusted=1",
            "$WORKSPACE_ORIGIN/other", "file:///app/index.html")) assertFalse(Uri.parse(url).isWorkspacePage())
    }

    @Test fun apkContainsTheWorkspaceAndItsThreeJsChunk() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val index = assets.open("wallflow/index.html").bufferedReader().use { it.readText() }
        assertTrue(index.contains("/assets/index-"))
        assertTrue(assets.list("wallflow/assets").orEmpty().any { it.startsWith("three-") && it.endsWith(".js") })
        assertTrue(assets.list("wallflow/assets").orEmpty().any { it.startsWith("WallScene-") && it.endsWith(".js") })
    }
}
