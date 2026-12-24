package com.mihubx.protocol

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Routes and result parsing for FlixVision FVSTREAM flows. Embed routes stay marked as
 * browser-playback candidates; only discovered .m3u8/.mp4 URLs are offered to Media3.
 */
object FlixVisionStreams {
    const val PROVIDER_KEY = "flixvision-fvstream5"
    const val PROVIDER_NAME = "FVSTREAM 5 · FlixVision"
    const val NORMAL_PROVIDER_NAME = "FVSTREAM · AllMovieLand"
    private const val HOST = "fli.cx"
    private const val NORMAL_HOST = "trinstor297undoint.com"
    private val normalRequestPattern = Regex("(?s)(?:(?:let|var|const)\\s+\\w+\\s*=\\s*)?(?:new\\s+\\w+\\s*\\(\\s*)?(\\{\"file\".*?\\})\\)?\\s*;")
    private val safePlaylistFile = Regex("[A-Za-z0-9._-]{1,180}")
    private val streamPath = Regex("""(?i)(?<![A-Za-z0-9.+-])(?:https?://(?:www\.)?fli\.cx)?/api/s/[^\s"'<>\\]+""")
    private val directMedia = Regex("""(?i)(?:https?:)?//[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""")

    fun watchPageUrl(title: String, year: String?, type: String, season: Int, episode: Int): String? {
        if (type !in setOf("movie", "tv")) return null
        if (type == "tv" && (season <= 0 || episode <= 0)) return null
        val slug = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(180).trim('-')
        if (slug.isBlank()) return null
        val yearSuffix = year?.takeIf { it.matches(Regex("\\d{4}")) }?.let { "-$it" }.orEmpty()
        val episodeSuffix = if (type == "tv" && season > 0 && episode > 0) "/s${season}e$episode" else ""
        return "https://$HOST/watch/$slug$yearSuffix$episodeSuffix"
    }

    data class NormalPlayRequest(val dataPath: String, val csrfToken: String, val apiHost: String, val href: String)
    data class NormalPlaylistEntry(val file: String, val id: String, val title: String)

    /** Normal (un-numbered) FVSTREAM uses the AllMovieLand /play and /playlist flow. */
    fun normalWatchPageUrl(imdbId: String?, type: String, season: Int, episode: Int): String? {
        if (type !in setOf("movie", "tv") || (type == "tv" && (season <= 0 || episode <= 0))) return null
        val id = imdbId?.takeIf { it.matches(Regex("(?i)tt[0-9]{5,12}")) }?.lowercase(Locale.ROOT) ?: return null
        return "https://$NORMAL_HOST/play/$id"
    }

