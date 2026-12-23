package com.mihubx.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mihubx.app.data.AppGraph
import com.mihubx.app.data.BrowsePageState
import com.mihubx.app.data.ContinueWatchingEntry
import com.mihubx.app.data.ContinueWatchingStore
import com.mihubx.app.data.DetailState
import com.mihubx.app.data.GenreFilter
import com.mihubx.app.data.HomeSection
import com.mihubx.app.data.LibraryEntity
import com.mihubx.app.data.MediaRef
import com.mihubx.app.data.ProviderPreset
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.SeekableSourceCache
import com.mihubx.app.data.TmdbDetails
import com.mihubx.app.data.TmdbTitle
import com.mihubx.app.data.TorrentPlayback
import com.mihubx.app.data.UiProvider
import com.mihubx.app.data.mergeMedia
import com.mihubx.app.data.libraryKey
import com.mihubx.app.data.toMediaRef
import com.mihubx.app.data.toProviderRecord
import com.mihubx.protocol.AddonSubtitle
import com.mihubx.protocol.ManifestParseResult
import com.mihubx.protocol.ManifestParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.security.MessageDigest

private data class AddonCatalogSearch(val items: List<MediaRef>, val hasMore: Boolean, val catalogCount: Int)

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
    val continueWatching: List<ContinueWatchingEntry> = emptyList(),
    val tmdbConfigured: Boolean = false,
    val tmdbTokenDraft: String = "",
    val tmdbStatus: String = "TMDB is optional; enabled add-on catalogs can provide search and browsing when their manifests support it.",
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
    val episodeLoading: Boolean = false,
    val episodeError: String? = null,
    val playerUrl: String? = null,
    val playerStream: StreamChoice? = null,
    val playerTitle: String = "",
    val playbackStatus: String? = null,
    val playbackStarting: Boolean = false,
    val playbackProgress: Float? = null,
    val failedSourceKeys: Set<String> = emptySet(),
    val playerProgressId: String = "",
    val playerResumePositionMs: Long? = null,
    val playerSubtitles: List<AddonSubtitle> = emptyList(),
    val toast: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = (application as MiHubXApplication).graph
    private val continueStore = ContinueWatchingStore(application)
    private var searchJob: Job? = null
    private var browseJob: Job? = null
    private var homeLoadJob: Job? = null
    private var providerCatalogJob: Job? = null
    private var streamScanJob: Job? = null
    private var searchRequestId = 0L
    private var browseRequestId = 0L
    private var detailsJob: Job? = null
    private var detailsRequestId = 0L
    private var episodeRequestId = 0L
    private var streamRequestId = 0L
    private var playbackRequestId = 0L
    private var seekableDownloadJob: Job? = null
    private var pendingResumeEntry: ContinueWatchingEntry? = null
    private val failedPlaybackSources = mutableSetOf<String>()
    private val _state = MutableStateFlow(
        AppUiState(
            tmdbConfigured = !graph.secureStore.getTmdbToken().isNullOrBlank(),
            continueWatching = continueStore.all(),
        ),
    )
    val state: StateFlow<AppUiState> = _state.asStateFlow()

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
            }
        }
        viewModelScope.launch {
            graph.database.library().observeAll().collect { entries ->
                _state.update { s -> s.copy(library = entries.map { it.toMediaRef() }) }
            }
        }
        if (_state.value.tmdbConfigured) loadHome()
        if (_state.value.tab == MainTab.Home) loadProviderCatalogs()
    }

    private val tabHistory = mutableListOf<MainTab>()

    fun navigate(tab: MainTab) {
        val current = _state.value.tab
        if (current != tab) tabHistory.add(current)
        showTab(tab)
    }

    fun navigateBack(): Boolean {
        val current = _state.value
        if (current.playerUrl != null) {
            closePlayer()
            return true
        }
        if (current.details != null) {
            closeDetails()
            return true
        }
        while (tabHistory.isNotEmpty()) {
            val previous = tabHistory.removeAt(tabHistory.lastIndex)
            if (previous != current.tab) {
                showTab(previous)
                return true
            }
        }
        if (current.tab != MainTab.Home) {
            showTab(MainTab.Home)
            return true
        }
        return false
    }

    private fun showTab(tab: MainTab) {
        if (_state.value.tab != tab) {
            browseJob?.cancel()
            browseRequestId++
        }
        if (tab != MainTab.Home) {
            providerCatalogJob?.cancel()
            providerCatalogJob = null
        }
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
        homeLoadJob?.cancel()
        browseJob?.cancel()
        browseRequestId++
        searchJob?.cancel()
        searchRequestId++
        viewModelScope.launch(Dispatchers.IO) {
            graph.secureStore.setTmdbToken("")
            _state.update { it.copy(tmdbConfigured = false, tmdbStatus = "TMDB token removed. Enabled add-on catalogs remain available where supported.", homeSections = emptyList(), searchResults = BrowsePageState()) }
            loadProviderCatalogs()
        }
    }

    fun loadHome() {
        if (graph.secureStore.getTmdbToken().isNullOrBlank()) return
        homeLoadJob?.cancel()
        _state.update { it.copy(homeLoading = true, homeError = null) }
        homeLoadJob = viewModelScope.launch {
            runCatchingCancellable { graph.tmdbRepository.homeRows() }
                .onSuccess { sections ->
                    _state.update { it.copy(homeSections = sections.map { (title, items) -> HomeSection(title, items.map(TmdbTitle::toMediaRef)) }, homeLoading = false, homeError = null) }
                }
                .onFailure { error -> _state.update { it.copy(homeLoading = false, homeError = error.message?.take(180) ?: "TMDB request failed") } }
        }
    }

    fun refreshHomeCatalog() {
        loadHome()
        loadProviderCatalogs()
    }

    private fun loadProviderCatalogs() {
        if (_state.value.tab != MainTab.Home) return
        providerCatalogJob?.cancel()
        providerCatalogJob = viewModelScope.launch {
            val enabled = graph.database.addons().enabled()
            val sections = supervisorScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<HomeSection?>>()
                enabled.forEach { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest
                    manifest?.catalogs?.take((40 - jobs.size).coerceAtLeast(0))?.forEach { catalog ->
                        jobs += async {
                            runCatchingCancellable { graph.addonRepository.getCatalog(entity, catalog.type, catalog.id) }
                                .getOrNull()?.asSequence()?.take(40)?.mapNotNull { it.toMediaRef(entity.providerKey) }?.toList()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { HomeSection("${entity.name} · ${catalog.name}", it) }
                        }
                    }
                }
                jobs.awaitAll().filterNotNull()
            }
            if (sections.isNotEmpty() && _state.value.tab == MainTab.Home) {
                val aggregate = HomeSection("From your add-ons", mergeMedia(sections.flatMap { it.items }))
                _state.update { current ->
                    val tmdb = current.homeSections.filter { it.title.startsWith("Trending") }
                    current.copy(homeSections = mergeSections(tmdb + listOf(aggregate) + sections))
                }
            }
        }
    }

    fun loadBrowse(type: String, page: Int = 1, append: Boolean = false) {
        browseJob?.cancel()
        val requestId = ++browseRequestId
        if (!graph.secureStore.getTmdbToken().isNullOrBlank()) {
            if (_state.value.genresForType != type) _state.update { it.copy(genres = emptyList(), genresForType = "", genreIndex = -1) }
            val current = _state.value
            _state.update { it.copy(browse = it.browse.copy(loading = true, error = null)) }
            browseJob = viewModelScope.launch {
                val result = runCatching {
                    val genre = current.genres.getOrNull(current.genreIndex)?.id
                    val year = current.yearFilter.toIntOrNull()?.takeIf { it in 1870..2100 }
                    graph.tmdbRepository.discoverPage(type, page, genre, year)
                }
                if (requestId != browseRequestId) return@launch
                result.onSuccess { resultPage ->
                    _state.update { state ->
                        val combined = if (append) mergeMedia(state.browse.items + resultPage.items) else resultPage.items
                        state.copy(browse = BrowsePageState(combined, resultPage.page, resultPage.totalPages, false, null, state.genres.getOrNull(state.genreIndex)?.id, state.yearFilter.toIntOrNull()))
                    }
                }.onFailure { error -> _state.update { it.copy(browse = it.browse.copy(loading = false, error = error.message?.take(160) ?: "Catalog request failed")) } }
                if (_state.value.genresForType != type) loadGenres(type)
            }
        } else {
            loadAddonBrowse(type, page, append, requestId)
        }
    }

    private fun loadAddonBrowse(type: String, page: Int, append: Boolean, requestId: Long) {
        _state.update { it.copy(browse = it.browse.copy(loading = true, error = null)) }
        browseJob = viewModelScope.launch {
            val enabled = graph.database.addons().enabled()
            val querySpecs = enabled.flatMap { entity ->
                val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@flatMap emptyList()
                manifest.catalogs.filter { catalog ->
                    catalog.type == stremioType(type) &&
                        manifest.supports("catalog", catalog.type) &&
                        catalog.extra.none { it.required && !it.name.equals("skip", true) } &&
                        (page == 1 || catalog.extra.any { it.name.equals("skip", true) })
                }.map { entity to it }
            }.take(40)
            val outcomes = supervisorScope {
                querySpecs.map { (entity, catalog) -> async {
                    val extra = if (catalog.extra.any { it.name.equals("skip", true) }) mapOf("skip" to ((page - 1) * 20).toString()) else emptyMap()
                    val metas = runCatchingCancellable { graph.addonRepository.getCatalog(entity, catalog.type, catalog.id, extra) }.getOrDefault(emptyList())
                    metas.take(40).mapNotNull { it.toMediaRef(entity.providerKey) } to
                        (catalog.extra.any { it.name.equals("skip", true) } && metas.size >= 20)
                } }.awaitAll()
            }
            if (requestId != browseRequestId) return@launch
            val found = outcomes.flatMap { it.first }
            val hasMore = outcomes.any { it.second }
            val old = if (append) _state.value.browse.items else emptyList()
            val items = mergeMedia(old + found)
            val error = if (querySpecs.isEmpty()) "No enabled add-on advertises a catalog for ${stremioType(type)}. Stream-only add-ons can still provide sources after opening a title." else null
            _state.update { it.copy(browse = BrowsePageState(items, page, if (hasMore) page + 1 else page, false, error)) }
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
        val query = _state.value.searchDraft.trim()
        val mode = _state.value.searchMode
        if (query.isBlank()) {
            searchJob?.cancel()
            searchRequestId++
            _state.update { it.copy(searchBusy = false, searchResults = BrowsePageState()) }
            return
        }
        searchJob?.cancel()
        val requestId = ++searchRequestId
        val hasTmdb = !graph.secureStore.getTmdbToken().isNullOrBlank()
        _state.update { current ->
            current.copy(
                searchBusy = true,
                searchResults = if (append) current.searchResults.copy(error = null) else BrowsePageState(loading = true),
            )
        }
        searchJob = viewModelScope.launch {
            val tmdbResult = if (hasTmdb) runCatchingCancellable { graph.tmdbRepository.searchPage(query, mode, page) } else null
            val addonResult = runCatchingCancellable { searchAddonCatalogs(query, mode, page) }
                .getOrElse { AddonCatalogSearch(emptyList(), false, 0) }
            if (requestId != searchRequestId) return@launch
            val tmdbPage = tmdbResult?.getOrNull()
            val tmdbTotalPages = tmdbPage?.totalPages ?: page
            val oldItems = if (append) _state.value.searchResults.items else emptyList()
            val items = mergeMedia(oldItems + tmdbPage?.items.orEmpty() + addonResult.items)
            val totalPages = maxOf(tmdbTotalPages, if (addonResult.hasMore) page + 1 else page)
            val error = when {
                !hasTmdb && addonResult.catalogCount == 0 -> "No enabled add-on advertises a searchable catalog. Add-ons that only provide streams cannot search titles."
                hasTmdb && tmdbResult?.isFailure == true && items.isEmpty() -> "TMDB search failed and no enabled add-on catalog returned results. Check your connection or provider configuration."
                else -> null
            }
            _state.update {
                it.copy(searchBusy = false, searchResults = BrowsePageState(items, page, totalPages, false, error))
            }
        }
    }

    private suspend fun searchAddonCatalogs(query: String, mode: String, page: Int): AddonCatalogSearch {
        val enabled = graph.database.addons().enabled()
        val specs = enabled.flatMap { entity ->
            val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@flatMap emptyList()
            manifest.catalogs.filter { catalog ->
                catalog.extra.any { it.name.equals("search", true) } &&
                    catalog.type in when (mode) {
                        "movie" -> setOf("movie", "other")
                        "tv" -> setOf("series", "tv", "other")
                        else -> setOf("movie", "series", "tv", "other")
                    } &&
                    manifest.supports("catalog", catalog.type) &&
                    catalog.extra.none { it.required && !it.name.equals("search", true) && !it.name.equals("skip", true) } &&
                    (page == 1 || catalog.extra.any { it.name.equals("skip", true) })
            }.map { entity to it }
        }.take(40)
        val results = supervisorScope {
            specs.map { (entity, catalog) -> async {
                val extra = buildMap {
                    put(catalog.extra.first { it.name.equals("search", true) }.name, query)
                    if (catalog.extra.any { it.name.equals("skip", true) }) put("skip", ((page - 1) * 20).toString())
                }
                val metas = runCatchingCancellable {
                    graph.addonRepository.getCatalog(entity, catalog.type, catalog.id, extra)
                }.getOrDefault(emptyList())
                val converted = metas.take(40).mapNotNull { it.toMediaRef(entity.providerKey) }
                val typed = when (mode) {
                    "movie" -> converted.filter { it.mediaType == "movie" }
                    "tv" -> converted.filter { it.mediaType == "tv" }
                    else -> converted
                }
                typed to (catalog.extra.any { it.name.equals("skip", true) } && metas.size >= 20)
            } }.awaitAll()
        }
        return AddonCatalogSearch(results.flatMap { it.first }, results.any { it.second }, specs.size)
    }

    fun setSearchDraft(value: String) = _state.update { it.copy(searchDraft = value) }
    fun setSearchMode(value: String) = _state.update { it.copy(searchMode = value) }
    fun nextSearchPage() {
        val current = _state.value
        val page = current.searchResults
        if (!current.searchBusy && !page.loading && page.page < page.totalPages) runSearch(page.page + 1, true)
    }

    fun openDetails(
        item: MediaRef,
        resumeSeason: Int? = null,
        resumeEpisode: Int? = null,
        continueEntry: ContinueWatchingEntry? = null,
    ) {
        pendingResumeEntry = continueEntry
        detailsJob?.cancel()
        streamScanJob?.cancel()
        val requestId = ++detailsRequestId
        episodeRequestId++
        streamRequestId++
        _state.update { it.copy(details = DetailState(item), episodeRows = emptyList(), episodeLoading = false, episodeError = null) }
        detailsJob = viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            var details: TmdbDetails? = null
            if (item.tmdbId != null && !graph.secureStore.getTmdbToken().isNullOrBlank()) {
                runCatching { graph.tmdbRepository.details(item) }.onSuccess { details = it }
            }
            if (requestId != detailsRequestId) return@launch
            if (details == null && item.providerId != null) {
                val entity = providers.firstOrNull { it.providerKey == item.providerId }
                val id = item.imdbId ?: item.contentId
                if (entity != null && id != null) {
                    val meta = runCatching { graph.addonRepository.getMeta(entity, stremioType(item.mediaType), id) }.getOrNull()
                    if (requestId != detailsRequestId) return@launch
                    meta?.let {
                        val title = it.get("name")?.asString ?: item.title
                        _state.update { state -> state.copy(details = state.details?.copy(item = item.copy(title = title, overview = it.get("description")?.asString ?: item.overview), loading = true)) }
                    }
                }
            }
            if (requestId != detailsRequestId) return@launch
            val enriched = details?.toMediaRef() ?: item
            val initialSeason = resumeSeason ?: details?.seasons?.firstOrNull { it.seasonNumber > 0 }?.seasonNumber ?: 1
            val initialEpisode = resumeEpisode ?: 1
            _state.update {
                it.copy(
                    details = DetailState(enriched, details, loading = true, selectedSeason = initialSeason, selectedEpisode = initialEpisode),
                    episodeRows = emptyList(), episodeLoading = false, episodeError = null,
                )
            }
            if (details != null && details?.seasons?.any { it.seasonNumber > 0 } == true) {
                loadEpisodes(details!!.id, initialSeason)
            }
            loadStreams(enriched, details, initialSeason, initialEpisode)
        }
    }

    private suspend fun loadEpisodes(tmdbId: Long, season: Int) {
        val requestId = ++episodeRequestId
        _state.update { it.copy(episodeRows = emptyList(), episodeLoading = true, episodeError = null) }
        val result = runCatching { graph.tmdbRepository.episodes(tmdbId, season) }
        if (requestId != episodeRequestId) return
        val active = _state.value.details
        if (active == null || active.details?.id != tmdbId || active.selectedSeason != season) return
        result.onSuccess { episodes ->
            _state.update { it.copy(episodeRows = episodes, episodeLoading = false, episodeError = null) }
        }.onFailure { error ->
            _state.update { it.copy(episodeRows = emptyList(), episodeLoading = false, episodeError = error.message?.take(140) ?: "Could not load episodes") }
        }
    }

    fun selectSeason(season: Int) {
        val detail = _state.value.details ?: return
        if (season == detail.selectedSeason) return
        _state.update {
            it.copy(
                details = detail.copy(selectedSeason = season, selectedEpisode = 1),
                episodeRows = emptyList(), episodeLoading = detail.details != null, episodeError = null,
            )
        }
        detail.details?.let { tmdb -> viewModelScope.launch { loadEpisodes(tmdb.id, season) } }
        loadStreams(detail.item, detail.details, season, 1)
    }

    fun selectEpisode(episode: Int) {
        val detail = _state.value.details ?: return
        if (episode == detail.selectedEpisode && detail.loading) return
        _state.update { it.copy(details = detail.copy(selectedEpisode = episode)) }
        loadStreams(detail.item, detail.details, detail.selectedSeason, episode)
    }

    private fun loadStreams(item: MediaRef, details: TmdbDetails?, season: Int, episode: Int, autoPlay: Boolean = false) {
        failedPlaybackSources.clear()
        val requestId = ++streamRequestId
        streamScanJob?.cancel()
        _state.update { it.copy(details = it.details?.copy(loading = true, error = null, streams = emptyList()), failedSourceKeys = emptySet()) }
        streamScanJob = viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            val base = details?.imdb ?: item.contentId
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
                    entity to runCatchingCancellable { graph.addonRepository.getStreams(entity, protocolType, id!!) }
                } }.awaitAll()
            }
            val returned = outcomes.flatMap { (entity, result) -> result.getOrDefault(emptyList()).take(80).map { StreamChoice(entity.providerKey, entity.name, it, id!!, protocolType) } }
            val unique = returned.distinctBy { it.playableUrl ?: "${it.providerKey}:${it.stream.infoHash}" }
                .sortedWith(compareByDescending<StreamChoice> { it.advisoryRank }.thenByDescending { it.playableUrl != null })
            val failures = outcomes.count { it.second.isFailure }
            val playable = unique.count(StreamChoice::isPlayable)
            if (requestId != streamRequestId) return@launch
            val activeDetail = _state.value.details
            if (activeDetail == null || activeDetail.item.key != item.key || activeDetail.selectedSeason != season || activeDetail.selectedEpisode != episode) return@launch
            val diagnostic = when {
                providers.isEmpty() -> "No add-ons are enabled. Install and enable a provider that advertises the stream resource."
                id == null -> "No usable content ID is available for stream lookup. Add an IMDb ID or select an item with a supported provider ID."
                compatible.isEmpty() -> "${providers.size} enabled add-on(s), but none advertises stream support for $protocolType IDs like ${id.take(40)}. Cinemeta is metadata/catalog only; add a compatible stream provider."
                failures == compatible.size -> "All $failures compatible provider request(s) failed. Check provider configuration, network access, and manifest status, then refresh."
                failures > 0 && unique.isEmpty() -> "$failures of ${compatible.size} compatible provider request(s) failed; the others returned no streams. Check provider status/configuration."
                unique.isEmpty() -> "${compatible.size} compatible provider(s) responded with no stream results for this title/episode."
                playable == 0 && unique.any { !it.stream.infoHash.isNullOrBlank() } -> "${unique.size} result(s) include a torrent hash, but it is malformed and cannot be started."
                playable == 0 && unique.any { it.stream.url?.startsWith("http://", ignoreCase = true) == true } -> "${unique.size} HTTP stream(s) were advertised but could not be parsed as media URLs."
                playable == 0 -> "${unique.size} stream result(s) were returned, but none is a supported HTTP(S) URL or valid torrent hash."
                else -> null
            }
            _state.update { state -> state.copy(details = state.details?.copy(streams = unique, loading = false, error = diagnostic)) }
            val pendingResume = pendingResumeEntry
            if (pendingResume != null && pendingResume.progressId == "$protocolType:$id") {
                pendingResumeEntry = null
                val exactSource = unique.firstOrNull {
                    it.matchesResumeSource(pendingResume.lastSourceProviderKey, pendingResume.lastSourceFingerprint)
                }
                val sameProviderQuality = unique.firstOrNull {
                    it.isPlayable && it.providerKey == pendingResume.lastSourceProviderKey &&
                        it.resumeQualityKey() == pendingResume.lastSourceQualityKey
                }
                val choice = exactSource ?: sameProviderQuality ?: unique.firstOrNull(StreamChoice::isPlayable)
                if (choice != null) {
                    val matched = exactSource != null || sameProviderQuality != null
                    if (!matched) _state.update { it.copy(toast = "The previous source was unavailable; resuming with the best available source.") }
                    play(choice, pendingResume.positionMs)
                } else {
                    _state.update { it.copy(toast = "No playable source is available to resume this title.") }
                }
            } else if (autoPlay) {
                val nextChoice = unique.firstOrNull(StreamChoice::isPlayable)
                if (nextChoice != null) play(nextChoice)
                else _state.update { it.copy(toast = "No playable HTTP(S) or torrent stream was returned for the next episode.") }
            }
        }
    }

    fun resumeContinueWatching(entry: ContinueWatchingEntry) {
        openDetails(entry.toMediaRef(), entry.seasonNumber, entry.episodeNumber, continueEntry = entry)
    }

    fun removeContinueWatching(entry: ContinueWatchingEntry) {
        _state.update {
            it.copy(
                continueWatching = continueStore.remove(entry.progressId),
                toast = "Removed ${entry.title.take(48)} from Continue Watching.",
            )
        }
    }

    fun recordPlaybackProgress(progressId: String, positionMs: Long, durationMs: Long) {
        val current = _state.value
        val detail = current.details ?: return
        if (progressId.isBlank() || (current.playerProgressId.isNotBlank() && current.playerProgressId != progressId)) return
        if (current.playerUrl != null) _state.update { it.copy(playerResumePositionMs = positionMs.coerceAtLeast(0L)) }
        if (durationMs <= 0L) return
        if (positionMs >= durationMs - 15_000L) {
            _state.update { it.copy(continueWatching = continueStore.remove(progressId)) }
            return
        }
        if (positionMs < 15_000L) return
        val episode = if (detail.item.mediaType == "tv") current.episodeRows.firstOrNull { it.episodeNumber == detail.selectedEpisode } else null
        val entry = ContinueWatchingEntry(
            progressId = progressId,
            title = detail.item.title,
            mediaType = detail.item.mediaType,
            tmdbId = detail.item.tmdbId,
            imdbId = detail.item.imdbId ?: detail.details?.imdb,
            posterUrl = detail.item.posterUrl,
            backdropUrl = detail.item.backdropUrl,
            overview = detail.item.overview,
            year = detail.item.year,
            seasonNumber = detail.selectedSeason.takeIf { detail.item.mediaType == "tv" },
            episodeNumber = detail.selectedEpisode.takeIf { detail.item.mediaType == "tv" },
            episodeTitle = episode?.name,
            positionMs = positionMs,
            durationMs = durationMs,
            lastSourceProviderKey = current.playerStream?.providerKey,
            lastSourceFingerprint = current.playerStream?.resumeFingerprint(),
            lastSourceQualityKey = current.playerStream?.resumeQualityKey(),
        )
        _state.update { it.copy(continueWatching = continueStore.put(entry)) }
    }

    fun playBestStream() {
        // Failures are scoped to one automatic fallback chain, not forever; a new user retry
        // starts with every advertised candidate eligible again.
        failedPlaybackSources.clear()
        val state = _state.value
        val best = state.details?.streams?.firstOrNull { it.isPlayable && it.sourceIdentity() !in failedPlaybackSources }
        if (best == null) {
            _state.update { it.copy(toast = "No untried HTTP(S) or torrent source is ready. Choose a source or refresh the list.") }
            return
        }
        play(best)
    }

    fun play(choice: StreamChoice, resumePositionMs: Long? = null) {
        if (seekableDownloadJob?.isActive == true) {
            seekableDownloadJob?.cancel()
            SeekableSourceCache.cancel()
        }
        failedPlaybackSources.remove(choice.sourceIdentity()) // An explicit user choice gets a fresh attempt.
        _state.update { it.copy(failedSourceKeys = it.failedSourceKeys - choice.sourceKey) }
        val requestId = ++playbackRequestId
        val directUrl = choice.playableUrl
        if (directUrl != null) {
            _state.update { it.copy(playbackStatus = null, playbackStarting = false, playbackProgress = null) }
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { TorrentPlayback.stop() }
                val cachedUrl = runCatching { SeekableSourceCache.cachedFile(getApplication<Application>(), choice) }
                    .getOrNull()?.let { android.net.Uri.fromFile(it).toString() }
                withContext(Dispatchers.Main) {
                    if (requestId == playbackRequestId) activatePlayer(choice, cachedUrl ?: directUrl, resumePositionMs)
                }
            }
            return
        }
        if (!choice.torrentPlayable) {
            _state.update { it.copy(toast = "This result is neither a valid torrent hash nor a supported direct HTTP(S) source.") }
            return
        }
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = "Searching for peers · 0 connected · attempt 0 / 60 sec. Progress shows the timeout window, not download completion. Your IP is visible to peers.",
                playbackProgress = 0f,
                toast = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val fileIndex = runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull()
                TorrentPlayback.prepare(checkNotNull(choice.torrentInfoHash), choice.torrentTrackers, fileIndex) { progress ->
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (requestId != playbackRequestId || !_state.value.playbackStarting) return@launch
                        val seconds = (progress.elapsedMs / 1_000L).coerceAtMost(progress.timeoutMs / 1_000L)
                        val timeoutSeconds = (progress.timeoutMs / 1_000L).coerceAtLeast(1L)
                        val peerText = if (progress.connectedPeers == 1) "1 peer connected" else "${progress.connectedPeers} peers connected"
                        val phase = if (progress.connectedPeers > 0) "Fetching torrent metadata" else "Searching for peers"
                        _state.update {
                            it.copy(
                                playbackStatus = "$phase · $peerText · attempt ${seconds}s / ${timeoutSeconds}s. Progress is the connection timeout window; your IP is visible to peers.",
                                playbackProgress = (progress.elapsedMs.toFloat() / progress.timeoutMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                            )
                        }
                    }
                }
            }
            if (result.isFailure) runCatching { TorrentPlayback.stop() }
            withContext(Dispatchers.Main) {
                if (requestId != playbackRequestId) return@withContext
                result.onSuccess { localUrl ->
                    val previousPosition = if (_state.value.playerUrl != null && _state.value.playerProgressId == "${choice.type}:${choice.mediaId}") {
                        maxOf(resumePositionMs ?: 0L, _state.value.playerResumePositionMs ?: 0L)
                    } else resumePositionMs
                    activatePlayer(choice, localUrl, previousPosition)
                }.onFailure { error ->
                    val reason = error.message?.take(160) ?: "no peers or metadata"
                    val directFallback = if (_state.value.playerUrl == null) {
                        _state.value.details?.streams.orEmpty()
                            .filter { it.playableUrl != null && it.sourceIdentity() !in failedPlaybackSources }
                            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
                    } else null
                    if (directFallback != null) {
                        _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "Torrent unavailable ($reason). Trying a direct stream instead.") }
                        play(directFallback, resumePositionMs)
                    } else {
                        _state.update { it.copy(playbackStarting = false, playbackStatus = "Torrent could not start: $reason", playbackProgress = null) }
                    }
                }
            }
        }
    }

    fun makeSourceSeekable(choice: StreamChoice) {
        val current = _state.value
        if (current.playerStream?.sourceIdentity() != choice.sourceIdentity() || choice.playableUrl == null) return
        if (seekableDownloadJob?.isActive == true) {
            _state.update { it.copy(toast = "A seekable copy is already being prepared.") }
            return
        }
        val requestId = playbackRequestId
        seekableDownloadJob = viewModelScope.launch {
            _state.update { it.copy(playbackStarting = true, playbackStatus = "Preparing a complete local copy so this source can seek…", playbackProgress = 0f, toast = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    SeekableSourceCache.download(getApplication<Application>(), choice) { downloaded, total ->
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if (requestId != playbackRequestId) return@launch
                            val totalLabel = if (total > 0L) formatBytes(total) else "size unknown"
                            val progress = if (total > 0L) (downloaded.toDouble() / total).toFloat().coerceIn(0f, 1f) else null
                            _state.update { it.copy(playbackStatus = "Downloading seekable copy · ${formatBytes(downloaded)} of $totalLabel", playbackProgress = progress) }
                        }
                    }
                }
            }
            if (requestId != playbackRequestId) return@launch
            result.onSuccess { file ->
                val position = _state.value.playerResumePositionMs ?: 0L
                _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "Local copy ready. Reopening this source with seeking enabled.") }
                activatePlayer(choice, android.net.Uri.fromFile(file).toString(), position)
            }.onFailure { error ->
                _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "Could not make this source seekable: ${error.message?.take(150) ?: "download failed"}") }
            }
        }
    }

    private fun formatBytes(value: Long): String = when {
        value >= 1L shl 30 -> "%.1f GB".format(value.toDouble() / (1L shl 30))
        value >= 1L shl 20 -> "%.0f MB".format(value.toDouble() / (1L shl 20))
        else -> "%.0f KB".format(value.toDouble() / (1L shl 10))
    }

    fun onStreamReady(
        choice: StreamChoice,
        seekable: Boolean,
        hasVideoTrack: Boolean,
        actualHeight: Int,
        actualAudioRank: Int,
        actualLanguageRank: Int,
        languageMismatch: Boolean,
        positionMs: Long,
    ) {
        if (_state.value.playerStream?.sourceIdentity() != choice.sourceIdentity() || choice.playableUrl == null) return
        if (!seekable) {
            _state.update { it.copy(toast = "This source is not seekable. Playback will continue on this source; it will not switch automatically for that reason.") }
        }
        val alternatives = _state.value.details?.streams.orEmpty()
            .filter { it.isPlayable && it.sourceIdentity() != choice.sourceIdentity() && it.sourceIdentity() !in failedPlaybackSources }
        val ranked = compareBy<StreamChoice> { it.advisoryRank }
        val direct = alternatives.filter { it.playableUrl != null }
        val torrents = alternatives.filter { it.torrentPlayable }
        val fallback = when {
            !hasVideoTrack -> direct.maxWithOrNull(ranked) ?: torrents.maxWithOrNull(ranked)
            else -> alternatives.takeIf { languageMismatch }?.filter {
                it.advisoryRank.language > actualLanguageRank
            }?.maxWithOrNull(ranked)
                ?: alternatives.filter { it.advisoryRank.audio > actualAudioRank }.maxWithOrNull(ranked)
                ?: alternatives.filter {
                    actualHeight > 0 &&
                        it.advisoryRank.language >= actualLanguageRank &&
                        it.advisoryRank.audio >= actualAudioRank &&
                        advertisedHeight(it.advisoryRank.resolution) > actualHeight
                }.maxWithOrNull(ranked)
        }
        if (fallback != null) {
            failedPlaybackSources += choice.sourceIdentity()
            val reason = when {
                !hasVideoTrack -> "This source has no selected video track."
                languageMismatch && fallback.advisoryRank.language > actualLanguageRank -> "The selected audio is not your preferred language."
                fallback.advisoryRank.audio > actualAudioRank -> "A better audio format is advertised."
                else -> "A higher-resolution stream is advertised."
            }
            _state.update { it.copy(toast = "$reason Trying the best matching source…") }
            play(fallback, positionMs)
        } else if (!hasVideoTrack) {
            _state.update { it.copy(toast = "This source reports no video track. Select another source or check the stream format.") }
        }
    }

    private fun advertisedHeight(rank: Int): Int = when (rank) { 6 -> 2160; 5 -> 1440; 4 -> 1080; 3 -> 720; 2 -> 480; else -> 0 }

    fun onStreamFailed(choice: StreamChoice, positionMs: Long) {
        if (_state.value.playerStream?.sourceIdentity() != choice.sourceIdentity()) return
        failedPlaybackSources += choice.sourceIdentity()
        _state.update { it.copy(failedSourceKeys = it.failedSourceKeys + choice.sourceKey) }
        val remaining = _state.value.details?.streams.orEmpty()
            .filter { it.isPlayable && it.sourceIdentity() !in failedPlaybackSources }
        val next = remaining.filter { it.playableUrl != null }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
            ?: remaining.maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank }.thenBy { it.playableUrl != null })
        if (next != null) {
            _state.update {
                it.copy(
                    playerUrl = null,
                    playerStream = null,
                    playerSubtitles = emptyList(),
                    toast = "Source failed. Trying ${if (next.torrentPlayable) "a P2P torrent" else "the next source"}…",
                )
            }
            play(next, positionMs)
        } else {
            _state.update { it.copy(toast = "This source failed and there are no untried alternatives.") }
        }
    }

    fun dismissPlaybackStatus(cancel: Boolean = false) {
        if (cancel && _state.value.playbackStarting) {
            playbackRequestId++
            seekableDownloadJob?.cancel()
            viewModelScope.launch(Dispatchers.IO) { SeekableSourceCache.cancel(); TorrentPlayback.stop() }
        }
        _state.update { it.copy(playbackStatus = null, playbackStarting = false, playbackProgress = null) }
    }

    private fun StreamChoice.sourceIdentity(): String = sourceKey

    private fun StreamChoice.resumeFingerprint(): String? {
        val value = torrentInfoHash?.lowercase() ?: playableUrl ?: return null
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun StreamChoice.resumeQualityKey(): String =
        "${advisoryRank.language}:${advisoryRank.audio}:${advisoryRank.resolution}"

    private fun StreamChoice.matchesResumeSource(providerKey: String?, fingerprint: String?): Boolean =
        !providerKey.isNullOrBlank() && !fingerprint.isNullOrBlank() &&
            this.providerKey == providerKey && resumeFingerprint() == fingerprint

    private fun activatePlayer(choice: StreamChoice, url: String, resumePositionMs: Long?) {
        val progressId = "${choice.type}:${choice.mediaId}"
        val detail = _state.value.details
        val episode = detail?.takeIf { it.item.mediaType == "tv" }?.let { selected ->
            val episodeTitle = _state.value.episodeRows.firstOrNull { it.episodeNumber == selected.selectedEpisode }?.name
            "S${selected.selectedSeason} · E${selected.selectedEpisode}${episodeTitle?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}"
        }
        val displayTitle = listOfNotNull(detail?.item?.title, episode).joinToString(" — ").ifBlank { choice.label }
        _state.update {
            it.copy(playerUrl = url, playerStream = choice, playerTitle = displayTitle, playerProgressId = progressId, playerResumePositionMs = resumePositionMs, playerSubtitles = choice.stream.subtitles, playbackStatus = null, playbackStarting = false, playbackProgress = null, toast = null)
        }
        viewModelScope.launch {
            val providers = graph.database.addons().enabled()
            val externalSubs = supervisorScope {
                providers.mapNotNull { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
                    if (!manifest.supports("subtitles", choice.type, choice.mediaId)) return@mapNotNull null
                    async<List<AddonSubtitle>> { runCatchingCancellable { graph.addonRepository.getSubtitles(entity, choice.type, choice.mediaId) }.getOrDefault(emptyList()).take(40) }
                }.awaitAll().flatten()
            }
            if (_state.value.playerUrl == url && _state.value.playerProgressId == progressId) {
                _state.update { it.copy(playerSubtitles = (choice.stream.subtitles + externalSubs).distinctBy(AddonSubtitle::url)) }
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

    fun closePlayer() {
        playbackRequestId++
        seekableDownloadJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) { SeekableSourceCache.cancel() }
        _state.update { it.copy(playerUrl = null, playerStream = null, playerProgressId = "", playerResumePositionMs = null, playerSubtitles = emptyList(), playbackStatus = null, playbackStarting = false) }
        viewModelScope.launch(Dispatchers.IO) { TorrentPlayback.stop() }
    }
    fun closeDetails() {
        if (_state.value.playbackStarting) {
            playbackRequestId++
            seekableDownloadJob?.cancel()
            viewModelScope.launch(Dispatchers.IO) { SeekableSourceCache.cancel(); TorrentPlayback.stop() }
        }
        detailsJob?.cancel()
        streamScanJob?.cancel()
        detailsRequestId++
        episodeRequestId++
        streamRequestId++
        _state.update { it.copy(details = null, episodeRows = emptyList(), episodeLoading = false, episodeError = null, playbackStatus = null, playbackStarting = false) }
    }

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
                    val note = if (record.manifest.configurationRequired) "Configuration is required by this manifest; playback is unverified." else "Manifest accepted; returned streams still need testing."
                    _state.update { it.copy(providerBusy = false, providerMessage = "${record.manifest.name} installed · $note", providerUrlDraft = "", configureUrlDraft = "") }
                    loadProviderCatalogs()
                }
                .onFailure { error -> _state.update { it.copy(providerBusy = false, providerMessage = error.message?.take(180) ?: "Could not validate manifest") } }
        }
    }

    fun installPreset(preset: ProviderPreset) {
        _state.update { it.copy(providerBusy = true, providerMessage = "Validating ${preset.name} manifest…") }
        viewModelScope.launch {
            graph.addonRepository.validateAndInstall(preset.manifestUrl, preset.configureUrl)
                .onSuccess { record ->
                    val note = if (record.manifest.configurationRequired) "Manifest requires configuration; playback is unverified." else "Manifest accepted; returned streams still need testing."
                    _state.update { it.copy(providerBusy = false, providerMessage = "${record.manifest.name} installed. $note") }
                    loadProviderCatalogs()
                }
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

private suspend fun <T> runCatchingCancellable(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

private fun stremioType(mediaType: String): String = if (mediaType == "tv" || mediaType == "series") "series" else "movie"
