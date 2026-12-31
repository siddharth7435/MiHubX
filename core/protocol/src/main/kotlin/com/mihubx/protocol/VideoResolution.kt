package com.mihubx.protocol

/** Resolution classes for the provider's advertised metadata and Media3-reported dimensions. */
enum class VideoResolutionTier(val rank: Int, val label: String) {
    UNKNOWN(0, "resolution unknown"),
    SD(2, "SD"),
    HD(3, "720p HD"),
    FULL_HD(4, "1080p Full HD"),
    QHD(5, "1440p / 2.5K QHD"),
    UHD_4K(6, "4K UHD"),
    UHD_8K(6, "8K UHD"),
}

object VideoResolution {
    /**
     * Classifies common cinema and ultrawide encodes by both dimensions, not height alone.
     * For example, 3804×1608 is a 4K-class source despite its cropped scope height.
     */
    fun classify(width: Int, height: Int): VideoResolutionTier {
        if (width <= 0 && height <= 0) return VideoResolutionTier.UNKNOWN
        if (width <= 0) return when {
            height >= 4_320 -> VideoResolutionTier.UHD_8K
            height >= 2_160 -> VideoResolutionTier.UHD_4K
            height >= 1_440 -> VideoResolutionTier.QHD
            height >= 1_080 -> VideoResolutionTier.FULL_HD
            height >= 720 -> VideoResolutionTier.HD
            else -> VideoResolutionTier.SD
        }
        if (height <= 0) return when {
            width >= 7_680 -> VideoResolutionTier.UHD_8K
            width >= 3_840 -> VideoResolutionTier.UHD_4K
            width >= 2_560 -> VideoResolutionTier.QHD
            width >= 1_920 -> VideoResolutionTier.FULL_HD
            width >= 1_280 -> VideoResolutionTier.HD
            else -> VideoResolutionTier.SD
        }
        val longSide = maxOf(width, height)
        val shortSide = minOf(width, height)
        val pixels = width.toLong() * height.toLong()
        return when {
            longSide >= 7_680 || shortSide >= 4_320 || pixels >= 30_000_000L -> VideoResolutionTier.UHD_8K
            shortSide >= 2_160 || longSide >= 3_600 && shortSide >= 1_400 || pixels >= 7_500_000L -> VideoResolutionTier.UHD_4K
            shortSide >= 1_440 || longSide >= 2_500 && shortSide >= 1_000 -> VideoResolutionTier.QHD
            shortSide >= 1_000 || longSide >= 1_800 && shortSide >= 750 -> VideoResolutionTier.FULL_HD
            shortSide >= 700 || longSide >= 1_200 && shortSide >= 500 -> VideoResolutionTier.HD
            else -> VideoResolutionTier.SD
        }
    }

    /** Parse only explicit dimension labels from provider metadata, never from URLs. */
    fun advertisedRank(text: String): Int = DIMENSIONS.findAll(text).mapNotNull { match ->
        val width = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
        val height = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
        if (width !in 400..20_000 || height !in 400..20_000) return@mapNotNull null
        classify(width, height).rank
    }.maxOrNull() ?: 0

    private val DIMENSIONS = Regex("(?<!\\d)(\\d{3,5})\\s*[x×*]\\s*(\\d{3,5})(?!\\d)", RegexOption.IGNORE_CASE)
}
