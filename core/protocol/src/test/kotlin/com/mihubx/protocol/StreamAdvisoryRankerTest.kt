package com.mihubx.protocol

import com.google.gson.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamAdvisoryRankerTest {
    @Test fun hindiOutranksAudioAndResolutionWhileEnglishIsTheFallbackLanguage() {
        val plavio1080Atmos = StreamAdvisoryRanker.rank(
            AddonStream(title = "1080p Dolby Atmos Hindi"), "PlavioHD",
        )
        val torrentio4kStereo = StreamAdvisoryRanker.rank(
            AddonStream(title = "2160p stereo English"), "Torrentio",
        )
        assertTrue(plavio1080Atmos > torrentio4kStereo)
        val hindiStereo = StreamAdvisoryRanker.rank(AddonStream(title = "1080p Stereo Hindi"), "Any")
        val englishAtmos = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Dolby Atmos English"), "Any")
        assertTrue(hindiStereo > englishAtmos)

        val hindi1080 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p Stereo Hindi"), "Any")
        val english4k = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Stereo English"), "Any")
        assertTrue(hindi1080 > english4k)
    }

    @Test fun audioAndFourKBreakTiesWithinLanguagePreference() {
        val surround1080 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p 7.1 English"), "Any")
        val surround51FourK = StreamAdvisoryRanker.rank(AddonStream(title = "2160p 5.1 English"), "Any")
        val surround51 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p 5.1 Hindi"), "Any")
        val stereo4kHindi = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Stereo Hindi"), "Any")
        val atmos1080Hindi = StreamAdvisoryRanker.rank(AddonStream(title = "1080p Atmos Hindi"), "Any")
        val atmos4kHindi = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Atmos Hindi"), "Any")
        assertTrue(surround1080 > surround51FourK)
        assertTrue(surround51 > stereo4kHindi)
        assertTrue(atmos4kHindi > atmos1080Hindi)
    }

    @Test fun providerFilenameCanFillMissingLanguageAndResolutionLabels() {
        val hints = JsonObject().apply { addProperty("filename", "Movie.2160p.Hindi.HEVC.mkv") }
        val fromFilename = StreamAdvisoryRanker.rank(AddonStream(behaviorHints = hints), "Any")
        assertEquals(3, fromFilename.language)
        assertEquals(6, fromFilename.resolution)
    }

    @Test fun recognizesFourKAndHigherResolutionLabels() {
        listOf("4K+", "2160p", "4320p", "8K UHD").forEach { label ->
            assertEquals(6, StreamAdvisoryRanker.rank(AddonStream(title = label), "Any").resolution)
        }
    }

    @Test fun recognizesCroppedCinemaDimensionsAsFourK() {
        assertEquals(6, StreamAdvisoryRanker.rank(AddonStream(title = "3804*1608"), "Any").resolution)
        assertEquals(VideoResolutionTier.UHD_4K, VideoResolution.classify(3804, 1608))
        assertEquals(VideoResolutionTier.QHD, VideoResolution.classify(3440, 1440))
        assertEquals(VideoResolutionTier.UHD_8K, VideoResolution.classify(7680, 3200))
    }

    @Test fun plavioWinsOnlyWhenAdvertisedQualityIsOtherwiseEqual() {
        val plavio = StreamAdvisoryRanker.rank(AddonStream(title = "2160p 7.1 Hindi"), "PlavioHD")
        val torrentio = StreamAdvisoryRanker.rank(AddonStream(title = "2160p 7.1 Hindi"), "Torrentio")
        assertTrue(plavio > torrentio)
    }

    @Test fun urlPathsDoNotCreateQualityClaims() {
        val rank = StreamAdvisoryRanker.rank(
            AddonStream(url = "https://media.example/2160p-atmos.mkv", name = "Mirror 1"), "PlavioHD",
        )
        assertEquals(0, rank.resolution)
        assertEquals(0, rank.audio)
        assertEquals("Audio format not specified", rank.tags.first())
        assertEquals("Resolution not specified", rank.tags.last())
    }
}
