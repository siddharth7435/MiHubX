package com.mihubx.app.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.mihubx.protocol.AddonManifest
import com.mihubx.protocol.AddonStream
import com.mihubx.protocol.AddonSubtitle
import com.mihubx.protocol.ManifestParseResult
import com.mihubx.protocol.ManifestParser
import com.mihubx.protocol.StremioResponseParser
import com.mihubx.protocol.StremioRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MAX_RESPONSE_BYTES = 1_000_000L
private const val MAX_PARALLEL_ADDON_REQUESTS = 3

private suspend fun <T> runCatchingCancellable(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}
private val SEARCH_YEAR = Regex("\\b(?:18\\d{2}|19\\d{2}|20\\d{2}|2100)\\b")

private fun titleRelevance(title: TmdbTitle, query: String, year: Int?): Int {
    val normalizedQuery = normalizeSearchText(query)
    if (normalizedQuery.isBlank()) return 0
    val queryTerms = normalizedQuery.split(' ').filter(String::isNotBlank).distinct()
    val candidates = listOfNotNull(title.displayTitle, title.originalTitle, title.originalName)
        .map(::normalizeSearchText).filter(String::isNotBlank)
    val resultYear = title.year?.toIntOrNull()
    var score = 0
    candidates.forEach { candidate ->
        val phraseScore = when {
            candidate == normalizedQuery -> 10_000
            candidate.startsWith(normalizedQuery) -> 8_000
            candidate.contains(normalizedQuery) -> 7_000
            else -> 0
        }
        val words = candidate.split(' ').toSet()
        val matchedTerms = queryTerms.count { term ->
            words.any { word -> word == term || word.startsWith(term) || (term.length >= 4 && word.contains(term)) }
        }
        val tokenScore = if (queryTerms.isEmpty()) 0 else matchedTerms * 500 + matchedTerms * 1_000 / queryTerms.size
        score = maxOf(score, phraseScore, tokenScore)
    }
    if (year != null) score += if (year == resultYear) 700 else if (resultYear == null) 0 else -150
    return score
}

