package com.mihubx.app.data

import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Small, bounded HTTP availability probe; torrents are checked only when their swarm is opened. */
internal object StreamHealthChecker {
    private data class RangeCheck(val checkedAtMs: Long, val supported: Boolean)
    private const val RANGE_CHECK_CACHE_MS = 30_000L
    private val rangeChecks = ConcurrentHashMap<String, RangeCheck>()
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** HEAD first, then a one-byte range request for hosts that do not implement HEAD. */
    fun isResponsive(choice: StreamChoice): Boolean {
        val url = choice.playableUrl ?: return false
        val headCode = requestCode(choice, url, "HEAD", range = false) ?: return false
        if (headCode in 200..299 || headCode == 206) return true
        // A few hosts reject HEAD even though ranged GET works; do not retry timeouts/404s.
        if (headCode in setOf(400, 403, 405, 501)) return requestCode(choice, url, "GET", range = true)?.let { it in 200..299 || it == 206 } == true
        return false
    }

    /** A strict 206 response is required before independent sources can be combined. */
    fun supportsByteRanges(choice: StreamChoice): Boolean {
        val url = choice.playableUrl ?: return false
        val path = url.substringBefore('?').lowercase()
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
        val key = choice.sourceKey
        val now = System.currentTimeMillis()
        rangeChecks[key]?.takeIf { now - it.checkedAtMs < RANGE_CHECK_CACHE_MS }?.let { return it.supported }
        val supported = requestCode(choice, url, "GET", range = true) == 206
        rangeChecks[key] = RangeCheck(now, supported)
        if (rangeChecks.size > 512) rangeChecks.forEach { entryKey, entry ->
            if (now - entry.checkedAtMs >= RANGE_CHECK_CACHE_MS) rangeChecks.remove(entryKey, entry)
        }
        return supported
    }

    private fun requestCode(choice: StreamChoice, url: String, method: String, range: Boolean): Int? = try {
        val builder = Request.Builder().url(url).method(method, null)
            .header("Accept-Encoding", "identity")
        if (range) builder.header("Range", "bytes=0-0")
        addProviderHeaders(builder, choice.stream.behaviorHints)
        client.newCall(builder.build()).execute().use { response ->
            if (method == "GET" && (response.code in 200..299 || response.code == 206)) {
                // Some servers ignore Range and return 200. Read at most one byte, then close.
                val body = response.body ?: return@use null
                if (body.byteStream().use { it.read() < 0 }) return@use null
            }
            response.code
        }
    } catch (_: Exception) {
        null
    }

    private fun addProviderHeaders(builder: Request.Builder, hints: JsonObject?) {
        val headers = runCatching {
            hints?.getAsJsonObject("proxyHeaders") ?: hints?.getAsJsonObject("requestHeaders")
        }.getOrNull() ?: return
        headers.entrySet().forEach { (name, jsonValue) ->
            val key = name.trim()
            if (key.isBlank() || key.equals("host", true) || key.equals("content-length", true) || key.equals("connection", true)) return@forEach
            val value = runCatching { jsonValue.asString }.getOrNull()?.takeIf { it.length <= 4_096 } ?: return@forEach
            runCatching { builder.header(key, value) }
        }
    }
}
