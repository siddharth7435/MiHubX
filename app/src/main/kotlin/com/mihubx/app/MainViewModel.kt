package com.mihubx.app

import android.app.Application
import android.content.Context
import android.os.SystemClock
import com.google.gson.JsonObject
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mihubx.app.data.AddonEntity
import com.mihubx.app.data.AppGraph
import com.mihubx.app.data.BrowsePageState
import com.mihubx.app.data.ContinueWatchingEntry
import com.mihubx.app.data.ContinueWatchingStore
import com.mihubx.app.data.defaultAddonPresets
import com.mihubx.app.data.DetailState
import com.mihubx.app.data.GenreFilter
import com.mihubx.app.data.HomeSection
import com.mihubx.app.data.ImdbSuEmbedProvider
import com.mihubx.app.data.LibraryEntity
import com.mihubx.app.data.MediaRef
import com.mihubx.app.data.ProviderPreset
import com.mihubx.app.data.ProviderEndpointCheck
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.SourceTrackScan
import com.mihubx.app.data.probeDirectSource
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
import com.mihubx.protocol.StremioRoutes
import com.mihubx.protocol.StreamAdvisoryRank
import com.mihubx.protocol.VideoResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private data class AddonCatalogSearch(val items: List<MediaRef>, val hasMore: Boolean, val catalogCount: Int)
private data class PlayBestPlan(val video: StreamChoice, val audio: StreamChoice? = null)
private data class RankedPlayBestChoice(
    val choice: StreamChoice,
    val rank: StreamAdvisoryRank,
    val direct: Boolean,
    val measured: SourceTrackScan? = null,
)
private data class RankedPlayBestPair(val video: RankedPlayBestChoice, val audio: RankedPlayBestChoice)
private data class SourceProbeResult(val candidate: RankedPlayBestChoice, val scan: SourceTrackScan?)

private fun resolutionPriority(candidate: RankedPlayBestChoice): Int {
    val scan = candidate.measured ?: return candidate.rank.resolution
    val tier = if (scan.videoDecoded) {
        VideoResolution.classify(scan.width, scan.height)
    } else {
        VideoResolution.classify(scan.trackWidth.takeIf { it > 0 } ?: scan.width,
            scan.trackHeight.takeIf { it > 0 } ?: scan.height)
    }
    return tier.rank.takeIf { tier != com.mihubx.protocol.VideoResolutionTier.UNKNOWN } ?: candidate.rank.resolution
}

private fun resolutionPixelCount(candidate: RankedPlayBestChoice): Long = candidate.measured?.let {
    if (it.videoDecoded) it.pixelCount
    else it.trackPixelCount.takeIf { pixels -> pixels > 0L } ?: it.width.toLong() * it.height
} ?: 0L

private fun isBetterPlayBestResolution(candidate: RankedPlayBestChoice, active: RankedPlayBestChoice): Boolean {
    val candidateRank = resolutionPriority(candidate)
    val activeRank = resolutionPriority(active)
    return candidateRank > activeRank || candidateRank == activeRank && resolutionPixelCount(candidate) > resolutionPixelCount(active)
}

private const val DEFAULT_ADDON_RETRY_DELAY_MS = 12L * 60L * 60L * 1000L
private const val MAX_PLAY_BEST_PAIR_HEADSTART = 3
private const val MAX_PLAY_BEST_PAIR_CANDIDATES = 24
private const val MAX_PLAY_BEST_EMBED_FALLBACKS = 6
private const val MAX_SIMULTANEOUS_SOURCE_PROBES = 3
private const val PLAY_BEST_SCAN_WINDOW_MS = 120_000L
private val PRIORITY_SCAN_RESOLUTIONS = setOf(0, 4, 6)

