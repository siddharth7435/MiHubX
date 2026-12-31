package com.mihubx.app.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mihubx.protocol.AddonStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Native in-app entry point for the authorized PlayIMDb movie embed. */
internal object ImdbSuEmbedProvider {
    const val PROVIDER_KEY = "mihubx-imdbsu"
    const val PROVIDER_NAME = "PlayIMDb · IMDb.su"
    private const val PLAYER_HOST = "player.imdb.su"
    private val imdbIdPattern = Regex("^tt\\d{7,10}$", RegexOption.IGNORE_CASE)
    private val resolverClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    fun movieChoice(imdbId: String?, mediaType: String): StreamChoice? {
        if (mediaType != "movie") return null
        val id = imdbId?.trim()?.takeIf(imdbIdPattern::matches)?.lowercase() ?: return null
        val url = "https://$PLAYER_HOST/embed/movie/$id"
        val hints = JsonObject().apply {
            addProperty("mihubxNativeEmbed", true)
            addProperty("mihubxEmbedProvider", "imdb-su")
        }
        return StreamChoice(
            providerKey = PROVIDER_KEY,
            providerName = PROVIDER_NAME,
            stream = AddonStream(
                name = "IMDb.su player",
                title = "PlayIMDb embedded movie player",
                url = url,
                behaviorHints = hints,
            ),
            mediaId = id,
            type = "movie",
        )
    }

    /**
     * Resolve IMDb.su's own iframe URL before WebView starts. The site wrapper calls this same
     * endpoint from JavaScript; doing it natively avoids a blank wrapper when its resolver script
     * is incompatible with a device WebView. This returns only the embed URL, never a media file.
     */
    suspend fun resolveFrameUrl(pageUrl: String, userAgent: String, cookieHeader: String?): String = withContext(Dispatchers.IO) {
        val page = pageUrl.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.host.equals(PLAYER_HOST, ignoreCase = true) && it.encodedPath.matches(Regex("/embed/movie/tt\\d{7,10}"))
        } ?: error("Invalid IMDb.su movie page")
        val endpoint = page.newBuilder()
            .encodedPath("/embed/va_src.php")
            .query(null)
            .addQueryParameter("path", page.encodedPath)
            .build()
        val request = Request.Builder()
            .url(endpoint)
            .header("Referer", page.toString())
            .header("Origin", "${page.scheme}://${page.host}")
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", userAgent)
            .apply { cookieHeader?.takeIf(String::isNotBlank)?.let { header("Cookie", it) } }
            .get()
            .build()
        resolverClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "IMDb.su resolver returned HTTP ${response.code}" }
            val payload = response.body?.string()?.take(256_000).orEmpty()
            val root = JsonParser.parseString(payload).takeIf { it.isJsonObject }?.asJsonObject
                ?: error("IMDb.su resolver returned invalid JSON")
            val data = root.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
            val src = sequenceOf(root.get("src"), data?.get("src"))
                .mapNotNull { element -> runCatching { element?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull() }
                .firstOrNull(String::isNotBlank)
                ?: error("IMDb.su resolver response did not include an iframe URL")
            val resolved = page.resolve(src)?.takeIf {
                it.scheme in setOf("https", "http") && it.host.isNotBlank() && it.username.isEmpty() && it.password.isEmpty()
            } ?: error("IMDb.su returned an invalid iframe URL")
            resolved.toString()
        }
    }

    /** Top-level navigation stays on the one requested title page; HTTPS subframes may host playback. */
    fun allowsTopLevelNavigation(target: String, initial: String): Boolean {
        val targetUrl = target.toHttpUrlOrNull() ?: return false
        val initialUrl = initial.toHttpUrlOrNull() ?: return false
        return targetUrl.isHttps && targetUrl.username.isEmpty() && targetUrl.password.isEmpty() &&
            targetUrl.host.equals(PLAYER_HOST, ignoreCase = true) &&
            targetUrl.encodedPath == initialUrl.encodedPath && targetUrl.encodedQuery == null &&
            initialUrl.host.equals(PLAYER_HOST, ignoreCase = true)
    }
}
