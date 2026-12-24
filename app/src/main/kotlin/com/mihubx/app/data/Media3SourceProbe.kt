@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.mihubx.app.data

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Opens a direct URL muted, decodes its first video frame to an off-screen surface, and reads
 * Media3's output dimensions plus the source's supported audio tracks. It is bounded and released
 * immediately; URLs that cannot produce an actual video frame stay unverified fallbacks.
 */
internal suspend fun probeDirectSource(
    context: Context,
    choice: StreamChoice,
    timeoutMs: Long = 4_500L,
): SourceTrackScan? {
    val uri = choice.playableUrl ?: return null
    return withTimeoutOrNull(timeoutMs) {
        val appContext = context.applicationContext
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(appContext)
                .setMediaSourceFactory(createMediaSourceFactory(appContext, choice, probe = true))
                .build().apply { volume = 0f }
        }
        var texture: SurfaceTexture? = null
        var outputSurface: Surface? = null
        try {
            withContext(Dispatchers.Main.immediate) {
                texture = SurfaceTexture(0).apply { setDefaultBufferSize(16, 16) }
                outputSurface = Surface(checkNotNull(texture))
                player.setVideoSurface(outputSurface)
                suspendCancellableCoroutine { continuation ->
                    val handler = Handler(Looper.getMainLooper())
                    var metadataFallback: Runnable? = null
                    fun finish(scan: SourceTrackScan?) {
                        if (!continuation.isActive) return
                        metadataFallback?.let(handler::removeCallbacks)
                        continuation.resume(scan)
                    }
                    fun inspectReadyTracks() {
                        if (!continuation.isActive || player.playbackState != Player.STATE_READY) return
                        val scan = scanTracks(player.currentTracks)
                        if (scan == null) return
                        if (!scan.hasVideoTrack && scan.audioTracks.isNotEmpty()) {
                            finish(scan)
                        } else if (scan.hasVideoTrack && metadataFallback == null) {
                            // Give the decoder a short head start. If the source only exposes
                            // track metadata, retain it explicitly as NOT decoded, never as a measured size.
                            metadataFallback = Runnable { finish(scan) }.also { handler.postDelayed(it, 2_000L) }
                        }
                    }
                    var maximumTrackRequested = false
                    val listener = object : Player.Listener {
                        override fun onTracksChanged(tracks: Tracks) {
                            val supportedVideo = tracks.groups.asSequence()
                                .filter { it.type == C.TRACK_TYPE_VIDEO }
                                .flatMap { group -> (0 until group.length).asSequence().filter(group::isTrackSupported).map { group to it } }
                                .maxByOrNull { (group, index) ->
                                    val format = group.getTrackFormat(index)
                                    format.width.toLong() * format.height.toLong()
                                }
                            if (supportedVideo != null && !maximumTrackRequested && !supportedVideo.first.isTrackSelected(supportedVideo.second)) {
                                maximumTrackRequested = true
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                    .setOverrideForType(TrackSelectionOverride(supportedVideo.first.mediaTrackGroup, supportedVideo.second))
                                    .build()
                            }
                            inspectReadyTracks()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) = inspectReadyTracks()
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            finish(scanTracks(player.currentTracks))
                        }
                    }
                    val analytics = object : AnalyticsListener {
                        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                            if (!continuation.isActive) return
                            val size = player.videoSize
                            if (size.width > 0 && size.height > 0) {
                                finish(scanTracks(player.currentTracks, size.width, size.height))
                            }
                        }
                    }
                    player.addListener(listener)
                    player.addAnalyticsListener(analytics)
                    player.setMediaItem(MediaItem.fromUri(uri))
                    player.prepare()
                    player.playWhenReady = true
                }
            }
        } finally {
            withContext(Dispatchers.Main.immediate) {
                player.release()
                outputSurface?.release()
                texture?.release()
            }
        }
    }
}

private fun scanTracks(tracks: Tracks, decodedWidth: Int = 0, decodedHeight: Int = 0): SourceTrackScan? {
    val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    val videoTrackPresent = videoGroups.any { it.length > 0 }
    val reportedVideos = videoGroups.flatMap { group -> (0 until group.length).map(group::getTrackFormat) }
    val videos = videoGroups.asSequence()
        .flatMap { group ->
            (0 until group.length).asSequence()
                .filter(group::isTrackSupported)
                .map(group::getTrackFormat)
        }
        .toList()
    val audios = tracks.groups.asSequence()
        .filter { it.type == C.TRACK_TYPE_AUDIO }
        .flatMap { group ->
            (0 until group.length).asSequence()
                .filter(group::isTrackSupported)
                .map(group::getTrackFormat)
        }
        .toList()
    if (videoTrackPresent.not() && audios.isEmpty() && decodedHeight <= 0) return null

    val bestVideo = (videos.ifEmpty { reportedVideos }).maxWithOrNull(
        compareBy<Format> { it.width.toLong() * it.height.toLong() }
            .thenBy { it.height }
            .thenBy { it.averageBitrate },
    )
    val audioTracks = audios.map { format ->
        val codec = format.codecs?.takeIf(String::isNotBlank)
            ?: format.sampleMimeType?.substringAfter('/')?.takeIf(String::isNotBlank)
        MeasuredAudioTrack(
            language = format.language?.takeUnless { it.equals("und", true) },
            channelCount = format.channelCount.coerceAtLeast(0),
            codec = codec,
            atmos = format.codecs?.contains("joc", ignoreCase = true) == true || format.sampleMimeType == "audio/eac3-joc",
        )
    }.distinctBy { "${it.language}|${it.channelCount}|${it.codec}|${it.atmos}" }
        .sortedWith(compareByDescending<MeasuredAudioTrack> { it.atmos }.thenByDescending { it.channelCount })

    val codec = bestVideo?.codecs?.takeIf(String::isNotBlank)
        ?: bestVideo?.sampleMimeType?.substringAfter('/')?.takeIf(String::isNotBlank)
    val transfer = when (bestVideo?.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10 / PQ"
        C.COLOR_TRANSFER_HLG -> "HLG HDR"
        else -> null
    }
    val videoCodecs = bestVideo?.codecs.orEmpty()
    val dolbyVision = videoCodecs.contains("dvhe", true) || videoCodecs.contains("dvh1", true) ||
        bestVideo?.sampleMimeType?.contains("dolby-vision", true) == true
    return SourceTrackScan(
        hasVideoTrack = videoTrackPresent || decodedHeight > 0,
        videoDecoded = decodedWidth > 0 && decodedHeight > 0,
        width = if (decodedWidth > 0) decodedWidth else bestVideo?.width?.coerceAtLeast(0) ?: 0,
        height = if (decodedHeight > 0) decodedHeight else bestVideo?.height?.coerceAtLeast(0) ?: 0,
        videoCodec = codec,
        hdr = transfer,
        dolbyVision = dolbyVision,
        stereo3D = when (bestVideo?.stereoMode) {
            C.STEREO_MODE_TOP_BOTTOM -> "Top/bottom"
            C.STEREO_MODE_LEFT_RIGHT -> "Left/right"
            C.STEREO_MODE_INTERLEAVED_LEFT_PRIMARY -> "Interleaved (left-first)"
            C.STEREO_MODE_INTERLEAVED_RIGHT_PRIMARY -> "Interleaved (right-first)"
            else -> null
        },
        audioTracks = audioTracks,
    )
}
