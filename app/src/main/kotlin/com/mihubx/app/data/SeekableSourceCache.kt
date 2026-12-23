package com.mihubx.app.data

import android.content.Context
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Explicit full-file cache for finite direct streams whose origin refuses byte ranges.
 * A non-Range HTTP origin cannot provide arbitrary seek offsets; only a complete local copy
 * can make that finite file seekable. Live/playlist sources are deliberately rejected.
 */
internal object SeekableSourceCache {
    private const val MAX_FILE_BYTES = 4L * 1024L * 1024L * 1024L
    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
    @Volatile private var activeCall: Call? = null

    fun cancel() { activeCall?.cancel() }

    fun canMakeSeekable(choice: StreamChoice): Boolean {
        val url = choice.playableUrl ?: return false
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("").lowercase()
        return !path.endsWith(".m3u8") && !path.endsWith(".mpd")
    }

    fun cachedFile(context: Context, choice: StreamChoice): File? {
        val url = choice.playableUrl ?: return null
        val directory = cacheDirectory(context)
        val key = fingerprint(url)
        val complete = File(directory, "$key.complete")
        if (!complete.isFile) return null
        return directory.listFiles()?.firstOrNull { it.name.startsWith("$key.") && it.extension != "complete" && it.extension != "part" && it.isFile && it.length() > 0L }
    }

    fun download(
        context: Context,
        choice: StreamChoice,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File {
        val url = choice.playableUrl ?: error("Only direct HTTP(S) sources can be cached for seeking.")
        val directory = cacheDirectory(context)
        cachedFile(context, choice)?.let { return it }
        val key = fingerprint(url)
        // Keep at most two complete sources so Play Best can pair one cached input with another.
        // Evict older complete entries and all abandoned partials before starting this copy.
        val otherComplete = directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".complete") && it.name != "$key.complete" }
            ?.sortedByDescending(File::lastModified).orEmpty()
        otherComplete.drop(1).forEach { marker ->
            val oldKey = marker.name.removeSuffix(".complete")
            directory.listFiles()?.filter { it.isFile && it.name.startsWith("$oldKey.") }?.forEach(File::delete)
        }
        directory.listFiles()?.filter { it.isFile && it.name.endsWith(".part") && it.name != "$key.part" }?.forEach(File::delete)
        directory.listFiles()?.filter { it.isFile && it.name.startsWith("$key.") && it.name != "$key.complete" }?.forEach(File::delete)
        val partial = File(directory, "$key.part")
        val requestBuilder = Request.Builder().url(url).header("Accept-Encoding", "identity").get()
        addProviderHeaders(requestBuilder, choice.stream.behaviorHints)
        val call = http.newCall(requestBuilder.build())
        activeCall = call
        try {
            call.execute().use { response ->
                check(response.isSuccessful) { "The source rejected the download (HTTP ${response.code})." }
                val body = response.body ?: error("The source returned an empty response.")
                val mime = body.contentType()?.toString()?.substringBefore(';')?.lowercase().orEmpty()
                val urlPath = runCatching { URI(url).path.orEmpty() }.getOrDefault("").lowercase()
                check(!mime.contains("mpegurl") && !mime.contains("dash+xml") && !urlPath.endsWith(".m3u8") && !urlPath.endsWith(".mpd")) {
                    "Live/adaptive playlists cannot be converted into a single seekable file."
                }
                val total = body.contentLength()
                check(total > 0L) { "This source does not report a finite content length, so it cannot be cached safely for seeking." }
                val storageLimit = (directory.usableSpace * 8L / 10L).coerceAtMost(MAX_FILE_BYTES)
                check(storageLimit > 0L) { "No free app storage is available for a seekable copy." }
                check(total <= 0L || total <= storageLimit) {
                    "This source is larger than the free storage available for a seekable copy."
                }
                var downloaded = 0L
                var lastReportedAt = System.currentTimeMillis()
                body.byteStream().use { input ->
                    partial.outputStream().buffered(128 * 1024).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) error("Seekable download was cancelled.")
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            check(downloaded <= storageLimit) { "The source exceeded available app storage while downloading." }
                            output.write(buffer, 0, count)
                            val now = System.currentTimeMillis()
                            if (now - lastReportedAt >= 500L) {
                                onProgress(downloaded, total)
                                lastReportedAt = now
                            }
                        }
                    }
                }
                check(downloaded > 0L) { "The source returned no media data." }
                check(total <= 0L || downloaded == total) { "The download ended before the complete file arrived." }
                val extension = extensionFor(urlPath, mime)
                val target = File(directory, "$key.$extension")
                check(partial.renameTo(target)) { "Could not finalize the seekable media file." }
                File(directory, "$key.complete").writeText("$downloaded")
                onProgress(downloaded, total.takeIf { it > 0L } ?: downloaded)
                return target
            }
        } catch (error: Throwable) {
            partial.delete()
            throw error
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private fun cacheDirectory(context: Context): File = File(context.cacheDir, "seekable-media").apply {
        check(isDirectory || mkdirs()) { "Could not create the seekable media cache." }
    }

    private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun addProviderHeaders(builder: Request.Builder, hints: com.google.gson.JsonObject?) {
        val headers = runCatching {
            hints?.getAsJsonObject("proxyHeaders") ?: hints?.getAsJsonObject("requestHeaders")
        }.getOrNull() ?: return
        headers.entrySet().forEach { (name, jsonValue) ->
            val safeName = name.trim()
            if (safeName.isBlank() || safeName.equals("host", true) || safeName.equals("content-length", true) || safeName.equals("connection", true)) return@forEach
            val value = runCatching { jsonValue.asString }.getOrNull()?.takeIf { it.length <= 4_096 } ?: return@forEach
            runCatching { builder.header(safeName, value) }
        }
    }

    private fun extensionFor(path: String, mime: String): String {
        val pathExtension = path.substringAfterLast('.', "").takeIf { it.matches(Regex("[a-z0-9]{2,5}")) }
        if (pathExtension != null && pathExtension !in setOf("m3u8", "mpd")) return pathExtension
        return when {
            mime.contains("matroska") -> "mkv"
            mime.contains("webm") -> "webm"
            mime.contains("mpeg") -> "mpg"
            mime.contains("quicktime") -> "mov"
            mime.contains("mp2t") -> "ts"
            else -> "mp4"
        }
    }
}
