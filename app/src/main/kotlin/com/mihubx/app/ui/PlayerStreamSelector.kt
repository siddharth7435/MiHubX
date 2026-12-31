package com.mihubx.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.mihubx.protocol.VideoResolution

private val SelectorSurface = Color(0xFF161C25)
private val SelectorOutline = Color(0xFF344050)
private val SelectorText = Color(0xFFF2EEE7)
private val SelectorMuted = Color(0xFFA5AFBC)
private val SelectorAccent = Color(0xFFC89B5D)

/** OTT-style, independent quality and audio-language controls for the in-player stream menu. */
@Composable
fun PlayerStreamSelector(
    streams: List<StreamChoice>,
    currentSourceKey: String?,
    currentAudioStream: StreamChoice?,
    unavailableSourceKeys: Set<String>,
    sourceTrackScans: Map<String, SourceTrackScan>,
    onSelect: (StreamChoice) -> Unit,
    onCombine: (video: StreamChoice, audio: StreamChoice) -> Unit,
    onPlayBest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listKey = remember(streams, sourceTrackScans) { streams.joinToString("|") { it.sourceKey } + "|scan:${sourceTrackScans.hashCode()}" }
    val allPlayable = streams.filter(StreamChoice::isPlayable)
    val hiddenCount = allPlayable.count { it.sourceKey in unavailableSourceKeys }
    var showUnavailable by remember(listKey) { mutableStateOf(false) }
    val candidates = allPlayable.filter { showUnavailable || it.sourceKey !in unavailableSourceKeys }
    val qualityOf: (StreamChoice) -> String = { choice -> sourceQuality(choice, sourceTrackScans[choice.sourceKey]) }
    val languagesOf: (StreamChoice) -> List<String> = { choice -> sourceLanguages(choice, sourceTrackScans[choice.sourceKey]) }
    val audioOf: (StreamChoice) -> String = { choice -> sourceAudio(choice, sourceTrackScans[choice.sourceKey]) }
    val hdrOf: (StreamChoice) -> String? = { choice -> sourceHdr(choice, sourceTrackScans[choice.sourceKey]) }
    val current = candidates.firstOrNull { it.sourceKey == currentSourceKey }
    fun resolutionPriority(choice: StreamChoice): Int {
        val scan = sourceTrackScans[choice.sourceKey]
        if (scan != null && !scan.hasVideoTrack) return -1
        val dimensionsRank = when {
            scan?.videoDecoded == true -> VideoResolution.classify(scan.width, scan.height).rank
            scan != null && (scan.trackWidth > 0 || scan.trackHeight > 0) -> VideoResolution.classify(scan.trackWidth, scan.trackHeight).rank
            else -> 0
        }
        return dimensionsRank.takeIf { it > 0 } ?: choice.advisoryRank.resolution
    }
    val best = current ?: candidates.maxWithOrNull(
        compareBy<StreamChoice> { resolutionPriority(it) }
            .thenBy { sourceTrackScans[it.sourceKey]?.let { scan -> maxOf(scan.trackPixelCount, scan.pixelCount) } ?: 0L }
            .thenBy { it.advisoryRank.language }
            .thenBy { it.advisoryRank.audio }
            .thenBy { it.advisoryRank.provider },
    )
    val qualities = candidates.map(qualityOf).distinct().sortedBy(::qualityOrder)
    val languages = candidates.flatMap(languagesOf).distinct().sortedBy(::languageOrder)

    var selectedQuality by remember(listKey, currentSourceKey) {
        mutableStateOf(best?.let(qualityOf) ?: qualities.firstOrNull().orEmpty())
    }
    var selectedLanguage by remember(listKey, currentSourceKey, currentAudioStream?.sourceKey) {
        mutableStateOf(currentAudioStream?.let { languagesOf(it).firstOrNull() }
            ?: best?.let { languagesOf(it).firstOrNull() } ?: languages.firstOrNull().orEmpty())
    }

    val matched = candidates.filter { choice ->
        qualityOf(choice) == selectedQuality && selectedLanguage in languagesOf(choice)
    }.maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
    val currentPairMatches = current != null && currentAudioStream != null &&
        qualityOf(current) == selectedQuality && selectedLanguage in languagesOf(currentAudioStream)
    fun subtitlePairEvidence(video: StreamChoice, audio: StreamChoice): Int {
        val videoSubs = video.stream.subtitles
        val audioSubs = audio.stream.subtitles
        val exactSharedSubtitle = videoSubs.any { videoSub -> audioSubs.any { audioSub ->
            videoSub.url.equals(audioSub.url, ignoreCase = true) ||
                videoSub.id.isNotBlank() && videoSub.id == audioSub.id
        } }
        val wantsEnglishSubs = selectedLanguage.equals("Hindi", ignoreCase = true) || selectedLanguage.equals("hi", ignoreCase = true)
        val englishSubOnVideo = wantsEnglishSubs && videoSubs.any {
            it.lang.lowercase().substringBefore('-').substringBefore('_') in setOf("en", "eng", "english")
        }
        return (if (exactSharedSubtitle) 4 else 0) + (if (englishSubOnVideo) 2 else 0)
    }
    fun playSelected(quality: String = selectedQuality, language: String = selectedLanguage) {
        val single = candidates.filter { qualityOf(it) == quality && language in languagesOf(it) }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
        if (single != null) {
            onSelect(single)
            return
        }
        val video = candidates.filter { qualityOf(it) == quality && (sourceTrackScans[it.sourceKey]?.hasVideoTrack ?: (it.advisoryRank.resolution > 0)) }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.resolution }.thenBy { it.advisoryRank.audio })
        val audio = candidates.filter { language in languagesOf(it) }
            .maxWithOrNull(compareBy<StreamChoice> { if (video == null) 0 else subtitlePairEvidence(video, it) }
                .thenBy { it.advisoryRank.audio }.thenBy { it.advisoryRank.provider })
        if (video != null && audio != null && video.sourceKey != audio.sourceKey) onCombine(video, audio)
    }
    fun combineSelected() {
        val video = candidates.filter { qualityOf(it) == selectedQuality && (sourceTrackScans[it.sourceKey]?.hasVideoTrack ?: (it.advisoryRank.resolution > 0)) }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.resolution }.thenBy { it.advisoryRank.audio })
        val audio = candidates.filter { selectedLanguage in languagesOf(it) && it.sourceKey != video?.sourceKey }
            .maxWithOrNull(compareBy<StreamChoice> { if (video == null) 0 else subtitlePairEvidence(video, it) }
                .thenBy { it.advisoryRank.audio }.thenBy { it.advisoryRank.provider })
        if (video != null && audio != null) onCombine(video, audio)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (hiddenCount > 0) {
            SelectorPill(if (showUnavailable) "HIDE $hiddenCount UNRESPONSIVE" else "SHOW $hiddenCount FILTERED SOURCES", selected = showUnavailable) {
                showUnavailable = !showUnavailable
            }
        }
        if (candidates.isEmpty()) {
            Text("No playable source results were returned. Refresh sources to try again.", color = SelectorMuted, fontSize = 12.sp)
        } else {
            SelectorOptionRow("VIDEO QUALITY", qualities, selectedQuality) { value ->
                selectedQuality = value
                playSelected(quality = value)
            }
            SelectorOptionRow("AUDIO LANGUAGE", languages, selectedLanguage) { value ->
                selectedLanguage = value
                playSelected(language = value)
            }
            if (matched != null || currentPairMatches) {
                val video = if (currentPairMatches) checkNotNull(current) else checkNotNull(matched)
                val audio = if (currentPairMatches) checkNotNull(currentAudioStream) else checkNotNull(matched)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (currentPairMatches && currentAudioStream != null) "PLAYING PAIR" else "SELECTED", color = SelectorMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = .8.sp)
                    Text(qualityOf(video), color = SelectorText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    languagesOf(audio).forEach { SelectorBadge(it) }
                    SelectorBadge(audioOf(audio))
                    hdrOf(video)?.let { SelectorBadge(it) }
                }
            } else {
                Text("No ${selectedLanguage.ifBlank { "language" }} source is available at ${selectedQuality.ifBlank { "this quality" }}. Choose another option.", color = Color(0xFFE8B6A9), fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PLAY BEST starts the best advertised source immediately, prefers known-seekable options, and checks up to three sources in parallel. It switches away from non-seekable or materially lower decoded quality when a better option is found. Provider claims stay advisory; decoded frames and reported track dimensions are shown separately. Separate audio/video sources use one synchronized Media3 timeline and are only paired when tracks need it.",  color = SelectorMuted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                SelectorPill("COMBINE", selected = false, onClick = ::combineSelected)
                SelectorPill("PLAY BEST", selected = false, onClick = onPlayBest)
            }
        }
        Text("Combining works best with seekable inputs and matching edits. Shared subtitle IDs/URLs and the requested subtitle language help rank pairs (Hindi audio prefers listed English subtitles), but subtitle metadata cannot prove identical timestamps. Audio-source subtitle URLs are not loaded onto the video timeline because they may need different headers or timing.", color = SelectorMuted.copy(alpha = .78f), fontSize = 9.sp, lineHeight = 13.sp)
    }
}

@Composable
private fun SelectorOptionRow(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = SelectorMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = .7.sp, modifier = Modifier.width(112.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            options.forEach { option -> SelectorPill(option, option == selected) { onSelect(option) } }
        }
    }
}

@Composable
private fun SelectorPill(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember(label) { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Text(
        label,
        color = if (selected || focused) SelectorText else SelectorMuted,
        fontSize = 10.sp,
        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.onFocusChanged { focused = it.isFocused }
            .background(if (selected) SelectorAccent.copy(alpha = .25f) else if (focused) SelectorSurface else Color.Transparent, shape)
            .border(if (selected || focused) 1.dp else .5.dp, if (selected || focused) SelectorAccent else SelectorOutline, shape)
            .clickable(onClick = onClick).focusable()
            .padding(horizontal = 11.dp, vertical = 8.dp),
    )
}

@Composable
private fun SelectorBadge(label: String) {
    Text(label, color = SelectorText.copy(alpha = .9f), fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(SelectorSurface, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 4.dp))
}
