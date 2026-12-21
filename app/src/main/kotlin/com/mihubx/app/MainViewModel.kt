package com.mihubx.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mihubx.app.data.AppGraph
import com.mihubx.app.data.BrowsePageState
import com.mihubx.app.data.DetailState
import com.mihubx.app.data.GenreFilter
import com.mihubx.app.data.HomeSection
import com.mihubx.app.data.LibraryEntity
import com.mihubx.app.data.MediaRef
import com.mihubx.app.data.ProviderPreset
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.TmdbDetails
import com.mihubx.app.data.TmdbTitle
import com.mihubx.app.data.UiProvider
import com.mihubx.app.data.mergeMedia
import com.mihubx.app.data.libraryKey
import com.mihubx.app.data.toMediaRef
import com.mihubx.app.data.toProviderRecord
import com.mihubx.protocol.AddonSubtitle
import com.mihubx.protocol.ManifestParseResult
import com.mihubx.protocol.ManifestParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed class MainTab(val label: String, val icon: String) {
    data object Home : MainTab("Home", "⌂")
    data object Movies : MainTab("Movies", "▣")
    data object Series : MainTab("Series", "▤")
    data object Discover : MainTab("Discover", "⌕")
    data object Search : MainTab("Search", "⌘")
    data object Library : MainTab("Library", "♡")
    data object Addons : MainTab("Add-ons", "◈")
    data object Settings : MainTab("Settings", "⚙")
}

