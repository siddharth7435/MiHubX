@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.mihubx.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.mihubx.app.MainTab
import com.mihubx.app.MainViewModel
import com.mihubx.app.data.BrowsePageState
import com.mihubx.app.data.ContinueWatchingEntry
import com.mihubx.app.data.HomeSection
import com.mihubx.app.data.MediaRef
import com.mihubx.app.data.ProviderPreset
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.providerPresets
import com.mihubx.app.data.libraryKey
import com.mihubx.app.data.toMediaRef
import androidx.compose.ui.text.input.VisualTransformation

private val Ink = Color(0xFF090B10)
internal val Panel = Color(0xFF12161E)
private val PanelRaised = Color(0xFF1A202A)
private val Brass = Color(0xFFC89B5D)
internal val Paper = Color(0xFFF2EEE7)
internal val Muted = Color(0xFF929BA8)
private val Line = Color(0xFF282F3A)

@Composable
fun MiHubXUi(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler {
        if (!viewModel.navigateBack()) viewModel.statusMessage("You're already at Home.")
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Ink).onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Back && state.playerUrl == null && state.details != null) {
                viewModel.closeDetails()
                true
            } else false
        },
    ) {
        val phoneLayout = maxWidth < 600.dp
        when {
            state.playerUrl != null && state.playerStream?.isNativeEmbed == true -> FlixEmbedPlayer(
                url = state.playerUrl!!,
                title = state.playerTitle,
                choice = state.playerStream!!,
                onClose = viewModel::closePlayer,
                onLoadFailed = { reason -> viewModel.onStreamFailed(state.playerStream!!, null, reason, 0L) },
                modifier = Modifier.fillMaxSize(),
            )
            state.playerUrl != null -> PlayerOverlay(
                url = state.playerUrl!!,
                audioUrl = state.playerAudioUrl,
                audioStream = state.playerAudioStream,
                title = state.playerTitle,
                posterUrl = state.details?.item?.posterUrl,
                overview = state.details?.item?.overview,
                year = state.details?.item?.year,
                subtitles = state.playerSubtitles,
                isSeries = state.details?.item?.mediaType == "tv",
                introHaterVideoId = state.details?.takeIf { it.item.mediaType == "tv" }?.let { detail ->
                    (detail.details?.imdb ?: detail.item.imdbId)?.let { "$it:${detail.selectedSeason}:${detail.selectedEpisode}" }
                },
                progressId = state.playerProgressId,
                resumePositionMs = state.playerResumePositionMs,
                streamChoices = state.details?.streams.orEmpty(),
                currentStream = state.playerStream,
                sourceTrackScans = state.details?.sourceTrackScans.orEmpty(),
                failedSourceKeys = state.failedSourceKeys,
                onSourceReady = viewModel::onStreamReady,
                onSourceVideoSize = viewModel::onSourceVideoSize,
                onCombinedReady = viewModel::onCombinedReady,
                onSourceFailed = viewModel::onStreamFailed,
                onMakeSeekable = viewModel::makeSourceSeekable,
                onClose = viewModel::closePlayer,
                onNextEpisode = viewModel::playNextEpisode,
                onSelectStream = { choice, resumeMs -> viewModel.play(choice, resumeMs) },
                onCombineStreams = { videoChoice, audioChoice, resumeMs -> viewModel.playCombined(videoChoice, audioChoice, resumeMs) },
                onPlayBest = viewModel::playBestStream,
                onProgress = viewModel::recordPlaybackProgress,
                onLivePosition = viewModel::recordLivePlaybackPosition,
                onRefreshSources = viewModel::refreshCurrentSources,
                modifier = Modifier.fillMaxSize(),
            )
            state.details != null -> DetailsOverlay(
                state.details!!, state.episodeRows, state.episodeLoading, state.episodeError, state.library, state.failedSourceKeys, state.sourceFailureReasons,
                viewModel, Modifier.fillMaxSize(),
            )
            phoneLayout -> Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(state.tab.label.uppercase(), color = Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.8.sp, modifier = Modifier.testTag("screen-heading"))
                    Spacer(Modifier.weight(1f))
                    Image(painterResource(com.mihubx.app.R.drawable.mihubx_brand), contentDescription = "MiHubX", modifier = Modifier.size(30.dp))
                }
                Crossfade(targetState = state.tab, modifier = Modifier.weight(1f).fillMaxWidth(), label = "main-screen") { tab ->
                    MainScreenContent(tab, state, viewModel, Modifier.fillMaxSize())
                }
                PhoneNavigationBar(selected = state.tab, onSelect = viewModel::navigate)
            }
            else -> Row(Modifier.fillMaxSize()) {
                NavigationRail(selected = state.tab, onSelect = viewModel::navigate)
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Row(
                        Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 34.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(state.tab.label.uppercase(), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp, modifier = Modifier.testTag("screen-heading"))
                        Spacer(Modifier.weight(1f))
                        Image(painterResource(com.mihubx.app.R.drawable.mihubx_brand), contentDescription = "MiHubX", modifier = Modifier.size(34.dp))
                    }
                    Crossfade(targetState = state.tab, modifier = Modifier.weight(1f).fillMaxWidth(), label = "main-screen") { tab ->
                        MainScreenContent(tab, state, viewModel, Modifier.fillMaxSize())
                    }
                }
            }
        }
        state.playbackStatus?.let { message ->
            Row(
                Modifier.align(Alignment.BottomCenter).padding(20.dp).clip(RoundedCornerShape(16.dp))
                    .background(PanelRaised).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.playbackStarting) CircularProgressIndicator(color = Brass, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f).widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(message, color = Paper, fontSize = 12.sp, lineHeight = 17.sp)
                    state.playbackProgress?.let { progress ->
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = Brass,
                        )
                    }
                }
                ActionChip(if (state.playbackStarting) "CANCEL" else "DISMISS", onClick = { viewModel.dismissPlaybackStatus(cancel = state.playbackStarting) })
            }
        }
        state.toast?.let { message ->
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = if (state.playbackStatus == null) 32.dp else 104.dp).background(PanelRaised, RoundedCornerShape(18.dp)).padding(horizontal = 22.dp, vertical = 12.dp)) {
                Text(message, color = Paper, fontSize = 14.sp)
            }
            LaunchedEffect(message) { kotlinx.coroutines.delay(3500); viewModel.statusMessage(null) }
        }
    }
}

