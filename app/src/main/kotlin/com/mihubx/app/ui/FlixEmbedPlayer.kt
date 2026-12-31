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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.mihubx.app.data.ImdbSuEmbedProvider
import com.mihubx.app.data.StreamChoice
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Runs FlixVision embed-only variants in their own HTTPS web player instead of misrouting them to Media3. */
@Composable
fun FlixEmbedPlayer(
    url: String,
    title: String,
    choice: StreamChoice,
    onClose: () -> Unit,
    onLoadFailed: (String) -> Unit,
    onPlaybackPosition: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var webView by remember(url) { mutableStateOf<WebView?>(null) }
    var pageError by remember(url) { mutableStateOf<String?>(null) }
    var loading by remember(url) { mutableStateOf(true) }
    var failureReported by remember(url) { mutableStateOf(false) }
    var resolverFallback by remember(url) { mutableStateOf(false) }
    var resolverFailure by remember(url) { mutableStateOf<String?>(null) }
    var resolverAttempt by remember(url) { mutableStateOf(0) }
    val latestPositionCallback by rememberUpdatedState(onPlaybackPosition)
    var positionPollRunnable by remember(url) { mutableStateOf<Runnable?>(null) }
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

    LaunchedEffect(url, loading) {
        if (loading) {
            delay(if (choice.isImdbSuEmbed) 45_000L else 12_000L)
            if (loading) {
                loading = false
                pageError = "The provider player is still loading. Check the network or use Reload."
            }
        }
    }

    LaunchedEffect(url, webView, choice.isImdbSuEmbed, resolverAttempt) {
        val view = webView
        if (choice.isImdbSuEmbed && view != null) {
            val cookieHeader = android.webkit.CookieManager.getInstance().getCookie(url)
            val resolvedFrame = runCatching {
                ImdbSuEmbedProvider.resolveFrameUrl(url, view.settings.userAgentString, cookieHeader)
            }
            if (webView === view) {
                view.post {
                    if (resolvedFrame.isSuccess) {
                        val frameUrl = android.text.TextUtils.htmlEncode(resolvedFrame.getOrThrow())
                        val shell = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1"><meta name="referrer" content="no-referrer-when-downgrade"><style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:#000}iframe{display:block;width:100%;height:100%;border:0;background:#000}</style></head><body><iframe src="$frameUrl" allow="autoplay; fullscreen; encrypted-media; picture-in-picture" allowfullscreen webkitallowfullscreen referrerpolicy="no-referrer-when-downgrade"></iframe></body></html>"""
                        resolverFallback = false
                        resolverFailure = null
                        view.loadDataWithBaseURL(url, shell, "text/html", "UTF-8", url)
                    } else {
                        val reason = resolvedFrame.exceptionOrNull()?.message.orEmpty()
                        resolverFailure = reason.takeIf { it.startsWith("IMDb.su resolver returned HTTP ") || it.startsWith("IMDb.su resolver response did not include") }
                            ?: "Resolver request failed or returned invalid data"
                        resolverFallback = true
                        view.loadUrl(url)
                    }
                }
            }
        }
    }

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
            positionPollRunnable?.let(loadTimeoutHandler::removeCallbacks)
            positionPollRunnable = null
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
                    "${choice.providerName} · embedded player · D-pad to navigate, OK to select",
                    color = Color(0xFFB8C7D5), maxLines = 2, style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(onClick = {
                pageError = null
                failureReported = false
                loading = true
                if (choice.isImdbSuEmbed) {
                    resolverFallback = false
                    resolverFailure = null
                    resolverAttempt += 1
                } else {
                    webView?.reload()
                }
            }, enabled = webView != null) { Text(if (choice.isImdbSuEmbed) "Resolve / Reload" else "Reload") }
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
                        if (choice.isImdbSuEmbed) {
                            settings.userAgentString = WebSettings.getDefaultUserAgent(viewContext)
                                .replace("; wv", "")
                                .replace(" Version/4.0", "")
                        }
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = if (choice.isImdbSuEmbed) {
                            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        } else {
                            WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        val currentWebView = this
                        android.webkit.CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(currentWebView, true)
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: android.os.Message?,
                            ): Boolean = false

                            override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
                                request?.deny()
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                                if (choice.isImdbSuEmbed && pageUrl != null &&
                                    !ImdbSuEmbedProvider.allowsTopLevelNavigation(pageUrl, url)
                                ) {
                                    view?.stopLoading()
                                    reportLoadFailure("Blocked a top-level redirect outside the PlayIMDb movie page.")
                                    return
                                }
                                positionPollRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                positionPollRunnable = null
                                loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                loading = true
                                pageError = null
                                failureReported = false
                                if (!choice.isImdbSuEmbed) {
                                    val currentView = view ?: return
                                    val timeout = Runnable {
                                        reportLoadFailure("The embedded player did not finish opening. Reload it or close this player.")
                                        runCatching { currentView.stopLoading() }
                                    }
                                    loadTimeoutRunnable = timeout
                                    loadTimeoutHandler.postDelayed(timeout, 30_000L)
                                }
                            }

                            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                                loadTimeoutRunnable?.let(loadTimeoutHandler::removeCallbacks)
                                loadTimeoutRunnable = null
                                pageError = null
                                loading = false
                                view?.requestFocus()
                                if (choice.isImdbSuEmbed) {
                                    val monitorScript = """(function(){
                                        if(window.__mihubxPositionMonitor)return;
                                        window.__mihubxPositionMonitor=true;
                                        window.__mihubxPositionMs=null;
                                        var playerFrame=document.getElementById('pf');
                                        function positionMs(data){
                                            if(!data||typeof data!=='object')return null;
                                            var d=data.data&&typeof data.data==='object'?data.data:data;
                                            var ms=d.positionMs??d.currentTimeMs??d.elapsedMs;
                                            if(typeof ms==='number')return ms;
                                            var seconds=d.currentTime??d.position??d.time;
                                            return typeof seconds==='number'?seconds*1000:null;
                                        }
                                        window.addEventListener('message',function(event){
                                            if(!playerFrame||event.source!==playerFrame.contentWindow)return;
                                            var data=event.data;
                                            if(!data||typeof data!=='object'||!/progress|position|time/i.test(String(data.type||'')))return;
                                            var value=positionMs(data);
                                            if(Number.isFinite(value)&&value>=0&&value<86400000)window.__mihubxPositionMs=Math.round(value);
                                        });
                                    })();""".trimIndent()
                                    view?.evaluateJavascript(monitorScript, null)
                                    view?.let { playerView ->
                                        val poll = object : Runnable {
                                            override fun run() {
                                                if (webView !== playerView) return
                                                playerView.evaluateJavascript("window.__mihubxPositionMs") { result ->
                                                    result?.trim()?.takeIf { it != "null" && it != "undefined" }
                                                        ?.toDoubleOrNull()?.toLong()?.let(latestPositionCallback)
                                                }
                                                loadTimeoutHandler.postDelayed(this, 1_000L)
                                            }
                                        }
                                        positionPollRunnable = poll
                                        loadTimeoutHandler.postDelayed(poll, 1_000L)
                                    }
                                }
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val requestUrl = request?.url?.toString() ?: return true
                                val target = requestUrl.toHttpUrlOrNull() ?: return true
                                if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) return true
                                if (choice.isImdbSuEmbed && request.isForMainFrame) {
                                    return !ImdbSuEmbedProvider.allowsTopLevelNavigation(requestUrl, url)
                                }
                                return false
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
                        if (!choice.isImdbSuEmbed) loadUrl(url, allowedHeaders)
                        webView = this
                        requestFocus()
                    }
                },
                update = {},
            )
            if (loading) {
                Text(
                    if (choice.isImdbSuEmbed && webView?.url == null) "Resolving IMDb.su player…" else "Loading provider player…",
                    Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(12.dp),
                    color = Color.White,
                )
            }
            if (resolverFallback) {
                Text(
                    "IMDb.su direct embed lookup failed; using its original page as fallback. ${resolverFailure.orEmpty()}",
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0xDD542D00)).padding(10.dp),
                    color = Color.White,
                )
            }
            pageError?.let { message ->
                Text(message, Modifier.align(Alignment.BottomCenter).background(Color(0xDD111820)).fillMaxWidth().padding(12.dp), color = Color.White)
            }
        }
        Text(
            "Embedded provider controls run inside MiHubX. Popup windows, permission requests, and off-page top-level redirects are blocked.",
            Modifier.fillMaxWidth().background(Color(0xFF111820)).padding(8.dp),
            color = Color(0xFFB8C7D5), style = MaterialTheme.typography.bodySmall,
        )
    }
}