data class AppUiState(
    val tab: MainTab = MainTab.Home,
    val homeSections: List<HomeSection> = emptyList(),
    val homeLoading: Boolean = false,
    val homeError: String? = null,
    val providers: List<UiProvider> = emptyList(),
    val library: List<MediaRef> = emptyList(),
    val tmdbConfigured: Boolean = false,
    val tmdbTokenDraft: String = "",
    val tmdbStatus: String = "Add a TMDB Read Access Token in Settings to enable live catalogs and search.",
    val providerUrlDraft: String = "",
    val configureUrlDraft: String = "",
    val providerBusy: Boolean = false,
    val providerMessage: String? = null,
    val browse: BrowsePageState = BrowsePageState(),
    val genres: List<GenreFilter> = emptyList(),
    val genresForType: String = "",
    val genreIndex: Int = -1,
    val yearFilter: String = "",
    val searchDraft: String = "",
    val searchMode: String = "all",
    val searchResults: BrowsePageState = BrowsePageState(),
    val searchBusy: Boolean = false,
    val details: DetailState? = null,
    val episodeRows: List<com.mihubx.app.data.TmdbEpisode> = emptyList(),
    val playerUrl: String? = null,
    val playerTitle: String = "",
    val playerSubtitles: List<AddonSubtitle> = emptyList(),
    val toast: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = (application as MiHubXApplication).graph
    private val _state = MutableStateFlow(AppUiState(tmdbConfigured = !graph.secureStore.getTmdbToken().isNullOrBlank()))
    val state: StateFlow<AppUiState> = _state.asStateFlow()
    private var playbackCandidates: List<StreamChoice> = emptyList()
    private var playbackCandidateIndex = -1
    private var playbackAttemptId = 0L

    init {
        viewModelScope.launch {
            graph.database.addons().observeAll().collect { entities ->
                val providers = entities.mapNotNull { entity ->
                    val record = entity.toProviderRecord(graph.secureStore) ?: return@mapNotNull null
                    UiProvider(
                        key = entity.providerKey,
                        name = entity.name,
                        version = entity.version,
                        description = entity.description,
                        resources = record.manifest.resources.map { it.name },
                        enabled = entity.enabled,
                        status = entity.status,
                        validatedAt = entity.validatedAt,
                        configureUrl = record.configureUrl,
                        manifestUrl = record.manifestUrl.toHttpUrlOrNull()?.host ?: "Saved provider",
                    )
                }
                _state.update { it.copy(providers = providers) }
                if (_state.value.tab == MainTab.Home) loadProviderCatalogs()
            }
        }
        viewModelScope.launch {
            graph.database.library().observeAll().collect { entries ->
                _state.update { s -> s.copy(library = entries.map { it.toMediaRef() }) }
            }
        }
        if (_state.value.tmdbConfigured) loadHome()
    }

    fun navigate(tab: MainTab) {
        _state.update { it.copy(tab = tab, toast = null) }
        when (tab) {
            MainTab.Home -> { loadHome(); loadProviderCatalogs() }
            MainTab.Movies -> loadBrowse("movie")
            MainTab.Series -> loadBrowse("tv")
            MainTab.Discover -> loadBrowse("movie")
            MainTab.Search -> Unit
            MainTab.Library -> Unit
            MainTab.Addons -> Unit
            MainTab.Settings -> Unit
        }
    }

    fun setTmdbTokenDraft(value: String) = _state.update { it.copy(tmdbTokenDraft = value) }

    fun saveTmdbToken() {
        val token = _state.value.tmdbTokenDraft.trim()
        if (token.isBlank()) {
            _state.update { it.copy(tmdbStatus = "Paste your TMDB Read Access Token first.") }
            return
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { graph.secureStore.setTmdbToken(token) } }
                .onSuccess {
                    _state.update { it.copy(tmdbConfigured = true, tmdbTokenDraft = "", tmdbStatus = "Token saved encrypted on this device.") }
                    loadHome()
                    loadBrowse("movie")
                }
                .onFailure { error -> _state.update { it.copy(tmdbStatus = "Could not securely save token: ${error.message}") } }
        }
    }

    fun clearTmdbToken() {
        viewModelScope.launch(Dispatchers.IO) {
            graph.secureStore.setTmdbToken("")
            _state.update { it.copy(tmdbConfigured = false, tmdbStatus = "TMDB token removed.", homeSections = emptyList(), searchResults = BrowsePageState()) }
        }
    }

    fun loadHome() {
        if (!graph.secureStore.getTmdbToken().isNullOrBlank()) {
            _state.update { it.copy(homeLoading = true, homeError = null) }
            viewModelScope.launch {
                runCatching { graph.tmdbRepository.homeRows() }
                    .onSuccess { sections ->
                        _state.update { it.copy(homeSections = sections.map { (title, items) -> HomeSection(title, items.map(TmdbTitle::toMediaRef)) }, homeLoading = false, homeError = null) }
                        loadProviderCatalogs()
                    }
                    .onFailure { error -> _state.update { it.copy(homeLoading = false, homeError = error.message?.take(180) ?: "TMDB request failed") } }
            }
        } else loadProviderCatalogs()
    }

    private fun loadProviderCatalogs() {
        viewModelScope.launch {
            val enabled = graph.database.addons().enabled()
            val sections = supervisorScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<HomeSection?>>()
                enabled.forEach { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest
                    manifest?.catalogs?.forEach { catalog ->
                        jobs += async {
                            runCatching { graph.addonRepository.getCatalog(entity, catalog.type, catalog.id) }
                                .getOrNull()?.mapNotNull { it.toMediaRef(entity.providerKey) }
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { HomeSection("${entity.name} · ${catalog.name}", it) }
                        }
                    }
                }
                jobs.awaitAll().filterNotNull()
            }
            if (sections.isNotEmpty()) {
                val aggregate = HomeSection("From your add-ons", mergeMedia(sections.flatMap { it.items }))
                _state.update { current ->
                    val tmdb = current.homeSections.filter { it.title.startsWith("Trending") }
                    current.copy(homeSections = mergeSections(tmdb + listOf(aggregate) + sections))
                }
            }
        }
    }

    fun loadBrowse(type: String, page: Int = 1, append: Boolean = false) {
        if (!graph.secureStore.getTmdbToken().isNullOrBlank()) {
            if (_state.value.genresForType != type) _state.update { it.copy(genres = emptyList(), genresForType = "", genreIndex = -1) }
            val current = _state.value
            _state.update { it.copy(browse = it.browse.copy(loading = true, error = null)) }
            viewModelScope.launch {
                runCatching {
                    val genre = current.genres.getOrNull(current.genreIndex)?.id
                    val year = current.yearFilter.toIntOrNull()?.takeIf { it in 1870..2100 }
                    graph.tmdbRepository.discoverPage(type, page, genre, year)
                }.onSuccess { result ->
                    _state.update { state ->
                        val combined = if (append) mergeMedia(state.browse.items + result.items) else result.items
                        state.copy(browse = BrowsePageState(combined, result.page, result.totalPages, false, null, state.genres.getOrNull(state.genreIndex)?.id, state.yearFilter.toIntOrNull()))
                    }
                }.onFailure { error -> _state.update { it.copy(browse = it.browse.copy(loading = false, error = error.message?.take(160) ?: "Catalog request failed")) } }
                if (_state.value.genresForType != type) loadGenres(type)
            }
        } else {
            _state.update { it.copy(browse = it.browse.copy(loading = false, error = "Add a TMDB Read Access Token in Settings to load live catalogs.")) }
        }
    }

    private fun loadGenres(type: String) {
        if (!graph.secureStore.getTmdbToken().isNullOrBlank()) viewModelScope.launch {
            runCatching { graph.tmdbRepository.genres(type) }.onSuccess { genres ->
                _state.update { it.copy(genres = listOf(GenreFilter(-1, "All genres")) + genres.map { GenreFilter(it.id, it.name) }, genresForType = type, genreIndex = -1) }
            }
        }
    }

    fun nextBrowsePage(type: String) {
        val current = _state.value.browse
        if (!current.loading && current.page < current.totalPages) loadBrowse(type, current.page + 1, append = true)
    }

    fun rotateGenre(type: String) {
        val next = if (_state.value.genres.isEmpty()) -1 else (_state.value.genreIndex + 1) % _state.value.genres.size
        _state.update { it.copy(genreIndex = next) }
        loadBrowse(type)
    }

    fun setYearFilter(value: String) = _state.update { it.copy(yearFilter = value.filter(Char::isDigit).take(4)) }

    fun runSearch(page: Int = 1, append: Boolean = false) {
        val s = _state.value
        if (s.searchDraft.isBlank()) return
        if (!graph.secureStore.getTmdbToken().isNullOrBlank()) {
            _state.update { it.copy(searchBusy = true, searchResults = it.searchResults.copy(error = null)) }
            viewModelScope.launch {
                runCatching { graph.tmdbRepository.searchPage(s.searchDraft, s.searchMode, page) }
                    .onSuccess { result ->
                        _state.update { state ->
                            val items = if (append) mergeMedia(state.searchResults.items + result.items) else result.items
                            state.copy(searchBusy = false, searchResults = BrowsePageState(items, result.page, result.totalPages, false))
                        }
                    }
                    .onFailure { error -> _state.update { it.copy(searchBusy = false, searchResults = it.searchResults.copy(error = error.message?.take(160) ?: "Search failed")) } }
            }
        } else _state.update { it.copy(searchResults = BrowsePageState(error = "Add a TMDB Read Access Token in Settings to search.")) }
    }

    fun setSearchDraft(value: String) = _state.update { it.copy(searchDraft = value) }
    fun setSearchMode(value: String) = _state.update { it.copy(searchMode = value) }
    fun nextSearchPage() {
        val page = _state.value.searchResults
        if (!page.loading && page.page < page.totalPages) runSearch(page.page + 1, true)
    }

    fun openDetails(item: MediaRef) {
        _state.update { it.copy(details = DetailState(item), episodeRows = emptyList()) }
        viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            var details: TmdbDetails? = null
            if (item.tmdbId != null && !graph.secureStore.getTmdbToken().isNullOrBlank()) {
                runCatching { graph.tmdbRepository.details(item) }.onSuccess { details = it }
            }
            if (details == null && item.providerId != null) {
                val entity = providers.firstOrNull { it.providerKey == item.providerId }
                val id = item.imdbId ?: item.contentId
                if (entity != null && id != null) {
                    runCatching { graph.addonRepository.getMeta(entity, stremioType(item.mediaType), id) }.getOrNull()?.let { meta ->
                        val title = meta.get("name")?.asString ?: item.title
                        _state.update { state -> state.copy(details = state.details?.copy(item = item.copy(title = title, overview = meta.get("description")?.asString ?: item.overview), loading = true)) }
                    }
                }
            }
            val enriched = details?.toMediaRef() ?: item
            _state.update { it.copy(details = DetailState(enriched, details, loading = true)) }
            if (details != null && details?.seasons?.isNotEmpty() == true) loadEpisodes(details!!.id, details!!.seasons.first().seasonNumber)
            loadStreams(enriched, details, 1, 1)
        }
    }

    private suspend fun loadEpisodes(tmdbId: Long, season: Int) {
        runCatching { graph.tmdbRepository.episodes(tmdbId, season) }.onSuccess { episodes ->
            _state.update { current -> current.copy(episodeRows = episodes) }
        }
    }

    fun selectSeason(season: Int) {
        val detail = _state.value.details ?: return
        _state.update { it.copy(details = detail.copy(selectedSeason = season, selectedEpisode = 1), episodeRows = emptyList()) }
        detail.details?.let { tmdb -> viewModelScope.launch { loadEpisodes(tmdb.id, season) } }
        loadStreams(detail.item, detail.details, season, 1)
    }

    fun selectEpisode(episode: Int) {
        val detail = _state.value.details ?: return
        _state.update { it.copy(details = detail.copy(selectedEpisode = episode)) }
        loadStreams(detail.item, detail.details, detail.selectedSeason, episode)
    }

    private fun loadStreams(item: MediaRef, details: TmdbDetails?, season: Int, episode: Int, autoPlay: Boolean = false) {
        _state.update { it.copy(details = it.details?.copy(loading = true, error = null, streams = emptyList())) }
        viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            val base = details?.imdb ?: item.imdbId ?: item.tmdbId?.let { "tmdb:$it" }
                ?: item.key.substringAfterLast(':').takeIf(String::isNotBlank)
            val protocolType = stremioType(item.mediaType)
            val id = base?.let { if (item.mediaType == "tv") "$it:$season:$episode" else it }
            val compatible = if (id == null) emptyList() else providers.mapNotNull { entity ->
                val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
                if (!manifest.supports("stream", protocolType, id)) return@mapNotNull null
                entity
            }
            val outcomes = supervisorScope {
                compatible.map { entity -> async {
                    entity to runCatching { graph.addonRepository.getStreams(entity, protocolType, id!!) }
                } }.awaitAll()
            }
            val returned = outcomes.flatMap { (entity, result) -> result.getOrDefault(emptyList()).map { StreamChoice(entity.providerKey, entity.name, it, id!!, protocolType) } }
            val unique = returned.distinctBy { it.playableUrl ?: "${it.providerKey}:${it.stream.infoHash}" }
                .sortedWith(compareByDescending<StreamChoice> { it.advisoryRank })
            val failures = outcomes.count { it.second.isFailure }
            val playable = unique.count { it.playableUrl != null }
            val diagnostic = when {
                providers.isEmpty() -> "No add-ons are enabled. Install and enable a provider that advertises the stream resource."
                id == null -> "No usable content ID is available for stream lookup. Add an IMDb ID or select an item with a supported provider ID."
                compatible.isEmpty() -> "${providers.size} enabled add-on(s), but none advertises stream support for $protocolType IDs like ${id.take(40)}. Cinemeta is metadata/catalog only; add a compatible stream provider."
                failures == compatible.size -> "All $failures compatible provider request(s) failed. Check provider configuration, network access, and manifest status, then refresh."
                failures > 0 && unique.isEmpty() -> "$failures of ${compatible.size} compatible provider request(s) failed; the others returned no streams. Check provider status/configuration."
                unique.isEmpty() -> "${compatible.size} compatible provider(s) responded with no stream results for this title/episode."
                playable == 0 -> "${unique.size} stream result(s) were returned, but none is a supported direct HTTP(S) source. Torrent-only results are not playable in this MVP."
                else -> null
            }
            _state.update { state -> state.copy(details = state.details?.copy(streams = unique, loading = false, error = diagnostic)) }
            if (autoPlay) {
                val nextChoice = unique.firstOrNull { it.playableUrl != null }
                if (nextChoice != null) play(nextChoice)
                else _state.update { it.copy(toast = "No direct HTTPS stream was returned for the next episode.") }
            }
        }
    }

    fun play(choice: StreamChoice) {
        if (choice.playableUrl == null) {
            _state.update { it.copy(toast = "This result is not a direct HTTPS source supported by the player.") }
            return
        }
        val ranked = _state.value.details?.streams.orEmpty()
            .filter { it.playableUrl != null }
            .sortedWith(compareByDescending<StreamChoice> { it.advisoryRank })
        playbackCandidates = listOf(choice) + ranked.filter { it.playableUrl != choice.playableUrl }
        playbackCandidateIndex = 0
        playbackAttemptId++
        openPlaybackCandidate(choice, playbackAttemptId)
    }

    /** Called for an actual Media3 error or a source that remains buffering too long. */
    fun playbackFailed(failedUrl: String, reason: String) {
        if (_state.value.playerUrl != failedUrl) return
        val nextIndex = playbackCandidateIndex + 1
        val next = playbackCandidates.getOrNull(nextIndex)
        if (next == null) {
            val attempted = playbackCandidates.size
            playbackCandidates = emptyList()
            playbackCandidateIndex = -1
            _state.update { it.copy(playerUrl = null, playerSubtitles = emptyList(), toast = "All $attempted ranked direct source(s) failed to open. Last issue: ${reason.take(100)}") }
            return
        }
        playbackCandidateIndex = nextIndex
        _state.update { it.copy(toast = "Source did not open; trying ${next.providerName} next…") }
        openPlaybackCandidate(next, playbackAttemptId)
    }

    private fun openPlaybackCandidate(choice: StreamChoice, attemptId: Long) {
        val url = choice.playableUrl ?: return
        _state.update { it.copy(playerUrl = url, playerTitle = choice.label, playerSubtitles = choice.stream.subtitles, toast = "Opening ${choice.providerName} source…") }
        viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            val externalSubs = supervisorScope {
                providers.mapNotNull { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
                    if (!manifest.supports("subtitles", choice.type, choice.mediaId)) return@mapNotNull null
                    async<List<AddonSubtitle>> { runCatching { graph.addonRepository.getSubtitles(entity, choice.type, choice.mediaId) }.getOrDefault(emptyList()) }
                }.awaitAll().flatten()
            }
            if (attemptId == playbackAttemptId && _state.value.playerUrl == url) {
                _state.update { it.copy(playerSubtitles = (choice.stream.subtitles + externalSubs).distinctBy(AddonSubtitle::url), toast = null) }
            }
        }
    }

    fun playNextEpisode() {
        val current = _state.value
        val detail = current.details ?: return
        if (detail.item.mediaType != "tv") return
        val nextEpisode = current.episodeRows.sortedBy { it.episodeNumber }
            .firstOrNull { it.episodeNumber > detail.selectedEpisode }
        if (nextEpisode != null) {
            _state.update { it.copy(playerUrl = null, playerSubtitles = emptyList(), details = detail.copy(selectedEpisode = nextEpisode.episodeNumber, streams = emptyList(), loading = true, error = null)) }
            loadStreams(detail.item, detail.details, detail.selectedSeason, nextEpisode.episodeNumber, autoPlay = true)
            return
        }
        val nextSeason = detail.details?.seasons?.firstOrNull { it.seasonNumber > detail.selectedSeason }
        if (nextSeason != null) {
            _state.update { it.copy(playerUrl = null, playerSubtitles = emptyList(), details = detail.copy(selectedSeason = nextSeason.seasonNumber, selectedEpisode = 1, streams = emptyList(), loading = true, error = null), episodeRows = emptyList()) }
            viewModelScope.launch {
                detail.details?.let { metadata ->
                    loadEpisodes(metadata.id, nextSeason.seasonNumber)
                    loadStreams(detail.item, metadata, nextSeason.seasonNumber, 1, autoPlay = true)
                }
            }
        } else {
            _state.update { it.copy(toast = "No next episode is listed for this series.") }
        }
    }

    fun closePlayer() = _state.update { it.copy(playerUrl = null, playerSubtitles = emptyList()) }
    fun closeDetails() = _state.update { it.copy(details = null, episodeRows = emptyList()) }

    fun toggleLibrary(item: MediaRef) {
        viewModelScope.launch(Dispatchers.IO) {
            val key = item.libraryKey()
            val dao = graph.database.library()
            if (dao.find(key) != null) dao.remove(key) else dao.upsert(item.toLibraryEntity(key))
        }
    }

    fun isSaved(item: MediaRef): Boolean = _state.value.library.any { it.key == item.libraryKey() }

    fun setProviderUrlDraft(value: String) = _state.update { it.copy(providerUrlDraft = value) }
    fun setConfigureUrlDraft(value: String) = _state.update { it.copy(configureUrlDraft = value) }

    fun installProvider() {
        val url = _state.value.providerUrlDraft
        val configure = _state.value.configureUrlDraft
        if (url.isBlank()) { _state.update { it.copy(providerMessage = "Paste the add-on manifest URL.") }; return }
        _state.update { it.copy(providerBusy = true, providerMessage = "Validating manifest…") }
        viewModelScope.launch {
            graph.addonRepository.validateAndInstall(url, configure)
                .onSuccess { record ->
                    _state.update { it.copy(providerBusy = false, providerMessage = "${record.manifest.name} installed · ${record.manifest.resources.joinToString { r -> r.name }}", providerUrlDraft = "", configureUrlDraft = "") }
                    loadProviderCatalogs()
                }
                .onFailure { error -> _state.update { it.copy(providerBusy = false, providerMessage = error.message?.take(180) ?: "Could not validate manifest") } }
        }
    }

    fun installPreset(preset: ProviderPreset) {
        _state.update { it.copy(providerBusy = true, providerMessage = "Validating ${preset.name} manifest…") }
        viewModelScope.launch {
            graph.addonRepository.validateAndInstall(preset.manifestUrl, preset.configureUrl)
                .onSuccess { record -> _state.update { it.copy(providerBusy = false, providerMessage = "${record.manifest.name} installed and ready.") } }
                .onFailure { error -> _state.update { it.copy(providerBusy = false, providerMessage = "${preset.name}: ${error.message?.take(150) ?: "unavailable"}") } }
        }
    }

    fun toggleProvider(provider: UiProvider, enabled: Boolean) = viewModelScope.launch {
        graph.addonRepository.setEnabled(provider.key, enabled)
        _state.update { it.copy(providerMessage = "${provider.name} ${if (enabled) "enabled" else "disabled"}.") }
    }

    fun removeProvider(provider: UiProvider) = viewModelScope.launch {
        graph.addonRepository.remove(provider.key)
        _state.update { it.copy(providerMessage = "${provider.name} removed.") }
    }

    fun refreshProvider(provider: UiProvider) = viewModelScope.launch {
        val entity = graph.database.addons().find(provider.key) ?: return@launch
        _state.update { it.copy(providerMessage = "Refreshing ${provider.name}…") }
        graph.addonRepository.refresh(entity)
            .onSuccess { _state.update { it.copy(providerMessage = "${provider.name} manifest refreshed.") } }
            .onFailure { error -> _state.update { it.copy(providerMessage = "${provider.name}: ${error.message?.take(150) ?: "unavailable"}") } }
    }

    fun statusMessage(message: String?) = _state.update { it.copy(toast = message) }

    private fun mergeSections(sections: List<HomeSection>): List<HomeSection> = sections.map { it.copy(items = mergeMedia(it.items)) }.filter { it.items.isNotEmpty() }

    private fun LibraryEntity.toMediaRef() = MediaRef(key, title, mediaType = mediaType, overview = overview, posterUrl = posterUrl, backdropUrl = backdropUrl, year = year, rating = rating, tmdbId = tmdbId.takeIf { it > 0 }, imdbId = imdbId)

    private fun MediaRef.toLibraryEntity(key: String) = LibraryEntity(key, tmdbId ?: -1, mediaType, title, posterUrl, backdropUrl, overview, year, rating, imdbId)
}

private fun stremioType(mediaType: String): String = if (mediaType == "tv" || mediaType == "series") "series" else "movie"
