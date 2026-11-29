package org.samesame.notes.feature.textdoc

import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Sandboxed preview of an HTML document: no JavaScript, no network, no access to app files or content providers, and
 * no navigation (a link or a `<meta http-equiv="refresh">` goes nowhere; without a client, WebView would hand the URL,
 * `intent:` URIs included, to another app). The markup comes from the file itself, so nothing else may run.
 */
@Composable
fun HtmlPreview(html: String, modifier: Modifier = Modifier) {
    // The WebView's renderer died (a page that exhausts it, or the system reclaimed it): the view can't be used again,
    // so it is released and the preview says so instead of taking the app down with it.
    var rendererGone by remember(html) { mutableStateOf(false) }
    if (rendererGone) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.feature_textdoc_preview_failed),
                Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                configureSandboxedWebView(this) { rendererGone = true }
            }
        },
        update = { view ->
            // loadDataWithBaseURL with a null base URL keeps relative links from resolving to stored files.
            view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        },
        onRelease = { view ->
            runCatching {
                view.stopLoading()
                view.destroy()
            }
        },
    )
}

internal fun configureSandboxedWebView(webView: WebView, onRendererGone: () -> Unit = {}) {
    webView.settings.apply {
        javaScriptEnabled = false
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        blockNetworkLoads = true
        loadsImagesAutomatically = false
        setGeolocationEnabled(false)
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
    }
    webView.webViewClient = NoNavigationClient(onRendererGone)
}

/**
 * Keeps the preview on the document it was given: every navigation the page starts is dropped. A renderer that dies is
 * handled ([onRendererGone]) rather than left to the default, which kills the app.
 */
internal class NoNavigationClient(private val onRendererGone: () -> Unit) : WebViewClient() {
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone()
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = true
}
