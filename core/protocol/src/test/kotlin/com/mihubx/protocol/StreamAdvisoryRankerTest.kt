package com.mihubx.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamAdvisoryRankerTest {
    @Test fun atmosOutranksResolutionAndLanguageOutranksResolution() {
        val plavio1080Atmos = StreamAdvisoryRanker.rank(
            AddonStream(title = "1080p Dolby Atmos Hindi"), "PlavioHD",
        )
        val torrentio4kStereo = StreamAdvisoryRanker.rank(
            AddonStream(title = "2160p stereo English"), "Torrentio",
        )
        assertTrue(plavio1080Atmos > torrentio4kStereo)

        val hindi1080 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p Stereo Hindi"), "Any")
        val english4k = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Stereo English"), "Any")
        assertTrue(hindi1080 > english4k)
    }

    @Test fun channelLayoutAndFourKAreRankedAfterLanguage() {
        val surround1080 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p 7.1 English"), "Any")
        val stereo4kHindi = StreamAdvisoryRanker.rank(AddonStream(title = "2160p Stereo Hindi"), "Any")
        val surround51 = StreamAdvisoryRanker.rank(AddonStream(title = "1080p 5.1 Hindi"), "Any")
        assertTrue(surround1080 > stereo4kHindi)
        assertTrue(surround1080 > surround51)
    }

    @Test fun plavioWinsOnlyWhenAdvertisedQualityIsOtherwiseEqual() {
        val plavio = StreamAdvisoryRanker.rank(AddonStream(title = "2160p 7.1 Hindi"), "PlavioHD")
        val torrentio = StreamAdvisoryRanker.rank(AddonStream(title = "2160p 7.1 Hindi"), "Torrentio")
        assertTrue(plavio > torrentio)
    }

    @Test fun urlAndFilenameDoNotCreateQualityClaims() {
        val rank = StreamAdvisoryRanker.rank(
            AddonStream(url = "https://media.example/2160p-atmos.mkv", name = "Mirror 1"), "PlavioHD",
        )
        assertEquals(0, rank.resolution)
        assertEquals(0, rank.audio)
        assertEquals("Audio format not specified", rank.tags.first())
        assertEquals("Resolution not specified", rank.tags.last())
    }
}
