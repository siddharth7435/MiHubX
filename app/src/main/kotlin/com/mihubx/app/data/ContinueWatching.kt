package com.mihubx.app.data

import android.content.Context
import com.google.gson.Gson

/** Local resume metadata only. Stream URLs and provider payloads are deliberately never stored. */
data class ContinueWatchingEntry(
    val progressId: String,
    val title: String,
    val mediaType: String,
    val tmdbId: Long?,
    val imdbId: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val overview: String?,
    val year: String?,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long = System.currentTimeMillis(),
    /** Safe source hints only: no raw URL or provider response is persisted. */
    val lastSourceProviderKey: String? = null,
    val lastSourceFingerprint: String? = null,
    val lastSourceQualityKey: String? = null,
    val lastAudioSourceProviderKey: String? = null,
    val lastAudioSourceFingerprint: String? = null,
) {
    fun toMediaRef() = MediaRef(
        key = "${mediaType}:${tmdbId ?: imdbId ?: progressId}",
        title = title,
        mediaType = mediaType,
        overview = overview,
        posterUrl = posterUrl,
        backdropUrl = backdropUrl,
        year = year,
        tmdbId = tmdbId,
        imdbId = imdbId,
    )
}

class ContinueWatchingStore(context: Context, private val gson: Gson = Gson()) {
    private val prefs = context.applicationContext.getSharedPreferences("mihubx_continue_watching", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<ContinueWatchingEntry> = runCatching {
        prefs.getString(KEY, null)?.let { gson.fromJson(it, Array<ContinueWatchingEntry>::class.java)?.toList() }.orEmpty()
            .filter { it.progressId.isNotBlank() && it.durationMs > 0 && it.positionMs > 0 }
            .sortedByDescending(ContinueWatchingEntry::updatedAt)
            .take(MAX_ITEMS)
    }.getOrDefault(emptyList())

    @Synchronized
    fun put(entry: ContinueWatchingEntry): List<ContinueWatchingEntry> {
        val updated = (all().filterNot { it.progressId == entry.progressId } + entry)
            .sortedByDescending(ContinueWatchingEntry::updatedAt)
            .take(MAX_ITEMS)
        prefs.edit().putString(KEY, gson.toJson(updated)).apply()
        return updated
    }

    @Synchronized
    fun remove(progressId: String): List<ContinueWatchingEntry> {
        val updated = all().filterNot { it.progressId == progressId }
        prefs.edit().putString(KEY, gson.toJson(updated)).apply()
        return updated
    }

    private companion object {
        const val KEY = "entries_json"
        const val MAX_ITEMS = 20
    }
}
