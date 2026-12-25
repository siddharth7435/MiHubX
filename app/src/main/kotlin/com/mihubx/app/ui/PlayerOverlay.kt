@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.mihubx.app.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.SourceTrackScan
import com.mihubx.app.data.createMediaSourceFactory
import com.mihubx.app.data.SubtitleDelayRenderersFactory
import com.mihubx.protocol.AddonSubtitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

private val PlayerPanel = Color(0xF0181D26)
private val PlayerGold = Color(0xFFC89B5D)
private data class IntroHaterSegment(val startMs: Long, val endMs: Long)
private val IntroHaterHttp = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.SECONDS)
    .callTimeout(8, TimeUnit.SECONDS)
    .build()
private val PlayerRed = Color(0xFFE50914)

@Composable
fun PlayerOverlay(
    url: String,
    audioUrl: String? = null,
    audioStream: StreamChoice? = null,
    title: String,
    posterUrl: String?,
    overview: String?,
    year: String?,
    subtitles: List<AddonSubtitle>,
    isSeries: Boolean,
    introHaterVideoId: String? = null,
    progressId: String,
    resumePositionMs: Long?,
    streamChoices: List<StreamChoice>,
    currentStream: StreamChoice?,
    sourceTrackScans: Map<String, SourceTrackScan>,
    failedSourceKeys: Set<String>,
    onSourceReady: (StreamChoice, seekable: Boolean, hasVideoTrack: Boolean) -> Boolean,
    onSourceVideoSize: (StreamChoice, width: Int, height: Int) -> Unit,
    onCombinedReady: (video: StreamChoice, audio: StreamChoice, seekable: Boolean, hasVideoTrack: Boolean, hasAudioTrack: Boolean, hasRequestedAudio: Boolean) -> Boolean,
    onSourceFailed: (video: StreamChoice, audio: StreamChoice?, failureCategory: String, positionMs: Long) -> Unit,
    onMakeSeekable: (StreamChoice) -> Unit,
    onClose: () -> Unit,
    onNextEpisode: () -> Unit,
    onSelectStream: (StreamChoice, resumePositionMs: Long) -> Unit,
    onCombineStreams: (video: StreamChoice, audio: StreamChoice, resumePositionMs: Long) -> Unit,
    onPlayBest: () -> Unit,
    onProgress: (progressId: String, positionMs: Long, durationMs: Long) -> Unit,
    onLivePosition: (positionMs: Long) -> Unit,
    onRefreshSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = remember(context) { context.findActivity() }
    var playbackBrightness by remember(activity) {
        mutableFloatStateOf(activity?.window?.attributes?.screenBrightness ?: -1f)
    }
    fun setPlaybackBrightness(value: Float) {
        val window = activity?.window ?: return
        val attributes = window.attributes
        attributes.screenBrightness = value.coerceIn(0f, 1f)
        window.attributes = attributes
        playbackBrightness = attributes.screenBrightness
    }
    fun resetPlaybackBrightness() {
        val window = activity?.window ?: return
        val attributes = window.attributes
        attributes.screenBrightness = -1f
        window.attributes = attributes
        playbackBrightness = -1f
    }
    DisposableEffect(activity) {
        val originalBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
        val decor = activity?.window?.decorView
        val previousFlags = decor?.systemUiVisibility
        if (decor != null && previousFlags != null) {
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = previousFlags or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        onDispose {
            if (decor != null && previousFlags != null) {
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = previousFlags
            }
            activity?.window?.let { window ->
                val attributes = window.attributes
                attributes.screenBrightness = originalBrightness
                window.attributes = attributes
            }
        }
    }
    val prefs = remember(context) { context.getSharedPreferences("mihubx_playback", Context.MODE_PRIVATE) }
    val playbackKey = remember(progressId, url, audioUrl, title) {
        val base = progressId.ifBlank { "$title|$url" }
        hashKey(if (audioUrl == null) base else "$base|video=$url|audio=$audioUrl")
    }
    val savedPosition = remember(playbackKey, url, audioUrl, resumePositionMs) {
        resumePositionMs?.coerceAtLeast(0L) ?: prefs.getLong("position_$playbackKey", 0L)
    }
    val delayUs = remember(playbackKey) { AtomicLong(prefs.getLong("subtitle_delay_$playbackKey", 0L)) }
    val preferredAudio = remember { prefs.getString("audio_language", null) }
    val combinedAudioPreference = when (audioStream?.advisoryRank?.language) { 3 -> "hi"; 2 -> "en"; else -> preferredAudio }
    val preferredAudioLanguages = remember(preferredAudio, audioStream?.sourceKey) {
        audioLanguagePreferenceOrder(combinedAudioPreference)
    }
    val sourceVideoSubtitles = remember(currentStream?.sourceKey) { currentStream?.stream?.subtitles.orEmpty() }
    val preferredText = remember(audioStream?.sourceKey, sourceVideoSubtitles) {
        prefs.getString("subtitle_language", null) ?: if (
            normalizeAudioLanguageTag(combinedAudioPreference) == "hi" &&
            sourceVideoSubtitles.any { normalizeAudioLanguageTag(it.lang) == "en" }
        ) "en" else null
    }
    val subtitlesDisabled = remember { prefs.getBoolean("subtitle_disabled", false) }
    val savedSpeed = remember(playbackKey) { prefs.getFloat("speed_$playbackKey", 1f) }
    val isTorrentStream = currentStream?.torrentPlayable == true || audioStream?.torrentPlayable == true
    val targetBufferBytes = remember(context, isTorrentStream) {
        val heapClassMb = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.memoryClass ?: 256
        val percent = if (isTorrentStream) 18L else 14L
        val upperBound = if (isTorrentStream) 96L else 64L
        (heapClassMb.toLong() * 1024L * 1024L * percent / 100L)
            .coerceIn(16L * 1024L * 1024L, upperBound * 1024L * 1024L).toInt()
    }
    val loadControl = remember(targetBufferBytes, isTorrentStream) {
        // Torrent swarms are bursty: build about 90 seconds of runway before rebuffering,
        // allow one bounded local-bridge retry, and keep the larger byte budget heap-aware.
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (isTorrentStream) 90_000 else 30_000,
                if (isTorrentStream) 180_000 else 360_000,
                if (isTorrentStream) 2_000 else 1_000,
                if (isTorrentStream) 20_000 else 15_000,
            )
            .setTargetBufferBytes(targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }
    val mediaSourceFactory = remember(context, currentStream) { createMediaSourceFactory(context, currentStream) }
    val player = remember(context, url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) {
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setRenderersFactory(SubtitleDelayRenderersFactory(context, delayUs))
            .build().apply {
                setHandleAudioBecomingNoisy(true)
                trackSelectionParameters = trackSelectionParameters.buildUpon().apply {
                    setPreferredAudioLanguages(*preferredAudioLanguages)
                    setPreferredAudioMimeTypes("audio/eac3-joc")
                    preferredText?.let(::setPreferredTextLanguage)
                    if (subtitlesDisabled) setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                }.build()
                setPlaybackSpeed(savedSpeed)
            }
    }
    val subtitleConfigs = remember(currentStream?.sourceKey) {
        sourceVideoSubtitles.mapNotNull { sub ->
            val parsed = sub.url.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
                ?: return@mapNotNull null
            val mime = when (parsed.encodedPath.substringAfterLast('.', "").lowercase()) {
                "srt" -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                "vtt" -> androidx.media3.common.MimeTypes.TEXT_VTT
                "ass", "ssa" -> androidx.media3.common.MimeTypes.TEXT_SSA
                "ttml", "xml" -> androidx.media3.common.MimeTypes.APPLICATION_TTML
                else -> return@mapNotNull null
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url)).setMimeType(mime)
                .setLanguage(sub.lang).setLabel(sub.label ?: sub.lang).build()
        }
    }

    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var playbackState by remember(player) { mutableStateOf(player.playbackState) }
    var bufferingVisible by remember(player) { mutableStateOf(false) }
    var combinedBufferingLong by remember(player) { mutableStateOf(false) }
    var isPlaying by remember(player) { mutableStateOf(player.isPlaying) }
    var position by remember(player) { mutableStateOf(0L) }
    var duration by remember(player) { mutableStateOf(0L) }
    var seekable by remember(player) { mutableStateOf(player.isCurrentMediaItemSeekable) }
    var error by remember(url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) { mutableStateOf<String?>(null) }
    var sourceChecked by remember(url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) { mutableStateOf(false) }
    var sourceFailureReported by remember(url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) { mutableStateOf(false) }
    var seekMessage by remember(url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) { mutableStateOf<String?>(null) }
    var introSegment by remember(introHaterVideoId) { mutableStateOf<IntroHaterSegment?>(null) }
    var panel by remember { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(true) }
    var playerControlFocused by remember { mutableStateOf(false) }
    var panelReturnRequester by remember { mutableStateOf<FocusRequester?>(null) }
    val panelFocusRequester = remember { FocusRequester() }
    val playFocusRequester = remember { FocusRequester() }
    val infoFocusRequester = remember { FocusRequester() }
    val audioFocusRequester = remember { FocusRequester() }
    val pictureFocusRequester = remember { FocusRequester() }
    val subtitleFocusRequester = remember { FocusRequester() }
    val streamFocusRequester = remember { FocusRequester() }
    val syncFocusRequester = remember { FocusRequester() }
    var scrubbing by remember { mutableStateOf(false) }
    var focusSubtitleWhenShown by remember { mutableStateOf(false) }
    var scrubMs by remember { mutableStateOf(0L) }
    var speed by remember(player) { mutableStateOf(savedSpeed) }
    var aspect by remember(playbackKey) { mutableStateOf(prefs.getInt("aspect_$playbackKey", 0).coerceIn(0, 2)) }
    val aspects = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT to "FIT", AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "ZOOM", AspectRatioFrameLayout.RESIZE_MODE_FILL to "STRETCH")
    val compact = LocalConfiguration.current.screenWidthDp < 760
    val activeIntro = introSegment?.takeIf { position >= (it.startMs - 5_000L).coerceAtLeast(0L) && position <= it.endMs }
    BackHandler(enabled = panel != null) { panel = null }
    LaunchedEffect(introHaterVideoId) {
        introSegment = null
        val videoId = introHaterVideoId?.takeIf { it.matches(Regex("tt\\d{7,10}:\\d{1,3}:\\d{1,3}")) }
            ?: return@LaunchedEffect
        introSegment = withContext(Dispatchers.IO) {
            runCatching {
                val endpoint = "https://introhater.com/".toHttpUrlOrNull()!!.newBuilder()
                    .addPathSegments("api/v1/segments").addPathSegment(videoId).build()
                IntroHaterHttp.newCall(Request.Builder().url(endpoint).get().build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val segments = JSONArray(response.body?.string() ?: "[]")
                    (0 until segments.length()).mapNotNull { index ->
                        val segment = segments.optJSONObject(index) ?: return@mapNotNull null
                        val label = segment.optString("label").lowercase()
                        if (!label.contains("intro") || label.contains("recap")) return@mapNotNull null
                        val start = segment.optDouble("start", Double.NaN)
                        val end = segment.optDouble("end", Double.NaN)
                        if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return@mapNotNull null
                        IntroHaterSegment((start * 1000).toLong(), (end * 1000).toLong())
                    }.minByOrNull { it.startMs }
                }
            }.getOrNull()
        }
    }
    LaunchedEffect(panel) {
        if (panel != null) {
            controls = true
            withFrameNanos { }
            runCatching { panelFocusRequester.requestFocus() }
        } else {
            val requester = panelReturnRequester
            if (requester != null) {
                withFrameNanos { }
                runCatching { requester.requestFocus() }
                panelReturnRequester = null
            }
        }
    }

    DisposableEffect(player, playbackKey, currentStream, audioStream) {
        var resumeApplied = savedPosition <= 10_000L
        var languageOverrideApplied = false
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracksNow: Tracks) {
                tracks = tracksNow
                if (!languageOverrideApplied && normalizeAudioLanguageTag(preferredAudioLanguages.firstOrNull()) == "hi") {
                    val hindiTrack = tracksNow.groups.asSequence()
                        .filter { it.type == C.TRACK_TYPE_AUDIO }
                        .flatMap { group ->
                            (0 until group.length).asSequence()
                                .filter { index -> group.isTrackSupported(index) && normalizeAudioLanguageTag(group.getTrackFormat(index).language) == "hi" }
                                .map { index -> group to index }
                        }
                        .maxWithOrNull(compareBy<Pair<Tracks.Group, Int>> { (group, index) -> audioFormatRank(group.getTrackFormat(index)) })
                    if (hindiTrack != null) {
                        val (group, index) = hindiTrack
                        if (!group.isTrackSelected(index)) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                                .build()
                        }
                        languageOverrideApplied = true
                    }
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                if (state == Player.STATE_READY) error = null
                if (state == Player.STATE_READY && !sourceChecked) {
                    sourceChecked = true
                    val currentTracks = player.currentTracks.groups
                    val hasVideoTrack = currentTracks.any { group ->
                        group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any(group::isTrackSelected)
                    }
                    val selectedAudio = currentTracks.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
                        (0 until group.length).filter(group::isTrackSelected).map { group.getTrackFormat(it).language }
                    }
                    val hasAudioTrack = selectedAudio.isNotEmpty()
                    val desiredAudioLanguage = when (audioStream?.advisoryRank?.language) { 3 -> "hi"; 2 -> "en"; else -> null }
                    val hasRequestedAudio = desiredAudioLanguage == null || selectedAudio.any {
                        normalizeAudioLanguageTag(it) == desiredAudioLanguage
                    }
                    currentStream?.let { choice ->
                        val accepted = if (audioStream == null) {
                            onSourceReady(choice, player.isCurrentMediaItemSeekable, hasVideoTrack)
                        } else {
                            val audioChoice = checkNotNull(audioStream)
                            onCombinedReady(choice, audioChoice, player.isCurrentMediaItemSeekable, hasVideoTrack, hasAudioTrack, hasRequestedAudio)
                        }
                        if (!accepted) player.pause()
                    }
                }
                if (state == Player.STATE_READY && !resumeApplied) {
                    if (player.isCurrentMediaItemSeekable) {
                        if (player.duration > savedPosition + 10_000L) player.seekTo(savedPosition)
                        else if (player.duration > 0 && player.duration != C.TIME_UNSET) prefs.edit().remove("position_$playbackKey").apply()
                    } else if (savedPosition > 10_000L) {
                        seekMessage = "This source cannot seek; playback started at the beginning."
                    }
                    // Keep the saved resume point if this particular source cannot seek; another
                    // selected source for the same title may support Range requests.
                    resumeApplied = true
                }
                if (state == Player.STATE_ENDED) prefs.edit().remove("position_$playbackKey").apply()
            }
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlayerError(exception: PlaybackException) {
                error = playerErrorMessage(exception)
                if (!sourceFailureReported) {
                    sourceFailureReported = true
                    currentStream?.let {
                        onSourceFailed(it, audioStream, playerErrorMessage(exception), player.currentPosition.coerceAtLeast(0L))
                    }
                }
            }
        }
        val analyticsListener = object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long,
            ) {
                val size = player.videoSize
                if (size.width > 0 && size.height > 0) {
                    currentStream?.let { onSourceVideoSize(it, size.width, size.height) }
                }
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analyticsListener)
        onDispose {
            val pos = player.currentPosition
            val total = player.duration
            if (total > 0 && pos > 10_000L && pos < total - 10_000L) {
                prefs.edit().putLong("position_$playbackKey", pos).apply()
                onProgress(progressId, pos, total)
            }
            player.removeListener(listener)
            player.removeAnalyticsListener(analyticsListener)
            runCatching { player.release() }
        }
    }
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, url, audioUrl, currentStream?.sourceKey, audioStream?.sourceKey) {
        // Do not rebuild/re-prepare a live merged A/V source when late subtitle lookup results
        // arrive. The selected streams' own subtitles are attached on the first load above.
        val videoItem = MediaItem.Builder().setUri(url).setSubtitleConfigurations(subtitleConfigs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build()
        if (audioUrl != null) {
            val videoSource = createMediaSourceFactory(context, currentStream).createMediaSource(videoItem)
            val audioSource = createMediaSourceFactory(context, audioStream).createMediaSource(MediaItem.fromUri(audioUrl))
            // A single ExoPlayer clock drives both tracks. Align timestamp offsets and clip the
            // common window to the shorter source; never run independent unsynchronized clocks.
            // Period-count mismatches still fail and are reported through the normal player error.
            player.setMediaSource(MergingMediaSource(true, true, videoSource, audioSource))
        } else {
            player.setMediaItem(videoItem)
        }
        player.prepare()
        player.playWhenReady = true
    }
    LaunchedEffect(player, playbackKey) {
        var lastPersistedPosition = 0L
        while (isActive) {
            position = player.currentPosition.coerceAtLeast(0L)
            onLivePosition(position)
            duration = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L
            seekable = player.isCurrentMediaItemSeekable
            playbackState = player.playbackState
            isPlaying = player.isPlaying
            if (duration > 0 && position > 10_000L && position < duration - 10_000L &&
                (position - lastPersistedPosition >= 5_000L || position < lastPersistedPosition)
            ) {
                prefs.edit().putLong("position_$playbackKey", position).apply()
                onProgress(progressId, position, duration)
                lastPersistedPosition = position
            }
            delay(200)
        }
    }
    LaunchedEffect(playbackState) {
        if (playbackState == Player.STATE_BUFFERING) {
            delay(120)
            bufferingVisible = playbackState == Player.STATE_BUFFERING
        } else {
            bufferingVisible = false
        }
    }
    LaunchedEffect(playbackState, audioUrl) {
        if (audioUrl != null && playbackState == Player.STATE_BUFFERING) {
            delay(15_000)
            combinedBufferingLong = audioUrl != null && playbackState == Player.STATE_BUFFERING
        } else {
            combinedBufferingLong = false
        }
    }
    LaunchedEffect(controls) {
        if (controls) {
            withFrameNanos { }
            if (focusSubtitleWhenShown) {
                runCatching { subtitleFocusRequester.requestFocus() }
                focusSubtitleWhenShown = false
            } else {
                runCatching { playFocusRequester.requestFocus() }
            }
        }
    }
    LaunchedEffect(controls, isPlaying, playbackState, panel) {
        val playbackCanAutoHide = isPlaying || playbackState == Player.STATE_BUFFERING
        if (controls && playbackCanAutoHide && panel == null) {
            delay(6_000)
            controls = false
        }
    }

    Box(
        modifier.fillMaxSize().background(Color.Black).focusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                        if (panel != null || playerControlFocused) false else {
                            controls = true
                            if (player.isPlaying) player.pause() else { error = null; player.play() }
                            true
                        }
                    }
                    Key.DirectionLeft -> if (controls && (playerControlFocused || panel != null)) false else {
                        controls = true
                        seekMessage = if (seekBy(player, -10_000L)) null else "This source does not support seeking."
                        true
                    }
                    Key.DirectionRight -> if (controls && (playerControlFocused || panel != null)) false else {
                        controls = true
                        seekMessage = if (seekBy(player, 30_000L)) null else "This source does not support seeking."
                        true
                    }
                    Key.DirectionDown -> {
                        if (panel != null) false else {
                            val wasVisible = controls
                            controls = true
                            if (wasVisible) runCatching { subtitleFocusRequester.requestFocus() }
                            else focusSubtitleWhenShown = true
                            true
                        }
                    }
                    Key.DirectionUp -> {
                        if (panel != null) false else {
                            controls = true
                            runCatching { playFocusRequester.requestFocus() }
                            true
                        }
                    }
                    Key.Back -> if (panel != null) { panel = null; true } else { onClose(); true }
                    Key.MediaPlayPause -> { if (player.isPlaying) player.pause() else player.play(); controls = true; true }
                    Key.MediaPlay -> { player.play(); controls = true; true }
                    Key.MediaPause -> { player.pause(); controls = true; true }
                    Key.MediaRewind -> { controls = true; seekBy(player, -10_000L); true }
                    Key.MediaFastForward -> { controls = true; seekBy(player, 30_000L); true }
                    else -> false
                }
            },
    ) {
        val exoPlayer = player
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(com.mihubx.app.R.layout.mihubx_player_view, null, false) as PlayerView).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    this.player = exoPlayer
                }
            },
            modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { controls = true } },
            update = { it.player = exoPlayer; it.resizeMode = aspects[aspect].first },
        )
        if (bufferingVisible) {
            Column(
                Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp))
                    .background(Color(0xCC10151D)).padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    color = PlayerGold,
                    strokeWidth = 3.dp,
                )
                Text("BUFFERING", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.1.sp)
                if (combinedBufferingLong && audioUrl != null && currentStream != null) {
                    Text(
                        "${currentStream.providerName} video + ${audioStream?.providerName ?: "separate"} audio are not ready together. Buffering alone has not switched playback.",
                        color = Color.White.copy(alpha = .82f),
                        fontSize = 10.sp,
                        maxLines = 2,
                    )
                    ActionChip(
                        "TRY VIDEO SOURCE ALONE",
                        onClick = { onSelectStream(currentStream, player.currentPosition.coerceAtLeast(0L)) },
                    )
                }
            }
        }
        if (controls && !isPlaying && playbackState == Player.STATE_READY && panel == null) {
            val selectedVideo = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
                (0 until group.length).filter { index -> group.isTrackSelected(index) }.map { group.getTrackFormat(it) }
            }.firstOrNull()
            val hdrLabel = when (selectedVideo?.colorInfo?.colorTransfer) {
                C.COLOR_TRANSFER_ST2084 -> "HDR10 / PQ"
                C.COLOR_TRANSFER_HLG -> "HLG HDR"
                else -> null
            }
            Row(
                Modifier.align(Alignment.CenterStart).padding(start = if (compact) 10.dp else 36.dp)
                    .fillMaxWidth(if (compact) .46f else .34f)
                    .clip(RoundedCornerShape(14.dp)).background(Color(0xCC10151D))
                    .padding(if (compact) 8.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (posterUrl != null) {
                    AsyncImage(
                        model = posterUrl,
                        contentDescription = "$title poster",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(if (compact) 52.dp else 68.dp, if (compact) 76.dp else 98.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column {
                    Text("PAUSED", color = PlayerGold, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(title, color = Color.White, fontSize = if (compact) 13.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val outputSize = player.videoSize
                    val trackDimensions = selectedVideo?.takeIf { it.height > 0 }?.let { format ->
                        "${format.width.takeIf { it > 0 }?.let { "${it}×" }.orEmpty()}${format.height}p"
                    }
                    val measuredResolution = if (outputSize.width > 0 && outputSize.height > 0) {
                        "Decoded output ${outputSize.width}×${outputSize.height}"
                    } else {
                        trackDimensions?.let { "Track reports $it · decoded output size unavailable" } ?: "Decoded output size not reported"
                    }
                    val selectedAudio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
                        (0 until group.length).filter { index -> group.isTrackSelected(index) }.map { group.getTrackFormat(it) }
                    }.firstOrNull()
                    val measuredVideoAttributes = selectedVideo?.let { format ->
                        val codecs = format.codecs.orEmpty()
                        val dolbyVision = codecs.contains("dvhe", true) || codecs.contains("dvh1", true) || format.sampleMimeType?.contains("dolby-vision", true) == true
                        val stereo3D = when (format.stereoMode) {
                            C.STEREO_MODE_TOP_BOTTOM -> "3D top/bottom reported by track"
                            C.STEREO_MODE_LEFT_RIGHT -> "3D left/right reported by track"
                            C.STEREO_MODE_INTERLEAVED_LEFT_PRIMARY -> "3D interleaved left-first reported by track"
                            C.STEREO_MODE_INTERLEAVED_RIGHT_PRIMARY -> "3D interleaved right-first reported by track"
                            else -> null
                        }
                        listOfNotNull(if (dolbyVision) "Dolby Vision reported by track" else null, hdrLabel?.let { "$it reported by track" }, stereo3D).joinToString(" · ")
                    }.orEmpty()
                    val measuredAudio = selectedAudio?.let { format ->
                        val channels = when (format.channelCount) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; in 3..5 -> "${format.channelCount}ch"; else -> null }
                        val language = format.language?.takeUnless { it.equals("und", true) }
                        val atmos = format.codecs?.contains("joc", ignoreCase = true) == true || format.sampleMimeType == "audio/eac3-joc"
                        listOfNotNull(language, channels, format.codecs?.takeIf { it.isNotBlank() }, if (atmos) "Atmos reported by track" else null).joinToString(" ").ifBlank { "Audio track details not reported" }
                    } ?: "Audio track not available"
                    val detailLine = listOfNotNull(year, measuredResolution, measuredVideoAttributes.takeIf { it.isNotBlank() }, measuredAudio).joinToString(" · ")
                    Text(detailLine, color = Color.White.copy(alpha = .78f), fontSize = 9.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    overview?.takeIf(String::isNotBlank)?.let {
                        Text(it, color = Color.White.copy(alpha = .68f), fontSize = 9.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
        }
        if (controls) {
            Column(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color(0xE6000000), Color(0x25000000), Color.Transparent, Color(0xC9000000)),
                    ),
                ).padding(horizontal = if (compact) 12.dp else 36.dp, vertical = if (compact) 10.dp else 20.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayerIconControl(Icons.Filled.ArrowBack, "BACK", onClose, onFocused = { playerControlFocused = it })
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (audioUrl != null) "COMBINED PLAYBACK" else "NOW PLAYING", color = PlayerRed, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(title, color = Color.White, fontSize = if (compact) 17.sp else 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (savedPosition > 10_000L && position < 5_000L) {
                            Text("Resume from ${timeText(savedPosition)}", color = Color.White.copy(alpha = .72f), fontSize = 11.sp)
                        }
                    }
                    PlayerIconControl(
                        Icons.Filled.Info, "INFO",
                        onClick = { panelReturnRequester = infoFocusRequester; panel = "info" },
                        onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(infoFocusRequester),
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerIconControl(
                        Icons.Filled.Replay10, "−10 SEC", enabled = seekable,
                        onClick = { seekMessage = if (seekBy(player, -10_000L)) null else "This source does not support seeking." },
                        onFocused = { playerControlFocused = it },
                    )
                    Spacer(Modifier.width(if (compact) 26.dp else 40.dp))
                    PlayerIconControl(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (isPlaying) "PAUSE" else "PLAY", prominent = true,
                        onClick = { if (player.isPlaying) player.pause() else { error = null; player.play() } },
                        onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(playFocusRequester),
                    )
                    Spacer(Modifier.width(if (compact) 26.dp else 40.dp))
                    PlayerIconControl(
                        Icons.Filled.Forward30, "+30 SEC", enabled = seekable,
                        onClick = { seekMessage = if (seekBy(player, 30_000L)) null else "This source does not support seeking." },
                        onFocused = { playerControlFocused = it },
                    )
                    if (activeIntro != null) {
                        Spacer(Modifier.width(if (compact) 18.dp else 28.dp))
                        PlayerIconControl(
                            Icons.Filled.SkipNext, "SKIP INTRO", enabled = seekable,
                            onClick = { if (seekable) player.seekTo(activeIntro.endMs) },
                            onFocused = { playerControlFocused = it },
                        )
                    }
                }

                Column(Modifier.fillMaxWidth()) {
                    error?.let { err ->
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(10.dp))
                                .background(Color(0xCC5B1518)).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(err, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            PlayerIconControl(Icons.Filled.Refresh, "RETRY", onClick = { error = null; player.prepare(); player.playWhenReady = true }, onFocused = { playerControlFocused = it })
                            PlayerIconControl(Icons.Filled.Refresh, "REFRESH SOURCES", onClick = onRefreshSources, onFocused = { playerControlFocused = it })
                        }
                    }
                    seekMessage?.let { Text(it, color = PlayerGold, fontSize = 11.sp, modifier = Modifier.padding(bottom = 5.dp)) }
                    Slider(
                        value = (if (scrubbing) scrubMs else position).toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
                        onValueChange = { scrubMs = it.toLong(); scrubbing = true },
                        onValueChangeFinished = { if (seekable && duration > 0) player.seekTo(scrubMs.coerceIn(0L, duration)); scrubbing = false },
                        enabled = seekable && duration > 0,
                        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = PlayerRed,
                            inactiveTrackColor = Color.White.copy(alpha = .32f),
                            activeTickColor = PlayerRed,
                            inactiveTickColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().height(42.dp).onFocusChanged { playerControlFocused = it.isFocused },
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(timeText(if (scrubbing) scrubMs else position), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text(if (duration > 0) timeText(duration) + if (seekable) "" else " · NOT SEEKABLE" else "LIVE / UNKNOWN", color = Color.White.copy(alpha = .78f), fontSize = 11.sp)
                    }
                    Row(
                        Modifier.fillMaxWidth().focusGroup().horizontalScroll(rememberScrollState()).padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        PlayerIconControl(
                            Icons.Filled.GraphicEq, "AUDIO",
                            onClick = { panelReturnRequester = audioFocusRequester; panel = "audio" },
                            onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(audioFocusRequester),
                        )
                        PlayerIconControl(
                            Icons.Filled.Brightness6, "PICTURE",
                            onClick = { panelReturnRequester = pictureFocusRequester; panel = "picture" },
                            onFocused = { playerControlFocused = it },
                            modifier = Modifier.focusRequester(pictureFocusRequester),
                        )
                        PlayerIconControl(
                            Icons.Filled.ClosedCaption, "SUBTITLES",
                            onClick = { panelReturnRequester = subtitleFocusRequester; panel = "text" },
                            onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(subtitleFocusRequester),
                        )
                        if (!seekable && audioUrl == null && currentStream?.playableUrl != null) {
                            PlayerIconControl(
                                Icons.Filled.Download, "MAKE SEEKABLE",
                                onClick = { player.pause(); onMakeSeekable(currentStream) },
                                onFocused = { playerControlFocused = it },
                            )
                        }
                        PlayerIconControl(
                            Icons.Filled.SwapHoriz, "STREAM",
                            onClick = { panelReturnRequester = streamFocusRequester; panel = "streams" },
                            onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(streamFocusRequester),
                        )
                        PlayerIconControl(
                            Icons.Filled.Sync, "SYNC ${delayText(delayUs.get())}",
                            onClick = { panelReturnRequester = syncFocusRequester; panel = "sync" },
                            onFocused = { playerControlFocused = it }, modifier = Modifier.focusRequester(syncFocusRequester),
                        )
                        PlayerIconControl(Icons.Filled.Speed, "${speed}×", onFocused = { playerControlFocused = it }, onClick = {
                            val rates = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
                            speed = rates[(rates.indexOf(speed).coerceAtLeast(0) + 1) % rates.size]
                            prefs.edit().putFloat("speed_$playbackKey", speed).apply()
                            player.setPlaybackSpeed(speed)
                        })
                        PlayerIconControl(Icons.Filled.AspectRatio, aspects[aspect].second, onFocused = { playerControlFocused = it }, onClick = {
                            aspect = (aspect + 1) % aspects.size
                            prefs.edit().putInt("aspect_$playbackKey", aspect).apply()
                        })
                        if (isSeries) PlayerIconControl(Icons.Filled.SkipNext, "NEXT EPISODE", onClick = onNextEpisode, onFocused = { playerControlFocused = it })
                    }
                }
            }
        }
        panel?.let { selectedPanel ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .56f)))
            PlayerOptionsPanel(
                panel = selectedPanel, tracks = tracks, player = player, prefs = prefs, delayUs = delayUs,
                playbackKey = playbackKey, streamChoices = streamChoices, currentSourceKey = currentStream?.sourceKey,
                currentAudioStream = audioStream, sourceTrackScans = sourceTrackScans, failedSourceKeys = failedSourceKeys, onSelectStream = onSelectStream,
                brightness = playbackBrightness, onBrightnessChange = ::setPlaybackBrightness,
                onResetBrightness = ::resetPlaybackBrightness,
                onCombineStreams = { videoChoice, audioChoice -> onCombineStreams(videoChoice, audioChoice, player.currentPosition.coerceAtLeast(0L)); panel = null },
                onPlayBest = { onPlayBest(); panel = null },
                onClose = { panel = null }, panelFocusRequester = panelFocusRequester,
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(if (compact) .92f else .60f),
            )
        }
    }
}

@Composable
private fun PlayerIconControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    prominent: Boolean = false,
    enabled: Boolean = true,
    onFocused: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.06f else 1f, animationSpec = tween(120), label = "player-control-focus")
    val shape = if (prominent) CircleShape else RoundedCornerShape(14.dp)
    Column(
        modifier.width(if (prominent) 72.dp else 70.dp).height(if (prominent) 72.dp else 60.dp)
            .graphicsLayer(scaleX = scale, scaleY = scale)
            .onFocusChanged { focused = it.isFocused; onFocused(it.isFocused) }
            .clip(shape)
            .background(Color.Transparent)
            .border(if (focused) 2.dp else 0.dp, if (focused) PlayerRed else Color.Transparent, shape)
            .clickable(enabled = enabled, onClick = onClick).focusable(enabled = enabled)
            .padding(horizontal = 4.dp, vertical = if (prominent) 8.dp else 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = when { !enabled -> Color.White.copy(alpha = .35f); prominent -> PlayerRed; else -> Color.White },
            modifier = Modifier.size(if (prominent) 38.dp else 24.dp),
        )
        Text(
            text = label,
            color = if (enabled) Color.White else Color.White.copy(alpha = .35f),
            fontSize = if (prominent) 10.sp else 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlayerOptionsPanel(
    panel: String, tracks: Tracks, player: ExoPlayer, prefs: SharedPreferences, delayUs: AtomicLong,
    playbackKey: String, streamChoices: List<StreamChoice>, currentSourceKey: String?, currentAudioStream: StreamChoice?,
    sourceTrackScans: Map<String, SourceTrackScan>, failedSourceKeys: Set<String>, brightness: Float, onBrightnessChange: (Float) -> Unit, onResetBrightness: () -> Unit,
    onSelectStream: (StreamChoice, resumePositionMs: Long) -> Unit,
    onCombineStreams: (video: StreamChoice, audio: StreamChoice) -> Unit,
    onPlayBest: () -> Unit,
    onClose: () -> Unit, panelFocusRequester: FocusRequester, modifier: Modifier,
) {
    val type = when (panel) { "audio" -> C.TRACK_TYPE_AUDIO; "text" -> C.TRACK_TYPE_TEXT; else -> C.TRACK_TYPE_UNKNOWN }
    val options = if (type == C.TRACK_TYPE_UNKNOWN) emptyList() else trackOptions(tracks, type)
    val panelMaxHeight = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(220).dp
    Column(modifier.heightIn(max = panelMaxHeight).focusGroup().background(PlayerPanel, RoundedCornerShape(18.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(when (panel) { "audio" -> "AUDIO & LANGUAGE"; "text" -> "SUBTITLES"; "streams" -> "CHANGE STREAM"; "sync" -> "SUBTITLE SYNC"; "picture" -> "PICTURE"; else -> "PLAYBACK DETAILS" }, color = PlayerRed, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f)); PlayerIconControl(
                Icons.Filled.Close, "CLOSE", onClick = onClose,
                modifier = Modifier.focusRequester(panelFocusRequester),
            )
        }
        Spacer(Modifier.height(8.dp))
        when (panel) {
            "picture" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (brightness < 0f) "DEVICE DEFAULT" else "${(brightness * 100f).toInt()}%",
                    color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                )
                Slider(
                    value = if (brightness < 0f) 0.7f else brightness.coerceIn(0.1f, 1f),
                    onValueChange = onBrightnessChange,
                    valueRange = 0.1f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = PlayerRed,
                        inactiveTrackColor = Color.White.copy(alpha = .32f),
                    ),
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                )
                Text(
                    "Raises or lowers display brightness only while the player is open. Your device brightness is restored when playback closes.",
                    color = Color.White.copy(alpha = .72f), fontSize = 10.sp, lineHeight = 14.sp,
                )
                TrackOptionRow("USE DEVICE BRIGHTNESS", brightness < 0f, onClick = onResetBrightness)
            }
            "audio", "text" -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (panel == "audio") Text("Hindi is preferred when present; choose an available English/original track below. Atmos depends on the actual track and device output support.", color = Color.White.copy(alpha = .72f), fontSize = 10.sp, lineHeight = 14.sp)
                if (panel == "text") TrackOptionRow("Off", false) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
                    prefs.edit().remove("subtitle_language").putBoolean("subtitle_disabled", true).apply()
                }
                if (options.isEmpty()) Text("No tracks reported by the player yet.", color = Color.White, fontSize = 11.sp)
                options.forEach { option ->
                    TrackOptionRow("${if (option.selected) "✓ " else ""}${option.label}${if (option.supported) "" else " · unsupported"}", option.selected, option.supported) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(type, false).clearOverridesOfType(type)
                            .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.index)).build()
                        option.format.language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }?.let { lang ->
                            val key = if (type == C.TRACK_TYPE_AUDIO) "audio_language" else "subtitle_language"
                            prefs.edit().putString(key, lang).apply()
                            if (type == C.TRACK_TYPE_TEXT) prefs.edit().putBoolean("subtitle_disabled", false).apply()
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .apply { if (type == C.TRACK_TYPE_AUDIO) setPreferredAudioLanguage(lang) else setPreferredTextLanguage(lang) }.build()
                        }
                    }
                }
            }
            "streams" -> PlayerStreamSelector(
                streams = streamChoices,
                currentSourceKey = currentSourceKey,
                currentAudioStream = currentAudioStream,
                unavailableSourceKeys = failedSourceKeys,
                sourceTrackScans = sourceTrackScans,
                onSelect = { choice ->
                    onSelectStream(choice, player.currentPosition.coerceAtLeast(0L))
                    onClose()
                },
                onCombine = onCombineStreams,
                onPlayBest = onPlayBest,
                modifier = Modifier.fillMaxWidth(),
            )
            "sync" -> {
                Text("Positive values delay subtitles; negative values show them earlier. Applies to embedded and external text tracks.", color = Color.White.copy(alpha = .8f), fontSize = 11.sp, lineHeight = 16.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionChip("−0.5s", onClick = { changeDelay(-500, delayUs, prefs, playbackKey) })
                    ActionChip("RESET", onClick = { delayUs.set(0); prefs.edit().putLong("subtitle_delay_$playbackKey", 0).apply() })
                    ActionChip("+0.5s", onClick = { changeDelay(500, delayUs, prefs, playbackKey) })
                    Text(delayText(delayUs.get()), color = Color.White, fontSize = 13.sp)
                }
            }
            else -> {
                val all = trackOptions(tracks, C.TRACK_TYPE_VIDEO) + trackOptions(tracks, C.TRACK_TYPE_AUDIO) + trackOptions(tracks, C.TRACK_TYPE_TEXT)
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Media3-parsed track data; provider labels and filenames are not treated as verified capabilities.", color = Color.White.copy(alpha = .75f), fontSize = 10.sp, lineHeight = 14.sp)
                    val container = all.mapNotNull { it.format.containerMimeType }.distinct().joinToString().ifBlank { "Not reported" }
                    Text("Container reported: $container", color = Color.White, fontSize = 11.sp)
                    all.forEach { option ->
                        Text("${trackType(option.type)} · ${option.label} · ${if (option.selected) "selected" else if (option.supported) "supported" else "unsupported by device"}", color = Color.White, fontSize = 10.sp)
                        Text(formatInfo(option.format), color = Color.White.copy(alpha = .75f), fontSize = 10.sp, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
                    }
                    Text("Atmos is not claimed unless the pipeline reports it explicitly.", color = Color.White.copy(alpha = .65f), fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun TrackOptionRow(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
        .background(if (selected) PlayerRed.copy(alpha = .28f) else if (focused) Color.White.copy(alpha = .12f) else Color.Transparent, shape)
        .border(if (focused) 2.dp else 1.dp, if (focused) PlayerRed else Color.Transparent, shape)
        .clickable(enabled = enabled, onClick = onClick).focusable(enabled = enabled)
        .padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (enabled) Color.White else Color.White.copy(alpha = .45f), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun audioFormatRank(format: Format): Int = when {
    format.sampleMimeType == "audio/eac3-joc" || format.codecs?.contains("joc", ignoreCase = true) == true -> 5
    format.channelCount >= 8 -> 4
    format.channelCount >= 6 -> 3
    format.channelCount >= 2 -> 2
    else -> 0
}

private fun normalizeAudioLanguageTag(language: String?): String {
    val tag = language?.trim()?.lowercase()?.replace('_', '-')?.substringBefore('-').orEmpty()
    return when (tag) {
        "hi", "hin", "hindi" -> "hi"
        "en", "eng", "english" -> "en"
        else -> tag
    }
}

private fun audioLanguagePreferenceOrder(preferred: String?): Array<String> = when (normalizeAudioLanguageTag(preferred)) {
    "hi" -> arrayOf("hi", "hin", "en", "eng")
    "en" -> arrayOf("en", "eng", "hi", "hin")
    else -> preferred?.takeIf(String::isNotBlank)?.let { arrayOf(it, "hi", "hin", "en", "eng") }
        ?: arrayOf("hi", "hin", "en", "eng")
}

private data class TrackOption(val group: Tracks.Group, val index: Int, val type: Int, val format: Format, val selected: Boolean, val supported: Boolean, val label: String)

private fun trackOptions(tracks: Tracks, type: Int): List<TrackOption> = tracks.groups.filter { it.type == type }.flatMap { group ->
    (0 until group.length).map { index ->
        val format = group.getTrackFormat(index)
        TrackOption(group, index, type, format, group.isTrackSelected(index), group.isTrackSupported(index),
            listOfNotNull(format.label, format.language?.takeIf(String::isNotBlank), format.sampleMimeType, format.codecs).distinct().joinToString(" · ").ifBlank { "Track ${index + 1}" })
    }
}

private fun playerErrorMessage(exception: PlaybackException): String = when (exception.errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Could not reach this stream server. Check the connection or choose another source."
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The stream server rejected the request or this link has expired. Try another source."
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> "The provider returned a webpage instead of media. Try another source."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "This source uses a media format the player cannot read. Choose another source."
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED -> "This device could not decode this stream's audio or video. Try another source."
    else -> "Playback failed (${exception.errorCodeName}). Retry or choose another source."
}

private fun seekBy(player: ExoPlayer, deltaMs: Long): Boolean {
    if (!player.isCurrentMediaItemSeekable) return false
    val durationMs = player.duration.takeIf { it > 0 && it != C.TIME_UNSET }
    val target = (player.currentPosition.coerceAtLeast(0L) + deltaMs).coerceAtLeast(0L)
    player.seekTo(durationMs?.let { target.coerceAtMost(it) } ?: target)
    return true
}

private fun formatInfo(format: Format): String {
    val resolution = if (format.height > 0) "${format.width.takeIf { it > 0 }?.let { "${it}×" }.orEmpty()}${format.height}p" else null
    val hdr = when (format.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR transfer PQ/ST2084"
        C.COLOR_TRANSFER_HLG -> "HDR transfer HLG"
        else -> null
    }
    val audio = if (format.channelCount > 0) {
        val layout = when (format.channelCount) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${format.channelCount} channels" }
        listOfNotNull(layout, format.sampleRate.takeIf { it > 0 }?.let { "$it Hz" }).joinToString(" · ")
    } else null
    val atmos = if (format.codecs?.contains("joc", ignoreCase = true) == true ||
        format.codecs?.contains("atmos", ignoreCase = true) == true || format.sampleMimeType == "audio/eac3-joc"
    ) "Atmos explicitly reported" else null
    return listOfNotNull(resolution, hdr, audio, atmos, format.sampleMimeType?.let { "sample $it" }, format.codecs?.let { "codec $it" }, format.containerMimeType?.let { "container $it" }, format.averageBitrate.takeIf { it > 0 }?.let { "${it / 1000} kb/s" }).joinToString(" · ").ifBlank { "No detailed format information reported" }
}

private fun trackType(type: Int) = when (type) { C.TRACK_TYPE_VIDEO -> "VIDEO"; C.TRACK_TYPE_AUDIO -> "AUDIO"; C.TRACK_TYPE_TEXT -> "SUBTITLE"; else -> "TRACK" }
private fun changeDelay(deltaMs: Long, offsetUs: AtomicLong, prefs: SharedPreferences, key: String) {
    val value = (offsetUs.get() + deltaMs * 1000L).coerceIn(-30_000_000L, 30_000_000L)
    offsetUs.set(value); prefs.edit().putLong("subtitle_delay_$key", value).apply()
}
private fun delayText(us: Long) = "${if (us > 0) "+" else ""}${"%.1f".format(us / 1_000_000.0)}s"
private fun timeText(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L; val hours = total / 3600; val mins = total % 3600 / 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, mins, total % 60) else "%02d:%02d".format(mins, total % 60)
}
private fun hashKey(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
private tailrec fun Context.findActivity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.findActivity(); else -> null }