private fun normalizeSearchText(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"), "")
    .lowercase(Locale.ROOT)
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
    .trim()
    .replace(Regex("\\s+"), " ")

private val baseHttpClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .callTimeout(25, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

class ProviderRecord(
    val providerKey: String,
    val manifestUrl: String,
    val configureUrl: String?,
    val manifest: AddonManifest,
    val manifestJson: String,
    val enabled: Boolean,
    val status: String,
    val validatedAt: Long,
)

data class ProviderPreset(
    val name: String,
    val manifestUrl: String,
    val configureUrl: String?,
    val note: String,
)

val providerPresets = listOf(
    ProviderPreset(
        "Comet | ElfHosted", "https://comet.elfhosted.com/manifest.json", null,
        "Torrent/debrid stream search for IMDb/Kitsu IDs; manifest has no catalogs. MiHubX can play valid infoHash results through its on-device P2P engine; availability, rights and debrid requirements depend on the provider/source.",
    ),
    ProviderPreset(
        "Cinemeta", "https://v3-cinemeta.strem.io/manifest.json", null,
        "Official metadata and catalog source for movies/series. Does not provide streams; install for discovery, not playback.",
    ),
    ProviderPreset(
        "Torrentio", TORRENTIO_HINDI_SEEDERS_MANIFEST, null,
        "Hindi-language, seeders-sorted torrent results. This exact configuration is the only Torrentio source used for P2P playback and background buffering.",
    ),
    ProviderPreset(
        "PlavioHD", "https://hd.plavio.site/manifest.json", "https://hd.plavio.site/configure",
        "Reported live manifest; returns stream/subtitle resources. Availability and returned links may vary.",
    ),
    ProviderPreset(
        "OpenSubtitles v3", "https://opensubtitles-v3.strem.io/manifest.json", null,
        "Official Stremio-compatible subtitle add-on; does not provide video streams.",
    ),
    ProviderPreset(
        "MediaFusion | ElfHosted", "https://mediafusion.elfhosted.com/manifest.json", null,
        "Advertises torrent/debrid streams and metadata for IMDb, TMDB, TVDB and other IDs. Its manifest has no catalog entries; valid infoHash results can use MiHubX's on-device P2P engine.",
    ),
    ProviderPreset(
        "TorrentsDB", TORRENTSDB_HINDI_SEEDERS_MANIFEST, null,
        "Hindi-language, seeders-sorted torrent results. This exact configuration is the only TorrentsDB source used for P2P playback and background buffering.",
    ),
    ProviderPreset(
        "Orion", "https://5a0d1888fa64-orion.baby-beamup.club/manifest.json", null,
        "Requires Orion configuration/API key. Manifest advertises torrent, Usenet and hoster links; MiHubX does not configure Orion automatically, but valid torrent hashes can use its built-in P2P engine.",
    ),
    ProviderPreset(
        "CineTorrent", "https://150203dd784e-cinetorrent-addon.baby-beamup.club/manifest.json", null,
        "Manifest advertises multilingual torrent streams for IMDb IDs; it says series support is still coming. Valid hashes use MiHubX's on-device P2P engine.",
    ),
    ProviderPreset(
        "Debrid Search", "https://68d69db7dc40-debrid-search.baby-beamup.club/manifest.json", null,
        "Searches a user's debrid cloud; the manifest requires configuration and IMDb IDs. MiHubX does not configure the debrid account for you.",
    ),
    ProviderPreset(
        "StreamX", "https://streamx.electron.al/manifest.json", null,
        "Manifest advertises filtered torrent results and optional TorBox/Real-Debrid support for IMDb IDs. Valid hashes use MiHubX's local P2P engine; configuration and availability may vary.",
    ),
    ProviderPreset(
        "Intelligent Debrid Search", "https://intell-debridsearch.nepiraw.com/manifest.json", null,
        "Searches the user's debrid cloud and advertises search/skip catalog extras. Configuration is required; this is not a standalone torrent engine.",
    ),
    ProviderPreset(
        "NoTorrent", "https://addon.notorrent2.workers.dev/manifest.json", null,
        "Manifest advertises catalog/stream resources for IMDb and tmdb_ IDs; its listed catalogs do not declare a search extra. Results are third-party claims and are not verified by the manifest.",
    ),
    ProviderPreset(
        "Webtor.io", "https://webtor.io/stremio/manifest.json", null,
        "Server-hosted torrent playback for a Webtor library. Manifest requires configuration and a paid plan; MiHubX does not yet implement Webtor's external account-configuration exchange, so installing this manifest alone may not yield playable streams.",
    ),
)

/** Add-ons requested by the user. These are auto-installed once available; unreachable manifests are retried later. */
val defaultAddonPresets = listOf(
    ProviderPreset("FastCine", "https://addon.fastcine.cc/c/nbbh4zq3/manifest.json", null, "Manifest describes movie/series streams and catalogs. Configuration or provider-issued links may be needed; availability and rights are not verified."),
    ProviderPreset("Moviezz", "https://moviezz.pxxl.pro/manifest.json", null, "Manifest describes movie/anime/live-TV catalogs and streams; it indicates configuration is required. The directory listing is not a separate add-on."),
    ProviderPreset("Hyper", "https://hyper.stravo.site/local/manifest.json", null, "Manifest describes movie/series streams for supported metadata IDs. Returned streams and availability are unverified."),
    ProviderPreset("CineMax Cloud", "https://cinemaxcloud.dpdns.org/manifest.json", null, "Manifest describes movie/series/TV catalogs, metadata and streams; configuration is required."),
    ProviderPreset("FrostStream", "https://froststream.cc/usr_b60f9a92016b6ca97471/manifest.json", null, "Configured FrostStream manifest supplied by the user; stream availability and authentication remain provider-dependent."),
    ProviderPreset("Torrentio", TORRENTIO_HINDI_SEEDERS_MANIFEST, null, "Exact Hindi-language, seeders-sorted configuration requested for torrent playback and startup buffering."),
    ProviderPreset("TorrentsDB", TORRENTSDB_HINDI_SEEDERS_MANIFEST, null, "Exact Hindi-language, seeders-sorted configuration requested for torrent playback and startup buffering."),
    ProviderPreset("TorrentClaw", "https://torrentclaw.com/api/stremio/manifest.json", null, "Manifest declares stream and metadata resources. Its debrid/provider claims and returned links are not verified."),
    ProviderPreset("IntroHater", "https://introhater.com/addon/manifest.json", null, "Intro-skip metadata utility; it does not provide video streams and may require configuration."),
    ProviderPreset("PosterHub", "https://posters.darshshah.xyz/manifest.json", null, "Poster/rating/catalog metadata utility; manifest says it uses MDBList and may require configuration."),
    ProviderPreset("Recommendr", "https://recommendr.lizaine.com/recommendr-integration/manifest.json", null, "Personalized catalog rows; profile/account setup is required."),
    ProviderPreset("OurSubX", "https://oursubx.vercel.app/manifest.json", null, "Subtitle utility; the manifest indicates configuration/API keys are required."),
    ProviderPreset("MammaMia", "https://mammamia-e5ib.onrender.com/fFNDfFNDX01GUHw=/manifest.json", null, "Manifest describes Italian movie/series/TV resources. Availability and returned links are unverified."),
    ProviderPreset("ReelFern", "https://reelfern.me/manifest.json", null, "Movie recommendation catalogs; configuration is required."),
    ProviderPreset("King Cine", "https://109-111-47-75.sslip.io/manifest.json", null, "Manifest describes Portuguese-language live-TV catalogs plus streams/subtitles."),
    ProviderPreset("DhakaFlix", "https://dhakaflix-five.vercel.app/manifest.json", null, "Manifest describes regional movie/series/anime/wrestling catalogs; its description says BDIX ISP access may be needed."),
    ProviderPreset("Armation", "https://armation.vercel.app/manifest.json", null, "Manifest did not respond during the initial check. MiHubX will retry automatically later."),
    ProviderPreset("Local Subtitles Manager", "https://dennisrosa.github.io/stremio-local-subtitles-manager/manifest.json", null, "Subtitle-only utility; its description warns that reinstalling may be needed when the local IP changes."),
)

const val TORRENTIO_HINDI_SEEDERS_MANIFEST = "https://torrentio.strem.fun/sort=seeders|language=hindi/manifest.json"
const val TORRENTSDB_HINDI_SEEDERS_MANIFEST = "https://torrentsdb.com/eyJzb3J0Ijoic2VlZGVycyIsImxhbmd1YWdlIjpbImhpbmRpIl19/manifest.json"

class AddonRepository(
    private val dao: AddonDao,
    private val secureStore: SecureTokenStore,
    private val gson: Gson = Gson(),
    private val http: OkHttpClient = baseHttpClient,
) {
    // A provider scan fans out across add-ons. Bound it so low-memory TV devices do not
    // retain a burst of response bodies and JSON trees at once.
    private val requestSlots = Semaphore(MAX_PARALLEL_ADDON_REQUESTS)

    fun observeProviders() = dao.observeAll()

    suspend fun isInstalled(manifestUrl: String): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val url = canonicalManifestUrl(manifestUrl)
            dao.find(sha256(url)) != null
        }.getOrDefault(false)
    }

    suspend fun configureAndInstall(providerKey: String, values: Map<String, String>): Result<ProviderRecord> {
        val source = runCatchingCancellable {
            val previous = dao.find(providerKey) ?: error("Provider is no longer installed")
            val rawUrl = secureStore.decryptOrNull(previous.manifestUrlCipher)
                ?: error("Saved manifest URL cannot be decrypted. Remove and install this provider again.")
            val manifest = parseStoredManifest(previous)
            val configuredUrl = StremioRoutes.configuredManifestUrl(rawUrl, manifest.config, values)?.toString()
                ?: error("Configuration is incomplete or unsupported by this add-on")
            val configureUrl = StremioRoutes.configurePageUrl(configuredUrl)?.toString()
            Triple(previous.providerKey, configuredUrl, configureUrl)
        }
        val (previousKey, configuredUrl, configureUrl) = source.getOrElse { return Result.failure(it) }
        val result = validateAndInstall(configuredUrl, configureUrl)
        if (result.isSuccess && result.getOrThrow().providerKey != previousKey) dao.remove(previousKey)
        return result
    }

    suspend fun validateAndInstall(urlInput: String, configureUrlInput: String? = null): Result<ProviderRecord> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val url = canonicalManifestUrl(urlInput)
            val configureUrl = configureUrlInput?.trim()?.takeIf(String::isNotBlank)?.let(::canonicalHttpsUrl)
            val raw = requestText(url)
            val manifest = when (val parsed = ManifestParser.parse(raw)) {
                is ManifestParseResult.Valid -> parsed.manifest
                is ManifestParseResult.Invalid -> error(parsed.reason)
            }
            val key = sha256(url)
            val previous = dao.find(key)
            val status = if (manifest.configurationRequired) "Manifest OK · configuration required" else "Manifest OK · streams unverified"
            val record = ProviderRecord(key, url, configureUrl, manifest, raw, previous?.enabled ?: true, status, System.currentTimeMillis())
            dao.upsert(record.toEntity(secureStore, gson))
            record
        }
    }

    suspend fun refresh(provider: AddonEntity): Result<ProviderRecord> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: error("Saved manifest URL cannot be decrypted. Remove and add this provider again.")
            val raw = requestText(url)
            val manifest = when (val parsed = ManifestParser.parse(raw)) {
                is ManifestParseResult.Valid -> parsed.manifest
                is ManifestParseResult.Invalid -> error(parsed.reason)
            }
            val configureUrl = provider.configureUrlCipher?.let(secureStore::decryptOrNull)
            val status = if (manifest.configurationRequired) "Manifest OK · configuration required" else "Manifest OK · streams unverified"
            val record = ProviderRecord(provider.providerKey, url, configureUrl, manifest, raw, provider.enabled, status, System.currentTimeMillis())
            dao.upsert(record.toEntity(secureStore, gson))
            record
        }.onFailure { failure ->
            val updated = provider.copy(status = failure.message?.take(120) ?: "Unavailable", validatedAt = System.currentTimeMillis())
            dao.upsert(updated)
        }
    }

    suspend fun setEnabled(key: String, enabled: Boolean) = dao.setEnabled(key, enabled)
    suspend fun remove(key: String) = dao.remove(key)

    /** Only the exact configured Hindi/seeders Torrentio and TorrentsDB manifests supply torrent results. */
    fun isApprovedTorrentProvider(provider: AddonEntity): Boolean {
        val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: return false
        val canonical = StremioRoutes.manifestUrl(url)?.toString() ?: return false
        return canonical == StremioRoutes.manifestUrl(TORRENTIO_HINDI_SEEDERS_MANIFEST)?.toString() ||
            canonical == StremioRoutes.manifestUrl(TORRENTSDB_HINDI_SEEDERS_MANIFEST)?.toString()
    }

    suspend fun getStreams(provider: AddonEntity, type: String, id: String): List<AddonStream> = withContext(Dispatchers.IO) {
        val manifest = parseStoredManifest(provider)
        if (!manifest.supports("stream", type, id)) return@withContext emptyList()
        val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: return@withContext emptyList()
        val route = StremioRoutes.resourceUrl(url, "stream", type, id) ?: return@withContext emptyList()
        StremioResponseParser.streams(requestText(route.toString()))
    }

    suspend fun getMeta(provider: AddonEntity, type: String, id: String): JsonObject? = withContext(Dispatchers.IO) {
        val manifest = parseStoredManifest(provider)
        if (!manifest.supports("meta", type, id)) return@withContext null
        val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: return@withContext null
        val route = StremioRoutes.resourceUrl(url, "meta", type, id) ?: return@withContext null
        StremioResponseParser.meta(requestText(route.toString()))
    }

    suspend fun getSubtitles(provider: AddonEntity, type: String, id: String): List<AddonSubtitle> = withContext(Dispatchers.IO) {
        val manifest = parseStoredManifest(provider)
        if (!manifest.supports("subtitles", type, id)) return@withContext emptyList()
        val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: return@withContext emptyList()
        val route = StremioRoutes.resourceUrl(url, "subtitles", type, id) ?: return@withContext emptyList()
        StremioResponseParser.subtitles(requestText(route.toString()))
    }

    suspend fun getCatalog(provider: AddonEntity, type: String, catalogId: String, extra: Map<String, String> = emptyMap()): List<JsonObject> = withContext(Dispatchers.IO) {
        val manifest = parseStoredManifest(provider)
        if (!manifest.supports("catalog", type)) return@withContext emptyList()
        val url = secureStore.decryptOrNull(provider.manifestUrlCipher) ?: return@withContext emptyList()
        val route = StremioRoutes.catalogUrl(url, type, catalogId, extra) ?: return@withContext emptyList()
        StremioResponseParser.metas(requestText(route.toString()))
    }

    fun configureUrl(provider: AddonEntity): String? = provider.configureUrlCipher?.let(secureStore::decryptOrNull)

    private fun parseStoredManifest(provider: AddonEntity): AddonManifest = when (val result = ManifestParser.parse(provider.manifestJson)) {
        is ManifestParseResult.Valid -> result.manifest
        is ManifestParseResult.Invalid -> throw IllegalStateException(result.reason)
    }

    private fun canonicalManifestUrl(input: String): String {
        val parsed = StremioRoutes.manifestUrl(input) ?: error("Enter a complete HTTPS manifest URL")
        if (!parsed.fragment.isNullOrEmpty()) error("Manifest URLs must not contain fragments")
        return parsed.toString()
    }

    private fun canonicalHttpsUrl(input: String): String {
        val parsed = StremioRoutes.manifestUrl(input) ?: error("Configure links must use HTTPS")
        if (!parsed.fragment.isNullOrEmpty()) error("Configure links must not contain fragments")
        return parsed.toString()
    }

    private suspend fun requestText(url: String): String = requestSlots.withPermit { getText(url) }

    private fun getText(url: String, redirectCount: Int = 0): String {
        val parsed = url.toHttpUrlOrNull() ?: error("Invalid URL")
        require(parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty()) { "Only HTTPS provider URLs are accepted" }
        val request = Request.Builder().url(parsed).header("User-Agent", "MiHubX/0.1.0 Android TV").get().build()
        http.newCall(request).execute().use { response ->
            if (response.isRedirect) {
                if (redirectCount >= 3) error("Provider redirect limit exceeded")
                val location = response.header("Location") ?: error("Provider returned a redirect without a Location")
                val target = response.request.url.resolve(location) ?: error("Provider returned an invalid redirect URL")
                require(target.isHttps && target.username.isEmpty() && target.password.isEmpty()) { "Provider redirect must remain HTTPS" }
                require(target.host.equals(parsed.host, ignoreCase = true) && target.port == parsed.port) {
                    "Provider redirected to a different host; add the final HTTPS manifest URL instead"
                }
                return getText(target.toString(), redirectCount + 1)
            }
            if (!response.isSuccessful) error("Provider returned HTTP ${response.code}")
            val body = response.body ?: error("Provider returned an empty response")
            if (body.contentLength() > MAX_RESPONSE_BYTES) error("Provider response is too large")
            val input = body.byteStream()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_RESPONSE_BYTES) error("Provider response is too large")
                output.write(buffer, 0, count)
            }
            return output.toByteArray().toString(Charsets.UTF_8)
        }
    }

    private fun ProviderRecord.toEntity(secure: SecureTokenStore, gson: Gson): AddonEntity = AddonEntity(
        providerKey = providerKey,
        manifestUrlCipher = secure.encrypt(manifestUrl),
        configureUrlCipher = configureUrl?.let(secure::encrypt),
        manifestId = manifest.id,
        name = manifest.name,
        description = manifest.description,
        version = manifest.version,
        typesJson = gson.toJson(manifest.types),
        prefixesJson = gson.toJson(manifest.idPrefixes),
        resourcesJson = gson.toJson(manifest.resources.map { it.name }),
        catalogsJson = gson.toJson(manifest.catalogs),
        manifestJson = manifestJson,
        enabled = enabled,
        status = status,
        validatedAt = validatedAt,
    )

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

