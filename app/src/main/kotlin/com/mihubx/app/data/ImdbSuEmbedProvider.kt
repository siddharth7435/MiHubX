package com.mihubx.app.data

import com.google.gson.JsonObject
import com.mihubx.protocol.AddonStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Native in-app entry point for the authorized PlayIMDb movie embed. */
internal object ImdbSuEmbedProvider {
    const val PROVIDER_KEY = "mihubx-imdbsu"
    const val PROVIDER_NAME = "PlayIMDb · IMDb.su"
    private const val PLAYER_HOST = "player.imdb.su"
    private val imdbIdPattern = Regex("^tt\\d{7,10}$", RegexOption.IGNORE_CASE)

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
