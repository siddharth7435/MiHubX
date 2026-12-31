package com.mihubx.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FramexPayloadTest {
    private val encryptedFixture = "yFV4rYlsPcTTxnSVIkaEltPQPSUhj6F-TUe5dZqAQgrU63x4-DRkspxqUB7zUF3_wA25sI-Cn8B_H1wKwGnNFX1Qr7A6CTQAPq_Hlw1H"
    private val insecureLinkFixture = "yFV4rYlsPcTTxnSVIkaEltPQPSUhj6F-TUe5ddOVQkjc6nFwt395q5B3TBe5Bwm6hhmj_47YnoF_CVxMhzjRXnR08A"

    @Test
    fun decryptsFlixVisionFramexPayloadAndKeepsAdvertisedQualityUnverified() {
        val plaintext = FramexPayload.decrypt(123L, encryptedFixture, "seed-test")
        assertEquals(
            "{\"sources\":[{\"url\":\"https://media.example/video.m3u8\",\"quality\":\"2160p\"}]}",
            plaintext,
        )
        val stream = FramexPayload.parseDirectStreams(123L, encryptedFixture, "seed-test").single()
        assertEquals("https://media.example/video.m3u8", stream.url)
        assertTrue(stream.name.orEmpty().contains("2160p"))
        assertTrue(stream.name.orEmpty().contains("FVSTREAM 6"))
        assertTrue(stream.title.orEmpty().contains("Provider-advertised"))
        assertFalse(stream.title.orEmpty().contains("HDR"))
    }

    @Test
    fun refusesWrongSeedMalformedPayloadAndNonHttpsMediaLinks() {
        assertNull(FramexPayload.decrypt(123L, encryptedFixture, "wrong-seed"))
        assertTrue(FramexPayload.parseDirectStreams(123L, "not base64!", "seed-test").isEmpty())
        assertTrue(FramexPayload.parseDirectStreams(123L, insecureLinkFixture, "seed-test").isEmpty())
    }
}
