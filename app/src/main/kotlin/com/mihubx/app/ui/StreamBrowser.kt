package com.mihubx.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.SourceTrackScan
import com.mihubx.app.data.MeasuredAudioTrack
import com.mihubx.protocol.VideoResolution

private val BrowserPanel = Color(0xFF151B24)
private val BrowserRaised = Color(0xFF202835)
private val BrowserLine = Color(0xFF303B4A)
private val BrowserPaper = Color(0xFFF2EEE7)
private val BrowserMuted = Color(0xFF9AA5B3)
private val BrowserGold = Color(0xFFC89B5D)

/** Filter-first, human-readable source picker shared by the details screen and player. */
@Composable
fun StreamBrowser(
    streams: List<StreamChoice>,
    currentSourceKey: String?,
    failedSourceKeys: Set<String>,
    failureReasons: Map<String, String> = emptyMap(),
    sourceTrackScans: Map<String, SourceTrackScan> = emptyMap(),
    sourceScanStatus: String? = null,
    onSelect: (StreamChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listKey = remember(streams, sourceTrackScans) { streams.map(StreamChoice::sourceKey).joinToString("|") + "|scan:${sourceTrackScans.hashCode()}" }
    var qualityFilter by remember(listKey) { mutableStateOf("All qualities") }
    var languageFilter by remember(listKey) { mutableStateOf("All languages") }
    var showFailed by remember(listKey) { mutableStateOf(false) }

    val playable = streams.filter(StreamChoice::isPlayable)
    val qualityFor: (StreamChoice) -> String = { choice -> sourceQuality(choice, sourceTrackScans[choice.sourceKey]) }
    val qualities = playable.map(qualityFor).distinct().sortedBy(::qualityOrder)
    val languages = playable.flatMap { choice -> sourceLanguages(choice, sourceTrackScans[choice.sourceKey]) }.distinct().sortedBy(::languageOrder)
    val matching = playable.filter { choice ->
        (qualityFilter == "All qualities" || qualityFor(choice) == qualityFilter) &&
            (languageFilter == "All languages" || languageFilter in sourceLanguages(choice, sourceTrackScans[choice.sourceKey])) &&
            (showFailed || choice.sourceKey !in failedSourceKeys)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(
            "QUALITY SCANS CHECK ONLY UNLISTED, 4K+, AND 1080P DIRECT SOURCES. PROVIDER LABELS ARE CLAIMS UNTIL VERIFIED; TORRENTS AND EMBED PLAYERS ARE NOT MEDIA3-PREFLIGHTED.",
            color = BrowserMuted,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            letterSpacing = .5.sp,
        )
        Text("“Resolution not reported” means the provider omitted quality metadata; it does not mean the source is low quality.", color = BrowserMuted, fontSize = 10.sp)
        sourceScanStatus?.let { status -> Text(status, color = BrowserGold, fontSize = 10.sp) }
        FilterLine("QUALITY", listOf("All qualities") + qualities, qualityFilter) { qualityFilter = it }
        FilterLine("AUDIO", listOf("All languages") + languages, languageFilter) { languageFilter = it }
        if (failedSourceKeys.isNotEmpty()) {
            FilterChip(
                label = if (showFailed) "Hide failed (${failedSourceKeys.size})" else "Show failed (${failedSourceKeys.size})",
                selected = showFailed,
                onClick = { showFailed = !showFailed },
            )
        }
        Text(
            "${matching.size} source${if (matching.size == 1) "" else "s"} shown · earlier playback failures are hidden by default",
            color = BrowserMuted,
            fontSize = 10.sp,
        )
        if (matching.isEmpty()) {
            Text("No sources match these filters. Choose All or refresh the source list.", color = BrowserMuted, fontSize = 12.sp)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                matching.forEach { choice ->
                    StreamSourceCard(
                        choice = choice,
                        selected = choice.sourceKey == currentSourceKey,
                        failed = choice.sourceKey in failedSourceKeys,
                        failureReason = failureReasons[choice.sourceKey],
                        measured = sourceTrackScans[choice.sourceKey],
                        onClick = { onSelect(choice) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterLine(
    label: String,
    choices: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = BrowserMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.width(54.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { choice ->
                FilterChip(choice, selected == choice) { onSelect(choice) }
            }
        }
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember(label) { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    Text(
        label,
        color = if (selected || focused) BrowserPaper else BrowserMuted,
        fontSize = 10.sp,
        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier.onFocusChanged { focused = it.isFocused }
            .background(if (selected) BrowserGold.copy(alpha = .28f) else if (focused) BrowserRaised else Color.Transparent, shape)
            .border(if (focused) 1.dp else .5.dp, if (focused) BrowserGold else BrowserLine, shape)
            .clickable(onClick = onClick).focusable()
            .padding(horizontal = 10.dp, vertical = 7.dp),
    )
}

@Composable
private fun StreamSourceCard(choice: StreamChoice, selected: Boolean, failed: Boolean, failureReason: String?, measured: SourceTrackScan?, onClick: () -> Unit) {
    var focused by remember(choice.sourceKey) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(if (selected) BrowserGold.copy(alpha = .13f) else BrowserPanel, shape)
            .border(if (focused || selected) 1.5.dp else 1.dp, if (focused || selected) BrowserGold else BrowserLine, shape)
            .clickable(onClick = onClick).focusable()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                sourceQuality(choice, measured),
                color = BrowserPaper,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) Badge("PLAYING", BrowserGold)
            else if (failed) Badge("FAILED", Color(0xFFE68A78))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (measured == null) {
                Badge("ADVERTISED · UNVERIFIED", BrowserRaised)
                sourceLanguages(choice).forEach { language -> Badge(language, BrowserRaised) }
                Badge(sourceAudio(choice), BrowserRaised)
                sourceHdr(choice)?.let { Badge(it, BrowserRaised) }
                source3D(choice)?.let { Badge("$it · UNVERIFIED", BrowserRaised) }
                sourceCodec(choice)?.let { Badge(it, BrowserRaised) }
                if (choice.advisoryRank.resolution == 0 || choice.advisoryRank.language == 0 || choice.advisoryRank.audio == 0) {
                    Badge("DETAILS NOT PROVIDED", BrowserRaised)
                }
            } else {
                Badge(if (measured.videoDecoded) "VIDEO FRAME DECODED · AUDIO TRACKS REPORTED" else "MEDIA3 TRACK REPORT · NOT DECODED", BrowserRaised)
                measured.seekable?.let { Badge(if (it) "MEDIA3 REPORTS SEEKABLE" else "MEDIA3 REPORTS NOT SEEKABLE", BrowserRaised) }
                if (measured.hasVideoTrack) {
                    val reportedDimensions = if (measured.height > 0) "${measured.width.takeIf { it > 0 }?.let { "${it}×" }.orEmpty()}${measured.height}p" else "VIDEO · RESOLUTION UNKNOWN"
                    Badge(if (measured.videoDecoded) "Decoded $reportedDimensions" else "Track reports $reportedDimensions", BrowserRaised)
                    if (measured.videoDecoded && measured.trackHeight > measured.height) {
                        val trackDimensions = if (measured.trackWidth > 0) "${measured.trackWidth}×${measured.trackHeight}" else "${measured.trackHeight}p"
                        Badge("Track reports up to ${resolutionLabel(measured.trackWidth, measured.trackHeight)} · $trackDimensions", BrowserRaised)
                    }
                    measured.hdr?.let { Badge("Track reports $it", BrowserRaised) }
                    if (measured.dolbyVision) Badge("Dolby Vision · track codec", BrowserRaised)
                    measured.stereo3D?.let { Badge("3D $it · stereo mode reported", BrowserRaised) }
                    measured.videoCodec?.let { Badge("Track codec · $it", BrowserRaised) }
                    if (measured.stereo3D == null) source3D(choice)?.let { Badge("3D label advertised · not verified", BrowserRaised) }
                } else Badge("NO VIDEO TRACK REPORTED", BrowserRaised)
                measured.audioTracks.take(3).forEach { audio ->
                    val label = listOfNotNull(audio.language, audio.channelCount.takeIf { it > 0 }?.let { "${it}ch" }, audio.codec, if (audio.atmos) "Atmos" else null).joinToString(" · ")
                    if (label.isNotBlank()) Badge(label, BrowserRaised)
                }
                if (measured.audioTracks.isEmpty()) Badge("NO AUDIO TRACK REPORTED", BrowserRaised)
            }
            Badge(if (choice.torrentPlayable) "P2P · CHECKED ON PLAY" else "URL REACHABLE", BrowserRaised)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(choice.providerName, color = BrowserMuted, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (failed) Text("${failureReason?.let { "Failed: $it · " }.orEmpty()}Tap to retry", color = Color(0xFFE6B4A8), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            else if (selected) Text("Active source", color = BrowserGold, fontSize = 9.sp)
            else Text("Tap to play", color = BrowserMuted, fontSize = 9.sp)
        }
    }
}

@Composable
private fun Badge(text: String, background: Color) {
    Text(
        text,
        color = BrowserPaper.copy(alpha = .92f),
        fontSize = 8.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = .3.sp,
        maxLines = 1,
        modifier = Modifier.background(background, RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 4.dp),
    )
}

private fun resolutionLabel(width: Int, height: Int): String = VideoResolution.classify(width, height).label

internal fun sourceQuality(choice: StreamChoice, measured: SourceTrackScan? = null): String {
    if (measured != null) {
        if (!measured.hasVideoTrack) return "No video track · Media3 scan"
        val trackHeight = measured.trackHeight.takeIf { it > 0 } ?: measured.height
        val trackWidth = measured.trackWidth.takeIf { it > 0 } ?: measured.width
        val trackTier = resolutionLabel(trackWidth, trackHeight)
        val trackDimensions = if (trackWidth > 0 && trackHeight > 0) "${trackWidth}×$trackHeight" else "${trackHeight}p"
        if (!measured.videoDecoded) {
            return if (trackHeight > 0) "Track reports $trackTier · $trackDimensions · not decoded" else "Video track reported · not decoded"
        }
        val decodedHeight = measured.height
        if (decodedHeight <= 0) return "Decoded video · resolution not reported"
        val decodedTier = resolutionLabel(measured.width, decodedHeight)
        val decodedDimensions = if (measured.width > 0) "${measured.width}×$decodedHeight" else "${decodedHeight}p"
        val trackPixels = trackWidth.toLong() * trackHeight
        val decodedPixels = measured.width.toLong() * decodedHeight
        val trackTierRank = VideoResolution.classify(trackWidth, trackHeight).rank
        val decodedTierRank = VideoResolution.classify(measured.width, decodedHeight).rank
        return if (trackTierRank > decodedTierRank || trackPixels > decodedPixels) {
            "Track reports up to $trackTier · frame decoded $decodedDimensions"
        } else {
            "Decoded $decodedTier · $decodedDimensions"
        }
    }
    return when (choice.advisoryRank.resolution) {
        6 -> "Advertised 4K or higher · unverified"
        5 -> "Advertised 1440p QHD · unverified"
        4 -> "Advertised 1080p Full HD · unverified"
        3 -> "Advertised 720p HD · unverified"
        2 -> "Advertised SD · unverified"
        else -> "Provider did not report resolution · not measured"
    }
}

internal fun sourceLanguages(choice: StreamChoice, measured: SourceTrackScan? = null): List<String> {
    val trackLanguages = measured?.audioTracks.orEmpty().mapNotNull { it.language?.let(::displayLanguageTag) }.distinct()
    if (measured != null) {
        if (trackLanguages.isNotEmpty()) return trackLanguages
        return listOf(if (measured.audioTracks.isEmpty()) "No audio track reported" else "Audio language not reported")
    }
    val text = sourceMetadata(choice)
    val namedLanguages = listOf(
        "Hindi", "English", "Tamil", "Telugu", "Kannada", "Malayalam", "Bengali", "Marathi",
        "Punjabi", "Gujarati", "Urdu", "Japanese", "Korean", "Chinese", "Mandarin", "Cantonese",
        "Spanish", "French", "German", "Italian", "Portuguese", "Russian", "Arabic", "Turkish",
        "Thai", "Indonesian", "Vietnamese", "Persian", "Polish", "Dutch", "Swedish", "Norwegian",
    )
    val found = namedLanguages.filter { language -> Regex("\\b${Regex.escape(language.lowercase())}\\b").containsMatchIn(text) }
    if (found.isNotEmpty()) return found
    return listOf(when (choice.advisoryRank.language) {
        3 -> "Hindi"
        2 -> "English"
        1 -> "Other / multi-audio"
        else -> "Language unlisted"
    })
}

private fun displayLanguageTag(tag: String): String = when (tag.lowercase().substringBefore('-').substringBefore('_')) {
    "hi", "hin" -> "Hindi"
    "en", "eng" -> "English"
    "ta", "tam" -> "Tamil"
    "te", "tel" -> "Telugu"
    "kn", "kan" -> "Kannada"
    "ml", "mal" -> "Malayalam"
    "bn", "ben" -> "Bengali"
    "ja", "jpn" -> "Japanese"
    "ko", "kor" -> "Korean"
    "zh", "zho", "chi" -> "Chinese"
    else -> tag.uppercase()
}

internal fun sourceAudio(choice: StreamChoice, measured: SourceTrackScan? = null): String {
    if (measured != null) {
        val track = measured.audioTracks.maxWithOrNull(compareBy<MeasuredAudioTrack> { it.atmos }.thenBy { it.channelCount })
            ?: return "No audio track reported"
        val layout = when (track.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; in 3..16 -> "${track.channelCount}ch"; else -> null }
        return listOfNotNull(if (track.atmos) "Atmos · track" else null, layout, track.codec).joinToString(" · ").ifBlank { "Audio track reported" }
    }
    val text = sourceMetadata(choice)
    return when {
        Regex("\\batmos\\b|\\bdolby\\s+atmos\\b").containsMatchIn(text) -> "Dolby Atmos"
        Regex("\\btruehd\\b").containsMatchIn(text) -> "Dolby TrueHD"
        Regex("\\bdts[ .-]?x\\b").containsMatchIn(text) -> "DTS:X"
        Regex("\\bddp?\\b|dolby digital plus").containsMatchIn(text) -> "Dolby Digital Plus"
        Regex("\\b7[.]1\\b").containsMatchIn(text) -> "7.1 surround"
        Regex("\\b5[.]1\\b").containsMatchIn(text) -> "5.1 surround"
        choice.advisoryRank.audio == 5 -> "Dolby Atmos"
        choice.advisoryRank.audio == 4 -> "7.1 surround"
        choice.advisoryRank.audio == 3 -> "5.1 surround"
        choice.advisoryRank.audio == 2 -> "Stereo"
        else -> "Audio unlisted"
    }
}

internal fun sourceMetadata(choice: StreamChoice): String = listOfNotNull(
    choice.stream.name,
    choice.stream.title,
    choice.stream.description,
    runCatching { choice.stream.behaviorHints?.get("filename")?.asString }.getOrNull(),
).joinToString(" ").lowercase()

internal fun sourceHdr(choice: StreamChoice, measured: SourceTrackScan? = null): String? {
    if (measured != null) {
        return when {
            measured.dolbyVision -> "Dolby Vision · track reported"
            measured.hdr != null -> "${measured.hdr} · track reported"
            else -> null
        }
    }
    val text = sourceMetadata(choice)
    return when {
        Regex("\\bdolby vision\\b|\\bdv\\b").containsMatchIn(text) -> "Dolby Vision"
        Regex("\\bhdr10\\s*\\+|\\bhdr10plus\\b").containsMatchIn(text) -> "HDR10+"
        Regex("\\bhdr10\\b").containsMatchIn(text) -> "HDR10"
        Regex("\\bhlg\\b").containsMatchIn(text) -> "HLG"
        Regex("\\bhdr\\b").containsMatchIn(text) -> "HDR"
        else -> null
    }
}

private fun source3D(choice: StreamChoice): String? {
    val text = sourceMetadata(choice)
    return when {
        Regex("\\b3d\\b|side[ .-]?by[ .-]?side|\\bsbs\\b|top[ .-]?and[ .-]?bottom").containsMatchIn(text) -> "3D (advertised)"
        else -> null
    }
}

private fun sourceCodec(choice: StreamChoice): String? {
    val text = sourceMetadata(choice)
    return when {
        Regex("\\bav1\\b").containsMatchIn(text) -> "AV1"
        Regex("\\bhevc\\b|\\bx265\\b|h[.]?265").containsMatchIn(text) -> "HEVC / H.265"
        Regex("\\bx264\\b|h[.]?264").containsMatchIn(text) -> "AVC / H.264"
        else -> null
    }
}

internal fun qualityOrder(label: String): Int = when {
    label.contains("8K", true) || label.contains("4K", true) -> 0
    label.contains("1440p", true) -> 1
    label.contains("1080p", true) -> 2
    label.contains("720p", true) -> 3
    label.endsWith("SD", true) -> 4
    else -> 5
}

internal fun languageOrder(label: String): Int = when (label) {
    "Hindi" -> 0
    "English" -> 1
    "Other / multi-audio" -> 2
    else -> 3
}