sealed class MainTab(val label: String, val icon: String) {
    data object Home : MainTab("Home", "⌂")
    data object Movies : MainTab("Movies", "▣")
    data object Series : MainTab("Series", "▤")
    data object Live : MainTab("Live", "◉")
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
    val addonConfigProviderKey: String? = null,
    val addonConfigValues: Map<String, String> = emptyMap(),
    val addonConfigBusy: Boolean = false,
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
    val sourceFailureReasons: Map<String, String> = emptyMap(),
    val autoFailoverOnFatal: Boolean = true,
    val showTorrentSources: Boolean = true,
    val backgroundTorrentPrefetch: Boolean = true,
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
    private var defaultAddonSetupJob: Job? = null
    private var streamScanJob: Job? = null
    private var sourceQualityScanJob: Job? = null
    private val sourceProbeSemaphore = Semaphore(MAX_SIMULTANEOUS_SOURCE_PROBES)
    private var searchRequestId = 0L
    private var browseRequestId = 0L
    private var detailsJob: Job? = null
    private var detailsRequestId = 0L
    private var episodeRequestId = 0L
    private var streamRequestId = 0L
    private var playbackRequestId = 0L
    private var seekableDownloadJob: Job? = null
    private var playBestScanJob: Job? = null
    private var torrentUpgradeJob: Job? = null
    private var activeTorrentUpgrade: RankedPlayBestChoice? = null
    private var torrentUpgradeStartedForSession = false
    private var playBestTorrentCandidates: List<RankedPlayBestChoice> = emptyList()
    private var playBestScanGeneration = 0L
    private var playBestPlans: List<PlayBestPlan> = emptyList()
    private var playBestPlanIndex = 0
    private var playBestAttemptsStarted = 0
    private var playBestScannedCount = 0
    private var playBestResumePositionMs: Long? = null
    private var lastEmbeddedPositionUpdateElapsedMs: Long = 0L
    @Volatile private var playBestSessionActive = false
    private var playBestProgressiveScanActive = false
    private var pendingBestUpgrade: RankedPlayBestChoice? = null
    private var activePlayBestChoice: RankedPlayBestChoice? = null
    private var activePlayBestPlan: PlayBestPlan? = null
    private val playBestCandidates = linkedMapOf<String, RankedPlayBestChoice>()
    private val playBestVisitedSources = mutableSetOf<String>()
    private val playBestVisitedPlans = mutableSetOf<String>()
    private val playBestWorkingPlans = mutableSetOf<String>()
    private val playBestPlanSeekability = ConcurrentHashMap<String, Boolean>()
    private var preservePlayBestSession = false
    private var pendingResumeEntry: ContinueWatchingEntry? = null
    private var lastPrefetchTriggeredProgressId: String? = null
    private val failedPlaybackSources = mutableSetOf<String>()
    private val sourceSeekability = ConcurrentHashMap<String, Boolean>()
    private val measuredSourceTracks = ConcurrentHashMap<String, SourceTrackScan>()
    private val recentSourceProbeFailures = ConcurrentHashMap<String, Long>()
    private val _state = MutableStateFlow(
        AppUiState(
            tmdbConfigured = !graph.secureStore.getTmdbToken().isNullOrBlank(),
            continueWatching = continueStore.all(),
            autoFailoverOnFatal = application.getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE)
                .getBoolean("auto_failover_on_fatal", true),
            showTorrentSources = application.getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE)
                .getBoolean("show_torrent_sources", true),
            backgroundTorrentPrefetch = TorrentPrefetchService.isPrefetchEnabled(application),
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
                        configureUrl = record.configureUrl ?: if (record.manifest.configurable || record.manifest.configurationRequired) {
                            StremioRoutes.configurePageUrl(record.manifestUrl)?.toString()
                        } else null,
                        manifestUrl = record.manifestUrl.toHttpUrlOrNull()?.host ?: "Saved provider",
                        configFields = record.manifest.config,
                        configurable = record.manifest.configurable,
                        configurationRequired = record.manifest.configurationRequired,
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
        ensureDefaultAddonsInstalled()
        if (_state.value.continueWatching.isNotEmpty()) TorrentPrefetchService.start(application)
    }

    private fun ensureDefaultAddonsInstalled() {
        if (defaultAddonSetupJob?.isActive == true) return
        val preferences = getApplication<Application>().getSharedPreferences("mihubx_addon_defaults", Context.MODE_PRIVATE)
        defaultAddonSetupJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val pending = mutableListOf<ProviderPreset>()
            for (preset in defaultAddonPresets) {
                if (preferences.getLong(defaultAddonRetryKey(preset), 0L) <= now &&
                    !graph.addonRepository.isInstalled(preset.manifestUrl)
                ) pending += preset
            }
            if (pending.isEmpty()) return@launch
            _state.update { it.copy(providerMessage = "Setting up ${pending.size} requested add-ons in the background…") }
            val outcomes = supervisorScope {
                pending.map { preset ->
                    async(Dispatchers.IO) {
                        val result = graph.addonRepository.validateAndInstall(preset.manifestUrl, preset.configureUrl)
                        val retryKey = defaultAddonRetryKey(preset)
                        if (result.isSuccess) preferences.edit().remove(retryKey).apply()
                        else preferences.edit().putLong(retryKey, System.currentTimeMillis() + DEFAULT_ADDON_RETRY_DELAY_MS).apply()
                        preset.name to result.isSuccess
                    }
                }.awaitAll()
            }
            val installed = outcomes.count { it.second }
            val unavailable = outcomes.filterNot { it.second }.map { it.first }
            if (installed > 0) {
                loadProviderCatalogs()
                _state.value.details?.let { detail ->
                    loadStreams(detail.item, detail.details, detail.selectedSeason, detail.selectedEpisode)
                }
            }
            val message = when {
                unavailable.isEmpty() -> "${installed} requested add-ons installed. Stream results still depend on each provider's configuration and availability."
                installed == 0 -> "Requested add-ons could not be reached: ${unavailable.joinToString()}. MiHubX will retry in 12 hours; you can also retry from Suggested Manifests."
                else -> "$installed requested add-ons installed; unavailable for now: ${unavailable.joinToString()}. Automatic retry in 12 hours."
            }
            _state.update { it.copy(providerMessage = message) }
            if (installed > 0 && _state.value.backgroundTorrentPrefetch && continueStore.all().isNotEmpty()) {
                TorrentPrefetchService.start(getApplication())
            }
        }
    }

    private fun defaultAddonRetryKey(preset: ProviderPreset): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(preset.manifestUrl.toByteArray())
        return "retry_" + digest.joinToString("") { "%02x".format(it) }
    }

    private val tabHistory = mutableListOf<MainTab>()

    fun setTorrentSourcesVisible(enabled: Boolean) {
        getApplication<Application>().getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE)
            .edit().putBoolean("show_torrent_sources", enabled).apply()
        _state.update { it.copy(showTorrentSources = enabled) }
        _state.value.details?.let { detail ->
            loadStreams(detail.item, detail.details, detail.selectedSeason, detail.selectedEpisode, preserveFailures = true)
        }
    }

    fun setBackgroundTorrentPrefetch(enabled: Boolean) {
        TorrentPrefetchService.setPrefetchEnabled(getApplication(), enabled)
        _state.update { it.copy(backgroundTorrentPrefetch = enabled) }
        if (enabled) {
            if (continueStore.all().isNotEmpty()) TorrentPrefetchService.start(getApplication())
        } else {
            TorrentPrefetchService.stop(getApplication())
        }
    }

    fun setAutoFailoverOnFatal(enabled: Boolean) {
        getApplication<Application>().getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE)
            .edit().putBoolean("auto_failover_on_fatal", enabled).apply()
        _state.update { it.copy(autoFailoverOnFatal = enabled) }
    }

    fun refreshCurrentSources() {
        val current = _state.value
        val detail = current.details ?: return
        loadStreams(detail.item, detail.details, detail.selectedSeason, detail.selectedEpisode, preserveFailures = true)
    }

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
            MainTab.Live -> loadBrowse("live")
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
        _state.update { current ->
            current.copy(browse = if (append) current.browse.copy(loading = true, error = null) else BrowsePageState(loading = true))
        }
        if (type != "live" && !graph.secureStore.getTmdbToken().isNullOrBlank()) {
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
            val catalogTypes = if (type == "live") setOf("tv", "channel", "live") else setOf(stremioType(type))
            val querySpecs = enabled.flatMap { entity ->
                val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@flatMap emptyList()
                manifest.catalogs.filter { catalog ->
                    catalog.type in catalogTypes &&
                        manifest.supports("catalog", catalog.type) &&
                        catalog.extra.none { it.required && !it.name.equals("skip", true) } &&
                        (page == 1 || catalog.extra.any { it.name.equals("skip", true) })
                }.map { entity to it }
            }.take(40)
            val outcomes = supervisorScope {
                querySpecs.map { (entity, catalog) -> async {
                    val extra = if (catalog.extra.any { it.name.equals("skip", true) }) mapOf("skip" to ((page - 1) * 20).toString()) else emptyMap()
                    val metas = runCatchingCancellable { graph.addonRepository.getCatalog(entity, catalog.type, catalog.id, extra) }.getOrDefault(emptyList())
                    metas.take(40).mapNotNull { meta -> meta.toMediaRef(entity.providerKey)?.let { item -> if (type == "live") item.copy(mediaType = "live") else item } } to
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
        sourceQualityScanJob?.cancel()
        sourceQualityScanJob = null
        val requestId = ++detailsRequestId
        episodeRequestId++
        streamRequestId++
        _state.update { it.copy(details = DetailState(item), episodeRows = emptyList(), episodeLoading = false, episodeError = null, failedSourceKeys = emptySet(), sourceFailureReasons = emptyMap()) }
        detailsJob = viewModelScope.launch {
            val providers = graph.database.addons().enabled().sortedBy { providerPriority(it.name) }
            var details: TmdbDetails? = null
            if (item.tmdbId != null && !graph.secureStore.getTmdbToken().isNullOrBlank()) {
                runCatching { graph.tmdbRepository.details(item) }.onSuccess { details = it }
            }
            if (requestId != detailsRequestId) return@launch
            var addonMeta: JsonObject? = null
            val needsAddonMeta = details == null || (item.mediaType == "tv" && details.seasons.none { it.seasonNumber > 0 })
            val metaId = item.imdbId ?: item.contentId
            if (needsAddonMeta && metaId != null) {
                val type = stremioType(item.mediaType)
                val metaProviders = providers.mapNotNull { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest
                        ?: return@mapNotNull null
                    if (manifest.supports("meta", type, metaId)) entity else null
                }.sortedWith(compareBy<AddonEntity> { it.providerKey != item.providerId }.thenBy { providerPriority(it.name) }).take(6)
                val metaResults = supervisorScope {
                    metaProviders.map { entity -> async {
                        entity to runCatchingCancellable { graph.addonRepository.getMeta(entity, type, metaId) }.getOrNull()
                    } }.awaitAll()
                }
                addonMeta = metaResults.firstNotNullOfOrNull { (_, meta) ->
                    meta?.takeIf { it.has("videos") || it.has("name") || it.has("description") }
                }
            }
            if (requestId != detailsRequestId) return@launch
            val addonEpisodes = parseAddonEpisodes(addonMeta)
            val addonSeasons = addonEpisodes.map { it.seasonNumber }.distinct().sorted()
            val enriched = details?.toMediaRef() ?: item.copy(
                title = addonMeta?.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: item.title,
                overview = addonMeta?.get("description")?.takeIf { it.isJsonPrimitive }?.asString ?: item.overview,
            )
            val availableSeasons = details?.seasons.orEmpty().map { it.seasonNumber }
                .filter { it > 0 }.ifEmpty { addonSeasons }
            val initialSeason = resumeSeason ?: availableSeasons.firstOrNull() ?: 1
            val initialEpisode = resumeEpisode ?: 1
            val hasTmdbEpisodes = details?.seasons?.any { it.seasonNumber > 0 } == true
            _state.update {
                it.copy(
                    details = DetailState(
                        enriched, details, loading = true, selectedSeason = initialSeason,
                        selectedEpisode = initialEpisode, availableSeasons = availableSeasons,
                    ),
                    episodeRows = if (hasTmdbEpisodes) emptyList() else addonEpisodes,
                    episodeLoading = hasTmdbEpisodes,
                    episodeError = if (item.mediaType == "tv" && availableSeasons.isEmpty()) "This provider did not return episode metadata. Try another catalog or add a TMDB token." else null,
                )
            }
            if (details != null && hasTmdbEpisodes) {
                loadEpisodes(details.id, initialSeason)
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
            _state.update { it.copy(episodeRows = episodes.map { episode -> episode.copy(seasonNumber = season) }, episodeLoading = false, episodeError = null) }
        }.onFailure { error ->
            _state.update { it.copy(episodeRows = emptyList(), episodeLoading = false, episodeError = error.message?.take(140) ?: "Could not load episodes") }
        }
    }

    fun selectSeason(season: Int) {
        val detail = _state.value.details ?: return
        if (season == detail.selectedSeason) return
        episodeRequestId++
        val hasTmdbSeason = detail.details?.seasons?.any { it.seasonNumber == season } == true
        _state.update {
            it.copy(
                details = detail.copy(selectedSeason = season, selectedEpisode = 1),
                episodeRows = if (hasTmdbSeason) emptyList() else it.episodeRows,
                episodeLoading = hasTmdbSeason,
                episodeError = null,
            )
        }
        if (hasTmdbSeason) detail.details?.let { tmdb -> viewModelScope.launch { loadEpisodes(tmdb.id, season) } }
        loadStreams(detail.item, detail.details, season, 1)
    }

    fun selectEpisode(episode: Int) {
        val detail = _state.value.details ?: return
        if (episode == detail.selectedEpisode && detail.loading) return
        _state.update { it.copy(details = detail.copy(selectedEpisode = episode)) }
        loadStreams(detail.item, detail.details, detail.selectedSeason, episode)
    }

    private fun loadStreams(
        item: MediaRef,
        details: TmdbDetails?,
        season: Int,
        episode: Int,
        autoPlay: Boolean = false,
        preserveFailures: Boolean = false,
    ) {
        if (!preserveFailures) failedPlaybackSources.clear()
        val requestId = ++streamRequestId
        streamScanJob?.cancel()
        sourceQualityScanJob?.cancel()
        sourceQualityScanJob = null
        _state.update { state ->
            state.copy(
                details = state.details?.copy(
                    loading = true, error = null,
                    streams = if (preserveFailures) state.details?.streams.orEmpty() else emptyList(),
                    endpointChecks = if (preserveFailures) state.details?.endpointChecks.orEmpty() else emptyList(),
                    sourceTrackScans = if (preserveFailures) state.details?.sourceTrackScans.orEmpty() else emptyMap(),
                    sourceScanStatus = null,
                ),
                failedSourceKeys = if (preserveFailures) state.failedSourceKeys else emptySet(),
                sourceFailureReasons = if (preserveFailures) state.sourceFailureReasons else emptyMap(),
            )
        }
        streamScanJob = viewModelScope.launch {
            val providers = graph.database.addons().enabled()
                .filterNot { provider ->
                    provider.name.equals("Showbox", true) || provider.name.equals("InfiniTerra", true) ||
                        (provider.name.equals("LooStream", true) &&
                            graph.secureStore.decryptOrNull(provider.manifestUrlCipher)?.toHttpUrlOrNull()?.let {
                                it.host.equals("loostream.watcher6.de5.net", true) && it.encodedPath == "/manifest.json"
                            } == true)
                }
                .sortedBy { providerPriority(it.name) }
            val base = details?.imdb ?: item.contentId
                ?: item.key.substringAfterLast(':').takeIf(String::isNotBlank)
            val protocolType = stremioType(item.mediaType)
            val id = base?.let { if (item.mediaType == "tv") "$it:$season:$episode" else it }
            val streamTypes = if (item.mediaType == "live") listOf("tv", "channel", "live") else listOf(protocolType)
            val compatible = if (id == null) emptyList() else providers.mapNotNull { entity ->
                val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
                val supportedType = streamTypes.firstOrNull { manifest.supports("stream", it, id) } ?: return@mapNotNull null
                entity to supportedType
            }
            val (outcomes, flixResult) = supervisorScope {
                val native = async {
                    runCatchingCancellable { graph.flixVisionRepository.scan(item, season, episode, details?.imdb ?: item.imdbId) }
                }
                val addonResults = compatible.map { (entity, resourceType) -> async {
                    Triple(entity, resourceType, runCatchingCancellable { graph.addonRepository.getStreams(entity, resourceType, id!!) })
                } }.awaitAll()
                addonResults to native.await()
            }
            val streamMediaId = id ?: item.key
            val flixScan = flixResult.getOrNull()
            val nativeStreams = flixScan?.streams.orEmpty()
            val imdbSuChoice = ImdbSuEmbedProvider.movieChoice(
                details?.imdb ?: item.imdbId ?: item.contentId?.takeIf { it.startsWith("tt", ignoreCase = true) },
                item.mediaType,
            )
            val returned = outcomes.flatMap { (entity, resourceType, result) ->
                result.getOrDefault(emptyList())
                    .map { StreamChoice(entity.providerKey, entity.name, it, id!!, resourceType) }
                    .filter { !it.torrentPlayable || graph.addonRepository.isApprovedTorrentProvider(entity) }
            } + nativeStreams.map { stream ->
                val flowNumber = Regex("FVSTREAM\\s+(\\d+)", RegexOption.IGNORE_CASE).find(stream.name.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                val nativeKey = flowNumber?.let { "flixvision-fvstream$it" } ?: "flixvision-fvstream"
                val nativeProvider = when (flowNumber) {
                    null -> "FVSTREAM · AllMovieLand"
                    2 -> "FVSTREAM 2 · StreamingUnity"
                    3 -> "FVSTREAM 3 · VixSrc/Vixcloud"
                    4 -> "FVSTREAM 4 · VidSrc/Cloudnestra"
                    6 -> "FVSTREAM 6 · Framex"
                    7 -> "FVSTREAM 7 · Xpass"
                    8 -> "FVSTREAM 8 · Cinejoy/VidSrc"
                    else -> "FVSTREAM 5 · FlixVision"
                }
                StreamChoice(nativeKey, nativeProvider, stream, streamMediaId, protocolType)
            } + listOfNotNull(imdbSuChoice)
            // Keep provider-specific copies of the same URL: their auth headers and health may differ.
            val showTorrents = _state.value.showTorrentSources
            val unique = returned.asSequence().distinctBy { it.sourceKey }
                .filter { showTorrents || !it.torrentPlayable }
                .sortedWith(compareBy<StreamChoice> { providerPriority(it.providerName) }
                    .thenByDescending { it.advisoryRank }.thenByDescending { it.playableUrl != null })
                .toList()
            val failures = outcomes.count { it.third.isFailure }
            val nativeQueried = item.mediaType in setOf("movie", "tv", "series")
            val totalFailedRequests = failures + if (nativeQueried && flixResult.isFailure) 1 else 0
            val totalStreamRequests = compatible.size + if (nativeQueried) 1 else 0
            val playable = unique.count(StreamChoice::isPlayable)
            val outcomeByProvider = outcomes.associateBy { it.first.providerKey }
            val endpointChecks = providers.map { entity ->
                val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest
                when {
                    id == null -> ProviderEndpointCheck(entity.name, "Not queried: no usable title ID", false)
                    manifest == null -> ProviderEndpointCheck(entity.name, "Not queried: invalid saved manifest", false)
                    streamTypes.none { manifest.supports("stream", it, id) } -> ProviderEndpointCheck(entity.name, "Not queried: no compatible live/episode resource for this ID", false)
                    else -> {
                        val outcome = outcomeByProvider[entity.providerKey]
                        val resourceType = outcome?.second ?: streamTypes.first { manifest.supports("stream", it, id) }
                        val result = outcome?.third
                        when {
                            result == null -> ProviderEndpointCheck(entity.name, "Not queried", false)
                            result.isSuccess -> {
                                val streams = result.getOrNull().orEmpty()
                                val playableCount = streams.count { stream ->
                                    StreamChoice(entity.providerKey, entity.name, stream, id!!, resourceType).isPlayable
                                }
                                val setupUrl = streams.asSequence().mapNotNull { it.externalUrl }
                                    .mapNotNull { it.toHttpUrlOrNull()?.takeIf { url -> url.isHttps && url.username.isEmpty() && url.password.isEmpty() }?.toString() }
                                    .firstOrNull()
                                val setupRequired = streams.any { stream ->
                                    val text = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ").lowercase()
                                    listOf("invalid api key", "invalid configuration", "not authenticated", "requires authentication", "requires personal authentication", "setup first", "set up infini", "pseudo requis").any(text::contains)
                                }
                                when {
                                    setupRequired -> ProviderEndpointCheck(entity.name, "Provider reports configuration/authentication required", false, setupUrl)
                                    playableCount > 0 -> ProviderEndpointCheck(entity.name, "Endpoint replied: $playableCount playable stream(s)", true)
                                    setupUrl != null -> ProviderEndpointCheck(entity.name, "Setup link returned; no media stream", false, setupUrl)
                                    streams.isEmpty() -> ProviderEndpointCheck(entity.name, "Endpoint replied: no streams", false)
                                    else -> ProviderEndpointCheck(entity.name, "Endpoint replied: ${streams.size} non-playable result(s)", false)
                                }
                            }
                            else -> {
                                val failure = result.exceptionOrNull()
                                val safeMessage = failure?.message?.takeIf {
                                    it.startsWith("Provider returned HTTP ") || it.startsWith("Provider redirected")
                                }
                                    ?: "Request failed (${failure?.javaClass?.simpleName ?: "unknown error"})"
                                ProviderEndpointCheck(entity.name, safeMessage, false)
                            }
                        }
                    }
                }
            } + (flixScan?.checks ?: listOf(
                ProviderEndpointCheck(
                    "Native FVSTREAM",
                    "Request failed (${flixResult.exceptionOrNull()?.javaClass?.simpleName ?: "unknown error"})",
                    false,
                ),
            )) + listOfNotNull(imdbSuChoice?.let {
                ProviderEndpointCheck("PlayIMDb embed", "Built-in movie embed route ready; web player checked when opened", true)
            })
            if (requestId != streamRequestId) return@launch
            val activeDetail = _state.value.details
            if (activeDetail == null || activeDetail.item.key != item.key || activeDetail.selectedSeason != season || activeDetail.selectedEpisode != episode) return@launch
            val diagnostic = when {
                providers.isEmpty() && unique.isEmpty() -> "No Stremio add-ons are enabled, and native FVSTREAM direct-source lookup returned no playable source. Provider status is listed below."
                id == null && unique.isEmpty() -> "No add-on-compatible content ID is available. FVSTREAM 5 still searched by title; FVSTREAM 6 needs a numeric TMDB ID. Check provider status below."
                compatible.isEmpty() && unique.isEmpty() -> "${providers.size} enabled add-on(s), but none advertises stream support for $protocolType IDs${id?.let { " like ${it.take(40)}" }.orEmpty()}. Native FVSTREAM direct-source lookup returned no playable source."
                totalStreamRequests > 0 && totalFailedRequests == totalStreamRequests -> "All $totalFailedRequests source request(s) failed. Check provider/network status below, then refresh."
                totalFailedRequests > 0 && unique.isEmpty() -> "$totalFailedRequests of $totalStreamRequests source request(s) failed; the others returned no playable sources. Check status below."
                unique.isEmpty() && !showTorrents && returned.any(StreamChoice::torrentPlayable) -> "Torrent results are hidden. Turn them on in Add-ons → Torrent Sources to display or play them."
                unique.isEmpty() -> "${compatible.size} compatible provider(s) responded with no stream results for this title/episode."
                playable == 0 && unique.any { !it.stream.infoHash.isNullOrBlank() } -> "${unique.size} result(s) include a torrent hash, but it is malformed and cannot be started."
                playable == 0 && unique.any { it.stream.url?.startsWith("http://", ignoreCase = true) == true } -> "${unique.size} HTTP stream(s) were advertised but could not be parsed as media URLs."
                playable == 0 -> "${unique.size} stream result(s) were returned, but none is a supported HTTP(S) URL or valid torrent hash."
                else -> null
            }
            _state.update { state -> state.copy(
                details = state.details?.copy(streams = unique, endpointChecks = endpointChecks, loading = false, error = diagnostic),
            ) }
            val viable = unique.filter(StreamChoice::isPlayable)
            val pendingResume = pendingResumeEntry
            if (!autoPlay) startSourceQualityScan(item.key, season, episode, unique, requestId)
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
                    _state.update { it.copy(toast = "The previous source is unavailable and no playable alternative was returned.") }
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

    private fun startSourceQualityScan(
        itemKey: String,
        season: Int,
        episode: Int,
        streams: List<StreamChoice>,
        streamRequest: Long,
    ) {
        sourceQualityScanJob?.cancel()
        val candidates = streams.asSequence()
            .filter { it.isPlayable && !it.isNativeEmbed && it.playableUrl != null }
            .filter { it.advisoryRank.resolution in PRIORITY_SCAN_RESOLUTIONS }
            .distinctBy { it.sourceIdentity() }
            .toList()
        if (candidates.isEmpty()) {
            _state.update { state -> state.copy(details = state.details?.copy(sourceScanStatus = "No direct unlisted, 4K+, or 1080p sources to scan.")) }
            return
        }
        sourceQualityScanJob = viewModelScope.launch {
            // Let a just-dismissed PlayerView release its decoder before starting probe players.
            delay(1_000L)
            while (streamRequest == streamRequestId) {
                val current = _state.value.details
                if (current?.item?.key != itemKey || current.selectedSeason != season || current.selectedEpisode != episode) break
                if (_state.value.playerUrl != null || _state.value.playbackStarting) {
                    delay(5_000L)
                    continue
                }
                val completed = AtomicInteger(0)
                _state.update { state -> state.copy(details = state.details?.copy(sourceScanStatus = "Scanning ${candidates.size} eligible direct sources · unlisted, 4K+, and 1080p only · 3 at a time.")) }
                supervisorScope {
                    candidates.map { choice -> async(Dispatchers.IO) {
                        sourceProbeSemaphore.withPermit {
                            val sourceId = choice.sourceIdentity()
                            val result = try {
                                probeDirectSource(getApplication<Application>(), choice)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            if (result != null && streamRequest == streamRequestId) {
                                measuredSourceTracks[sourceId] = result
                                result.seekable?.let { sourceSeekability[sourceId] = it }
                                recentSourceProbeFailures.remove(sourceId)
                                withContext(Dispatchers.Main.immediate) {
                                    _state.update { state ->
                                        if (streamRequest != streamRequestId) state else state.copy(details = state.details?.let { detail ->
                                            detail.copy(sourceTrackScans = detail.sourceTrackScans + (choice.sourceKey to result))
                                        })
                                    }
                                }
                            } else if (streamRequest == streamRequestId) {
                                recentSourceProbeFailures[sourceId] = System.currentTimeMillis()
                            }
                            val finished = completed.incrementAndGet()
                            withContext(Dispatchers.Main.immediate) {
                                _state.update { state ->
                                    if (streamRequest != streamRequestId) state else state.copy(details = state.details?.copy(
                                        sourceScanStatus = "Continuous scan · $finished/${candidates.size} eligible direct sources checked; next pass in 60 seconds."
                                    ))
                                }
                            }
                        }
                    } }.awaitAll()
                }
                delay(60_000L)
            }
        }
    }

    private fun resumeSourceQualityScan() {
        val detail = _state.value.details ?: return
        if (detail.streams.isNotEmpty() && _state.value.playerUrl == null && !_state.value.playbackStarting) {
            startSourceQualityScan(detail.item.key, detail.selectedSeason, detail.selectedEpisode, detail.streams, streamRequestId)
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
        if (_state.value.backgroundTorrentPrefetch && continueStore.all().isNotEmpty()) {
            TorrentPrefetchService.start(getApplication())
        }
    }

    fun recordLivePlaybackPosition(positionMs: Long) {
        val position = positionMs.coerceAtLeast(0L)
        _state.update { state ->
            if (state.playerUrl != null) state.copy(playerResumePositionMs = position) else state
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
            if (_state.value.backgroundTorrentPrefetch && continueStore.all().isNotEmpty()) {
                TorrentPrefetchService.start(getApplication())
            }
            return
        }
        if (positionMs < 15_000L) return
        val episode = if (detail.item.mediaType == "tv") current.episodeRows.firstOrNull { it.seasonNumber == detail.selectedSeason && it.episodeNumber == detail.selectedEpisode } else null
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
        if (_state.value.backgroundTorrentPrefetch && lastPrefetchTriggeredProgressId != progressId) {
            lastPrefetchTriggeredProgressId = progressId
            TorrentPrefetchService.start(getApplication())
        }
    }

    private fun clearPlayBestSession() {
        playBestScanGeneration++
        torrentUpgradeJob?.cancel()
        torrentUpgradeJob = null
        activeTorrentUpgrade = null
        torrentUpgradeStartedForSession = false
        playBestTorrentCandidates = emptyList()
        TorrentPlayback.cancelPrefetch()
        playBestScanJob?.cancel()
        playBestScanJob = null
        playBestPlans = emptyList()
        playBestPlanIndex = 0
        playBestAttemptsStarted = 0
        playBestScannedCount = 0
        playBestResumePositionMs = null
        lastEmbeddedPositionUpdateElapsedMs = 0L
        playBestSessionActive = false
        playBestProgressiveScanActive = false
        pendingBestUpgrade = null
        activePlayBestChoice = null
        activePlayBestPlan = null
        playBestCandidates.clear()
        playBestVisitedSources.clear()
        playBestVisitedPlans.clear()
        playBestWorkingPlans.clear()
        playBestPlanSeekability.clear()
    }

    fun playBestStream() = startPlayBest(resetFailedHistory = true)

    private fun startPlayBest(resetFailedHistory: Boolean) {
        clearPlayBestSession()
        TorrentPrefetchService.stopForPlayback(getApplication())
        val qualityScanToStop = sourceQualityScanJob
        qualityScanToStop?.cancel()
        sourceQualityScanJob = null
        _state.update { state -> state.copy(details = state.details?.copy(sourceScanStatus = "Paused during Play Best preflight.")) }
        if (resetFailedHistory) failedPlaybackSources.clear()
        val state = _state.value
        playBestResumePositionMs = state.playerResumePositionMs
        if (state.playerUrl != null) {
            _state.update { it.copy(playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null, playerSubtitles = emptyList()) }
        }
        val previouslyFailedKeys = state.failedSourceKeys
        val streamChoices = state.details?.streams.orEmpty()
        val requestId = ++playbackRequestId
        val scanGeneration = ++playBestScanGeneration
        playBestProgressiveScanActive = true
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = "Starting the best advertised direct source; checking other direct tracks while buffering all torrent candidates…",
                playbackProgress = null,
                toast = null,
            )
        }
        val scanDeadlineElapsedMs = SystemClock.elapsedRealtime() + PLAY_BEST_SCAN_WINDOW_MS
        playBestScanJob = viewModelScope.launch {
            qualityScanToStop?.join()
            if (requestId != playbackRequestId) return@launch
            val rawCandidates = withContext(Dispatchers.IO) {
                streamChoices.asSequence()
                    .filter(StreamChoice::isPlayable)
                    .distinctBy { it.sourceIdentity() }
                    .map { choice -> RankedPlayBestChoice(choice, choice.advisoryRank, choice.playableUrl != null && !choice.isNativeEmbed) }
                    .toList()
            }
            if (requestId != playbackRequestId || scanGeneration != playBestScanGeneration) return@launch
            val directChoices = rawCandidates.filter { it.direct }
            val priorityDirectChoices = directChoices.filter { it.choice.advisoryRank.resolution in PRIORITY_SCAN_RESOLUTIONS }
            val nowMs = System.currentTimeMillis()
            val toProbe = priorityDirectChoices.filter { candidate ->
                val key = candidate.choice.sourceIdentity()
                measuredSourceTracks[key] == null && (nowMs - (recentSourceProbeFailures[key] ?: 0L) > 60_000L)
            }

            fun sortCandidates(values: List<RankedPlayBestChoice>) = values.sortedWith(
                compareBy<RankedPlayBestChoice> {
                    when {
                        it.choice.isImdbSuEmbed -> -1
                        it.direct -> 0
                        it.choice.torrentPlayable -> 1
                        else -> 2
                    }
                }
                    .thenByDescending(::resolutionPriority)
                    .thenBy {
                        if (it.choice.isNativeEmbed) 2 else seekabilityOrder(
                            sourceSeekability[it.choice.sourceIdentity()] ?: it.measured?.seekable,
                        )
                    }
                    .thenBy { it.choice.sourceKey in previouslyFailedKeys }
                    .thenBy { when {
                        it.measured?.videoDecoded == true -> 0
                        it.measured?.hasVideoTrack == true -> 1
                        it.measured == null && it.direct -> 2
                        it.measured != null -> 3
                        else -> 4
                    } }
                    .thenByDescending(::resolutionPixelCount)
                    .thenBy { providerPriority(it.choice.providerName) }
                    .thenByDescending { it.rank }
                    .thenByDescending { it.direct },
            )

            fun makeFallbackPlans(values: List<RankedPlayBestChoice>): List<PlayBestPlan> = values.asSequence()
                .filter { candidate ->
                    candidate.choice.sourceKey !in previouslyFailedKeys &&
                        candidate.choice.isPlayable && (candidate.measured?.hasVideoTrack ?: true)
                }
                .map { PlayBestPlan(it.choice) }
                .toList()

            var candidates = sortCandidates(rawCandidates.map { candidate ->
                candidate.copy(measured = measuredSourceTracks[candidate.choice.sourceIdentity()])
            })
            playBestCandidates.clear()
            candidates.forEach { playBestCandidates[it.choice.sourceIdentity()] = it }
            playBestTorrentCandidates = candidates.filter { it.choice.torrentPlayable && !it.direct }
            var fallbackPlans = makeFallbackPlans(candidates)
            val playbackStarted = AtomicBoolean(false)
            fun startProgressiveChoice(candidate: RankedPlayBestChoice) {
                if (!playbackStarted.compareAndSet(false, true)) return
                val choice = candidate.choice
                activePlayBestChoice = candidate
                val existingIndex = fallbackPlans.indexOfFirst { it.video.sourceIdentity() == choice.sourceIdentity() }
                if (existingIndex < 0) fallbackPlans = listOf(PlayBestPlan(choice)) + fallbackPlans
                val selectedIndex = if (existingIndex < 0) 0 else existingIndex
                activePlayBestPlan = PlayBestPlan(choice)
                playBestVisitedPlans += playBestPlanIdentity(choice, null)
                playBestVisitedSources += choice.sourceIdentity()
                playBestPlans = fallbackPlans
                playBestPlanIndex = selectedIndex + 1
                playBestSessionActive = true
                playBestAttemptsStarted++
                _state.update { stateNow -> stateNow.copy(
                    playbackStarting = true,
                    playbackStatus = "Starting ${choice.providerName} now; scanning remaining sources in the background…",
                    playbackProgress = null,
                    toast = null,
                ) }
                preservePlayBestSession = true
                try {
                    play(choice, playBestResumePositionMs)
                } finally {
                    preservePlayBestSession = false
                }
            }

            // Do not hold playback for preflight: start the best advertised/known-seekable option,
            // then let probes and the real player correct provider claims as evidence arrives.
            fallbackPlans.firstOrNull()?.video?.let { choice ->
                candidates.firstOrNull { it.choice.sourceIdentity() == choice.sourceIdentity() }?.let(::startProgressiveChoice)
            }

            val probeCompleted = AtomicInteger(0)
            val initialDecodeIds = toProbe.take(MAX_SIMULTANEOUS_SOURCE_PROBES)
                .mapTo(mutableSetOf()) { it.choice.sourceIdentity() }
            val initialDecodeResults = linkedMapOf<String, RankedPlayBestChoice>()
            val upgradeFrameProbeAttempted = mutableSetOf<String>()
            if (toProbe.isNotEmpty()) {
                _state.update { stateNow -> stateNow.copy(
                    playbackStatus = if (playbackStarted.get()) stateNow.playbackStatus
                        else "Playing the best advertised source while checking up to 3 candidates for seekability and actual tracks.",
                ) }
                val resultChannel = Channel<SourceProbeResult>(Channel.UNLIMITED)
                supervisorScope {
                    val workers = toProbe.map { candidate ->
                        async(Dispatchers.IO) {
                            val result = try {
                                val remainingMs = scanDeadlineElapsedMs - SystemClock.elapsedRealtime()
                                if (remainingMs <= 0L) null else withTimeoutOrNull(remainingMs) {
                                    sourceProbeSemaphore.withPermit {
                                        probeDirectSource(
                                            getApplication<Application>(), candidate.choice,
                                            decodeFrame = !playbackStarted.get(),
                                        )
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            resultChannel.send(SourceProbeResult(candidate.copy(measured = result), result))
                        }
                    }
                    var initialCompleted = 0
                    repeat(toProbe.size) {
                        var result = resultChannel.receive()
                        var candidate = result.candidate
                        val sourceId = candidate.choice.sourceIdentity()
                        val active = activePlayBestChoice
                        val firstScan = result.scan
                        if (SystemClock.elapsedRealtime() < scanDeadlineElapsedMs &&
                            playbackStarted.get() && firstScan != null && firstScan.hasVideoTrack &&
                            !firstScan.videoDecoded && active != null &&
                            isBetterPlayBestResolution(candidate, active) &&
                            upgradeFrameProbeAttempted.add(sourceId)) {
                            val remainingMs = scanDeadlineElapsedMs - SystemClock.elapsedRealtime()
                            val decoded = runCatching {
                                withTimeoutOrNull(remainingMs) {
                                    sourceProbeSemaphore.withPermit {
                                        probeDirectSource(getApplication<Application>(), candidate.choice, decodeFrame = true)
                                    }
                                }
                            }.getOrNull()
                            if (decoded != null) {
                                candidate = candidate.copy(measured = decoded)
                                result = SourceProbeResult(candidate, decoded)
                            }
                        }
                        val previousActive = activePlayBestChoice
                        val previousScan = previousActive?.takeIf {
                            it.choice.sourceIdentity() == sourceId
                        }?.measured
                        val incomingScan = candidate.measured
                        if (previousScan?.videoDecoded == true && incomingScan?.videoDecoded != true) {
                            candidate = candidate.copy(measured = previousScan.copy(
                                tracksInspected = incomingScan?.tracksInspected ?: previousScan.tracksInspected,
                                seekable = incomingScan?.seekable ?: previousScan.seekable,
                                trackWidth = incomingScan?.trackWidth?.takeIf { it > 0 } ?: previousScan.trackWidth,
                                trackHeight = incomingScan?.trackHeight?.takeIf { it > 0 } ?: previousScan.trackHeight,
                                audioTracks = incomingScan?.audioTracks?.takeIf { it.isNotEmpty() } ?: previousScan.audioTracks,
                            ))
                            result = SourceProbeResult(candidate, candidate.measured)
                        }
                        val choice = candidate.choice
                        val completed = probeCompleted.incrementAndGet()
                        if (sourceId in initialDecodeIds) {
                            initialCompleted++
                            initialDecodeResults[sourceId] = candidate
                        }
                        if (result.scan != null) {
                            measuredSourceTracks[sourceId] = result.scan
                            result.scan.seekable?.let { sourceSeekability[sourceId] = it }
                            recentSourceProbeFailures.remove(sourceId)
                        } else {
                            recentSourceProbeFailures[sourceId] = System.currentTimeMillis()
                        }
                        playBestCandidates[sourceId] = candidate
                        if (activePlayBestChoice?.choice?.sourceIdentity() == sourceId) {
                            activePlayBestChoice = candidate
                        }
                        if (scanGeneration == playBestScanGeneration) {
                            _state.update { stateNow ->
                                if (stateNow.details?.item?.key != state.details?.item?.key) stateNow else stateNow.copy(
                                    details = stateNow.details?.let { detail ->
                                        detail.copy(
                                            sourceTrackScans = result.scan?.let { scan -> detail.sourceTrackScans + (choice.sourceKey to scan) }
                                                ?: detail.sourceTrackScans,
                                            sourceScanStatus = "Play Best scan $completed/${toProbe.size} · ${if (playbackStarted.get()) "playback continues during remaining probes" else "looking for the first working source"}.",
                                        )
                                    },
                                )
                            }
                        }
                        if (!playbackStarted.get() && result.scan?.videoDecoded == true) {
                            startProgressiveChoice(result.candidate)
                        } else if (playbackStarted.get()) {
                            considerPlayBestUpgrade(candidate)
                        }
                        if (!playbackStarted.get() && initialDecodeIds.isNotEmpty() && initialCompleted >= initialDecodeIds.size) {
                            val firstTrackFallback = initialDecodeResults.values
                                .filter { it.measured?.hasVideoTrack == true }
                                .maxWithOrNull(compareBy<RankedPlayBestChoice> { resolutionPriority(it) }
                                    .thenBy { it.measured?.trackPixelCount ?: 0L })
                            val firstAvailable = firstTrackFallback ?: candidates.firstOrNull { it.choice == fallbackPlans.firstOrNull()?.video }
                            firstAvailable?.let(::startProgressiveChoice)
                        }
                    }
                    workers.awaitAll()
                    resultChannel.close()
                }
            } else if (!playbackStarted.get()) {
                val fallback = fallbackPlans.firstOrNull()?.video
                fallback?.let { choice ->
                    candidates.firstOrNull { it.choice.sourceIdentity() == choice.sourceIdentity() }?.let(::startProgressiveChoice)
                }
            }
            if (requestId != playbackRequestId && !playbackStarted.get()) return@launch
            if (scanGeneration != playBestScanGeneration) return@launch
            candidates = sortCandidates(rawCandidates.map { candidate ->
                candidate.copy(measured = measuredSourceTracks[candidate.choice.sourceIdentity()])
            })
            playBestCandidates.clear()
            candidates.forEach { playBestCandidates[it.choice.sourceIdentity()] = it }
            playBestTorrentCandidates = candidates.filter { it.choice.torrentPlayable && !it.direct }
            playBestScannedCount = candidates.size
            val eligibleIds = priorityDirectChoices.mapTo(mutableSetOf()) { it.choice.sourceIdentity() }
            val eligibleCandidates = candidates.filter { it.choice.sourceIdentity() in eligibleIds }
            val decodedVideos = eligibleCandidates.count { it.measured?.videoDecoded == true }
            val reportedVideoTracks = eligibleCandidates.count { it.measured?.hasVideoTrack == true }
            val reported4kTracks = eligibleCandidates.count {
                VideoResolution.classify(
                    it.measured?.trackWidth?.takeIf { width -> width > 0 } ?: (it.measured?.width ?: 0),
                    it.measured?.trackHeight?.takeIf { height -> height > 0 } ?: (it.measured?.height ?: 0),
                ).rank >= 6
            }
            val reportedAudioTracks = eligibleCandidates.count { it.measured?.audioTracks?.isNotEmpty() == true }
            if (candidates.isEmpty()) {
                playBestResumePositionMs = null
                playBestProgressiveScanActive = false
                playBestScanJob = null
                _state.update {
                    it.copy(
                        playbackStarting = false,
                        playbackStatus = null,
                        playbackProgress = null,
                        toast = "No playable source is available. Refresh sources or inspect filtered results.",
                    )
                }
                resumeSourceQualityScan()
                return@launch
            }
            if (!playbackStarted.get()) {
                _state.update { it.copy(playbackStatus = "Media3 scanned ${priorityDirectChoices.size} eligible direct URLs (unlisted, 4K+, and 1080p only): decoded real frames from $decodedVideos; $reported4kTracks source tracks report 4K+ and $reportedAudioTracks report audio. Seekability ranks first; decoded dimensions refine the advertised quality, and track-only results remain explicitly unverified.") }
            }
            val plans = withContext(Dispatchers.IO) {
                // Separate-source combinations are formed only from Media3-confirmed video-only
                // and audio-only sources. Unknown/unprobed URLs are single-source fallbacks, never
                // guessed into a video/audio pair based on filenames or provider labels.
                val videoCandidates = candidates.asSequence()
                    .filter { it.measured?.videoDecoded == true }
                    .take(MAX_PLAY_BEST_PAIR_CANDIDATES)
                    .toList()
                val audioCandidates = candidates.asSequence()
                    .filter { it.measured?.let { scan -> scan.tracksInspected && !scan.hasVideoTrack && scan.audioTracks.isNotEmpty() } == true }
                    .take(MAX_PLAY_BEST_PAIR_CANDIDATES)
                    .toList()
                val playbackPrefs = getApplication<Application>()
                    .getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE)
                val preferredAudioLanguage = playbackPrefs.getString("audio_language", null)
                val preferredSubtitleLanguage = playbackPrefs.getString("subtitle_language", null)
                fun languageCode(value: String?): String = when (
                    value?.trim()?.lowercase()?.replace('_', '-')?.substringBefore('-')
                ) {
                    "hin", "hindi", "hi" -> "hi"
                    "eng", "english", "en" -> "en"
                    else -> value?.trim()?.lowercase()?.take(2).orEmpty()
                }
                val desiredSubtitleLanguage = preferredSubtitleLanguage?.let(::languageCode)
                    ?.takeIf(String::isNotBlank)
                    ?: "en".takeIf { languageCode(preferredAudioLanguage) == "hi" }
                fun subtitlePairEvidence(video: StreamChoice, audio: StreamChoice): Int {
                    val videoSubs = video.stream.subtitles
                    val audioSubs = audio.stream.subtitles
                    val sameSubtitle = videoSubs.any { videoSub -> audioSubs.any { audioSub ->
                        videoSub.url.equals(audioSub.url, ignoreCase = true) ||
                            videoSub.id.isNotBlank() && videoSub.id == audioSub.id
                    } }
                    val videoHasPreferredSub = desiredSubtitleLanguage != null &&
                        videoSubs.any { languageCode(it.lang) == desiredSubtitleLanguage }
                    val audioHasPreferredSub = desiredSubtitleLanguage != null &&
                        audioSubs.any { languageCode(it.lang) == desiredSubtitleLanguage }
                    return (if (sameSubtitle) 4 else 0) +
                        (if (videoHasPreferredSub) 2 else 0) +
                        (if (audioHasPreferredSub) 1 else 0)
                }
                fun videoNeedsSeparateAudio(video: RankedPlayBestChoice): Boolean {
                    val scan = video.measured ?: return false
                    if (!scan.tracksInspected) return false
                    val tracks = scan.audioTracks
                    if (tracks.isEmpty()) return true
                    val requested = preferredAudioLanguage?.lowercase()?.take(2) ?: return false
                    return tracks.none { track ->
                        val language = track.language?.lowercase().orEmpty()
                        val normalized = when {
                            language.startsWith("hin") -> "hi"
                            language.startsWith("eng") -> "en"
                            else -> language.take(2)
                        }
                        normalized == requested
                    }
                }
                val pairs = videoCandidates.flatMap { video -> audioCandidates.mapNotNull { audio ->
                    val videoChoice = video.choice
                    val audioChoice = audio.choice
                    val torrentCount = listOf(video, audio).count { !it.direct && it.choice.torrentPlayable }
                    if (!videoNeedsSeparateAudio(video) || videoChoice.sourceIdentity() == audioChoice.sourceIdentity() ||
                        videoChoice.type != audioChoice.type || videoChoice.mediaId != audioChoice.mediaId || torrentCount > 0) {
                        null
                    } else {
                        RankedPlayBestPair(video, audio)
                    }
                } }.distinctBy { "${it.video.choice.sourceIdentity()}|${it.audio.choice.sourceIdentity()}" }.sortedWith(
                    compareBy<RankedPlayBestPair> {
                        listOf(it.video, it.audio).count { source ->
                            (sourceSeekability[source.choice.sourceIdentity()] ?: source.measured?.seekable) == false
                        }
                    }
                        .thenBy { listOf(it.video, it.audio).count { source ->
                            sourceSeekability[source.choice.sourceIdentity()] == null && source.measured?.seekable == null
                        } }
                        .thenByDescending { resolutionPriority(it.video) }
                        .thenBy { listOf(it.video.choice, it.audio.choice).count { source -> source.sourceKey in previouslyFailedKeys } }
                        .thenBy { minOf(providerPriority(it.video.choice.providerName), providerPriority(it.audio.choice.providerName)) }
                        .thenByDescending { resolutionPixelCount(it.video) }
                        .thenByDescending { subtitlePairEvidence(it.video.choice, it.audio.choice) }
                        .thenByDescending { it.audio.measured?.measuredAudioRank(preferredAudioLanguage) ?: 0 }
                        .thenByDescending { it.video.rank.provider },
                ).map { PlayBestPlan(it.video.choice, it.audio.choice) }
                // Keep every unique torrent result eligible; any resource throttling happens in the background worker pool.
                val singles = candidates.asSequence()
                    .filter { candidate ->
                        (candidate.direct || candidate.choice.isNativeEmbed || candidate.choice.torrentPlayable) &&
                            (candidate.measured?.hasVideoTrack ?: true)
                    }
                    .map { PlayBestPlan(it.choice) }
                    .toList()
                val rankedBySource = candidates.associateBy { it.choice.sourceIdentity() }
                fun planSeekability(value: StreamChoice): Boolean? =
                    if (value.isNativeEmbed) false
                    else sourceSeekability[value.sourceIdentity()] ?: rankedBySource[value.sourceIdentity()]?.measured?.seekable
                fun planSeekabilityValues(plan: PlayBestPlan): List<Boolean?> {
                    playBestPlanSeekability[playBestPlanIdentity(plan.video, plan.audio)]?.let { return listOf(it) }
                    return listOfNotNull(plan.video, plan.audio).map(::planSeekability)
                }
                val rankedPlans = (pairs.take(MAX_PLAY_BEST_PAIR_HEADSTART) + singles + pairs.drop(MAX_PLAY_BEST_PAIR_HEADSTART))
                    .sortedWith(
                        compareBy<PlayBestPlan> { plan -> planSeekabilityValues(plan).count { it == false } }
                            .thenBy { plan -> planSeekabilityValues(plan).count { it == null } }
                            .thenByDescending { plan ->
                            rankedBySource[plan.video.sourceIdentity()]?.let(::resolutionPriority) ?: plan.video.advisoryRank.resolution
                        }.thenByDescending { plan ->
                            plan.audio?.let { audio ->
                                (rankedBySource[audio.sourceIdentity()]?.measured?.measuredAudioRank(preferredAudioLanguage) ?: 0) +
                                    subtitlePairEvidence(plan.video, audio)
                            } ?: (rankedBySource[plan.video.sourceIdentity()]?.measured?.measuredAudioRank(preferredAudioLanguage) ?: 0)
                        }.thenBy { plan ->
                            listOfNotNull(plan.video, plan.audio).count { it.sourceKey in previouslyFailedKeys }
                        },
                    )
                val embedFallbacks = rankedPlans.filter { it.video.isNativeEmbed }.take(MAX_PLAY_BEST_EMBED_FALLBACKS)
                val boundedNonTorrentPlans = (rankedPlans.filterNot { it.video.isNativeEmbed || (it.video.torrentPlayable && it.video.playableUrl == null) }
                    .take(MAX_PLAY_BEST_PAIR_CANDIDATES - MAX_PLAY_BEST_EMBED_FALLBACKS) + embedFallbacks)
                    .take(MAX_PLAY_BEST_PAIR_CANDIDATES)
                val everyTorrentPlan = singles.filter { it.video.torrentPlayable && it.video.playableUrl == null }
                (boundedNonTorrentPlans + everyTorrentPlan).distinctBy { playBestPlanIdentity(it.video, it.audio) }
            }
            withContext(Dispatchers.Main.immediate) {
                if (requestId != playbackRequestId && !playbackStarted.get()) return@withContext
                if (scanGeneration != playBestScanGeneration) return@withContext
                playBestScanJob = null
                if (plans.isEmpty() && playbackStarted.get()) {
                    playBestProgressiveScanActive = false
                    _state.update { it.copy(toast = "The scan found no additional compatible track plan; keeping the source already playing.") }
                } else if (plans.isEmpty()) {
                    playBestSessionActive = false
                    playBestResumePositionMs = null
                    playBestProgressiveScanActive = false
                    _state.update { it.copy(playbackStarting = false, playbackStatus = null, playbackProgress = null, toast = "All ${candidates.size} playable sources were ranked, but none formed a compatible video/audio plan. Choose a source manually or refresh results.") }
                    resumeSourceQualityScan()
                } else {
                    playBestPlans = plans
                    playBestPlanIndex = 0
                    playBestSessionActive = true
                    playBestProgressiveScanActive = false
                    if (playbackStarted.get()) {
                        activePlayBestPlan?.let { activePlan ->
                            val activeIndex = plans.indexOfFirst {
                                playBestPlanIdentity(it.video, it.audio) == playBestPlanIdentity(activePlan.video, activePlan.audio)
                            }
                            if (activeIndex >= 0) playBestPlanIndex = activeIndex + 1
                        }
                        // Keep the live source untouched; the completed ranking only refreshes
                        // failover options. A superior frame-decoded source may already be queued.
                        applyPendingPlayBestUpgrade()
                    } else {
                        advancePlayBestPlan()
                    }
                }
            }
        }
    }

    private fun considerPlayBestUpgrade(candidate: RankedPlayBestChoice) {
        if (!playBestSessionActive) return
        val active = activePlayBestChoice ?: return
        val activeSeekability = active.measured?.seekable ?: sourceSeekability[active.choice.sourceIdentity()]
        if (activeSeekability == false && switchToBestPlayBestAlternative(active.choice, requireBetterQuality = false)) return
        val candidateSeekability = candidate.measured?.seekable ?: sourceSeekability[candidate.choice.sourceIdentity()]
        if (candidate.choice.sourceIdentity() == active.choice.sourceIdentity() ||
            candidate.choice.sourceIdentity() in playBestVisitedSources || candidateSeekability == false ||
            activeSeekability == true && candidateSeekability != true ||
            candidate.measured?.videoDecoded != true || !isBetterPlayBestResolution(candidate, active)) return
        val queued = pendingBestUpgrade
        if (queued == null || isBetterPlayBestResolution(candidate, queued)) pendingBestUpgrade = candidate
        applyPendingPlayBestUpgrade()
    }

    private fun switchToBestPlayBestAlternative(currentChoice: StreamChoice, requireBetterQuality: Boolean): Boolean {
        if (!playBestSessionActive || _state.value.playbackStarting || _state.value.playerUrl == null) return false
        if (_state.value.playerStream?.sourceIdentity() != currentChoice.sourceIdentity()) return false
        val active = activePlayBestChoice
        val currentRank = active?.let(::resolutionPriority) ?: currentChoice.advisoryRank.resolution
        val activeAudioId = _state.value.playerAudioStream?.sourceIdentity()
        val plans = playBestPlans.withIndex()
            .filter { (_, plan) ->
                val isSamePlan = plan.video.sourceIdentity() == currentChoice.sourceIdentity() &&
                    plan.audio?.sourceIdentity() == activeAudioId
                val videoScan = playBestCandidates[plan.video.sourceIdentity()]?.measured
                val audioScan = plan.audio?.let { playBestCandidates[it.sourceIdentity()]?.measured }
                !isSamePlan &&
                    videoScan?.let { it.tracksInspected && !it.hasVideoTrack } != true &&
                    audioScan?.let { it.tracksInspected && it.audioTracks.isEmpty() } != true &&
                    playBestPlanIdentity(plan.video, plan.audio) !in playBestVisitedPlans &&
                    listOfNotNull(plan.video, plan.audio).none { it.sourceIdentity() in failedPlaybackSources } &&
                    (!requireBetterQuality || playBestCandidates[plan.video.sourceIdentity()]?.let(::resolutionPriority)
                        ?.let { it > currentRank } == true)
            }
            .sortedWith(
                compareBy<IndexedValue<PlayBestPlan>> { (_, plan) ->
                    playBestPlanSeekability[playBestPlanIdentity(plan.video, plan.audio)]?.let { if (it) 0 else 1 }
                        ?: listOfNotNull(plan.video, plan.audio).count { choice ->
                            choice.isNativeEmbed || (sourceSeekability[choice.sourceIdentity()]
                                ?: playBestCandidates[choice.sourceIdentity()]?.measured?.seekable) == false
                        }
                }.thenBy { (_, plan) ->
                    if (playBestPlanSeekability.containsKey(playBestPlanIdentity(plan.video, plan.audio))) 0
                    else listOfNotNull(plan.video, plan.audio).count { choice ->
                        !choice.isNativeEmbed && sourceSeekability[choice.sourceIdentity()] == null &&
                            playBestCandidates[choice.sourceIdentity()]?.measured?.seekable == null
                    }
                }.thenByDescending { (_, plan) ->
                    playBestCandidates[plan.video.sourceIdentity()]?.let(::resolutionPriority)
                        ?: plan.video.advisoryRank.resolution
                }.thenByDescending { (_, plan) ->
                    playBestCandidates[plan.video.sourceIdentity()]?.let(::resolutionPixelCount) ?: 0L
                }.thenByDescending { (_, plan) ->
                    plan.audio?.let { playBestCandidates[it.sourceIdentity()]?.measured?.audioTracks?.size } ?: 0
                },
            )
        val selected = plans.firstOrNull() ?: return false
        val planIndex = selected.index
        val plan = selected.value
        val position = _state.value.playerResumePositionMs ?: playBestResumePositionMs
        val ranked = playBestCandidates[plan.video.sourceIdentity()] ?: RankedPlayBestChoice(
            plan.video, plan.video.advisoryRank, plan.video.playableUrl != null && !plan.video.isNativeEmbed,
        )
        activePlayBestChoice = ranked
        activePlayBestPlan = plan
        pendingBestUpgrade = null
        playBestResumePositionMs = position
        playBestPlanIndex = maxOf(playBestPlanIndex, planIndex + 1)
        playBestVisitedPlans += playBestPlanIdentity(plan.video, plan.audio)
        listOfNotNull(plan.video, plan.audio).forEach { playBestVisitedSources += it.sourceIdentity() }
        playBestAttemptsStarted++
        preservePlayBestSession = true
        try {
            if (plan.audio != null) playCombined(plan.video, plan.audio, position) else play(plan.video, position)
        } finally {
            preservePlayBestSession = false
        }
        return true
    }

    private fun applyPendingPlayBestUpgrade() {
        val candidate = pendingBestUpgrade ?: return
        if (!playBestSessionActive) return
        val current = _state.value
        val active = activePlayBestChoice ?: return
        if (current.playbackStarting || current.playerUrl == null ||
            current.playerStream?.sourceIdentity() != active.choice.sourceIdentity()) return
        if (active.choice.isImdbSuEmbed &&
            (lastEmbeddedPositionUpdateElapsedMs == 0L || SystemClock.elapsedRealtime() - lastEmbeddedPositionUpdateElapsedMs > 5_000L)
        ) return
        val position = current.playerResumePositionMs ?: playBestResumePositionMs
        pendingBestUpgrade = null
        activePlayBestChoice = candidate
        activePlayBestPlan = PlayBestPlan(candidate.choice)
        playBestVisitedPlans += playBestPlanIdentity(candidate.choice, null)
        playBestVisitedSources += candidate.choice.sourceIdentity()
        playBestResumePositionMs = position
        playBestAttemptsStarted++
        preservePlayBestSession = true
        try {
            play(candidate.choice, position)
        } finally {
            preservePlayBestSession = false
        }
    }

    fun onEmbeddedPlaybackPosition(positionMs: Long) {
        if (positionMs !in 0L..(24L * 60L * 60L * 1_000L) || _state.value.playerStream?.isImdbSuEmbed != true) return
        lastEmbeddedPositionUpdateElapsedMs = SystemClock.elapsedRealtime()
        playBestResumePositionMs = positionMs
        _state.update { state ->
            if (state.playerStream?.isImdbSuEmbed == true) state.copy(playerResumePositionMs = positionMs) else state
        }
        applyPendingPlayBestUpgrade()
    }

    fun onSourceVideoSize(choice: StreamChoice, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || !playBestSessionActive ||
            _state.value.playerStream?.sourceIdentity() != choice.sourceIdentity()) return
        val active = activePlayBestChoice ?: return
        if (active.choice.sourceIdentity() != choice.sourceIdentity()) return
        val existing = active.measured
        val updated = (existing ?: SourceTrackScan(hasVideoTrack = true)).copy(
            hasVideoTrack = true,
            videoDecoded = true,
            seekable = sourceSeekability[choice.sourceIdentity()] ?: existing?.seekable,
            width = width,
            height = height,
        )
        val observed = active.copy(measured = updated)
        activePlayBestChoice = observed
        playBestCandidates[choice.sourceIdentity()] = observed
        measuredSourceTracks[choice.sourceIdentity()] = updated
        _state.update { state ->
            state.copy(details = state.details?.let { detail ->
                detail.copy(sourceTrackScans = detail.sourceTrackScans + (choice.sourceKey to updated))
            })
        }
        val misreportedQuality = resolutionPriority(observed) < active.rank.resolution
        if (misreportedQuality && switchToBestPlayBestAlternative(choice, requireBetterQuality = true)) return
        playBestCandidates.values
            .asSequence()
            .filter { it.choice.sourceIdentity() != choice.sourceIdentity() && it.measured?.videoDecoded == true }
            .sortedWith(compareByDescending<RankedPlayBestChoice>(::resolutionPriority))
            .firstOrNull { isBetterPlayBestResolution(it, observed) }
            ?.let(::considerPlayBestUpgrade)
    }

    private fun advancePlayBestPlan(reason: String? = null) {
        if (!playBestSessionActive) return
        var plan: PlayBestPlan? = null
        fun canAttempt(candidate: PlayBestPlan): Boolean {
            val videoScan = playBestCandidates[candidate.video.sourceIdentity()]?.measured
            val audioScan = candidate.audio?.let { playBestCandidates[it.sourceIdentity()]?.measured }
            val incompatibleTracks = videoScan?.let { it.tracksInspected && !it.hasVideoTrack } == true ||
                audioScan?.let { it.tracksInspected && it.audioTracks.isEmpty() } == true
            return !incompatibleTracks && listOfNotNull(candidate.video, candidate.audio)
                .none { it.sourceIdentity() in failedPlaybackSources }
        }
        while (playBestPlanIndex < playBestPlans.size && plan == null) {
            val candidate = playBestPlans[playBestPlanIndex++]
            if (playBestPlanIdentity(candidate.video, candidate.audio) !in playBestVisitedPlans && canAttempt(candidate)) plan = candidate
        }
        if (plan == null) {
            val remaining = playBestPlans.withIndex().firstOrNull { (_, candidate) ->
                playBestPlanIdentity(candidate.video, candidate.audio) !in playBestVisitedPlans && canAttempt(candidate)
            }
            if (remaining != null) {
                plan = remaining.value
                playBestPlanIndex = remaining.index + 1
            }
        }
        if (plan == null) {
            val workingFallback = playBestPlans.withIndex().firstOrNull { (_, candidate) ->
                playBestPlanIdentity(candidate.video, candidate.audio) in playBestWorkingPlans && canAttempt(candidate)
            }
            if (workingFallback != null) {
                plan = workingFallback.value
                playBestPlanIndex = workingFallback.index + 1
            } else {
                playBestSessionActive = false
                playBestPlans = emptyList()
                playBestResumePositionMs = null
                activePlayBestChoice = null
                activePlayBestPlan = null
                _state.update {
                    it.copy(
                        playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null,
                        playerSubtitles = emptyList(), playbackStarting = false, playbackStatus = null,
                        playbackProgress = null,
                        toast = "Ranked $playBestScannedCount playable sources and tried $playBestAttemptsStarted startup options. None exposed a usable video track. Choose another result manually or refresh sources.${reason?.let { text -> " Last issue: ${text.take(100)}" }.orEmpty()}",
                    )
                }
                resumeSourceQualityScan()
                return
            }
        }
        val selectedPlan = checkNotNull(plan)
        activePlayBestChoice = playBestCandidates[selectedPlan.video.sourceIdentity()] ?: RankedPlayBestChoice(
            selectedPlan.video, selectedPlan.video.advisoryRank, selectedPlan.video.playableUrl != null && !selectedPlan.video.isNativeEmbed,
        )
        activePlayBestPlan = selectedPlan
        playBestVisitedPlans += playBestPlanIdentity(selectedPlan.video, selectedPlan.audio)
        listOfNotNull(selectedPlan.video, selectedPlan.audio).forEach { playBestVisitedSources += it.sourceIdentity() }
        pendingBestUpgrade = null
        playBestAttemptsStarted++
        _state.update {
            it.copy(
                playbackStarting = true,
                playbackStatus = reason?.let { issue -> "A source was rejected ($issue). Trying the next ranked option…" } ?: "Starting the highest-ranked option…",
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
        val qualityScanToStop = if (!preservePlayBestSession) sourceQualityScanJob else null
        if (!preservePlayBestSession) {
            qualityScanToStop?.cancel()
            sourceQualityScanJob = null
            _state.update { state -> state.copy(details = state.details?.copy(sourceScanStatus = "Paused during playback.")) }
            clearPlayBestSession()
            SeekableSourceCache.cancel()
        }
        if (seekableDownloadJob?.isActive == true) {
            seekableDownloadJob?.cancel()
            SeekableSourceCache.cancel()
        }
        failedPlaybackSources.remove(choice.sourceIdentity()) // An explicit user choice gets a fresh attempt.
        _state.update {
            it.copy(
                failedSourceKeys = it.failedSourceKeys - choice.sourceKey,
                sourceFailureReasons = it.sourceFailureReasons - choice.sourceKey,
            )
        }
        val requestId = ++playbackRequestId
        val directUrl = choice.playableUrl
        if (choice.isNativeEmbed && directUrl != null) {
            viewModelScope.launch(Dispatchers.IO) {
                qualityScanToStop?.join()
                runCatching { TorrentPlayback.stop() }
                withContext(Dispatchers.Main.immediate) {
                    if (requestId == playbackRequestId) activatePlayer(choice, directUrl, resumePositionMs)
                }
            }
            return
        }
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
                qualityScanToStop?.join()
                val result = runCatching {
                    runCatching { TorrentPlayback.stop() }
                    val context = getApplication<Application>()
                    val cached = SeekableSourceCache.cachedFile(context, choice)
                    val finalUrl = cached?.let { android.net.Uri.fromFile(it).toString() } ?: directUrl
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
            qualityScanToStop?.join()
            val result = runCatching {
                val fileIndex = runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull()
                TorrentPlayback.prepare(
                    checkNotNull(choice.torrentInfoHash),
                    choice.torrentTrackers,
                    fileIndex,
                    onPeerProgress = { progress -> reportTorrentProgress(requestId, progress) },
                    preserveBackgroundPrefetch = bestAttempt,
                )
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
        if (videoChoice.isNativeEmbed || audioChoice.isNativeEmbed) {
            _state.update { it.copy(toast = "Provider embed pages do not expose separate Media3 video/audio tracks to combine.") }
            return
        }
        val qualityScanToStop = if (!preservePlayBestSession) sourceQualityScanJob else null
        if (!preservePlayBestSession) {
            qualityScanToStop?.cancel()
            sourceQualityScanJob = null
            _state.update { state -> state.copy(details = state.details?.copy(sourceScanStatus = "Paused during playback.")) }
            clearPlayBestSession()
            SeekableSourceCache.cancel()
        }
        if (videoChoice.sourceIdentity() == audioChoice.sourceIdentity()) {
            if (qualityScanToStop == null) play(videoChoice, resumePositionMs)
            else viewModelScope.launch { qualityScanToStop.join(); play(videoChoice, resumePositionMs) }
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
        _state.update {
            it.copy(
                failedSourceKeys = it.failedSourceKeys - videoChoice.sourceKey - audioChoice.sourceKey,
                sourceFailureReasons = it.sourceFailureReasons - videoChoice.sourceKey - audioChoice.sourceKey,
            )
        }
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
            qualityScanToStop?.join()
            val result = runCatching {
                val context = getApplication<Application>()
                fun cachedUrl(choice: StreamChoice): String? = SeekableSourceCache.cachedFile(context, choice)
                    ?.let { android.net.Uri.fromFile(it).toString() }
                val cachedVideo = cachedUrl(videoChoice)
                val cachedAudio = cachedUrl(audioChoice)
                if (torrentChoices.isEmpty()) runCatching { TorrentPlayback.stop() }
                val torrentChoice = torrentChoices.singleOrNull()
                val torrentUrl = torrentChoice?.let { choice ->
                    TorrentPlayback.prepare(
                        checkNotNull(choice.torrentInfoHash), choice.torrentTrackers,
                        runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull(),
                    ) { progress -> reportTorrentProgress(requestId, progress) }
                }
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
        if (choice.isNativeEmbed) {
            _state.update { it.copy(toast = "Provider embed pages cannot be copied as a direct media file.") }
            return
        }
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

    private fun recordPlaybackFailure(choice: StreamChoice, category: String) {
        failedPlaybackSources += choice.sourceIdentity()
        _state.update { state ->
            state.copy(
                failedSourceKeys = state.failedSourceKeys + choice.sourceKey,
                sourceFailureReasons = state.sourceFailureReasons + (choice.sourceKey to category.take(120)),
            )
        }
    }

    private fun recoverAfterPlaybackFailure(positionMs: Long?, reason: String) {
        if (playBestSessionActive) {
            advancePlayBestPlan(reason.lowercase())
            return
        }
        val current = _state.value
        if (current.autoFailoverOnFatal) {
            _state.update { it.copy(playerResumePositionMs = positionMs?.coerceAtLeast(0L) ?: it.playerResumePositionMs, toast = null) }
            startPlayBest(resetFailedHistory = false)
        } else {
            _state.update {
                it.copy(
                    playerUrl = null, playerStream = null, playerAudioUrl = null, playerAudioStream = null,
                    playerSubtitles = emptyList(), playbackStarting = false,
                    toast = "$reason Automatic failover is off; select another source or enable it in Add-ons.",
                )
            }
        }
    }

    fun onStreamReady(choice: StreamChoice, seekable: Boolean, hasVideoTrack: Boolean): Boolean {
        if (_state.value.playerStream?.sourceIdentity() != choice.sourceIdentity()) return false
        if (!hasVideoTrack) {
            recordPlaybackFailure(choice, "No video track")
            recoverAfterPlaybackFailure(_state.value.playerResumePositionMs, "The source exposed no video track")
            return false
        }
        sourceSeekability[choice.sourceIdentity()] = seekable
        val singlePlanKey = playBestPlanIdentity(choice, null)
        playBestPlanSeekability[singlePlanKey] = seekable
        if (playBestSessionActive) playBestWorkingPlans += singlePlanKey
        activePlayBestChoice?.takeIf { it.choice.sourceIdentity() == choice.sourceIdentity() }?.let { active ->
            val updated = active.measured?.copy(seekable = seekable)
            activePlayBestChoice = active.copy(measured = updated)
            if (updated != null) {
                playBestCandidates[choice.sourceIdentity()] = active.copy(measured = updated)
                measuredSourceTracks[choice.sourceIdentity()] = updated
                _state.update { state -> state.copy(details = state.details?.let { detail ->
                    detail.copy(sourceTrackScans = detail.sourceTrackScans + (choice.sourceKey to updated))
                }) }
            }
        }
        if (!seekable && playBestSessionActive && switchToBestPlayBestAlternative(choice, requireBetterQuality = false)) {
            _state.update { it.copy(toast = "This source is not seekable; switching to the best remaining seekable option…") }
            return true
        }
        if (!seekable && choice.playableUrl != null) _state.update { it.copy(toast = "No better seekable source is available yet. Playback continues; another source will be preferred if the scan finds one.") }
        else if (!seekable) _state.update { it.copy(toast = "No seekable alternative is available yet. The torrent cannot seek, but playback can continue from its current position.") }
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
            val failedChoice = if (!hasVideoTrack) videoChoice else audioChoice
            recordPlaybackFailure(failedChoice, rejection)
            recoverAfterPlaybackFailure(current.playerResumePositionMs, rejection)
            return false
        }
        val combinedPlanKey = playBestPlanIdentity(videoChoice, audioChoice)
        playBestPlanSeekability[combinedPlanKey] = seekable
        if (playBestSessionActive) playBestWorkingPlans += combinedPlanKey
        if (!seekable && playBestSessionActive && switchToBestPlayBestAlternative(videoChoice, requireBetterQuality = false)) {
            _state.update { it.copy(toast = "The combined sources cannot seek; switching to a seekable synchronized option…") }
            return true
        }
        if (!seekable) {
            _state.update { it.copy(toast = "No seekable synchronized alternative is available yet. Playback continues from the beginning.") }
        }
        return true
    }

    fun onStreamFailed(choice: StreamChoice, audioChoice: StreamChoice?, failureCategory: String, positionMs: Long) {
        val current = _state.value
        if (current.playerStream?.sourceIdentity() != choice.sourceIdentity()) return
        recordPlaybackFailure(choice, failureCategory)
        audioChoice?.let { recordPlaybackFailure(it, failureCategory) }
        recoverAfterPlaybackFailure(positionMs.coerceAtLeast(0L), failureCategory)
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

    private fun playBestPlanIdentity(video: StreamChoice, audio: StreamChoice?): String =
        "${video.sourceIdentity()}|${audio?.sourceIdentity().orEmpty()}"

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

    private fun startTorrentUpgradeBuffering() {
        if (!playBestSessionActive || torrentUpgradeStartedForSession || torrentUpgradeJob?.isActive == true) return
        val candidates = playBestTorrentCandidates
            .distinctBy { it.choice.torrentInfoHash?.lowercase() }
            .sortedWith(compareByDescending<RankedPlayBestChoice>(::resolutionPriority)
                .thenByDescending { it.rank }
                .thenBy { providerPriority(it.choice.providerName) })
        if (candidates.isEmpty()) return
        val requests = candidates.mapNotNull { candidate ->
            val choice = candidate.choice
            val hash = choice.torrentInfoHash ?: return@mapNotNull null
            val fileIndex = runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull()
            ActiveTorrentPrefetchRequest(hash, choice.torrentTrackers, fileIndex)
        }
        if (requests.isEmpty()) return
        val candidatesByHash = candidates.mapNotNull { candidate ->
            candidate.choice.torrentInfoHash?.lowercase()?.let { it to candidate }
        }.toMap()
        val targetProgressId = "${candidates.first().choice.type}:${candidates.first().choice.mediaId}"
        val targetItemKey = _state.value.details?.item?.key ?: return
        val sessionId = "$targetProgressId:${System.nanoTime()}"
        torrentUpgradeStartedForSession = true
        val generation = TorrentPlayback.beginPrefetchQueue()
        if (TorrentPlayback.isPrefetchCancelled(generation)) {
            torrentUpgradeStartedForSession = false
            return
        }
        TorrentPlayback.retainPrefetchedHashes(requests.map { it.infoHash.lowercase() }.toSet())
        torrentUpgradeJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            TorrentPrefetchService.activeTorrentReady
                .takeWhile { !it.finished }
                .collect { event ->
                    if (event.sessionId != sessionId) return@collect
                    val candidate = candidatesByHash[event.infoHash.lowercase()] ?: return@collect
                    handoffToBufferedTorrent(candidate, targetProgressId, targetItemKey)
                }
        }
        if (!TorrentPrefetchService.startActiveUpgrade(getApplication(), sessionId, requests)) {
            TorrentPlayback.cancelPrefetch(generation)
            torrentUpgradeJob?.cancel()
            torrentUpgradeJob = null
            torrentUpgradeStartedForSession = false
        }
    }

    private suspend fun handoffToBufferedTorrent(
        candidate: RankedPlayBestChoice,
        targetProgressId: String,
        targetItemKey: String,
    ) {
        val scanGeneration = playBestScanGeneration
        while (playBestSessionActive && scanGeneration == playBestScanGeneration &&
            _state.value.details?.item?.key == targetItemKey && _state.value.playerUrl == null
        ) delay(120)
        if (!playBestSessionActive || scanGeneration != playBestScanGeneration) return
        while (playBestSessionActive && scanGeneration == playBestScanGeneration && _state.value.playbackStarting) delay(120)
        val current = _state.value
        if (!playBestSessionActive || scanGeneration != playBestScanGeneration ||
            current.details?.item?.key != targetItemKey || current.playerProgressId != targetProgressId
        ) return
        val currentChoice = current.playerStream ?: return
        if (currentChoice.isImdbSuEmbed &&
            (lastEmbeddedPositionUpdateElapsedMs == 0L || SystemClock.elapsedRealtime() - lastEmbeddedPositionUpdateElapsedMs > 5_000L)
        ) return
        val currentTorrent = activeTorrentUpgrade ?: playBestCandidates[currentChoice.sourceIdentity()]
        val shouldUpgrade = when {
            currentChoice.playableUrl != null && !currentChoice.isNativeEmbed -> true
            currentTorrent == null -> false
            resolutionPriority(candidate) != resolutionPriority(currentTorrent) -> resolutionPriority(candidate) > resolutionPriority(currentTorrent)
            else -> candidate.rank > currentTorrent.rank
        }
        if (!shouldUpgrade || currentChoice.sourceIdentity() == candidate.choice.sourceIdentity()) return

        val position = current.playerResumePositionMs ?: playBestResumePositionMs ?: 0L
        activeTorrentUpgrade = candidate
        activePlayBestChoice = candidate
        playBestResumePositionMs = position
        playBestVisitedPlans += playBestPlanIdentity(candidate.choice, null)
        playBestVisitedSources += candidate.choice.sourceIdentity()
        preservePlayBestSession = true
        try {
            play(candidate.choice, position)
        } finally {
            preservePlayBestSession = false
        }
        val requestId = playbackRequestId
        while (requestId == playbackRequestId && _state.value.playbackStarting && scanGeneration == playBestScanGeneration) delay(120)
        if (_state.value.playerStream?.sourceIdentity() != candidate.choice.sourceIdentity() && activeTorrentUpgrade == candidate) {
            activeTorrentUpgrade = null
        }
    }

    private fun activatePlayer(
        choice: StreamChoice,
        url: String,
        resumePositionMs: Long?,
        audioChoice: StreamChoice? = null,
        audioUrl: String? = null,
    ) {
        if (choice.isImdbSuEmbed) lastEmbeddedPositionUpdateElapsedMs = 0L
        val progressId = "${choice.type}:${choice.mediaId}"
        val detail = _state.value.details
        val episode = detail?.takeIf { it.item.mediaType == "tv" }?.let { selected ->
            val episodeTitle = _state.value.episodeRows.firstOrNull { it.seasonNumber == selected.selectedSeason && it.episodeNumber == selected.selectedEpisode }?.name
            "S${selected.selectedSeason} · E${selected.selectedEpisode}${episodeTitle?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}"
        }
        val displayTitle = listOfNotNull(detail?.item?.title, episode).joinToString(" — ").ifBlank { choice.label }
        _state.update {
            it.copy(
                playerUrl = url,
                playerStream = choice,
                playerAudioStream = audioChoice,
                playerAudioUrl = audioUrl,
                playerTitle = displayTitle,
                playerProgressId = progressId,
                playerResumePositionMs = resumePositionMs,
                // Only captions advertised by the video source are loaded on its timeline.
                // Audio-source subtitle URLs can need different headers and have different timing.
                playerSubtitles = choice.stream.subtitles.distinctBy(AddonSubtitle::url),
                playbackStatus = null,
                playbackStarting = false,
                playbackProgress = null,
                toast = null,
            )
        }
        if (playBestSessionActive) {
            if ((choice.playableUrl != null && !choice.isNativeEmbed) || choice.isImdbSuEmbed) {
                startTorrentUpgradeBuffering()
            } else if (choice.torrentPlayable) {
                activeTorrentUpgrade = playBestCandidates[choice.sourceIdentity()]
            }
        }
        applyPendingPlayBestUpgrade()
        viewModelScope.launch {
            val providers = graph.database.addons().enabled().sortedBy { providerPriority(it.name) }
            val externalSubs = supervisorScope {
                providers.mapNotNull { entity ->
                    val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
                    if (!manifest.supports("subtitles", choice.type, choice.mediaId)) return@mapNotNull null
                    async<List<AddonSubtitle>> { runCatchingCancellable { graph.addonRepository.getSubtitles(entity, choice.type, choice.mediaId) }.getOrDefault(emptyList()).take(40) }
                }.awaitAll().flatten()
            }
            if (_state.value.playerUrl == url && _state.value.playerProgressId == progressId) {
                _state.update {
                    it.copy(playerSubtitles = (choice.stream.subtitles + externalSubs).distinctBy(AddonSubtitle::url))
                }
            }
        }
    }

    fun playNextEpisode() {
        clearPlayBestSession()
        val current = _state.value
        val detail = current.details ?: return
        if (detail.item.mediaType != "tv") return
        val currentSeasonEpisodes = current.episodeRows.filter { it.seasonNumber == detail.selectedSeason }
        val nextEpisode = currentSeasonEpisodes.sortedBy { it.episodeNumber }
            .firstOrNull { it.episodeNumber > detail.selectedEpisode }
        if (nextEpisode != null) {
            _state.update { it.copy(playerUrl = null, playerAudioUrl = null, playerAudioStream = null, playerSubtitles = emptyList(), details = detail.copy(selectedEpisode = nextEpisode.episodeNumber, streams = emptyList(), loading = true, error = null)) }
            loadStreams(detail.item, detail.details, detail.selectedSeason, nextEpisode.episodeNumber, autoPlay = true)
            return
        }
        val nextSeason = detail.availableSeasons.sorted().firstOrNull { it > detail.selectedSeason }
        if (nextSeason != null) {
            val hasTmdbSeason = detail.details?.seasons?.any { it.seasonNumber == nextSeason } == true
            _state.update { it.copy(playerUrl = null, playerAudioUrl = null, playerAudioStream = null, playerSubtitles = emptyList(), details = detail.copy(selectedSeason = nextSeason, selectedEpisode = 1, streams = emptyList(), loading = true, error = null), episodeRows = if (hasTmdbSeason) emptyList() else it.episodeRows, episodeLoading = hasTmdbSeason) }
            viewModelScope.launch {
                if (hasTmdbSeason) detail.details?.let { metadata -> loadEpisodes(metadata.id, nextSeason) }
                loadStreams(detail.item, detail.details, nextSeason, 1, autoPlay = true)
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
        val detail = _state.value.details
        _state.update { it.copy(playerUrl = null, playerStream = null, playerAudioStream = null, playerAudioUrl = null, playerProgressId = "", playerResumePositionMs = null, playerSubtitles = emptyList(), playbackStatus = null, playbackStarting = false) }
        viewModelScope.launch(Dispatchers.IO) { TorrentPlayback.stop() }
        if (detail != null && detail.streams.isNotEmpty()) {
            startSourceQualityScan(detail.item.key, detail.selectedSeason, detail.selectedEpisode, detail.streams, streamRequestId)
        }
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
        sourceQualityScanJob?.cancel()
        sourceQualityScanJob = null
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

    fun beginAddonSetup(provider: UiProvider) {
        val initial = provider.configFields.associate { field ->
            val default = field.defaultValue.orEmpty()
            field.key to when {
                field.type == "checkbox" && default.equals("checked", true) -> "checked"
                field.type == "select" -> default.takeIf { it in field.options } ?: field.options.firstOrNull().orEmpty()
                else -> default
            }
        }
        _state.update { it.copy(addonConfigProviderKey = provider.key, addonConfigValues = initial, addonConfigBusy = false, providerMessage = null) }
    }

    fun setAddonConfigValue(key: String, value: String) = _state.update { state ->
        state.copy(addonConfigValues = state.addonConfigValues + (key to value.take(4_096)))
    }

    fun closeAddonSetup() = _state.update { it.copy(addonConfigProviderKey = null, addonConfigValues = emptyMap(), addonConfigBusy = false) }

    fun saveAddonSetup() {
        val current = _state.value
        val provider = current.providers.firstOrNull { it.key == current.addonConfigProviderKey } ?: run {
            _state.update { it.copy(addonConfigBusy = false, providerMessage = "Provider is no longer installed.") }
            return
        }
        _state.update { it.copy(addonConfigBusy = true, providerMessage = "Saving ${provider.name} setup…") }
        viewModelScope.launch {
            graph.addonRepository.configureAndInstall(provider.key, current.addonConfigValues)
                .onSuccess { record ->
                    _state.update { it.copy(addonConfigProviderKey = null, addonConfigValues = emptyMap(), addonConfigBusy = false, providerMessage = "${record.manifest.name} setup saved; testing the stream endpoint for the open title.") }
                    loadProviderCatalogs()
                    _state.value.details?.let { detail -> loadStreams(detail.item, detail.details, detail.selectedSeason, detail.selectedEpisode) }
                    refreshBackgroundPrefetchIfNeeded()
                }
                .onFailure { error ->
                    _state.update { it.copy(addonConfigBusy = false, providerMessage = error.message?.take(180) ?: "Could not save add-on setup") }
                }
        }
    }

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
                    refreshBackgroundPrefetchIfNeeded()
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
                    refreshBackgroundPrefetchIfNeeded()
                }
                .onFailure { error -> _state.update { it.copy(providerBusy = false, providerMessage = "${preset.name}: ${error.message?.take(150) ?: "unavailable"}") } }
        }
    }

    fun toggleProvider(provider: UiProvider, enabled: Boolean) = viewModelScope.launch {
        graph.addonRepository.setEnabled(provider.key, enabled)
        _state.update { it.copy(providerMessage = "${provider.name} ${if (enabled) "enabled" else "disabled"}.") }
        refreshBackgroundPrefetchIfNeeded()
    }

    fun removeProvider(provider: UiProvider) = viewModelScope.launch {
        graph.addonRepository.remove(provider.key)
        _state.update { it.copy(providerMessage = "${provider.name} removed.") }
        refreshBackgroundPrefetchIfNeeded()
    }

    private fun refreshBackgroundPrefetchIfNeeded() {
        if (_state.value.backgroundTorrentPrefetch && continueStore.all().isNotEmpty()) {
            TorrentPrefetchService.start(getApplication())
        }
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

private fun SourceTrackScan.measuredAudioRank(preferredLanguage: String?): Int = audioTracks.maxOfOrNull { track ->
    val preferred = preferredLanguage?.lowercase()?.let {
        when {
            it.contains("hindi") || it == "hi" -> "hi"
            it.contains("english") || it == "en" -> "en"
            else -> it.take(2)
        }
    }
    val actual = track.language?.lowercase()?.take(2)
    val languageScore = if (preferred != null && actual == preferred) 1_000 else 0
    languageScore + track.channelCount.coerceAtMost(16) * 50 + if (track.atmos) 25 else 0
} ?: 0

private fun seekabilityOrder(seekable: Boolean?): Int = when (seekable) {
    true -> 0
    null -> 1
    false -> 2
}

private fun providerPriority(name: String): Int = when (name.trim().lowercase()) {
    "playimdb · imdb.su" -> -1
    "loostream" -> 0
    "plaviohd" -> 1
    "froststream" -> 2
    else -> 10
}

private fun parseAddonEpisodes(meta: JsonObject?): List<com.mihubx.app.data.TmdbEpisode> {
    val videos = meta?.get("videos")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
    return videos.mapNotNull { element ->
        runCatching {
            val video = element.asJsonObject
            val videoId = video.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val season = video.get("season")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1
            val number = video.get("number")?.takeIf { it.isJsonPrimitive }?.asInt
                ?: video.get("episode")?.takeIf { it.isJsonPrimitive }?.asInt
                ?: videoId.substringAfterLast(':').toIntOrNull()
                ?: return@runCatching null
            if (number <= 0 || season < 0) return@runCatching null
            com.mihubx.app.data.TmdbEpisode(
                id = videoId.hashCode().toLong(),
                episodeNumber = number,
                name = video.get("title")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: video.get("name")?.takeIf { it.isJsonPrimitive }?.asString,
                overview = video.get("overview")?.takeIf { it.isJsonPrimitive }?.asString,
                seasonNumber = season,
                imageUrl = video.get("thumbnail")?.takeIf { it.isJsonPrimitive }?.asString,
            )
        }.getOrNull()
    }.distinctBy { it.seasonNumber to it.episodeNumber }
        .sortedWith(compareBy<com.mihubx.app.data.TmdbEpisode> { it.seasonNumber }.thenBy { it.episodeNumber })
}

private fun stremioType(mediaType: String): String = when (mediaType) {
    "tv", "series" -> "series"
    "live" -> "tv"
    else -> "movie"
}
