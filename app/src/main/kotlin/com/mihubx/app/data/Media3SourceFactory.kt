@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.mihubx.app.data

import android.content.Context
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy

/** Shares provider request headers and redirect policy between playback and Media3 preflight scans. */
internal fun createMediaSourceFactory(context: Context, choice: StreamChoice?, probe: Boolean = false): DefaultMediaSourceFactory {
    val headers = runCatching {
        val sourceHeaders = linkedMapOf<String, String>().apply {
            putAll(choice?.stream?.headers.orEmpty())
            val hints = choice?.stream?.behaviorHints
            val json = hints?.getAsJsonObject("proxyHeaders") ?: hints?.getAsJsonObject("requestHeaders")
            json?.entrySet()?.forEach { (name, value) ->
                runCatching { value.asString }.getOrNull()?.let { put(name, it) }
            }
        }
        sourceHeaders.mapNotNull { (name, value) ->
            val key = name.trim()
            if (!key.matches(Regex("[A-Za-z0-9-]{1,100}")) ||
                key.equals("host", true) || key.equals("content-length", true) ||
                key.equals("connection", true) || key.equals("transfer-encoding", true)
            ) return@mapNotNull null
            value.takeIf { valueText -> valueText.length <= 4_096 && valueText.none { it.code == 13 || it.code == 10 } }?.let { key to it }
        }.toMap()
    }.getOrDefault(emptyMap())
    val http = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(if (probe) 3_500 else 20_000)
        .setReadTimeoutMs(if (probe) 3_500 else 60_000)
        .setAllowCrossProtocolRedirects(false)
        .setDefaultRequestProperties(headers)
    val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
    if (choice?.playableUrl == null && choice?.torrentPlayable == true) {
        factory.setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(1))
    }
    return factory
}
