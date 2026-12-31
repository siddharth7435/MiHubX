package com.mihubx.app.data

import com.google.gson.JsonParser
import com.mihubx.protocol.AddonStream
import com.mihubx.protocol.FlixVisionStreams
import com.mihubx.protocol.FramexPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

private const val MAX_FLIX_PAGE_BYTES = 1_000_000L
private const val MAX_FLIX_REDIRECTS = 3
private const val FRAME_API_BASE = "https://api.wecollege.net"
private const val FRAME_ORIGIN = "https://www.movy.sx"
private const val FRAME_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

internal data class FlixVisionScanResult(
    val streams: List<AddonStream>,
    val checks: List<ProviderEndpointCheck>,
)

/** Native direct-source flows identified in FlixVision 4.5.1r; kept separate from Stremio add-ons. */
class FlixVisionRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) {
    internal suspend fun scan(item: MediaRef, season: Int, episode: Int, imdbId: String? = item.imdbId): FlixVisionScanResult = withContext(Dispatchers.IO) {
        if (item.mediaType !in setOf("movie", "tv", "series")) {
            return@withContext FlixVisionScanResult(
                emptyList(),
                listOf(
                    ProviderEndpointCheck("FVSTREAM · AllMovieLand", "Not queried: only movie/series sources are supported", false),
                    ProviderEndpointCheck("FVSTREAM 5 · FlixVision", "Not queried: only movie/series page routes are supported", false),
                    ProviderEndpointCheck("FVSTREAM 6 · Framex", "Not queried: only movie/series sources are supported", false),
                ),
            )
        }

        val nativeType = if (item.mediaType == "series") "tv" else item.mediaType
        val pageUrl = FlixVisionStreams.watchPageUrl(item.title, item.year, nativeType, season, episode)
        val mediaId = item.tmdbId?.takeIf { it > 0 }
            ?: item.key.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 }
        coroutineScope {
            val fv5 = async { capture {
                if (pageUrl == null) emptyList() else {
                    val html = fetchHtml(pageUrl)
                    FlixVisionStreams.parseDirectStreams(html, pageUrl) + FlixVisionStreams.parsePlaylistMedia(html, pageUrl, "FVSTREAM 5")
                }
            } }
            val fv6 = async {
                capture {
                    if (mediaId == null) error("FVSTREAM 6 needs a numeric TMDB id")
                    framexStreams(item, mediaId, season, episode)
                }
            }
            val fvLegacy = async { capture { legacyStreams(item, nativeType, season, episode, imdbId) } }
            val fvNormal = async { capture { normalFvStreams(item, nativeType, season, episode, imdbId) } }
            val result5 = fv5.await()
            val result6 = fv6.await()
            val resultLegacy = fvLegacy.await()
            val resultNormal = fvNormal.await()
            val streams = result5.getOrDefault(emptyList()) + result6.getOrDefault(emptyList()) + resultLegacy.getOrDefault(emptyList()) + resultNormal.getOrDefault(emptyList())
            FlixVisionScanResult(
                streams = streams.distinctBy { it.name to it.url },
                checks = listOf(
                    resultCheck("FVSTREAM 5 · FlixVision", result5),
                    resultCheck("FVSTREAM · AllMovieLand", resultNormal),
                    resultCheck("FVSTREAM 6 · Framex", result6),
                    resultCheck("FVSTREAM 2/3/4/7/8 · Embedded providers", resultLegacy),
                ),
            )
        }
    }

    private fun normalFvStreams(item: MediaRef, type: String, season: Int, episode: Int, imdbId: String?): List<AddonStream> {
        val externalId = imdbId ?: item.contentId
        val playPage = FlixVisionStreams.normalWatchPageUrl(externalId, type, season, episode)
            ?: error("Normal FVSTREAM needs an IMDb ID and a valid movie/episode selection")
        val pageUrl = playPage.toHttpUrlOrNull() ?: error("Normal FVSTREAM generated an invalid page URL")
        val base = "https://trinstor297undoint.com/".toHttpUrlOrNull() ?: error("Normal FVSTREAM base URL is invalid")
        val pageHeaders = mapOf(
            "Accept" to "text/html,application/xhtml+xml",
            "Referer" to "https://allmovieland.you/",
            "User-Agent" to FRAME_USER_AGENT,
        )
        val html = fetchText(pageUrl, "trinstor297undoint.com", pageHeaders)
        val sourceRequest = FlixVisionStreams.parseNormalPlayRequest(html)
            ?: error("Normal FVSTREAM page did not expose a source request")
        val requestUrl = sourceRequest.dataPath.toHttpUrlOrNull() ?: base.resolve(sourceRequest.dataPath)
            ?: error("Normal FVSTREAM source request URL is invalid")
        require(requestUrl.isHttps && requestUrl.host == "trinstor297undoint.com" && requestUrl.username.isEmpty() && requestUrl.password.isEmpty()) {
            "Normal FVSTREAM source request failed its HTTPS host check"
        }
        val apiHeaders = mapOf(
            "Accept" to "application/json,text/plain,*/*",
            "Referer" to pageUrl.toString(),
            "Origin" to "https://trinstor297undoint.com",
            "X-Csrf-Token" to sourceRequest.csrfToken,
            "X-Requested-With" to "XMLHttpRequest",
            "User-Agent" to FRAME_USER_AGENT,
        )
        val playlistJson = fetchText(requestUrl, "trinstor297undoint.com", apiHeaders)
        val playlistEntries = FlixVisionStreams.parseNormalPlaylist(playlistJson, type, season, episode)
        if (playlistEntries.isEmpty()) error("Normal FVSTREAM returned no matching language/episode playlists")

        return playlistEntries.mapNotNull { entry ->
            ignoreSourceFailure {
                val playlistUrl = base.newBuilder().addPathSegment("playlist").addPathSegment("${entry.file}.txt").build()
                val payload = fetchText(playlistUrl, "trinstor297undoint.com", apiHeaders)
                val sourceText = runCatching {
                    JsonParser.parseString(payload.trim()).takeIf { it.isJsonPrimitive }?.asString
                }.getOrNull() ?: payload.trim().trim('"', '\'')
                val sourceUrl = pageUrl.resolve(sourceText)?.takeIf {
                    it.isHttps && it.username.isEmpty() && it.password.isEmpty()
                } ?: return@ignoreSourceFailure null
                AddonStream(
                    name = "${FlixVisionStreams.NORMAL_PROVIDER_NAME} · ${entry.title} · resolution not reported",
                    title = "Direct playlist source from the un-numbered FVSTREAM flow. Provider language label: ${entry.title}. Quality and tracks are unverified.",
                    url = sourceUrl.toString(),
                    headers = mapOf("Referer" to pageUrl.toString(), "User-Agent" to FRAME_USER_AGENT),
                )
            }
        }
    }

    private fun legacyStreams(
        item: MediaRef,
        type: String,
        season: Int,
        episode: Int,
        imdbId: String?,
    ): List<AddonStream> {
        val candidateTmdbId = item.tmdbId?.takeIf { it > 0 } ?: item.key.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 }
        val candidates = FlixVisionStreams.legacyCandidates(item.title, imdbId ?: item.imdbId ?: item.contentId, type, season, episode, candidateTmdbId).toMutableList()
        val vixCandidate = candidates.firstOrNull { it.name.orEmpty().startsWith("FVSTREAM 3") }
        if (vixCandidate != null) {
            val resolved = ignoreSourceFailure {
                val apiUrl = vixCandidate.url?.toHttpUrlOrNull() ?: error("FVSTREAM 3 generated an invalid API URL")
                val payload = fetchText(apiUrl, "vixsrc.to", mapOf(
                    "Accept" to "application/json,text/plain,*/*",
                    "Referer" to "https://vixsrc.to/",
                    "User-Agent" to FRAME_USER_AGENT,
                ))
                val src = JsonParser.parseString(payload).asJsonObject.get("src")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.takeIf(String::isNotBlank) ?: error("FVSTREAM 3 response did not include an embed source")
                val embed = apiUrl.resolve(src) ?: error("FVSTREAM 3 returned an invalid embed source")
                require(embed.isHttps && embed.host in setOf("vixsrc.to", "www.vixsrc.to") && embed.username.isEmpty() && embed.password.isEmpty()) {
                    "FVSTREAM 3 embed source was outside the verified HTTPS host"
                }
                embed
            }
            val index = candidates.indexOf(vixCandidate)
            if (resolved == null) candidates.removeAt(index)
            else candidates[index] = vixCandidate.copy(url = resolved.toString(), headers = mapOf("Referer" to "https://vixsrc.to/"))
        }

        val mediaResults = mutableListOf<AddonStream>()
        val search = candidates.firstOrNull { it.name.orEmpty().startsWith("FVSTREAM 2") }
        search?.url?.let { searchUrl -> ignoreSourceFailure {
            val url = searchUrl.toHttpUrlOrNull() ?: error("FVSTREAM 2 generated an invalid search URL")
            val html = fetchText(url, "streamingunity.day", mapOf("Accept" to "text/html", "User-Agent" to FRAME_USER_AGENT), allowWww = true)
            mediaResults += FlixVisionStreams.parsePlaylistMedia(html, searchUrl, "FVSTREAM 2")
        } }
        val xpass = candidates.firstOrNull { it.name.orEmpty().startsWith("FVSTREAM 7") }
        xpass?.url?.let { route -> ignoreSourceFailure {
            val url = route.toHttpUrlOrNull() ?: error("FVSTREAM 7 generated an invalid page URL")
            val page = fetchText(url, "play.xpass.top", mapOf("Accept" to "text/html", "Referer" to "https://play.xpass.top/", "User-Agent" to FRAME_USER_AGENT))
            mediaResults += FlixVisionStreams.parsePlaylistMedia(page, route, "FVSTREAM 7")
        } }
        return candidates + mediaResults
    }

    private fun framexStreams(item: MediaRef, mediaId: Long, season: Int, episode: Int): List<AddonStream> {
        val seedUrl = apiUrl("/seed").newBuilder()
            .addQueryParameter("mediaId", mediaId.toString())
            .build()
        val seedJson = JsonParser.parseString(fetchText(seedUrl, "api.wecollege.net", frameHeaders())).asJsonObject
        val seed = seedJson.get("seed")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
            ?: error("FVSTREAM 6 seed response did not include a seed")

        val requestUrl = apiUrl("/miami/sources").newBuilder()
            .addQueryParameter("mediaType", if (item.mediaType in setOf("tv", "series")) "tv" else "movie")
            .addQueryParameter("tmdbId", mediaId.toString())
            .addQueryParameter("enc", "2")
            .addQueryParameter("seed", seed)
            .apply {
                if (item.mediaType in setOf("tv", "series") && season > 0 && episode > 0) {
                    addQueryParameter("seasonId", season.toString())
                    addQueryParameter("episodeId", episode.toString())
                }
                item.imdbId?.takeIf(String::isNotBlank)?.let { addQueryParameter("imdbId", it) }
                item.title.takeIf(String::isNotBlank)?.let { addQueryParameter("title", it) }
            }
            .build()
        val encrypted = fetchText(requestUrl, "api.wecollege.net", frameHeaders())
        if (encrypted.contains("rate_limited", ignoreCase = true)) error("FVSTREAM 6 source service rate limited the request")
        return FramexPayload.parseDirectStreams(mediaId, encrypted, seed)
    }

    private fun apiUrl(path: String): HttpUrl = (FRAME_API_BASE + path).toHttpUrlOrNull()
        ?: error("FVSTREAM 6 API URL is invalid")

    private fun frameHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Origin" to FRAME_ORIGIN,
        "Referer" to "$FRAME_ORIGIN/",
        "User-Agent" to FRAME_USER_AGENT,
    )

    private fun fetchHtml(url: String, redirects: Int = 0): String = fetchText(url.toHttpUrlOrNull() ?: error("FVSTREAM 5 generated an invalid page URL"), "fli.cx", mapOf(
        "Accept" to "text/html,application/xhtml+xml",
        "User-Agent" to "MiHubX/0.1.0 Android TV",
    ), redirects, allowWww = true)

    private fun fetchText(
        url: HttpUrl,
        allowedHost: String,
        headers: Map<String, String>,
        redirects: Int = 0,
        allowWww: Boolean = false,
    ): String {
        val allowedHosts = if (allowWww) setOf(allowedHost, "www.$allowedHost") else setOf(allowedHost)
        require(url.isHttps && url.host in allowedHosts && url.username.isEmpty() && url.password.isEmpty()) {
            "FVSTREAM request failed its HTTPS host check"
        }
        val requestBuilder = Request.Builder().url(url).get()
        headers.forEach { (name, value) -> requestBuilder.header(name, value) }
        client.newCall(requestBuilder.build()).execute().use { response ->
            if (response.isRedirect) {
                if (redirects >= MAX_FLIX_REDIRECTS) error("FVSTREAM redirect limit exceeded")
                val location = response.header("Location") ?: error("FVSTREAM returned a redirect without a location")
                val next = response.request.url.resolve(location) ?: error("FVSTREAM returned an invalid redirect")
                require(next.isHttps && next.host in allowedHosts && next.username.isEmpty() && next.password.isEmpty()) {
                    "FVSTREAM redirected outside its HTTPS service"
                }
                return fetchText(next, allowedHost, headers, redirects + 1, allowWww)
            }
            if (!response.isSuccessful) error("FVSTREAM request returned HTTP ${response.code}")
            val body = response.body ?: error("FVSTREAM returned an empty response")
            if (body.contentLength() > MAX_FLIX_PAGE_BYTES) error("FVSTREAM response is too large")
            body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_FLIX_PAGE_BYTES) error("FVSTREAM response is too large")
                    output.write(buffer, 0, count)
                }
                return output.toString(Charsets.UTF_8.name())
            }
        }
    }

    private inline fun <T> ignoreSourceFailure(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun <T> capture(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private fun resultCheck(name: String, result: Result<List<AddonStream>>): ProviderEndpointCheck {
        return when {
            result.isFailure -> {
                val failure = result.exceptionOrNull()
                val safeMessage = failure?.message?.takeIf {
                    it.startsWith("FVSTREAM request returned HTTP ") ||
                        it.startsWith("Normal FVSTREAM ") ||
                        it == "FVSTREAM 6 needs a numeric TMDB id" ||
                        it == "FVSTREAM 6 source service rate limited the request"
                } ?: "Request failed (${failure?.javaClass?.simpleName ?: "unknown error"})"
                ProviderEndpointCheck(name, safeMessage, false)
            }
            result.getOrNull().isNullOrEmpty() -> ProviderEndpointCheck(name, "Endpoint replied: no selectable sources", false)
            else -> ProviderEndpointCheck(name, "Endpoint replied: ${result.getOrNull().orEmpty().size} source candidate(s)", true)
        }
    }
}