fun AddonEntity.toProviderRecord(secure: SecureTokenStore): ProviderRecord? {
    val url = secure.decryptOrNull(manifestUrlCipher) ?: return null
    val manifest = when (val parsed = ManifestParser.parse(manifestJson)) {
        is ManifestParseResult.Valid -> parsed.manifest
        is ManifestParseResult.Invalid -> return null
    }
    return ProviderRecord(
        providerKey, url, configureUrlCipher?.let(secure::decryptOrNull), manifest,
        manifestJson, enabled, status, validatedAt,
    )
}

class TmdbRepository(private val api: TmdbApi, private val cacheDao: MetadataCacheDao, private val gson: Gson = Gson()) {
    suspend fun homeRows(): List<Pair<String, List<TmdbTitle>>> = withContext(Dispatchers.IO) {
        cacheDao.clearExpired(System.currentTimeMillis())
        val movies = cachedPage("trending-movies") { api.trendingMovies() }
        val series = cachedPage("trending-series") { api.trendingSeries() }
        listOf("Trending Movies" to movies, "Trending Series" to series)
    }

    suspend fun search(query: String, type: String = "all", page: Int = 1): List<TmdbTitle> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        when (type) {
            "movie" -> api.searchMovies(q, page).results
            "tv" -> api.searchSeries(q, page).results
            else -> api.searchMovies(q, page).results + api.searchSeries(q, page).results
        }.sortedByDescending { it.rating ?: 0.0 }
    }

    suspend fun searchPage(query: String, type: String, page: Int): MediaPage = withContext(Dispatchers.IO) {
        val rawQuery = query.trim()
        if (rawQuery.isEmpty()) return@withContext MediaPage(emptyList(), page, 1)
        val yearMatch = SEARCH_YEAR.find(rawQuery)
        val year = yearMatch?.value?.toIntOrNull()
        val textQuery = if (yearMatch != null) rawQuery.replaceRange(yearMatch.range, " ")
            .replace(Regex("\\s+"), " ").trim().ifBlank { rawQuery } else rawQuery
        val response = when (type) {
            "movie" -> api.searchMovies(textQuery, page, year = year)
            "tv" -> api.searchSeries(textQuery, page, year = year)
            else -> {
                val movies = api.searchMovies(textQuery, page, year = year)
                val series = api.searchSeries(textQuery, page, year = year)
                TmdbPage(page, movies.results + series.results, maxOf(movies.totalPages, series.totalPages), movies.totalResults + series.totalResults)
            }
        }
        val ranked = response.results.sortedWith(
            compareByDescending<TmdbTitle> { titleRelevance(it, textQuery, year) }
                .thenByDescending { it.rating ?: 0.0 }
                .thenByDescending { it.voteCount ?: 0 },
        )
        MediaPage(mergeMedia(ranked.map(TmdbTitle::toMediaRef)), response.page, response.totalPages.coerceAtLeast(1))
    }

    suspend fun discover(type: String, page: Int = 1, genreId: Int? = null, year: Int? = null): List<TmdbTitle> = withContext(Dispatchers.IO) {
        if (type == "tv") api.discoverSeries(page, genreId, year).results else api.discoverMovies(page, genreId, year).results
    }

    suspend fun discoverPage(type: String, page: Int, genreId: Int?, year: Int?): MediaPage = withContext(Dispatchers.IO) {
        val response = if (type == "tv") api.discoverSeries(page, genreId, year) else api.discoverMovies(page, genreId, year)
        MediaPage(mergeMedia(response.results.map(TmdbTitle::toMediaRef)), response.page, response.totalPages.coerceAtLeast(1))
    }

    suspend fun genres(type: String): List<TmdbGenre> = withContext(Dispatchers.IO) {
        if (type == "tv") api.tvGenres().genres else api.movieGenres().genres
    }

    suspend fun episodes(tmdbId: Long, season: Int): List<TmdbEpisode> = withContext(Dispatchers.IO) {
        api.seasonEpisodes(tmdbId, season).episodes
    }

    suspend fun details(title: MediaRef): TmdbDetails = withContext(Dispatchers.IO) {
        val id = title.tmdbId ?: error("This title has no TMDB identifier")
        val key = "details:${title.mediaType}:$id"
        val cached = cacheDao.find(key)?.takeIf { it.expiresAt > System.currentTimeMillis() }
        if (cached != null) return@withContext gson.fromJson(cached.body, TmdbDetails::class.java)
        val result = if (title.mediaType == "tv") api.seriesDetails(id) else api.movieDetails(id)
        cacheDao.put(MetadataCacheEntity(key, gson.toJson(result), System.currentTimeMillis() + 12 * 60 * 60 * 1000L))
        result
    }

    private suspend fun cachedPage(key: String, load: suspend () -> TmdbPage<TmdbTitle>): List<TmdbTitle> {
        val cached = cacheDao.find(key)?.takeIf { it.expiresAt > System.currentTimeMillis() }
        if (cached != null) return gson.fromJson(cached.body, Array<TmdbTitle>::class.java).toList()
        val results = load().results
        cacheDao.put(MetadataCacheEntity(key, gson.toJson(results), System.currentTimeMillis() + 60 * 60 * 1000L))
        return results
    }
}

class AppGraph(context: Context) {
    val secureStore = SecureTokenStore(context)
    val database = AppDatabase.get(context)
    val addonRepository = AddonRepository(database.addons(), secureStore)
    val flixVisionRepository = FlixVisionRepository()
    private val tmdbClient = baseHttpClient.newBuilder().addInterceptor { chain ->
        val token = secureStore.getTmdbToken()
        val request = chain.request().newBuilder().apply {
            if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
            header("accept", "application/json")
        }.build()
        chain.proceed(request)
    }.build()
    private val tmdbApi = Retrofit.Builder()
        .baseUrl("https://api.themoviedb.org/3/")
        .client(tmdbClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(TmdbApi::class.java)
    val tmdbRepository = TmdbRepository(tmdbApi, database.metadataCache())
}
