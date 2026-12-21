package com.mihubx.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamAdvisoryRankerTest {
    @Test fun videoResolutionOutranksAudioAndProviderPreference() {
        val plavio1080Atmos = StreamAdvisoryRanker.rank(
            AddonStream(title = "1080p Dolby Atmos Hindi"), "PlavioHD",
        )
        val torrentio4kStereo = StreamAdvisoryRanker.rank(
            AddonStream(title = "2160p stereo English"), "Torrentio",
        )
        assertTrue(torrentio4kStereo > plavio1080Atmos)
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
        assertEquals("Resolution not specified", rank.tags.first())
    }
}