    fun parseNormalPlayRequest(html: String): NormalPlayRequest? {
        val json = normalRequestPattern.find(html.take(1_000_000))?.groupValues?.getOrNull(1) ?: return null
        return runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val data = obj.get("file")?.asString?.takeIf(String::isNotBlank) ?: return null
            val token = obj.get("key")?.asString?.takeIf(String::isNotBlank) ?: return null
            val host = obj.get("host")?.asString?.takeIf(String::isNotBlank) ?: return null
            val href = obj.get("href")?.asString?.takeIf(String::isNotBlank) ?: return null
            NormalPlayRequest(data, token, host, href)
        }.getOrNull()
    }

    fun parseNormalPlaylist(payload: String, type: String, season: Int, episode: Int): List<NormalPlaylistEntry> {
        if (type !in setOf("movie", "tv") || (type == "tv" && (season <= 0 || episode <= 0))) return emptyList()
        return runCatching {
            val root = JsonParser.parseString(payload).asJsonArray
            val items: Sequence<JsonObject> = if (type == "movie") {
                root.asSequence().mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            } else {
                root.asSequence().mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
                    .filter { it.stringValue("id") == season.toString() }
                    .flatMap { it.getAsJsonArray("folder")?.asSequence()?.mapNotNull { e -> e.takeIf { x -> x.isJsonObject }?.asJsonObject } ?: emptySequence() }
                    .filter { it.stringValue("episode") == episode.toString() }
                    .flatMap { it.getAsJsonArray("folder")?.asSequence()?.mapNotNull { e -> e.takeIf { x -> x.isJsonObject }?.asJsonObject } ?: emptySequence() }
            }
            items.mapNotNull { item ->
                val file = item.stringValue("file")?.takeIf { safePlaylistFile.matches(it) } ?: return@mapNotNull null
                val id = item.stringValue("id") ?: return@mapNotNull null
                val title = item.stringValue("title")?.takeIf(String::isNotBlank) ?: "Unknown language"
                NormalPlaylistEntry(file, id, title)
            }.distinctBy(NormalPlaylistEntry::file).toList()
        }.getOrDefault(emptyList())
    }

    private fun JsonObject.stringValue(name: String): String? =
        runCatching { get(name)?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()

    fun legacyCandidates(title: String, imdbId: String?, type: String, season: Int, episode: Int, tmdbId: Long? = null): List<AddonStream> {
        if (type !in setOf("movie", "tv") || (type == "tv" && (season <= 0 || episode <= 0))) return emptyList()
        val imdb = imdbId?.takeIf { it.matches(Regex("(?i)tt[0-9]{5,12}")) }
        val providerId = imdb ?: tmdbId?.takeIf { it > 0 }?.toString()
        val episodeTail = if (type == "tv") "/$season/$episode" else ""
        val mediaTail = if (type == "movie") "movie" else "tv"
        val entries = mutableListOf(
            "flixvision-fvstream2" to "https://streamingunity.day/en/search?q=${URLEncoder.encode(title, StandardCharsets.UTF_8.name())}",
        )
        if (providerId != null) {
            entries += "flixvision-fvstream4" to "https://vidsrc.sh/embed/$mediaTail/$providerId${if (type == "tv") "/$season-$episode" else ""}"
            entries += "flixvision-fvstream7" to "https://play.xpass.top/e/$mediaTail/$providerId$episodeTail?autostart=true"
            entries += "flixvision-fvstream8-cinejoy" to "https://cinejoy.pk/watch/$mediaTail/$providerId$episodeTail"
            entries += "flixvision-fvstream8-vidsrc" to "https://vidsrc.pm/embed/$mediaTail/$providerId$episodeTail"
        }
        if (imdb != null) {
            entries += "flixvision-fvstream3" to "https://vixsrc.to/api/$mediaTail/$imdb$episodeTail"
        }
        return entries.mapNotNull { (key, url) ->
            val parsed = url.toHttpUrlOrNull() ?: return@mapNotNull null
            if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return@mapNotNull null
            val flow = key.substringAfter("flixvision-fvstream").substringBefore('-')
            val label = when (flow) {
                "2" -> "FVSTREAM 2 · StreamingUnity search"
                "3" -> "FVSTREAM 3 · VixSrc/Vixcloud"
                "4" -> "FVSTREAM 4 · VidSrc/Cloudnestra"
                "7" -> "FVSTREAM 7 · Xpass"
                else -> if (key.endsWith("cinejoy")) "FVSTREAM 8 · Cinejoy" else "FVSTREAM 8 · VidSrc fallback"
            }
            AddonStream(
                name = label,
                title = "Provider embed route. Plays in the provider web player; Media3 track, quality, subtitle and DRM details are not verified.",
                url = parsed.toString(),
                behaviorHints = JsonObject().apply { addProperty("mihubxNativeEmbed", true) },
                headers = when (flow) {
                    "3" -> mapOf("Referer" to "https://vixsrc.to/")
                    "7" -> mapOf("Referer" to "https://play.xpass.top/")
                    else -> emptyMap()
                },
            )
        }
    }

    fun parseDirectStreams(html: String, watchPageUrl: String): List<AddonStream> {
        val watchUrl = watchPageUrl.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.host.isFlixVisionHost() && it.username.isEmpty() && it.password.isEmpty() }
            ?: return emptyList()
        val results = linkedMapOf<String, AddonStream>()
        streamPath.findAll(html.take(1_000_000)).forEach { match ->
            val candidate = match.value.replace("&amp;", "&").trimEnd('.', ',', ';', ')', ']')
            val url = when {
                candidate.startsWith("https://", true) -> candidate.toHttpUrlOrNull()
                candidate.startsWith("http://", true) -> candidate.toHttpUrlOrNull()
                else -> "https://${watchUrl.host}$candidate".toHttpUrlOrNull()
            } ?: return@forEach
            if (!url.isHttps || !url.host.isFlixVisionHost() || url.username.isNotEmpty() || url.password.isNotEmpty()) return@forEach
            if (!url.encodedPath.startsWith("/api/s/")) return@forEach
            val qualityClaim = url.queryParameter("quality")?.trim()?.take(48)?.takeIf { claim ->
                StreamAdvisoryRanker.rank(AddonStream(name = claim), PROVIDER_NAME).resolution > 0
            }
            val qualityLabel = qualityClaim ?: "resolution not reported"
            val qualitySuffix = if (qualityClaim == null) "" else " · provider claim, unverified"
            val qualityDescription = qualityClaim?.let { "Provider-reported quality: $it; this is unverified until stream tracks are inspected." }
                ?: "FlixVision did not report a resolution in the page source; inspect stream tracks after playback starts."
            results[url.toString()] = AddonStream(
                name = "$PROVIDER_NAME · Direct · $qualityLabel$qualitySuffix",
                title = "Direct source from FlixVision's FVSTREAM 5 flow. $qualityDescription",
                url = url.toString(), headers = mapOf("Referer" to watchUrl.toString()),
            )
        }
        return results.values.toList()
    }

    /** Extract only explicit media-file references from pages fetched through the FVSTREAM provider flow. */
    fun parsePlaylistMedia(html: String, referer: String, providerKey: String): List<AddonStream> {
        val refererUrl = referer.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } ?: return emptyList()
        val results = linkedMapOf<String, AddonStream>()
        directMedia.findAll(html.take(1_000_000)).forEach { match ->
            val raw = match.value.removeSurrounding("\"", "'").replace("\\/", "/").replace("&amp;", "&")
            val resolved = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("http://", true) -> return@forEach
                raw.startsWith("https://", true) -> raw
                else -> return@forEach
            }
            val media = resolved.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } ?: return@forEach
            results[media.toString()] = AddonStream(
                name = "$providerKey · Playlist media · resolution not reported",
                title = "Media URL referenced by an FVSTREAM page. This is an unverified direct source; track and quality metadata are unknown.",
                url = media.toString(), headers = mapOf("Referer" to refererUrl.toString()),
            )
        }
        return results.values.toList()
    }

    private fun String.isFlixVisionHost(): Boolean = equals(HOST, true) || equals("www.$HOST", true)
}
