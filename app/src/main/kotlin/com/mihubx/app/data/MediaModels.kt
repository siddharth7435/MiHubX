package com.mihubx.app.data

import com.google.gson.JsonObject
import com.mihubx.protocol.AddonStream
import com.mihubx.protocol.AddonSubtitle
import com.mihubx.protocol.StreamAdvisoryRank
import com.mihubx.protocol.StreamAdvisoryRanker
import com.mihubx.protocol.ManifestConfigField
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@JvmInline value class ScreenId(val value: String)

data class MediaRef(
    val key: String,
    val title: String,
    val originalTitle: String? = null,
    val mediaType: String = "movie",
    val overview: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    val ratingSource: String = "TMDB",
    val tmdbId: Long? = null,
    val imdbId: String? = null,
    val genres: List<String> = emptyList(),
    val providerId: String? = null,
) {
    val contentId: String? get() = imdbId?.takeIf(String::isNotBlank)
        ?: tmdbId?.let { "tmdb:$it" }
        ?: providerId?.let { providerKey -> key.substringAfter("$providerKey:", "").takeIf(String::isNotBlank) }
        ?: key.takeIf { it.startsWith("tt") || it.startsWith("kitsu") || it.startsWith("tmdb:") }
}

data class HomeSection(val title: String, val items: List<MediaRef>)
data class MediaPage(val items: List<MediaRef>, val page: Int, val totalPages: Int)

data class MeasuredAudioTrack(
    val language: String? = null,
    val channelCount: Int = 0,
    val codec: String? = null,
    val atmos: Boolean = false,
)

data class SourceTrackScan(
    val hasVideoTrack: Boolean,
    val videoDecoded: Boolean = false,
    /** True when Media3's supported-track inventory was inspected; false for frame-only reports. */
    val tracksInspected: Boolean = false,
    /** Media3's runtime seekability report for this source, if it was probed. */
    val seekable: Boolean? = null,
    /** Decoded output dimensions, or a best-track fallback when no frame was decoded. */
    val width: Int = 0,
    val height: Int = 0,
    /** Largest dimensions reported in Media3's supported source tracks (may exceed the decoded frame). */
    val trackWidth: Int = 0,
    val trackHeight: Int = 0,
    val videoCodec: String? = null,
    val hdr: String? = null,
    val dolbyVision: Boolean = false,
    val stereo3D: String? = null,
    val audioTracks: List<MeasuredAudioTrack> = emptyList(),
) {
    val pixelCount: Long get() = if (videoDecoded) width.toLong() * height.toLong() else 0L
    val trackPixelCount: Long get() = trackWidth.toLong() * trackHeight.toLong()
}

data class StreamChoice(
    val providerKey: String,
    val providerName: String,
    val stream: AddonStream,
    val mediaId: String,
    val type: String,
) {
    val playableUrl: String? get() = stream.url?.trim()?.toHttpUrlOrNull()
        ?.takeIf { it.scheme in setOf("https", "http") && it.host.isNotBlank() && it.username.isEmpty() && it.password.isEmpty() }
        ?.toString()
    val torrentInfoHash: String? get() = stream.infoHash?.trim()?.takeIf { it.matches(Regex("(?i)([0-9a-f]{40}|[a-z2-7]{32})")) }
        ?: stream.url?.takeIf { it.startsWith("magnet:", true) }
            ?.let { Regex("(?i)(?:\\?|&)xt=urn:btih:([0-9a-f]{40}|[a-z2-7]{32})").find(it)?.groupValues?.getOrNull(1) }
    val torrentTrackers: List<String> get() {
        val magnetTrackers = stream.url?.takeIf { it.startsWith("magnet:", true) }
            ?.substringAfter('?', "")?.split('&')?.mapNotNull { pair ->
                if (pair.substringBefore('=').equals("tr", true)) runCatching {
                    java.net.URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name())
                }.getOrNull() else null
            }.orEmpty()
        return (stream.sources + magnetTrackers).distinct()
    }
    val torrentPlayable: Boolean get() = torrentInfoHash != null
    val isNativeEmbed: Boolean get() = (providerKey.startsWith("flixvision-fvstream") || providerKey == ImdbSuEmbedProvider.PROVIDER_KEY) &&
        runCatching { stream.behaviorHints?.get("mihubxNativeEmbed")?.asBoolean == true }.getOrDefault(false)
    val isImdbSuEmbed: Boolean get() = providerKey == ImdbSuEmbedProvider.PROVIDER_KEY && isNativeEmbed
    val isPlayable: Boolean get() = playableUrl != null || torrentPlayable || isNativeEmbed
    /** Stable in-memory source identifier; never persist the raw URL. */
    val sourceKey: String get() = "$providerKey:${torrentInfoHash ?: playableUrl ?: stream.url.orEmpty()}"
    val transportDescription: String get() = when {
        isNativeEmbed -> "Embedded provider web player · Media3 tracks unavailable"
        playableUrl?.startsWith("https://", true) == true -> "Direct HTTPS · Media3 candidate"
        playableUrl?.startsWith("http://", true) == true -> "Direct HTTP · unencrypted connection"
        torrentPlayable -> "Torrent/P2P · built-in engine; connects to peers"
        !stream.infoHash.isNullOrBlank() -> "Torrent/P2P · invalid infoHash"
        stream.url?.startsWith("http://", ignoreCase = true) == true -> "HTTP URL is malformed or contains unsupported credentials"
        else -> "Unsupported stream format"
    }
    val advisoryRank: StreamAdvisoryRank get() = StreamAdvisoryRanker.rank(stream, providerName)
    val label: String get() = stream.name?.takeIf(String::isNotBlank)
        ?: stream.title?.lineSequence()?.firstOrNull()?.take(120)
        ?: providerName
}

