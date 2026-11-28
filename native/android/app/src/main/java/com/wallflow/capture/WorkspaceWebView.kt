package com.wallflow.capture

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream

internal const val WORKSPACE_ORIGIN = "https://appassets.androidplatform.net"
internal const val WORKSPACE_ENTRY = "$WORKSPACE_ORIGIN/app/"

internal fun Uri.isWorkspaceOrigin(): Boolean = scheme == "https" &&
    host == WebViewAssetLoader.DEFAULT_DOMAIN && port == -1 && encodedUserInfo == null

internal fun Uri.isWorkspacePage(): Boolean = isWorkspaceOrigin() && encodedQuery == null &&
    encodedPath in setOf("/", "/app", "/app/", "/sign-in")

internal class WorkspaceAssets(context: Context, project: String) {
    private val projectUrl = Uri.parse(project)
    private val assets = WebViewAssetLoader.AssetsPathHandler(context)
    private val securityHeaders = mapOf(
        "Content-Security-Policy" to ("default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data: blob:; font-src 'self' data:; connect-src $project wss://${projectUrl.host}; " +
            "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"),
        "Referrer-Policy" to "no-referrer",
        "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to "no-store",
    )
    private val loader = WebViewAssetLoader.Builder().addPathHandler("/") { path ->
        if (path in setOf("", "app", "app/", "sign-in")) {
            assets.handle("wallflow/index.html")?.apply { responseHeaders = securityHeaders }
        } else if (path == "favicon.svg" || path == "manifest.webmanifest" ||
            assetPrefixes.any { path.startsWith(it) }) {
            if (path.split('/').any { it == ".." || it == "." } || '\\' in path) null else assets.handle("wallflow/$path")
        } else null
    }.build()

    fun load(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        if (uri.isWorkspaceOrigin()) {
            if (request.method == "GET" && (!request.isForMainFrame || uri.isWorkspacePage())) {
                loader.shouldInterceptRequest(uri)?.let { return it }
            }
        } else if (!request.isForMainFrame && uri.scheme == "https" && uri.host == projectUrl.host &&
            uri.port == projectUrl.port && uri.encodedUserInfo == null) {
            return null
        }
        return WebResourceResponse("text/plain", "UTF-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    private companion object {
        val assetPrefixes = listOf("assets/", "environments/", "fonts/", "icons/")
    }
}
