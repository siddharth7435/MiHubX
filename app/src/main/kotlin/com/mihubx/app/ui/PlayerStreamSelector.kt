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
    onSelect: (StreamChoice) -> Unit,
    onCombine: (video: StreamChoice, audio: StreamChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listKey = remember(streams) { streams.joinToString("|") { it.sourceKey } }
    val allPlayable = streams.filter(StreamChoice::isPlayable)
    val hiddenCount = allPlayable.count { it.sourceKey in unavailableSourceKeys }
    var showUnavailable by remember(listKey) { mutableStateOf(false) }
    val candidates = allPlayable.filter { showUnavailable || it.sourceKey !in unavailableSourceKeys }
    val current = candidates.firstOrNull { it.sourceKey == currentSourceKey }
    val best = current ?: candidates.maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
    val qualities = candidates.map(::sourceQuality).distinct().sortedBy(::qualityOrder)
    val languages = candidates.flatMap(::sourceLanguages).distinct().sortedBy(::languageOrder)

    var selectedQuality by remember(listKey, currentSourceKey) {
        mutableStateOf(best?.let(::sourceQuality) ?: qualities.firstOrNull().orEmpty())
    }
    var selectedLanguage by remember(listKey, currentSourceKey, currentAudioStream?.sourceKey) {
        mutableStateOf(currentAudioStream?.let { sourceLanguages(it).firstOrNull() }
            ?: best?.let { sourceLanguages(it).firstOrNull() } ?: languages.firstOrNull().orEmpty())
    }

    val matched = candidates.filter { choice ->
        sourceQuality(choice) == selectedQuality && selectedLanguage in sourceLanguages(choice)
    }.maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
    val currentPairMatches = current != null && currentAudioStream != null &&
        sourceQuality(current) == selectedQuality && selectedLanguage in sourceLanguages(currentAudioStream)
    fun playSelected(quality: String = selectedQuality, language: String = selectedLanguage) {
        val single = candidates.filter { sourceQuality(it) == quality && language in sourceLanguages(it) }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
        if (single != null) {
            onSelect(single)
            return
        }
        val video = candidates.filter { sourceQuality(it) == quality && it.advisoryRank.resolution > 0 }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.resolution }.thenBy { it.advisoryRank.audio })
        val audio = candidates.filter { language in sourceLanguages(it) }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.audio }.thenBy { it.advisoryRank.provider })
        if (video != null && audio != null && video.sourceKey != audio.sourceKey) onCombine(video, audio)
    }
    val bestVideo = candidates.filter { it.advisoryRank.resolution > 0 }
        .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.resolution }.thenBy { it.advisoryRank.audio })
    val bestHindi = candidates.filter { "Hindi" in sourceLanguages(it) }
        .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.audio }.thenBy { it.advisoryRank.provider })
    fun combineSelected() {
        val video = candidates.filter { sourceQuality(it) == selectedQuality && it.advisoryRank.resolution > 0 }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.resolution }.thenBy { it.advisoryRank.audio })
        val audio = candidates.filter { selectedLanguage in sourceLanguages(it) && it.sourceKey != video?.sourceKey }
            .maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank.audio }.thenBy { it.advisoryRank.provider })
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
                    Text(sourceQuality(video), color = SelectorText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    sourceLanguages(audio).forEach { SelectorBadge(it) }
                    SelectorBadge(sourceAudio(audio))
                    sourceHdr(video)?.let { SelectorBadge(it) }
                }
            } else {
                Text("No ${selectedLanguage.ifBlank { "language" }} source is available at ${selectedQuality.ifBlank { "this quality" }}. Choose another option.", color = Color(0xFFE8B6A9), fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Quality and language are independent. A matching pair uses one shared Media3 clock; both sources can still rebuffer.", color = SelectorMuted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                SelectorPill("COMBINE", selected = false, onClick = ::combineSelected)
                SelectorPill("PLAY BEST", selected = false) {
                    val singleBest = candidates.maxWithOrNull(compareBy<StreamChoice> { it.advisoryRank })
                    if (bestVideo != null && bestHindi != null && bestVideo.sourceKey != bestHindi.sourceKey &&
                        bestVideo.advisoryRank.language != 3 && bestVideo.advisoryRank.resolution > bestHindi.advisoryRank.resolution) {
                        onCombine(bestVideo, bestHindi)
                    } else singleBest?.let(onSelect)
                }
            }
        }
        Text("Combining requires range-seekable inputs and compatible timelines. At most one torrent can be paired with a direct source. Different edits can still desync or rebuffer.", color = SelectorMuted.copy(alpha = .78f), fontSize = 9.sp, lineHeight = 13.sp)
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