private fun navTabTag(tab: MainTab) = "nav-${tab.label.lowercase().replace(' ', '-') }"

private fun remainingTimeText(ms: Long): String {
    val minutes = ms.coerceAtLeast(0L) / 60_000L
    val hours = minutes / 60L
    return if (hours > 0) "${hours}H ${minutes % 60}M" else "${minutes}M"
}

@Composable
private fun tabVector(tab: MainTab) = when (tab) {
    MainTab.Home -> Icons.Filled.Home
    MainTab.Movies -> Icons.Filled.Movie
    MainTab.Series -> Icons.Filled.Tv
    MainTab.Live -> Icons.Filled.Tv
    MainTab.Discover -> Icons.Filled.Explore
    MainTab.Search -> Icons.Filled.Search
    MainTab.Library -> Icons.Filled.FavoriteBorder
    MainTab.Addons -> Icons.Filled.Extension
    MainTab.Settings -> Icons.Filled.Settings
}

@Composable
private fun NavigationRail(selected: MainTab, onSelect: (MainTab) -> Unit) {
    Column(
        Modifier.width(182.dp).fillMaxHeight().background(Color(0xFF0D1016)).padding(start = 22.dp, end = 16.dp, top = 26.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, bottom = 27.dp)) {
            Image(painterResource(com.mihubx.app.R.drawable.mihubx_brand), contentDescription = "MiHubX", modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("CINEMA, CURATED", color = Paper, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text("YOUR MEDIA UNIVERSE", color = Muted, fontSize = 7.sp, letterSpacing = 1.1.sp)
            }
        }
        val tabs = listOf(MainTab.Home, MainTab.Movies, MainTab.Series, MainTab.Live, MainTab.Discover, MainTab.Search, MainTab.Library, MainTab.Addons, MainTab.Settings)
        tabs.forEach { tab ->
            var focused by remember { mutableStateOf(false) }
            val scale by animateFloatAsState(if (focused) 1.035f else 1f, label = "nav-focus")
            Row(
                Modifier.fillMaxWidth().height(48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
                    .onFocusChanged { focused = it.isFocused }
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (tab == selected) Color(0xFF1D222B) else Color.Transparent)
                    .border(if (focused) BorderStroke(1.dp, Brass.copy(alpha = .9f)) else BorderStroke(1.dp, Color.Transparent), RoundedCornerShape(12.dp))
                    .testTag(navTabTag(tab)).clickable { onSelect(tab) }.focusable().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(tabVector(tab), contentDescription = null, tint = if (tab == selected || focused) Brass else Muted, modifier = Modifier.size(21.dp).width(28.dp))
                Text(tab.label, color = if (tab == selected || focused) Paper else Muted, fontSize = 13.sp, fontWeight = if (tab == selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        Spacer(Modifier.weight(1f))
        Text("A personal media hub", color = Color(0xFF65707E), fontSize = 10.sp, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun PhoneNavigationBar(selected: MainTab, onSelect: (MainTab) -> Unit) {
    val tabs = listOf(MainTab.Home, MainTab.Movies, MainTab.Series, MainTab.Live, MainTab.Discover, MainTab.Search, MainTab.Library, MainTab.Addons, MainTab.Settings)
    Row(
        Modifier.fillMaxWidth().height(62.dp).background(Color(0xFF0D1016))
            .horizontalScroll(rememberScrollState()).padding(horizontal = 7.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabs.forEach { tab ->
            val active = tab == selected
            Column(
                Modifier.width(66.dp).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                    .background(if (active) Color(0xFF1D222B) else Color.Transparent)
                    .testTag(navTabTag(tab)).clickable { onSelect(tab) }.focusable().padding(horizontal = 4.dp, vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(tabVector(tab), contentDescription = tab.label, tint = if (active) Brass else Muted, modifier = Modifier.size(19.dp))
                Text(tab.label, color = if (active) Paper else Muted, fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun MainScreenContent(tab: MainTab, state: com.mihubx.app.AppUiState, vm: MainViewModel, modifier: Modifier = Modifier) {
    when (tab) {
        MainTab.Home -> HomeScreen(state.homeSections, state.continueWatching, state.homeLoading, state.homeError, state.tmdbConfigured, vm, modifier)
        MainTab.Movies -> BrowseScreen("Movies", "movie", state.browse, state.genres, state.genreIndex, state.yearFilter, state.tmdbConfigured, vm, modifier)
        MainTab.Series -> BrowseScreen("Series", "tv", state.browse, state.genres, state.genreIndex, state.yearFilter, state.tmdbConfigured, vm, modifier)
        MainTab.Live -> BrowseScreen("Live", "live", state.browse, emptyList(), -1, "", false, vm, modifier)
        MainTab.Discover -> BrowseScreen("Discover", "movie", state.browse, state.genres, state.genreIndex, state.yearFilter, state.tmdbConfigured, vm, modifier)
        MainTab.Search -> SearchScreen(state, vm, modifier)
        MainTab.Library -> LibraryScreen(state.library, vm, modifier)
        MainTab.Addons -> AddonsScreen(state, vm, modifier)
        MainTab.Settings -> SettingsScreen(state, vm, modifier)
    }
}

@Composable
private fun HomeScreen(
    sections: List<HomeSection>, continueWatching: List<ContinueWatchingEntry>, loading: Boolean,
    error: String?, configured: Boolean, vm: MainViewModel, modifier: Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 44.dp)) {
        val featured = sections.firstOrNull()?.items?.firstOrNull()
        if (featured != null) {
            Hero(featured, vm, Modifier.fillMaxWidth().padding(start = 32.dp, end = 30.dp, bottom = 26.dp))
        } else {
            Box(
                Modifier.fillMaxWidth().padding(start = 32.dp, end = 30.dp, bottom = 24.dp).height(300.dp)
                    .clip(RoundedCornerShape(22.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF171C25), Color(0xFF10131A), Color(0xFF11151D))))
                    .padding(horizontal = 42.dp, vertical = 32.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(Modifier.widthIn(max = 580.dp)) {
                    Text("YOUR NEXT\nGREAT STORY", color = Paper, fontSize = 37.sp, lineHeight = 43.sp, fontWeight = FontWeight.Light, letterSpacing = 1.2.sp)
                    Spacer(Modifier.height(11.dp))
                    Text(if (!configured) "TMDB is optional: installed add-ons can still provide catalogs and search when their manifests advertise those features." else "Your live catalog is gathered from TMDB and enabled add-on catalogs." , color = Muted, fontSize = 14.sp, lineHeight = 21.sp)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        ActionChip("REFRESH CATALOG", onClick = vm::refreshHomeCatalog)
                        if (!configured) ActionChip("TMDB SETTINGS", onClick = { vm.navigate(MainTab.Settings) })
                    }
                }
            }
        }
        if (continueWatching.isNotEmpty()) ContinueWatchingSection(continueWatching, vm)
        if (loading) StatusLine("Refreshing your catalog…", modifier = Modifier.padding(start = 36.dp, bottom = 16.dp))
        error?.let { StatusLine("TMDB: $it", modifier = Modifier.padding(start = 36.dp, bottom = 14.dp), warning = true) }
        if (sections.isEmpty() && !loading) {
            EmptyPanel("No catalog rows yet", "Add a provider that declares catalogs, or connect TMDB in Settings. Stream-only providers are queried from a title's details page.", Modifier.padding(horizontal = 34.dp))
        }
        sections.forEach { section -> MediaSection(section, vm) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueWatchingSection(entries: List<ContinueWatchingEntry>, vm: MainViewModel) {
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text("CONTINUE WATCHING", color = Paper, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.1.sp, modifier = Modifier.padding(start = 36.dp, bottom = 10.dp))
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 34.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(entries, key = ContinueWatchingEntry::progressId) { entry ->
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(14.dp)
                Column(
                    Modifier.width(224.dp).clip(shape).background(Panel)
                        .border(if (focused) 2.dp else 1.dp, if (focused) Brass else Line, shape)
                        .onFocusChanged { focused = it.isFocused }
                        .combinedClickable(
                            onClick = { vm.resumeContinueWatching(entry) },
                            onLongClickLabel = "Remove from Continue Watching",
                            onLongClick = { vm.removeContinueWatching(entry) },
                        ).focusable()
                        .testTag("continue-${entry.progressId}"),
                ) {
                    Box(Modifier.fillMaxWidth().height(126.dp).background(PanelRaised)) {
                        (entry.backdropUrl ?: entry.posterUrl)?.let { image ->
                            AsyncImage(model = image, contentDescription = entry.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = .35f)))
                        Text(
                            "HOLD TO REMOVE",
                            color = Color.White,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = .6.sp,
                            modifier = Modifier.align(Alignment.TopEnd).padding(7.dp)
                                .clip(RoundedCornerShape(6.dp)).background(Color(0xAA111318))
                                .padding(horizontal = 7.dp, vertical = 4.dp),
                        )
                        Box(
                            Modifier.align(Alignment.BottomStart).fillMaxWidth(
                                (entry.positionMs.toFloat() / entry.durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                            ).height(4.dp).background(Color(0xFFE50914)),
                        )
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp)) {
                        Text(entry.title, color = Paper, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val episodeLabel = if (entry.seasonNumber != null && entry.episodeNumber != null) {
                            "S${entry.seasonNumber} · E${entry.episodeNumber}${entry.episodeTitle?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}"
                        } else listOfNotNull(entry.year, entry.mediaType.uppercase()).joinToString(" · ")
                        Text(episodeLabel, color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                        Text("RESUME · ${remainingTimeText(entry.durationMs - entry.positionMs)} LEFT", color = Color(0xFFE50914), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = .6.sp, modifier = Modifier.padding(top = 7.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Hero(item: MediaRef, vm: MainViewModel, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "hero-ambient")
    val glow by transition.animateFloat(
        initialValue = .035f, targetValue = .11f,
        animationSpec = infiniteRepeatable(tween(5_500), RepeatMode.Reverse), label = "hero-glow",
    )
    Box(modifier.height(350.dp).clip(RoundedCornerShape(22.dp)).background(Panel)) {
        item.backdropUrl?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = .48f + glow }
                .background(Brush.radialGradient(listOf(Brass.copy(alpha = .12f), Color.Transparent), radius = 760f)),
        )
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xE8090B10), Color(0xA8090B10), Color(0x12090B10)))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xA0090B10)))))
        Column(Modifier.align(Alignment.CenterStart).padding(start = 38.dp, end = 30.dp).widthIn(max = 600.dp)) {
            Text("FEATURED", color = Brass, fontSize = 10.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text(item.title, color = Paper, fontSize = 35.sp, lineHeight = 39.sp, fontWeight = FontWeight.Light, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Text(listOfNotNull(item.year, item.mediaType.uppercase(), item.rating?.let { "TMDB ${"%.1f".format(it)}" }).joinToString("   ·   "), color = Muted, fontSize = 12.sp)
            item.overview?.takeIf(String::isNotBlank)?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = Color(0xFFD0D2D5), fontSize = 13.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(18.dp))
            ActionChip("VIEW DETAILS", onClick = { vm.openDetails(item) })
        }
    }
}

@Composable
private fun MediaSection(section: HomeSection, vm: MainViewModel) {
    if (section.items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 23.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 36.dp, end = 32.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(section.title, color = Paper, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("${section.items.size} TITLES", color = Muted, fontSize = 9.sp, letterSpacing = 1.4.sp)
        }
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 36.dp, end = 38.dp), horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            items(section.items, key = { it.key }) { item -> PosterCard(item, { vm.openDetails(item) }) }
        }
    }
}

@Composable
private fun PosterCard(item: MediaRef, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.075f else 1f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = .72f, stiffness = 420f), label = "poster-focus")
    Column(
        modifier.width(132.dp).graphicsLayer(scaleX = scale, scaleY = scale)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(13.dp))
            .border(if (focused) BorderStroke(2.dp, Brass) else BorderStroke(1.dp, Line), RoundedCornerShape(13.dp))
            .background(Panel).clickable(onClick = onClick).focusable(),
    ) {
        Box(Modifier.fillMaxWidth().height(184.dp).background(PanelRaised), contentAlignment = Alignment.Center) {
            item.posterUrl?.let { AsyncImage(model = it, contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            if (item.posterUrl.isNullOrBlank()) Text(item.title.take(1).uppercase(), color = Brass, fontSize = 42.sp, fontWeight = FontWeight.Light)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(item.title, color = Paper, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(listOfNotNull(item.year, item.rating?.let { "★ ${"%.1f".format(it)}" }).joinToString("  ·  ").ifBlank { item.mediaType.uppercase() }, color = Muted, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun posterColumns(horizontalPadding: Int = 68): Int {
    val width = LocalConfiguration.current.screenWidthDp
    return ((width - horizontalPadding + 14) / 146).coerceIn(1, 6)
}

@Composable
private fun BrowseScreen(
    title: String, type: String, page: BrowsePageState, genres: List<com.mihubx.app.data.GenreFilter>, genreIndex: Int, year: String,
    tmdbConfigured: Boolean, vm: MainViewModel, modifier: Modifier,
) {
    val compact = LocalConfiguration.current.screenWidthDp < 600
    val columns = posterColumns(if (compact) 32 else 68)
    Column(modifier.padding(horizontal = if (compact) 16.dp else 34.dp).fillMaxSize()) {
        if (compact) {
            Column(Modifier.padding(bottom = 10.dp)) {
                Text(title, color = Paper, fontSize = 24.sp, fontWeight = FontWeight.Light)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (tmdbConfigured && type != "live") {
                        if (genres.isNotEmpty()) ActionChip(genres.getOrNull(genreIndex)?.name ?: "All genres", onClick = { vm.rotateGenre(type) })
                        InputField(year, vm::setYearFilter, "Year", Modifier.width(96.dp))
                        ActionChip("APPLY", onClick = { vm.loadBrowse(type) })
                    } else Text(if (type == "live") "LIVE CHANNELS · ENABLED ADD-ONS" else "ENABLED ADD-ON CATALOGS", color = Brass, fontSize = 9.sp, letterSpacing = .8.sp)
                    Text("${page.page}/${page.totalPages}", color = Muted, fontSize = 10.sp)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
                Text(title, color = Paper, fontSize = 27.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.width(28.dp))
                if (tmdbConfigured && type != "live") {
                    if (genres.isNotEmpty()) ActionChip(genres.getOrNull(genreIndex)?.name ?: "All genres", onClick = { vm.rotateGenre(type) })
                    Spacer(Modifier.width(12.dp))
                    InputField(year, vm::setYearFilter, "Year", Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    ActionChip("APPLY", onClick = { vm.loadBrowse(type) })
                } else Text(if (type == "live") "LIVE CHANNELS · ENABLED ADD-ONS" else "ENABLED ADD-ON CATALOGS", color = Brass, fontSize = 9.sp, letterSpacing = .8.sp)
                Spacer(Modifier.weight(1f))
                Text("PAGE ${page.page} / ${page.totalPages}", color = Muted, fontSize = 10.sp, letterSpacing = 1.sp)
            }
        }
        page.error?.let { StatusLine(it, warning = true, modifier = Modifier.padding(bottom = 10.dp)) }
        if (page.loading && page.items.isEmpty()) StatusLine(if (type == "live") "Loading live channels from enabled add-ons…" else "Loading titles…")
        if (page.items.isEmpty() && !page.loading && page.error == null) EmptyPanel(
            if (type == "live") "No live channels found" else "Nothing to show",
            when {
                type == "live" -> "Live channels depend on enabled add-ons that publish tv, channel, or live catalogs."
                tmdbConfigured -> "No titles were returned for these filters. Try clearing the year or genre."
                else -> "Browsing uses enabled add-on catalogs. Stream-only add-ons cannot populate movie lists; install a provider that advertises catalogs or add a TMDB token."
            },
        )
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 22.dp)) {
            items(page.items.chunked(columns), key = { row -> row.firstOrNull()?.key ?: row.hashCode().toString() }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { row.forEach { PosterCard(it, { vm.openDetails(it) }) } }
            }
            if (page.page < page.totalPages) item { ActionChip(if (page.loading) "LOADING…" else "LOAD MORE", onClick = { vm.nextBrowsePage(type) }) }
        }
    }
}

@Composable
private fun SearchScreen(state: com.mihubx.app.AppUiState, vm: MainViewModel, modifier: Modifier) {
    val compact = LocalConfiguration.current.screenWidthDp < 600
    val columns = posterColumns(if (compact) 32 else 68)
    val searchFieldFocusRequester = remember { FocusRequester() }
    LaunchedEffect(compact) {
        if (!compact) {
            withFrameNanos { }
            searchFieldFocusRequester.requestFocus()
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal = if (compact) 16.dp else 34.dp)) {
        Text("Search", color = Paper, fontSize = 27.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(13.dp))
        if (compact) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InputField(state.searchDraft, vm::setSearchDraft, "Search movies and series", Modifier.weight(1f), onSearch = { vm.runSearch() }, fieldFocusRequester = searchFieldFocusRequester)
                ActionChip("GO", onClick = { vm.runSearch() })
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("all" to "All", "movie" to "Movies", "tv" to "Series").forEach { (value, label) ->
                    ActionChip(label, selected = state.searchMode == value, onClick = { vm.setSearchMode(value) })
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InputField(state.searchDraft, vm::setSearchDraft, "Search movies and series", Modifier.weight(1f), onSearch = { vm.runSearch() }, fieldFocusRequester = searchFieldFocusRequester)
                ActionChip("SEARCH", onClick = { vm.runSearch() })
                listOf("all" to "All", "movie" to "Movies", "tv" to "Series").forEach { (value, label) ->
                    ActionChip(label, selected = state.searchMode == value, onClick = { vm.setSearchMode(value) })
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        state.searchResults.error?.let { StatusLine(it, warning = true) }
        if (state.searchBusy) StatusLine(if (state.tmdbConfigured) "Searching TMDB and enabled add-on catalogs…" else "Searching enabled add-on catalogs…")
        if (state.searchResults.items.isEmpty() && !state.searchBusy && state.searchResults.error == null) {
            EmptyPanel(
                "Find your next watch",
                if (state.tmdbConfigured) "Search results combine TMDB with enabled add-on catalogs that explicitly advertise a search field. Stream-only providers are queried after you choose a title."
                else "Without a TMDB key, search uses enabled add-on catalogs that explicitly advertise search. Stream-only add-ons cannot search titles, but can return sources for IDs you already have.",
            )
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 12.dp, bottom = 24.dp)) {
            items(state.searchResults.items.chunked(columns), key = { it.firstOrNull()?.key ?: it.hashCode().toString() }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { row.forEach { PosterCard(it, { vm.openDetails(it) }) } }
            }
            if (state.searchResults.page < state.searchResults.totalPages && state.searchResults.items.isNotEmpty()) item { ActionChip("LOAD MORE RESULTS", onClick = vm::nextSearchPage) }
        }
    }
}

@Composable
private fun LibraryScreen(items: List<MediaRef>, vm: MainViewModel, modifier: Modifier) {
    val compact = LocalConfiguration.current.screenWidthDp < 600
    val columns = posterColumns(if (compact) 32 else 62)
    Column(modifier.fillMaxSize().padding(start = if (compact) 16.dp else 34.dp, end = if (compact) 16.dp else 28.dp, top = 8.dp)) {
        Text("Your Library", color = Paper, fontSize = 27.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(8.dp))
        Text("Saved titles stay on this device.", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(20.dp))
        if (items.isEmpty()) EmptyPanel("Your list is ready", "Save a movie or series from its details page to keep it here.")
        else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(items.chunked(columns), key = { it.firstOrNull()?.key ?: it.hashCode().toString() }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { row.forEach { PosterCard(it, { vm.openDetails(it) }) } }
            }
        }
    }
}

@Composable
private fun DetailsOverlay(
    detail: com.mihubx.app.data.DetailState,
    episodes: List<com.mihubx.app.data.TmdbEpisode>,
    episodeLoading: Boolean,
    episodeError: String?,
    library: List<MediaRef>,
    failedSourceKeys: Set<String>,
    sourceFailureReasons: Map<String, String>,
    vm: MainViewModel,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val metadata = detail.details
    val seasons = metadata?.seasons.orEmpty()
    val seasonNumbers = detail.availableSeasons.ifEmpty { seasons.map { it.seasonNumber }.filter { it > 0 } }
    val visibleEpisodes = episodes.filter { it.seasonNumber == detail.selectedSeason }
    val item = metadata?.toMediaRef() ?: detail.item
    val compact = LocalConfiguration.current.screenWidthDp < 600
    var showAllSources by remember(detail.item.key, detail.selectedSeason, detail.selectedEpisode) { mutableStateOf(false) }
    var showEndpointChecks by remember(detail.item.key, detail.selectedSeason, detail.selectedEpisode) { mutableStateOf(false) }
    val playFocusRequester = remember { FocusRequester() }
    LaunchedEffect(detail.item.key) {
        withFrameNanos { }
        runCatching { playFocusRequester.requestFocus() }
    }
    Box(modifier.background(Ink.copy(alpha = .985f)).focusGroup()) {
        item.backdropUrl?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(350.dp)) }
        Box(Modifier.fillMaxWidth().height(360.dp).background(Brush.verticalGradient(listOf(Color(0x44090B10), Ink))))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = if (compact) 18.dp else 48.dp, end = if (compact) 18.dp else 45.dp, top = if (compact) 18.dp else 35.dp, bottom = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("DETAILS", color = Brass, fontSize = 10.sp, letterSpacing = 2.4.sp)
                Spacer(Modifier.weight(1f))
                ActionChip("CLOSE", onClick = vm::closeDetails, modifier = Modifier.testTag("details-close"))
            }
            Spacer(Modifier.height(24.dp))
            if (compact) {
                Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp)).background(Panel)) {
                        item.posterUrl?.let { AsyncImage(model = it, contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.height(14.dp))
                    DetailsMetadata(item, detail, library, failedSourceKeys, vm, playFocusRequester, Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.width(170.dp).height(246.dp).clip(RoundedCornerShape(14.dp)).background(Panel)) {
                        item.posterUrl?.let { AsyncImage(model = it, contentDescription = item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.width(26.dp))
                    DetailsMetadata(item, detail, library, failedSourceKeys, vm, playFocusRequester, Modifier.weight(1f).padding(top = 8.dp))
                }
            }
            Spacer(Modifier.height(25.dp))
            detail.details?.credits?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
                Text("CAST & CREW", color = Paper, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(11.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(cast.take(16), key = { it.id }) { person ->
                        Column(Modifier.width(91.dp)) {
                            Box(Modifier.width(82.dp).height(94.dp).clip(RoundedCornerShape(12.dp)).background(PanelRaised)) {
                                person.profileUrl?.let { AsyncImage(model = it, contentDescription = person.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(person.name, color = Paper, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(person.character ?: "Cast", color = Muted, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(15.dp))
            }
            detail.details?.credits?.crew?.takeIf { it.isNotEmpty() }?.let { crew ->
                val directors = crew.filter { it.job == "Director" }.take(4)
                if (directors.isNotEmpty()) Text("Directed by ${directors.joinToString { it.name }}", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 14.dp))
            }
            if (detail.item.mediaType == "tv" || seasonNumbers.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SEASONS & EPISODES", color = Paper, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text("S${detail.selectedSeason} · ${visibleEpisodes.size} EPISODES", color = Brass, fontSize = 9.sp, letterSpacing = 1.sp)
                }
                Spacer(Modifier.height(10.dp))
                if (seasonNumbers.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(seasonNumbers, key = { it }) { season ->
                        ActionChip(
                            "SEASON $season",
                            selected = season == detail.selectedSeason,
                            onClick = { vm.selectSeason(season) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Choose an episode to load its available sources.", color = Muted, fontSize = 11.sp)
                Spacer(Modifier.height(7.dp))
                when {
                    episodeLoading -> StatusLine("Loading episodes…")
                    episodeError != null -> StatusLine(episodeError, warning = true)
                    visibleEpisodes.isEmpty() -> StatusLine(episodeError ?: "No episodes were returned for this season.", warning = episodeError != null)
                    else -> LazyRow(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 5.dp, horizontal = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(visibleEpisodes, key = { it.id }) { episode ->
                            EpisodeCard(
                                episode = episode,
                                selected = episode.episodeNumber == detail.selectedEpisode,
                                fallbackPoster = item.posterUrl,
                                onClick = { vm.selectEpisode(episode.episodeNumber) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel.copy(alpha = .94f))
                    .border(1.dp, Line, RoundedCornerShape(18.dp)).padding(if (compact) 14.dp else 20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("SMART PLAYBACK", color = Paper, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = .7.sp)
                        val readyCount = detail.streams.count { it.isPlayable && it.sourceKey !in failedSourceKeys }
                        val hiddenCount = detail.streams.count { it.sourceKey in failedSourceKeys }
                        Text("${readyCount} playable sources${if (hiddenCount > 0) " · $hiddenCount failed earlier" else ""}", color = Brass, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    ActionChip(if (detail.loading) "SEARCHING…" else "REFRESH SOURCES", enabled = !detail.loading, onClick = vm::refreshCurrentSources)
                }
                Text("PLAY BEST starts the best advertised source immediately and probes up to three direct sources concurrently for no more than two minutes. A verified better source may replace the current one, with a brief buffer; it resumes from the live position when the replacement is seekable. Optional failover also starts only after a fatal error. Source changes are not gapless, and torrent availability depends on peers and network conditions.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 10.dp))
                detail.error?.let { StatusLine(it, warning = true, modifier = Modifier.padding(top = 10.dp)) }
                if (!detail.loading && detail.streams.isEmpty() && detail.error == null) Text("No stream results were returned.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                if (detail.endpointChecks.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    ActionChip(if (showEndpointChecks) "HIDE PROVIDER CHECKS" else "CHECK PROVIDERS (${detail.endpointChecks.size})", onClick = { showEndpointChecks = !showEndpointChecks })
                    if (showEndpointChecks) Column(
                        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        detail.endpointChecks.forEach { check ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(check.providerName, color = Paper, fontSize = 10.sp, modifier = Modifier.weight(0.42f))
                                Text(check.result, color = if (check.success) Color(0xFF91B99A) else Color(0xFFD59C79), fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.weight(if (check.actionUrl == null) 0.58f else 0.42f))
                                check.actionUrl?.let { url ->
                                    Spacer(Modifier.width(6.dp))
                                    ActionChip("OPEN SETUP", onClick = { openExternal(context, url) })
                                }
                            }
                        }
                    }
                }
                if (detail.streams.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    ActionChip(if (showAllSources) "HIDE SOURCE LIST" else "MANAGE SOURCES (${detail.streams.size})", onClick = { showAllSources = !showAllSources })
                }
                if (showAllSources) StreamBrowser(
                    streams = detail.streams,
                    currentSourceKey = null,
                    failedSourceKeys = failedSourceKeys,
                    failureReasons = sourceFailureReasons,
                    sourceTrackScans = detail.sourceTrackScans,
                    sourceScanStatus = detail.sourceScanStatus,
                    onSelect = { choice -> vm.play(choice) },
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                )
        }
    }
}
}

@Composable
private fun EpisodeCard(
    episode: com.mihubx.app.data.TmdbEpisode,
    selected: Boolean,
    fallbackPoster: String?,
    onClick: () -> Unit,
) {
    val compact = LocalConfiguration.current.screenWidthDp < 600
    var focused by remember(episode.id) { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused) 1.035f else 1f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = .78f, stiffness = 420f),
        label = "episode-focus",
    )
    val shape = RoundedCornerShape(14.dp)
    val stillUrl = episode.imageUrl ?: episode.stillPath?.let { "https://image.tmdb.org/t/p/w500$it" } ?: fallbackPoster
    Column(
        Modifier.width(if (compact) 194.dp else 232.dp).graphicsLayer(scaleX = scale, scaleY = scale)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(Panel)
            .border(if (focused || selected) 2.dp else 1.dp, if (focused) Brass else if (selected) Brass.copy(alpha = .75f) else Line, shape)
            .clickable(onClick = onClick).focusable(),
    ) {
        Box(Modifier.fillMaxWidth().height(if (compact) 100.dp else 122.dp).background(PanelRaised)) {
            stillUrl?.let {
                AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC090B10)))))
            Text(
                "EPISODE ${episode.episodeNumber.toString().padStart(2, '0')}",
                color = Brass,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 11.dp, vertical = 9.dp),
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(episode.name?.takeIf(String::isNotBlank) ?: "Episode ${episode.episodeNumber}", color = Paper, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            episode.overview?.takeIf(String::isNotBlank)?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = Muted, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DetailsMetadata(item: MediaRef, detail: com.mihubx.app.data.DetailState, library: List<MediaRef>, failedSourceKeys: Set<String>, vm: MainViewModel, playFocusRequester: FocusRequester, modifier: Modifier) {
    val compact = LocalConfiguration.current.screenWidthDp < 600
    Column(modifier) {
        Text(item.title, color = Paper, fontSize = if (compact) 27.sp else 33.sp, lineHeight = if (compact) 32.sp else 38.sp, fontWeight = FontWeight.Light, maxLines = 2, overflow = TextOverflow.Ellipsis)
        item.originalTitle?.takeIf { it != item.title }?.let { Text(it, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 5.dp)) }
        Spacer(Modifier.height(9.dp))
        Text(listOfNotNull(item.year, item.mediaType.uppercase(), detail.details?.runtime?.let { "$it min" }, item.rating?.let { "★ ${"%.1f".format(it)} TMDB" }).joinToString("   ·   "), color = Brass, fontSize = 12.sp)
        if (detail.details?.genres?.isNotEmpty() == true) {
            Spacer(Modifier.height(7.dp))
            Text(detail.details.genres.joinToString("  ·  ") { it.name }, color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(13.dp))
        val readySources = detail.streams.filter { it.isPlayable && it.sourceKey !in failedSourceKeys }
        val bestReady = readySources.isNotEmpty()
        val torrentOnly = readySources.any { it.torrentPlayable } && readySources.none { it.playableUrl != null }
        ActionChip(
            when { bestReady -> "▶  PLAY BEST SOURCE"; detail.loading -> "SEARCHING SOURCES…"; torrentOnly -> "P2P SOURCE · SEE OPTIONS BELOW"; else -> "NO PLAYABLE SOURCE" },
            selected = bestReady,
            enabled = bestReady,
            onClick = vm::playBestStream,
            modifier = Modifier.focusRequester(playFocusRequester).testTag("details-play"),
        )
        Spacer(Modifier.height(13.dp))
        Text(item.overview?.ifBlank { "No synopsis available." } ?: "No synopsis available.", color = Color(0xFFD1D3D7), fontSize = 14.sp, lineHeight = 22.sp, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
        Spacer(Modifier.height(18.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionChip(if (library.any { it.key == item.libraryKey() }) "REMOVE FROM LIBRARY" else "ADD TO LIBRARY", onClick = { vm.toggleLibrary(item) })
            Text("TMDB ${item.rating?.let { "%.1f".format(it) } ?: "—"}", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterVertically))
        }
    }
}

@Composable
private fun AddonsScreen(state: com.mihubx.app.AppUiState, vm: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val compact = LocalConfiguration.current.screenWidthDp < 600
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (compact) 16.dp else 34.dp, vertical = 8.dp)) {
        Text("Add-ons", color = Paper, fontSize = 27.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(6.dp))
        Text("Requested public add-on manifests are set up automatically in the background; unreachable manifests are retried every 12 hours. Provider URLs are stored encrypted on this device; remote manifests and results are untrusted. For LooStream, paste your configured manifest URL here rather than installing its unconfigured base manifest; configured links remain encrypted on this device. Some add-ons expose setup fields here; for custom web setup, open the provider page, then paste its configured manifest URL above. Catalogs, subtitles, and stream sources are separate capabilities.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.widthIn(max = 850.dp))
        SectionPanel(
            "ONE MORE OPTION · INTERNET ARCHIVE",
            "I found a community Stremio add-on that searches Internet Archive by IMDb ID. Its current README documents local/self-hosted deployment, not a shared hosted manifest, so I did not invent a one-click URL. Archive uploads vary in rights, quality and availability.",
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ActionChip("SELF-HOST PROJECT", onClick = { openExternal(context, "https://github.com/Dj-Frixz/stremio-internet-archive-addon-v2") })
                ActionChip("COMMUNITY ADD-ON DIRECTORY", onClick = { openExternal(context, "https://stremio-addons.net/") })
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionPanel("TORRENT SOURCES", "Torrent results from the configured Hindi, seeders-sorted Torrentio and TorrentsDB manifests appear in source lists when enabled. Peer connections may expose your IP; availability depends on the swarm.") {
            ActionChip(
                if (state.showTorrentSources) "TORRENT SOURCES: ON" else "TORRENT SOURCES: OFF",
                selected = state.showTorrentSources,
                onClick = { vm.setTorrentSourcesVisible(!state.showTorrentSources) },
            )
        }
        Spacer(Modifier.height(12.dp))
        SectionPanel("BACKGROUND STARTUP BUFFER", "When enabled, MiHubX checks the five most recently updated Continue Watching items using the configured Torrentio/TorrentsDB sources, then fetches about 2 MiB of startup pieces per available result. It may use Wi-Fi or mobile data, pauses each torrent afterward, and shows a foreground notification while active. Peer connections expose your IP; availability is not guaranteed. Android notification permission is required.") {
            ActionChip(
                if (state.backgroundTorrentPrefetch) "BACKGROUND BUFFER: ON" else "BACKGROUND BUFFER: OFF",
                selected = state.backgroundTorrentPrefetch,
                onClick = {
                    val enable = !state.backgroundTorrentPrefetch
                    vm.setBackgroundTorrentPrefetch(enable)
                    if (enable && Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7301)
                    }
                },
            )
        }
        Spacer(Modifier.height(12.dp))
        SectionPanel("SOURCE RECOVERY", "Automatic failover runs only after a fatal Media3 error or failed track validation. Buffering alone never triggers a switch; Media3 is allowed to keep waiting. A replacement resumes at the captured position only when seekable; source changes are not seamless.") {
            ActionChip(
                if (state.autoFailoverOnFatal) "AUTO FAILOVER ON FATAL ERROR: ON" else "AUTO FAILOVER ON FATAL ERROR: OFF",
                selected = state.autoFailoverOnFatal,
                onClick = { vm.setAutoFailoverOnFatal(!state.autoFailoverOnFatal) },
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("SUGGESTED MANIFESTS", color = Brass, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(9.dp))
        providerPresets.forEach { preset -> PresetRow(preset, state.providerBusy, state.providers.any { it.name.equals(preset.name, true) }, { vm.installPreset(preset) }) }
        Spacer(Modifier.height(20.dp))
        Text("ADD A CONFIGURED MANIFEST URL", color = Brass, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(9.dp))
        InputField(state.providerUrlDraft, vm::setProviderUrlDraft, "Paste configured LooStream or another HTTPS manifest URL", Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        InputField(state.configureUrlDraft, vm::setConfigureUrlDraft, "Optional add-on configuration page URL", Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        ActionChip(if (state.providerBusy) "VALIDATING…" else "VALIDATE & INSTALL", enabled = !state.providerBusy, onClick = vm::installProvider)
        state.providerMessage?.let { StatusLine(it, modifier = Modifier.padding(top = 8.dp), warning = it.contains("failed", true) || it.contains("HTTP", true)) }
        Spacer(Modifier.height(22.dp))
        Text("INSTALLED PROVIDERS", color = Brass, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(9.dp))
        if (state.providers.isEmpty()) EmptyPanel("No providers installed", "Choose a suggested manifest above or paste a trusted HTTPS manifest URL.")
        state.providers.forEach { provider ->
            if (compact) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(13.dp)).background(Panel)
                        .border(1.dp, Line, RoundedCornerShape(13.dp)).padding(13.dp),
                ) {
                    Text(provider.name, color = Paper, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("${provider.manifestUrl} · v${provider.version} · ${provider.resources.joinToString()}", color = Muted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    Text(provider.status, color = if (provider.status == "Manifest OK") Color(0xFF91B99A) else Color(0xFFD59C79), fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp, bottom = 7.dp))
                    ProviderControls(provider, vm, context, compact = true)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(13.dp)).background(Panel).border(1.dp, Line, RoundedCornerShape(13.dp)).padding(13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(provider.name, color = Paper, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("${provider.manifestUrl} · v${provider.version} · ${provider.resources.joinToString()}", color = Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
                        Text(provider.status, color = if (provider.status == "Manifest OK") Color(0xFF91B99A) else Color(0xFFD59C79), fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    ProviderControls(provider, vm, context, compact = false)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    AddonConfigurationDialog(state, vm)
}

@Composable
private fun ProviderControls(provider: com.mihubx.app.data.UiProvider, vm: MainViewModel, context: android.content.Context, compact: Boolean) {
    Row(
        Modifier.then(if (compact) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionChip(if (provider.enabled) "ON" else "OFF", selected = provider.enabled, onClick = { vm.toggleProvider(provider, !provider.enabled) })
        Spacer(Modifier.width(7.dp))
        ActionChip("REFRESH", onClick = { vm.refreshProvider(provider) })
        if (provider.configFields.isNotEmpty()) {
            Spacer(Modifier.width(7.dp))
            ActionChip("SET UP HERE", onClick = { vm.beginAddonSetup(provider) })
        }
        provider.configureUrl?.let { configure ->
            Spacer(Modifier.width(7.dp))
            ActionChip(if (provider.configFields.isEmpty()) "OPEN SETUP" else "WEB SETUP", onClick = { openExternal(context, configure) })
        }
        Spacer(Modifier.width(7.dp))
        ActionChip("REMOVE", onClick = { vm.removeProvider(provider) })
    }
}

@Composable
private fun PresetRow(preset: ProviderPreset, busy: Boolean, installed: Boolean, onInstall: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 7.dp).clip(RoundedCornerShape(13.dp)).background(Panel).padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(preset.name, color = Paper, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(preset.note, color = Muted, fontSize = 10.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 3.dp))
            Text(preset.manifestUrl, color = Color(0xFF6F7A88), fontSize = 9.sp, modifier = Modifier.padding(top = 4.dp))
        }
        ActionChip(if (installed) "INSTALLED" else if (busy) "WAIT…" else "INSTALL", enabled = !busy && !installed, selected = installed, onClick = onInstall)
    }
}

@Composable
private fun SettingsScreen(state: com.mihubx.app.AppUiState, vm: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val compact = LocalConfiguration.current.screenWidthDp < 600
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (compact) 16.dp else 34.dp, vertical = 8.dp)) {
        Text("Settings", color = Paper, fontSize = 27.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(20.dp))
        SectionPanel("TMDB CONNECTION", "TMDB adds global metadata, search and browse. It is optional: enabled add-ons can supply search/catalog results only when their manifests explicitly advertise those resources.") {
            Text(if (state.tmdbConfigured) "Connected token is encrypted locally." else "No TMDB token configured.", color = if (state.tmdbConfigured) Color(0xFF91B99A) else Muted, fontSize = 12.sp)
            Spacer(Modifier.height(9.dp))
            InputField(state.tmdbTokenDraft, vm::setTmdbTokenDraft, "TMDB Read Access Token", Modifier.fillMaxWidth(), password = true)
            Spacer(Modifier.height(9.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ActionChip("SAVE TOKEN", onClick = vm::saveTmdbToken)
                if (state.tmdbConfigured) ActionChip("REMOVE TOKEN", onClick = vm::clearTmdbToken)
                ActionChip("TMDB API SETTINGS", onClick = { openExternal(context, "https://www.themoviedb.org/settings/api") })
            }
            Text(state.tmdbStatus, color = Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(12.dp))
        SectionPanel("PLAYBACK SCOPE", "Direct HTTP(S) media URLs are sent to Media3; HTTPS is preferred because HTTP is unencrypted. Valid infoHash results can use MiHubX's bundled on-device libtorrent engine and local range-stream bridge; this is genuine peer-to-peer traffic, not a debrid relay. Peers can see your connection IP, availability depends on the swarm, and mobile/TV networks may restrict peer traffic. The optional Webtor manifest uses Webtor's servers and requires paid-plan configuration. Codec support still depends on your Android device.") { }
        Spacer(Modifier.height(12.dp))
        SectionPanel("PRIVACY & PROVIDERS", "Add-ons are independent third-party services. When searched, they receive your search term; stream and metadata requests send the selected content ID. MiHubX does not forward the TMDB token to add-ons. Review each provider before enabling it.") { }
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(com.mihubx.app.R.drawable.mihubx_brand), contentDescription = "MiHubX", modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(7.dp))
            Text("BUILD 0.1.0", color = Color(0xFF66707D), fontSize = 9.sp, letterSpacing = 1.2.sp)
        }
    }
}

@Composable
private fun SectionPanel(title: String, description: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Panel).border(1.dp, Line, RoundedCornerShape(15.dp)).padding(18.dp)) {
        Text(title, color = Brass, fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(7.dp))
        Text(description, color = Muted, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.widthIn(max = 820.dp))
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
internal fun InputField(
    value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    password: Boolean = false, onSearch: (() -> Unit)? = null,
    fieldFocusRequester: FocusRequester? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.clip(shape).background(Panel).border(if (focused) BorderStroke(1.5.dp, Brass) else BorderStroke(1.dp, Line), shape).padding(horizontal = 13.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Paper, fontSize = 13.sp),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done),
            keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }, onDone = { onSearch?.invoke() }),
            modifier = Modifier.weight(1f)
                .then(fieldFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
    }
}

@Composable
internal fun ActionChip(
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.045f else 1f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = .72f, stiffness = 450f), label = "button-focus")
    Box(
        modifier.graphicsLayer(scaleX = scale, scaleY = scale).onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Brass else if (focused) Color(0xFF252C37) else Panel)
            .border(if (focused) 2.dp else 1.dp, if (focused || selected) Brass else Line, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick).focusable()
            .padding(horizontal = 16.dp, vertical = 11.dp).heightIn(min = 26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Ink else if (enabled) Paper else Muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = .5.sp)
    }
}

@Composable
private fun StatusLine(text: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    Text(text, color = if (warning) Color(0xFFD7A184) else Muted, fontSize = 11.sp, lineHeight = 16.sp, modifier = modifier)
}

@Composable
private fun EmptyPanel(title: String, message: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(horizontal = 22.dp, vertical = 19.dp)) {
        Text(title, color = Paper, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(message, color = Muted, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.widthIn(max = 820.dp))
    }
}

private fun openExternal(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
