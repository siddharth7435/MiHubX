package com.mihubx.app.ui

import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.mihubx.app.data.StreamChoice
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Runs FlixVision embed-only variants in their own HTTPS web player instead of misrouting them to Media3. */
@Composable
fun FlixEmbedPlayer(
    url: String,
    title: String,
    choice: StreamChoice,
    onClose: () -> Unit,
    onLoadFailed: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var webView by remember(url) { mutableStateOf<WebView?>(null) }
    var pageError by remember(url) { mutableStateOf<String?>(null) }
    var loading by remember(url) { mutableStateOf(true) }
    var failureReported by remember(url) { mutableStateOf(false) }
    fun reportLoadFailure(message: String) {
        loading = false
        pageError = message
        if (!failureReported) {
            failureReported = true
            onLoadFailed(message)
        }
    }
    val loadTimeoutHandler = remember(url) { Handler(Looper.getMainLooper()) }
    var loadTimeoutRunnable by remember(url) { mutableStateOf<Runnable?>(null) }
    BackHandler(onBack = onClose)

    DisposableEffect(lifecycleOwner, webView) {
        val view = webView
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
            loadTimeoutRunnable = null
            view?.let {
                it.stopLoading()
                it.loadUrl("about:blank")
                it.removeAllViews()
                it.destroy()
            }
        }
    }

    Column(modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF111820)).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onClose) { Text("Close") }
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${choice.providerName} · embedded web player · quality and tracks not verified by Media3",
                    color = Color(0xFFB8C7D5), maxLines = 2, style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(onClick = {
                pageError = null
                failureReported = false
                loading = true
                webView?.reload()
            }, enabled = webView != null) { Text("Reload") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        setBackgroundColor(AndroidColor.BLACK)
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        keepScreenOn = true
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        val currentWebView = this
                        android.webkit.CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(currentWebView, true)
                        }
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                                loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                loading = true
                                pageError = null
                                failureReported = false
                                val currentView = view ?: return
                                val timeout = Runnable {
                                    reportLoadFailure("The embedded player did not finish opening. Reload it or close this player.")
                                    runCatching { currentView.stopLoading() }
                                }
                                loadTimeoutRunnable = timeout
                                loadTimeoutHandler.postDelayed(timeout, 30_000L)
                            }

                            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                                loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                loadTimeoutRunnable = null
                                loading = false
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val target = request?.url?.toString()?.toHttpUrlOrNull() ?: return true
                                return !target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: android.webkit.WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                    loadTimeoutRunnable = null
                                    reportLoadFailure("The embedded provider page could not be loaded. Check its availability and network access, then reload.")
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: android.webkit.WebResourceResponse?,
                            ) {
                                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                                    loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                    loadTimeoutRunnable = null
                                    reportLoadFailure("The embedded provider returned HTTP ${errorResponse?.statusCode}. Reload or choose another source.")
                                }
                            }
                        }
                        val allowedHeaders = choice.stream.headers.filterKeys {
                            it.equals("Referer", true) || it.equals("Origin", true) || it.equals("User-Agent", true) ||
                                it.equals("Accept", true) || it.equals("Accept-Language", true)
                        }
                        loadUrl(url, allowedHeaders)
                        webView = this
                        requestFocus()
                    }
                },
                update = {},
            )
            if (loading) {
                Text("Loading provider player…", Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(12.dp), color = Color.White)
            }
            pageError?.let { message ->
                Text(message, Modifier.align(Alignment.BottomCenter).background(Color(0xDD111820)).fillMaxWidth().padding(12.dp), color = Color.White)
            }
        }
        Text(
            "This is the provider's own embed player. MiHubX does not alter DRM or claim Media3 track metadata for this source.",
            Modifier.fillMaxWidth().background(Color(0xFF111820)).padding(8.dp),
            color = Color(0xFFB8C7D5), style = MaterialTheme.typography.bodySmall,
        )
    }
}