data class UiProvider(
    val key: String,
    val name: String,
    val version: String,
    val description: String?,
    val resources: List<String>,
    val enabled: Boolean,
    val status: String,
    val validatedAt: Long,
    val configureUrl: String?,
    val manifestUrl: String,
    val configFields: List<ManifestConfigField> = emptyList(),
    val configurable: Boolean = false,
    val configurationRequired: Boolean = false,
)

data class GenreFilter(val id: Int, val name: String)

data class ProviderEndpointCheck(val providerName: String, val result: String, val success: Boolean, val actionUrl: String? = null)

data class DetailState(
    val item: MediaRef,
    val details: TmdbDetails? = null,
    val streams: List<StreamChoice> = emptyList(),
    val sourceTrackScans: Map<String, SourceTrackScan> = emptyMap(),
    val sourceScanStatus: String? = null,
    val endpointChecks: List<ProviderEndpointCheck> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val selectedSeason: Int = 1,
    val selectedEpisode: Int = 1,
    val availableSeasons: List<Int> = emptyList(),
)

data class BrowsePageState(
    val items: List<MediaRef> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
    val loading: Boolean = false,
    val error: String? = null,
    val genreId: Int? = null,
    val year: Int? = null,
)

fun TmdbTitle.toMediaRef(): MediaRef = MediaRef(
    key = "${mediaType}:$id",
    title = displayTitle,
    originalTitle = originalTitle ?: originalName,
    mediaType = mediaType,
    overview = overview,
    posterUrl = posterUrl,
    backdropUrl = backdropUrl,
    year = year,
    rating = rating,
    tmdbId = id,
    imdbId = null,
    genres = genreIds.map { it.toString() },
)

fun TmdbDetails.toMediaRef(): MediaRef = MediaRef(
    key = "${mediaType}:$id",
    title = displayTitle,
    originalTitle = originalTitle ?: originalName,
    mediaType = mediaType,
    overview = overview,
    posterUrl = posterUrl,
    backdropUrl = backdropUrl,
    year = year,
    rating = rating,
    tmdbId = id,
    imdbId = imdb,
    genres = genres.map { it.name },
)

fun JsonObject.toMediaRef(providerKey: String): MediaRef? {
    val contentId = get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
    val declaredType = get("type")?.asString ?: "movie"
    val type = if (declaredType == "series") "tv" else declaredType
    val name = get("name")?.asString ?: get("title")?.asString ?: return null
    val poster = get("poster")?.asString?.takeIf(String::isNotBlank)
    val backdrop = get("background")?.asString?.takeIf(String::isNotBlank)
    val description = get("description")?.asString
    val release = get("releaseInfo")?.asString
    val rating = get("imdbRating")?.asString?.toDoubleOrNull()
    val tmdb = contentId.removePrefix("tmdb:").toLongOrNull()
    val genres = getAsJsonArray("genres")?.mapNotNull { runCatching { it.asString }.getOrNull() }.orEmpty()
    return MediaRef(
        key = "$providerKey:$contentId",
        title = name,
        mediaType = type,
        overview = description,
        posterUrl = poster,
        backdropUrl = backdrop,
        year = release?.take(4),
        rating = rating,
        ratingSource = "Add-on",
        tmdbId = tmdb,
        imdbId = contentId.takeIf { it.startsWith("tt") },
        genres = genres,
        providerId = providerKey,
    )
}

fun MediaRef.libraryKey(): String {
    val stableId = tmdbId?.takeIf { it > 0 }?.toString() ?: imdbId
    if (stableId != null) return "$mediaType:$stableId"
    return key.takeIf { it.startsWith("$mediaType:") } ?: "$mediaType:$key"
}

fun mergeMedia(items: List<MediaRef>): List<MediaRef> {
    val grouped = linkedMapOf<String, MediaRef>()
    items.forEach { item ->
        val normalized = item.title.lowercase().filter(Char::isLetterOrDigit)
        val identity = item.imdbId ?: "${item.mediaType}:${normalized}:${item.year.orEmpty()}"
        val existing = grouped[identity]
        if (existing == null) grouped[identity] = item
        else grouped[identity] = existing.copy(
            originalTitle = existing.originalTitle ?: item.originalTitle,
            overview = existing.overview?.takeIf(String::isNotBlank) ?: item.overview,
            posterUrl = existing.posterUrl ?: item.posterUrl,
            backdropUrl = existing.backdropUrl ?: item.backdropUrl,
            rating = existing.rating ?: item.rating,
            genres = (existing.genres + item.genres).distinct(),
            imdbId = existing.imdbId ?: item.imdbId,
            tmdbId = existing.tmdbId ?: item.tmdbId,
        )
    }
    return grouped.values.toList()
}
