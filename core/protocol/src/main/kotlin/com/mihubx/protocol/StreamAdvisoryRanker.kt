package com.mihubx.protocol

/**
 * Ranks provider-advertised stream metadata for a first playback attempt.
 * It deliberately never inspects URLs or filenames. All parsed attributes are advisory
 * and must be verified by Media3 after the source is opened.
 */
data class StreamAdvisoryRank(
    val resolution: Int,
    val audio: Int,
    val language: Int,
    val provider: Int,
    val tags: List<String>,
) : Comparable<StreamAdvisoryRank> {
    // Hindi is a hard preference when advertised, then English; within a language tier choose
    // the strongest advertised audio, and use resolution as the final quality tiebreaker.
    // Seekability is verified against the actual opened source in the player.
    override fun compareTo(other: StreamAdvisoryRank): Int =
        compareValuesBy(this, other, StreamAdvisoryRank::language, StreamAdvisoryRank::audio, StreamAdvisoryRank::resolution, StreamAdvisoryRank::provider)
}

object StreamAdvisoryRanker {
    fun rank(stream: AddonStream, providerName: String): StreamAdvisoryRank {
        // Use provider-supplied labels and filename metadata only; never infer quality from URL paths.
        val filename = runCatching { stream.behaviorHints?.get("filename")?.asString }.getOrNull()
        val advertised = listOfNotNull(stream.name, stream.title, stream.description, filename).joinToString(" ")
        val text = advertised.lowercase()
        val labeledResolution = when {
            Regex("(?<![a-z0-9])(?:4320\\s*p?|7680\\s*[x×]\\s*4320|8\\s*k|2160\\s*p?|3840\\s*[x×]\\s*2160|4\\s*k|ultra[ -]*hd|uhd)(?![a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 6
            Regex("(?<!\\d)(1440\\s*p?|2560\\s*[x×]\\s*1440|2\\s*k)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 5
            Regex("(?<!\\d)(1080\\s*[pi]?|fhd|full\\s*hd)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 4
            Regex("(?<!\\d)(720\\s*p?|hd)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 3
            Regex("(?<!\\d)(576\\s*p|480\\s*p|sd)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 2
            else -> 0
        }
        val resolution = maxOf(labeledResolution, VideoResolution.advertisedRank(advertised))
        val audio = when {
            Regex("\\batmos\\b|dolby\\s*atmos", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 5
            Regex("\\b7\\s*[.]?1\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 4
            Regex("\\b5\\s*[.]?1\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 3
            Regex("\\bstereo\\b|\\b2\\s*[.]?0\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 2
            else -> 0
        }
        val language = when {
            Regex("(?<![a-z])(?:hindi|hin|hi)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 3
            Regex("(?<![a-z])(?:english|eng|en)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 2
            Regex("\\boriginal\\b|\\b(multi|dual)[ -]?audio\\b|\\b(french|spanish|tamil|telugu|bengali|arabic|japanese|korean|german|italian|russian|chinese|portuguese|turkish|thai|malayalam|marathi|punjabi)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> 1
            else -> 0
        }
        val provider = when {
            providerName.contains("plavio", ignoreCase = true) -> 2
            providerName.contains("torrentio", ignoreCase = true) -> 1
            else -> 0
        }
        val tags = buildList {
            add(when (audio) { 5 -> "Advertised Atmos"; 4 -> "Advertised 7.1"; 3 -> "Advertised 5.1"; 2 -> "Advertised stereo"; else -> "Audio format not specified" })
            when {
                language == 3 -> add("Hindi listed")
                language == 2 -> add("English listed")
                language == 1 && Regex("\\boriginal\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> add("Original audio listed")
                language == 1 -> add("Other or multiple languages listed")
            }
            add(when (resolution) { 6 -> "Advertised 4K or higher/2160p+"; 5 -> "Advertised 1440p/2K"; 4 -> "Advertised 1080p"; 3 -> "Advertised 720p"; 2 -> "Advertised SD"; else -> "Resolution not specified" })
        }
        return StreamAdvisoryRank(resolution, audio, language, provider, tags)
    }
}
