package com.wallflow.capture

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream

internal const val WIDGET_HOST = "capture.wallflow.invalid"
internal const val WIDGET_ORIGIN = "https://$WIDGET_HOST"
internal const val WIDGET_ENTRY = "$WIDGET_ORIGIN/android-widget.html"

internal fun Uri.isWidgetOrigin() = scheme == "https" && host == WIDGET_HOST && port == -1 && encodedUserInfo == null

internal class WidgetAssets(context: Context) {
    private val assets = WebViewAssetLoader.AssetsPathHandler(context)
    private val pageHeaders = mapOf(
        "Content-Security-Policy" to ("default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data:; font-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"),
        "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to "no-store",
        "Referrer-Policy" to "no-referrer",
    )
    private val loader = WebViewAssetLoader.Builder().setDomain(WIDGET_HOST).addPathHandler("/") { path ->
        if (path == "android-widget.html") assets.handle("wallflow/$path")?.apply { responseHeaders = pageHeaders }
        else if ((path.startsWith("assets/") || path.startsWith("fonts/")) &&
            path.split('/').none { it == "." || it == ".." } && '\\' !in path) assets.handle("wallflow/$path")
        else null
    }.build()

    fun load(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        if (uri.isWidgetOrigin() && request.method == "GET" && uri.encodedQuery == null &&
            (!request.isForMainFrame || uri.toString() == WIDGET_ENTRY)) {
            loader.shouldInterceptRequest(uri)?.let { return it }
        }
        return WebResourceResponse("text/plain", "UTF-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}
