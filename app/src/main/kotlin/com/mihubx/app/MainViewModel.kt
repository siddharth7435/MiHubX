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
import com.mihubx.app.data.StreamHealthChecker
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

private data class AddonCatalogSearch(val items: List<MediaRef>, val hasMore: Boolean, val catalogCount: Int)
private data class PlayBestPlan(val video: StreamChoice, val audio: StreamChoice? = null)

private const val MAX_PLAY_BEST_START_ATTEMPTS = 8
private const val MAX_PLAY_BEST_PAIR_HEADSTART = 3
private const val PLAY_BEST_PROBE_CONCURRENCY = 8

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
    val playerAudioStream: StreamChoice? = null,
    val playerAudioUrl: String? = null,
    val playerTitle: String = "",
    val playbackStatus: String? = null,
    val playbackStarting: Boolean = false,
    val playbackProgress: Float? = null,
    val failedSourceKeys: Set<String> = emptySet(),
    val sourceCheckInProgress: Boolean = false,
    val sourceCheckTotal: Int = 0,
    val sourceCheckCompleted: Int = 0,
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
    private var playBestScanJob: Job? = null
    private var playBestPlans: List<PlayBestPlan> = emptyList()
    private var playBestPlanIndex = 0
    private var playBestAttemptsStarted = 0
    private var playBestScannedCount = 0
    private var playBestResumePositionMs: Long? = null
    @Volatile private var playBestSessionActive = false
    private var preservePlayBestSession = false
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
        _state.update { it.copy(details = it.details?.copy(loading = true, error = null, streams = emptyList()), failedSourceKeys = emptySet(), sourceCheckInProgress = false, sourceCheckTotal = 0, sourceCheckCompleted = 0) }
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
            val returned = outcomes.flatMap { (entity, result) -> result.getOrDefault(emptyList()).map { StreamChoice(entity.providerKey, entity.name, it, id!!, protocolType) } }
            // Keep provider-specific copies of the same URL: their auth headers and health may differ.
            val unique = returned.distinctBy { it.sourceKey }
                .sortedWith(compareByDescending<StreamChoice> { it.advisoryRank }.thenByDescending { it.playableUrl != null })
            val failures = outcomes.count { it.second.isFailure }
            val playable = unique.count(StreamChoice::isPlayable)
            if (requestId != streamRequestId) return@launch
            val activeDetail = _state.value.details
            if (activeDetail == null || activeDetail.item.key != item.key || activeDetail.selectedSeason != season || activeDetail.selectedEpisode != episode) return@launch
            val directSources = unique.filter { it.playableUrl != null }
            _state.update { it.copy(sourceCheckInProgress = true, sourceCheckTotal = directSources.size, sourceCheckCompleted = 0, details = it.details?.copy(loading = true)) }
            val probeSlots = Semaphore(8)
            val unavailable = supervisorScope {
                directSources.map { choice -> async(Dispatchers.IO) {
                    probeSlots.withPermit {
                        val responsive = StreamHealthChecker.isResponsive(choice)
                        withContext(Dispatchers.Main.immediate) {
                            if (requestId == streamRequestId) _state.update { state -> state.copy(sourceCheckCompleted = (state.sourceCheckCompleted + 1).coerceAtMost(state.sourceCheckTotal)) }
                        }
                        if (responsive) null else choice.sourceKey
                    }
                } }.awaitAll().filterNotNull().toSet()
            }
            if (requestId != streamRequestId) return@launch
            failedPlaybackSources.addAll(unique.filter { it.sourceKey in unavailable }.map { it.sourceIdentity() })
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
            _state.update { state -> state.copy(
                details = state.details?.copy(streams = unique, loading = false, error = diagnostic),
                failedSourceKeys = state.failedSourceKeys + unavailable,
                sourceCheckInProgress = false,
                sourceCheckCompleted = directSources.size,
            ) }
            val viable = unique.filter { it.isPlayable && it.sourceKey !in unavailable }
            val pendingResume = pendingResumeEntry
            if (pendingResume != null && pendingResume.progressId == "$protocolType:$id") {
                pendingResumeEntry = null
                val exactSource = viable.firstOrNull {
                    it.matchesResumeSource(pendingResume.lastSourceProviderKey, pendingResume.lastSourceFingerprint)
                }
                val exactAudioSource = if (pendingResume.lastAudioSourceProviderKey != null) viable.firstOrNull {
                    it.matchesResumeSource(pendingResume.lastAudioSourceProviderKey, pendingResume.lastAudioSourceFingerprint)
                } else null
                if (exactSource != null && pendingResume.lastAudioSourceProviderKey != null && exactAudioSource != null) {
                    playCombined(exactSource, exactAudioSource, pendingResume.positionMs)
                } else if (exactSource != null && pendingResume.lastAudioSourceProviderKey == null) {
                    play(exactSource, pendingResume.positionMs)
                } else if (viable.isEmpty()) {
                    _state.update { it.copy(toast = "The previous source is unavailable and no responsive alternative is ready.") }
                } else {
                    _state.update { it.copy(toast = "The previous source is unavailable. Choose another source manually to resume.") }
                }
            } else if (autoPlay) {
                val nextChoice = viable.firstOrNull()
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
            lastAudioSourceProviderKey = current.playerAudioStream?.providerKey,
            lastAudioSourceFingerprint = current.playerAudioStream?.resumeFingerprint(),
        )
        _state.update { it.copy(continueWatching = continueStore.put(entry)) }
    }

    private fun clearPlayBestSession() {
        playBestScanJob?.cancel()
        playBestScanJob = null
        playBestPlans = emptyList()
        playBestPlanIndex = 0
        playBestAttemptsStarted = 0
        playBestScannedCount = 0
        playBestResumePositionMs = null
        playBestSessionActive = false
    }

    fun playBestStream() {
        clearPlayBestSession()
        failedPlaybackSources.clear()
        val state = _state.value
        playBestResumePositionMs = state.playerResumePositionMs
        if (state.playerUrl != null) {
            _state.update { it.copy(playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null, playerSubtitles = emptyList()) }
        }
        val previouslyFailedKeys = state.failedSourceKeys
        val candidates = state.details?.streams.orEmpty().filter(StreamChoice::isPlayable)
            .distinctBy { it.sourceIdentity() }
            .sortedWith(
                compareBy<StreamChoice> { it.sourceKey in previouslyFailedKeys }
                    .thenByDescending { it.advisoryRank }
                    .thenByDescending { it.playableUrl != null },
            )
        if (candidates.isEmpty()) {
            playBestResumePositionMs = null
            _state.update { it.copy(toast = "No playable source is available. Refresh sources or inspect filtered results.") }
            return
        }
        val requestId = ++playbackRequestId
        playBestScannedCount = candidates.size
        playBestAttemptsStarted = 0
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = "Checking all ${candidates.size} playable sources for seek support…",
                playbackProgress = 0f,
                toast = null,
            )
        }
        playBestScanJob = viewModelScope.launch {
            val plans = withContext(Dispatchers.IO) {
                // A Hindi-labelled torrent is still a valid video candidate. Keep language
                // preference on the separate audio input rather than excluding that video.
                val videoCandidates = candidates.filter { it.advisoryRank.resolution > 0 }
                val audioCandidates = candidates.filter {
                    it.advisoryRank.language > 0 || it.advisoryRank.resolution == 0
                }
                val probeCandidates = candidates
                val slots = Semaphore(PLAY_BEST_PROBE_CONCURRENCY)
                val checkedCount = AtomicInteger(0)
                val seekability = supervisorScope {
                    probeCandidates.map { choice -> async(Dispatchers.IO) {
                        slots.withPermit {
                            val seekable = runCatching {
                                when {
                                    choice.playableUrl == null -> choice.torrentPlayable
                                    SeekableSourceCache.cachedFile(getApplication<Application>(), choice) != null -> true
                                    else -> StreamHealthChecker.supportsByteRanges(choice)
                                }
                            }.getOrDefault(false)
                            val checked = checkedCount.incrementAndGet()
                            if (checked % 5 == 0 || checked == probeCandidates.size) {
                                withContext(Dispatchers.Main.immediate) {
                                    if (requestId == playbackRequestId && playBestScanJob?.isActive == true) {
                                        _state.update {
                                            it.copy(
                                                playbackStatus = "Checking all ${probeCandidates.size} sources · $checked/${probeCandidates.size} checked…",
                                                playbackProgress = checked.toFloat() / probeCandidates.size.coerceAtLeast(1),
                                            )
                                        }
                                    }
                                }
                            }
                            choice.sourceIdentity() to seekable
                        }
                    } }.awaitAll().toMap()
                }
                val pairs = videoCandidates.flatMap { video -> audioCandidates.mapNotNull { audio ->
                    val torrentCount = listOf(video, audio).count { it.playableUrl == null && it.torrentPlayable }
                    if (video.sourceIdentity() == audio.sourceIdentity() || video.type != audio.type || video.mediaId != audio.mediaId ||
                        video.advisoryRank.resolution <= audio.advisoryRank.resolution || torrentCount > 1
                    ) null else PlayBestPlan(video, audio)
                } }.distinctBy { "${it.video.sourceIdentity()}|${it.audio?.sourceIdentity()}" }.sortedWith(
                    compareBy<PlayBestPlan> { listOfNotNull(it.video, it.audio).count { source -> source.sourceKey in previouslyFailedKeys } }
                        .thenBy { listOfNotNull(it.video, it.audio).count { source -> source.playableUrl == null && source.torrentPlayable } }
                        .thenByDescending { it.video.advisoryRank.resolution }
                        .thenByDescending { it.audio?.advisoryRank?.language ?: 0 }
                        .thenByDescending { it.audio?.advisoryRank?.audio ?: 0 }
                        .thenByDescending { it.video.advisoryRank.provider }
                        .thenByDescending { it.video.advisoryRank.language },
                )
                val rankedSingles = candidates.sortedWith(
                    compareBy<StreamChoice> { it.sourceKey in previouslyFailedKeys }
                        .thenByDescending { it.advisoryRank }
                        .thenByDescending { seekability[it.sourceIdentity()] == true }
                        .thenByDescending { it.playableUrl != null },
                )
                // Keep torrent startup bounded while retaining every direct source as a fallback.
                val allowedTorrentIds = rankedSingles.asSequence()
                    .filter { it.playableUrl == null && it.torrentPlayable }
                    .take(2)
                    .map { it.sourceIdentity() }
                    .toSet()
                val singles = rankedSingles.filter {
                    it.playableUrl != null || it.sourceIdentity() in allowedTorrentIds
                }.map { PlayBestPlan(it) }
                pairs.take(MAX_PLAY_BEST_PAIR_HEADSTART) + singles + pairs.drop(MAX_PLAY_BEST_PAIR_HEADSTART)
            }
            withContext(Dispatchers.Main.immediate) {
                if (requestId != playbackRequestId) return@withContext
                playBestScanJob = null
                if (plans.isEmpty()) {
                    playBestSessionActive = false
                    playBestResumePositionMs = null
                    _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "All ${candidates.size} playable sources were checked, but none could form a usable video/audio plan. Choose a source manually or refresh results.") }
                } else {
                    playBestPlans = plans
                    playBestPlanIndex = 0
                    playBestSessionActive = true
                    advancePlayBestPlan()
                }
            }
        }
    }

    private fun advancePlayBestPlan(reason: String? = null) {
        if (!playBestSessionActive) return
        if (playBestPlanIndex >= playBestPlans.size || playBestAttemptsStarted >= MAX_PLAY_BEST_START_ATTEMPTS) {
            playBestSessionActive = false
            playBestPlans = emptyList()
            playBestResumePositionMs = null
            _state.update {
                it.copy(
                    playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null,
                    playerSubtitles = emptyList(), playbackStarting = false, playbackStatus = null,
                    playbackProgress = null,
                    toast = "Checked $playBestScannedCount playable sources and tried $playBestAttemptsStarted startup options. None exposed a usable video track. Choose another result manually or refresh sources.${reason?.let { text -> " Last issue: ${text.take(100)}" }.orEmpty()}",
                )
            }
            return
        }
        var plan: PlayBestPlan? = null
        while (playBestPlanIndex < playBestPlans.size && plan == null) {
            val candidate = playBestPlans[playBestPlanIndex++]
            val attemptedSources = listOfNotNull(candidate.video, candidate.audio)
            if (attemptedSources.none { it.sourceIdentity() in failedPlaybackSources }) plan = candidate
        }
        if (plan == null) {
            playBestPlanIndex = playBestPlans.size
            advancePlayBestPlan(reason)
            return
        }
        val selectedPlan = checkNotNull(plan)
        playBestAttemptsStarted++
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = reason?.let { issue -> "A source was rejected ($issue). Trying the next checked option…" } ?: "Starting the best checked option…",
                playbackProgress = null,
                toast = null,
            )
        }
        preservePlayBestSession = true
        try {
            if (selectedPlan.audio != null) playCombined(selectedPlan.video, selectedPlan.audio, playBestResumePositionMs)
            else play(selectedPlan.video, playBestResumePositionMs)
        } finally {
            preservePlayBestSession = false
        }
    }

    private fun reportPairCacheProgress(requestId: Long, choice: StreamChoice, downloaded: Long, total: Long) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (requestId != playbackRequestId || !_state.value.playbackStarting) return@launch
            val progress = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
            val totalLabel = if (total > 0L) formatBytes(total) else "size unknown"
            _state.update {
                it.copy(
                    playbackStatus = "Making ${choice.label.take(36)} seekable · ${formatBytes(downloaded)} of $totalLabel. This is a full local download.",
                    playbackProgress = progress,
                )
            }
        }
    }

    private fun reportTorrentProgress(requestId: Long, progress: TorrentPlayback.PeerProgress) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (requestId != playbackRequestId || !_state.value.playbackStarting) return@launch
            val seconds = (progress.elapsedMs / 1_000L).coerceAtMost(progress.timeoutMs / 1_000L)
            val timeoutSeconds = (progress.timeoutMs / 1_000L).coerceAtLeast(1L)
            val peerText = if (progress.connectedPeers == 1) "1 peer connected" else "${progress.connectedPeers} peers connected"
            val phase = when (progress.phase) {
                "first media piece" -> "Waiting for the first media piece"
                else -> if (progress.connectedPeers > 0) "Fetching torrent metadata" else "Searching for peers"
            }
            _state.update {
                it.copy(
                    playbackStatus = "$phase · $peerText · ${seconds}s / ${timeoutSeconds}s. Progress is the connection timeout window; your IP is visible to peers.",
                    playbackProgress = (progress.elapsedMs.toFloat() / progress.timeoutMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                )
            }
        }
    }

    fun play(choice: StreamChoice, resumePositionMs: Long? = null) {
        if (!preservePlayBestSession) {
            clearPlayBestSession()
            SeekableSourceCache.cancel()
        }
        if (seekableDownloadJob?.isActive == true) {
            seekableDownloadJob?.cancel()
            SeekableSourceCache.cancel()
        }
        failedPlaybackSources.remove(choice.sourceIdentity()) // An explicit user choice gets a fresh attempt.
        _state.update { it.copy(failedSourceKeys = it.failedSourceKeys - choice.sourceKey) }
        val requestId = ++playbackRequestId
        val directUrl = choice.playableUrl
        if (directUrl != null) {
            val bestAttempt = preservePlayBestSession
            _state.update {
                it.copy(
                    playbackStarting = bestAttempt,
                    playbackStatus = if (bestAttempt) "Preparing the selected source…" else null,
                    playbackProgress = null,
                )
            }
            viewModelScope.launch(Dispatchers.IO) {
                val result = runCatching {
                    runCatching { TorrentPlayback.stop() }
                    val context = getApplication<Application>()
                    val cached = SeekableSourceCache.cachedFile(context, choice)
                    val finalUrl = when {
                        cached != null -> android.net.Uri.fromFile(cached).toString()
                        bestAttempt && !StreamHealthChecker.supportsByteRanges(choice) && SeekableSourceCache.canMakeSeekable(choice) -> {
                            val file = SeekableSourceCache.download(context, choice) { downloaded, total ->
                                reportPairCacheProgress(requestId, choice, downloaded, total)
                            }
                            android.net.Uri.fromFile(file).toString()
                        }
                        else -> directUrl
                    }
                    finalUrl
                }
                withContext(Dispatchers.Main) {
                    if (requestId != playbackRequestId) return@withContext
                    result.onSuccess { preparedUrl -> activatePlayer(choice, preparedUrl, resumePositionMs) }
                        .onFailure { failure ->
                            if (bestAttempt && playBestSessionActive) advancePlayBestPlan(failure.message?.lowercase() ?: "source preparation failed")
                            else _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "Could not prepare this source: ${failure.message?.take(120) ?: "source failed"}") }
                        }
                }
            }
            return
        }
        if (!choice.torrentPlayable) {
            _state.update { it.copy(toast = "This result is neither a valid torrent hash nor a supported direct HTTP(S) source.") }
            return
        }
        val bestAttempt = preservePlayBestSession
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = "Searching for torrent metadata · 0 peers · 0 / 20 sec. This is a startup timeout, not download progress. Your IP is visible to peers.",
                playbackProgress = 0f,
                toast = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val fileIndex = runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull()
                TorrentPlayback.prepare(checkNotNull(choice.torrentInfoHash), choice.torrentTrackers, fileIndex) { progress ->
                    reportTorrentProgress(requestId, progress)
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
                    if (bestAttempt && playBestSessionActive) advancePlayBestPlan(reason.lowercase())
                    else _state.update {
                        it.copy(
                            playbackStarting = false,
                            playbackStatus = "Torrent could not start: $reason. Choose another source manually.",
                            playbackProgress = null,
                        )
                    }
                }
            }
        }
    }

    /** Combine one video candidate with one audio candidate on a single Media3 timeline. */
    fun playCombined(videoChoice: StreamChoice, audioChoice: StreamChoice, resumePositionMs: Long? = null) {
        if (!preservePlayBestSession) {
            clearPlayBestSession()
            SeekableSourceCache.cancel()
        }
        if (videoChoice.sourceIdentity() == audioChoice.sourceIdentity()) {
            play(videoChoice, resumePositionMs)
            return
        }
        if (videoChoice.type != audioChoice.type || videoChoice.mediaId != audioChoice.mediaId) {
            _state.update { it.copy(toast = "These sources do not describe the same title or episode.") }
            return
        }
        val torrentChoices = listOf(videoChoice, audioChoice).filter { it.playableUrl == null && it.torrentPlayable }
        if (torrentChoices.size > 1) {
            _state.update { it.copy(toast = "Combining two separate torrents is not supported yet. Choose one torrent and one direct source.") }
            return
        }
        if (videoChoice.playableUrl == null && !videoChoice.torrentPlayable || audioChoice.playableUrl == null && !audioChoice.torrentPlayable) {
            _state.update { it.copy(toast = "Both selected sources must be playable HTTP(S) or valid torrent streams.") }
            return
        }

        if (seekableDownloadJob?.isActive == true) {
            seekableDownloadJob?.cancel()
            SeekableSourceCache.cancel()
        }
        failedPlaybackSources.remove(videoChoice.sourceIdentity())
        failedPlaybackSources.remove(audioChoice.sourceIdentity())
        _state.update { it.copy(failedSourceKeys = it.failedSourceKeys - videoChoice.sourceKey - audioChoice.sourceKey) }
        val requestId = ++playbackRequestId
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = "Preparing compatible video and audio sources…",
                playbackProgress = null,
                toast = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                supervisorScope {
                    val context = getApplication<Application>()
                    fun cachedUrl(choice: StreamChoice): String? = SeekableSourceCache.cachedFile(context, choice)
                        ?.let { android.net.Uri.fromFile(it).toString() }
                    var cachedVideo = cachedUrl(videoChoice)
                    var cachedAudio = cachedUrl(audioChoice)
                    val videoSupportsRanges = cachedVideo != null || videoChoice.playableUrl == null ||
                        StreamHealthChecker.supportsByteRanges(videoChoice)
                    val audioSupportsRanges = cachedAudio != null || audioChoice.playableUrl == null ||
                        StreamHealthChecker.supportsByteRanges(audioChoice)
                    val needsCache = listOf(videoChoice to videoSupportsRanges, audioChoice to audioSupportsRanges)
                        .filter { (choice, supportsRanges) ->
                            choice.playableUrl != null && !supportsRanges && SeekableSourceCache.canMakeSeekable(choice)
                        }
                        .map { it.first }
                    if (torrentChoices.isEmpty()) runCatching { TorrentPlayback.stop() }
                    val torrentChoice = torrentChoices.singleOrNull()
                    // Start the torrent swarm while a finite, non-range direct input is cached.
                    val torrentPreparation = torrentChoice?.let { choice ->
                        async(Dispatchers.IO) {
                            TorrentPlayback.prepare(
                                checkNotNull(choice.torrentInfoHash), choice.torrentTrackers,
                                runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull(),
                            ) { progress -> reportTorrentProgress(requestId, progress) }
                        }
                    }
                    try {
                        needsCache.forEach { choice ->
                            val file = SeekableSourceCache.download(context, choice) { downloaded, total ->
                                reportPairCacheProgress(requestId, choice, downloaded, total)
                            }
                            val localUrl = android.net.Uri.fromFile(file).toString()
                            if (choice.sourceIdentity() == videoChoice.sourceIdentity()) cachedVideo = localUrl
                            if (choice.sourceIdentity() == audioChoice.sourceIdentity()) cachedAudio = localUrl
                        }
                        val torrentUrl = torrentPreparation?.await()
                        val videoUrl = when {
                            cachedVideo != null -> cachedVideo
                            videoChoice.playableUrl != null -> checkNotNull(videoChoice.playableUrl)
                            videoChoice.torrentPlayable -> checkNotNull(torrentUrl)
                            else -> checkNotNull(videoChoice.playableUrl)
                        }
                        val audioUrl = when {
                            cachedAudio != null -> cachedAudio
                            audioChoice.playableUrl != null -> checkNotNull(audioChoice.playableUrl)
                            audioChoice.torrentPlayable -> checkNotNull(torrentUrl)
                            else -> checkNotNull(audioChoice.playableUrl)
                        }
                        check(videoUrl != audioUrl) { "The selected sources resolve to the same media URL; choose a different audio source." }
                        videoUrl to audioUrl
                    } finally {
                        if (torrentPreparation?.isActive == true) {
                            runCatching { TorrentPlayback.stop() }
                            torrentPreparation.cancel()
                        }
                    }
                }
            }
            if (result.isFailure && torrentChoices.isNotEmpty()) runCatching { TorrentPlayback.stop() }
            withContext(Dispatchers.Main) {
                if (requestId != playbackRequestId) return@withContext
                result.onSuccess { (videoUrl, audioUrl) ->
                    activatePlayer(videoChoice, videoUrl, resumePositionMs, audioChoice, audioUrl)
                }.onFailure { error ->
                    val reason = error.message?.take(160) ?: "the timelines could not be prepared"
                    if (playBestSessionActive) advancePlayBestPlan(reason.lowercase())
                    else _state.update {
                        it.copy(
                            playbackStarting = false,
                            playbackStatus = "Could not combine these sources: $reason. Choose another option manually.",
                            playbackProgress = null,
                        )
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

    fun onStreamReady(choice: StreamChoice, seekable: Boolean, hasVideoTrack: Boolean): Boolean {
        if (_state.value.playerStream?.sourceIdentity() != choice.sourceIdentity()) return false
        if (!hasVideoTrack) {
            failedPlaybackSources += choice.sourceIdentity()
            _state.update { it.copy(failedSourceKeys = it.failedSourceKeys + choice.sourceKey) }
            if (playBestSessionActive) advancePlayBestPlan("the source exposed no video track")
            else _state.update {
                it.copy(
                    playerUrl = null, playerStream = null, playerAudioUrl = null, playerAudioStream = null,
                    playerSubtitles = emptyList(), toast = "This source has no video track, so playback was stopped. Choose another source or use PLAY BEST.",
                )
            }
            return false
        }
        if (playBestSessionActive) {
            playBestSessionActive = false
            playBestPlans = emptyList()
            playBestPlanIndex = 0
            playBestResumePositionMs = null
        }
        if (!seekable && choice.playableUrl != null) _state.update { it.copy(toast = "This source is not seekable. Playback can continue, or choose MAKE SEEKABLE for a local copy.") }
        else if (!seekable) _state.update { it.copy(toast = "This torrent endpoint is not seekable; playback can continue from its current position.") }
        return true
    }

    fun onCombinedReady(
        videoChoice: StreamChoice,
        audioChoice: StreamChoice,
        seekable: Boolean,
        hasVideoTrack: Boolean,
        hasAudioTrack: Boolean,
        hasRequestedAudio: Boolean,
    ): Boolean {
        val current = _state.value
        if (current.playerStream?.sourceIdentity() != videoChoice.sourceIdentity() ||
            current.playerAudioStream?.sourceIdentity() != audioChoice.sourceIdentity()) return false
        val rejection = when {
            !hasVideoTrack -> "The selected video source exposes no video track."
            !hasAudioTrack -> "The selected audio source exposes no audio track."
            !hasRequestedAudio -> "The requested audio language was not reported by the player."
            else -> null
        }
        if (rejection != null) {
            if (playBestSessionActive) {
                when {
                    !hasVideoTrack -> failedPlaybackSources += videoChoice.sourceIdentity()
                    !hasAudioTrack || !hasRequestedAudio -> failedPlaybackSources += audioChoice.sourceIdentity()
                }
                advancePlayBestPlan(rejection.lowercase())
            } else _state.update {
                it.copy(
                    playerUrl = null, playerStream = null, playerAudioUrl = null, playerAudioStream = null,
                    playerSubtitles = emptyList(), toast = "$rejection The pair was stopped; choose another source or use PLAY BEST.",
                )
            }
            return false
        }
        playBestSessionActive = false
        playBestPlans = emptyList()
        playBestPlanIndex = 0
        playBestResumePositionMs = null
        if (!seekable) {
            _state.update { it.copy(toast = "Combined video/audio playback is ready, but one input cannot seek. Playback starts at the beginning.") }
        }
        return true
    }

    fun onStreamFailed(choice: StreamChoice, audioChoice: StreamChoice?) {
        val current = _state.value
        if (current.playerStream?.sourceIdentity() != choice.sourceIdentity()) return
        if (audioChoice == null || !playBestSessionActive) {
            failedPlaybackSources += choice.sourceIdentity()
            audioChoice?.let { failedPlaybackSources += it.sourceIdentity() }
        }
        val reason = "${if (audioChoice == null) "The source" else "The combined sources"} did not load or stopped before a usable video was ready."
        _state.update {
            it.copy(
                failedSourceKeys = it.failedSourceKeys + choice.sourceKey + listOfNotNull(audioChoice?.sourceKey),
                toast = if (playBestSessionActive) null else "$reason Playback won't change sources automatically; choose one manually.",
            )
        }
        if (playBestSessionActive) advancePlayBestPlan(reason.lowercase())
    }

    fun dismissPlaybackStatus(cancel: Boolean = false) {
        if (cancel && _state.value.playbackStarting) {
            clearPlayBestSession()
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

    private fun activatePlayer(
        choice: StreamChoice,
        url: String,
        resumePositionMs: Long?,
        audioChoice: StreamChoice? = null,
        audioUrl: String? = null,
    ) {
        val progressId = "${choice.type}:${choice.mediaId}"
        val detail = _state.value.details
        val episode = detail?.takeIf { it.item.mediaType == "tv" }?.let { selected ->
            val episodeTitle = _state.value.episodeRows.firstOrNull { it.episodeNumber == selected.selectedEpisode }?.name
            "S${selected.selectedSeason} · E${selected.selectedEpisode}${episodeTitle?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}"
        }
        val displayTitle = listOfNotNull(detail?.item?.title, episode).joinToString(" — ").ifBlank { choice.label }
        _state.update {
            it.copy(playerUrl = url, playerStream = choice, playerAudioStream = audioChoice, playerAudioUrl = audioUrl, playerTitle = displayTitle, playerProgressId = progressId, playerResumePositionMs = resumePositionMs, playerSubtitles = choice.stream.subtitles, playbackStatus = null, playbackStarting = false, playbackProgress = null, toast = null)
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
        clearPlayBestSession()
        val current = _state.value
        val detail = current.details ?: return
        if (detail.item.mediaType != "tv") return
        val nextEpisode = current.episodeRows.sortedBy { it.episodeNumber }
            .firstOrNull { it.episodeNumber > detail.selectedEpisode }
        if (nextEpisode != null) {
            _state.update { it.copy(playerUrl = null, playerAudioUrl = null, playerAudioStream = null, playerSubtitles = emptyList(), details = detail.copy(selectedEpisode = nextEpisode.episodeNumber, streams = emptyList(), loading = true, error = null)) }
            loadStreams(detail.item, detail.details, detail.selectedSeason, nextEpisode.episodeNumber, autoPlay = true)
            return
        }
        val nextSeason = detail.details?.seasons?.firstOrNull { it.seasonNumber > detail.selectedSeason }
        if (nextSeason != null) {
            _state.update { it.copy(playerUrl = null, playerAudioUrl = null, playerAudioStream = null, playerSubtitles = emptyList(), details = detail.copy(selectedSeason = nextSeason.seasonNumber, selectedEpisode = 1, streams = emptyList(), loading = true, error = null), episodeRows = emptyList()) }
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
        clearPlayBestSession()
        playbackRequestId++
        seekableDownloadJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) { SeekableSourceCache.cancel() }
        _state.update { it.copy(playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null, playerProgressId = "", playerResumePositionMs = null, playerSubtitles = emptyList(), playbackStatus = null, playbackStarting = false) }
        viewModelScope.launch(Dispatchers.IO) { TorrentPlayback.stop() }
    }
    fun closeDetails() {
        clearPlayBestSession()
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
        _state.update { it.copy(details = null, episodeRows = emptyList(), episodeLoading = false, episodeError = null, playbackStatus = null, playbackStarting = false, sourceCheckInProgress = false, sourceCheckTotal = 0, sourceCheckCompleted = 0) }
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
