package com.mihubx.app.data

import com.google.gson.annotations.SerializedName
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

private const val IMAGE_BASE = "https://image.tmdb.org/t/p/"

data class TmdbPage<T>(
    val page: Int = 1,
    val results: List<T> = emptyList(),
    @SerializedName("total_pages") val totalPages: Int = 1,
    @SerializedName("total_results") val totalResults: Int = 0,
)

data class TmdbTitle(
    val id: Long,
    val title: String? = null,
    @SerializedName("name") val seriesName: String? = null,
    @SerializedName("original_title") val originalTitle: String? = null,
    @SerializedName("original_name") val originalName: String? = null,
    val overview: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("release_date") val releaseDate: String? = null,
    @SerializedName("first_air_date") val firstAirDate: String? = null,
    @SerializedName("vote_average") val rating: Double? = null,
    @SerializedName("vote_count") val voteCount: Int? = null,
    @SerializedName("genre_ids") val genreIds: List<Int> = emptyList(),
    val adult: Boolean = false,
    val media_type: String? = null,
) {
    val displayTitle: String get() = title ?: seriesName ?: originalTitle ?: originalName ?: "Untitled"
    val mediaType: String get() = media_type ?: if (seriesName != null || firstAirDate != null) "tv" else "movie"
    val year: String? get() = (releaseDate ?: firstAirDate)?.take(4)
    val posterUrl: String? get() = posterPath?.let { IMAGE_BASE + "w500" + it }
    val backdropUrl: String? get() = backdropPath?.let { IMAGE_BASE + "w1280" + it }
}

data class TmdbGenre(val id: Int, val name: String)
data class TmdbGenreList(val genres: List<TmdbGenre> = emptyList())

data class TmdbCast(
    val id: Long,
    val name: String,
    val character: String? = null,
    @SerializedName("profile_path") val profilePath: String? = null,
) {
    val profileUrl: String? get() = profilePath?.let { IMAGE_BASE + "w185" + it }
}

data class TmdbCrew(
    val id: Long,
    val name: String,
    val job: String? = null,
    val department: String? = null,
)

data class TmdbCredits(val cast: List<TmdbCast> = emptyList(), val crew: List<TmdbCrew> = emptyList())

data class TmdbSeason(
    val id: Long,
    @SerializedName("season_number") val seasonNumber: Int,
    val name: String? = null,
    @SerializedName("episode_count") val episodeCount: Int? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
)

data class TmdbEpisode(
    val id: Long,
    @SerializedName("episode_number") val episodeNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerializedName("still_path") val stillPath: String? = null,
    val seasonNumber: Int = 1,
    val imageUrl: String? = null,
)

data class TmdbEpisodePage(val episodes: List<TmdbEpisode> = emptyList())

data class TmdbDetails(
    val id: Long,
    val title: String? = null,
    @SerializedName("name") val seriesName: String? = null,
    @SerializedName("original_title") val originalTitle: String? = null,
    @SerializedName("original_name") val originalName: String? = null,
    val overview: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("release_date") val releaseDate: String? = null,
    @SerializedName("first_air_date") val firstAirDate: String? = null,
    @SerializedName("vote_average") val rating: Double? = null,
    @SerializedName("vote_count") val voteCount: Int? = null,
    val genres: List<TmdbGenre> = emptyList(),
    val runtime: Int? = null,
    @SerializedName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
    val seasons: List<TmdbSeason> = emptyList(),
    val credits: TmdbCredits? = null,
    @SerializedName("imdb_id") val imdbId: String? = null,
    @SerializedName("external_ids") val externalIds: Map<String, String?>? = null,
) {
    val displayTitle: String get() = title ?: seriesName ?: originalTitle ?: originalName ?: "Untitled"
    val mediaType: String get() = if (seriesName != null || firstAirDate != null) "tv" else "movie"
    val year: String? get() = (releaseDate ?: firstAirDate)?.take(4)
    val posterUrl: String? get() = posterPath?.let { IMAGE_BASE + "w500" + it }
    val backdropUrl: String? get() = backdropPath?.let { IMAGE_BASE + "w1280" + it }
    val imdb: String? get() = imdbId ?: externalIds?.get("imdb_id")
}

interface TmdbApi {
    @GET("trending/movie/week") suspend fun trendingMovies(@Query("language") language: String = "en-US"): TmdbPage<TmdbTitle>
    @GET("trending/tv/week") suspend fun trendingSeries(@Query("language") language: String = "en-US"): TmdbPage<TmdbTitle>
    @GET("search/movie") suspend fun searchMovies(@Query("query") query: String, @Query("page") page: Int = 1, @Query("include_adult") includeAdult: Boolean = false, @Query("year") year: Int? = null): TmdbPage<TmdbTitle>
    @GET("search/tv") suspend fun searchSeries(@Query("query") query: String, @Query("page") page: Int = 1, @Query("first_air_date_year") year: Int? = null): TmdbPage<TmdbTitle>
    @GET("discover/movie") suspend fun discoverMovies(@Query("page") page: Int = 1, @Query("with_genres") genreId: Int? = null, @Query("primary_release_year") year: Int? = null): TmdbPage<TmdbTitle>
    @GET("discover/tv") suspend fun discoverSeries(@Query("page") page: Int = 1, @Query("with_genres") genreId: Int? = null, @Query("first_air_date_year") year: Int? = null): TmdbPage<TmdbTitle>
    @GET("genre/movie/list") suspend fun movieGenres(): TmdbGenreList
    @GET("genre/tv/list") suspend fun tvGenres(): TmdbGenreList
    @GET("tv/{id}/season/{season}") suspend fun seasonEpisodes(@Path("id") id: Long, @Path("season") season: Int): TmdbEpisodePage
    @GET("movie/{id}") suspend fun movieDetails(@Path("id") id: Long, @Query("append_to_response") append: String = "credits,external_ids"): TmdbDetails
    @GET("tv/{id}") suspend fun seriesDetails(@Path("id") id: Long, @Query("append_to_response") append: String = "credits,external_ids"): TmdbDetails
}
