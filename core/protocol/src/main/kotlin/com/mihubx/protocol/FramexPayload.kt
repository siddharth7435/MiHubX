package com.mihubx.protocol

import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64

/** Client-side decoding and direct-source parsing used by FlixVision's FVSTREAM 6 Framex flow. */
object FramexPayload {
    private const val UINT_MASK = 0xffff_ffffL
    private const val GOLDEN = 2_654_435_769L
    private const val MAX_PAYLOAD_BYTES = 1_000_000
    private const val ORIGIN = "https://www.movy.sx"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    fun decrypt(mediaId: Long, encrypted: String, seed: String): String? {
        if (mediaId <= 0 || encrypted.isBlank() || encrypted.length > 1_500_000 || seed.isBlank() || seed.length > 512) return null
        val normalized = encrypted.trim().replace('-', '+').replace('_', '/')
            .let { text -> text + "=".repeat((4 - text.length % 4) % 4) }
        val bytes = normalized.decodeBase64()?.toByteArray() ?: return null
        if (bytes.size !in 5..MAX_PAYLOAD_BYTES) return null

        val state = createState(mediaId, seed)
        var block = 0
        var offset = 0
        while (offset < bytes.size) {
            val slot = (state.current % 61L).toInt()
            val initialized = state.initialized[slot]
            val prior = if (initialized) state.keys[slot] else 0L
            val priorMask = if (initialized) UINT_MASK else 0L
            val count = ((block + 1L) * GOLDEN) and UINT_MASK
            val mixed = (prior xor count) and UINT_MASK
            var word = ((state.current xor mixed) and UINT_MASK) or
                (mixed and state.current and priorMask)
            word = (word + state.current) and UINT_MASK
            word = rotateLeft32(word, slot and 31) xor rotateLeft32(state.current, (slot * 7) and 31)
            word = mix32((word + 1L) and UINT_MASK)
            state.keys[slot] = word
            state.initialized[slot] = true
            state.current = word

            for (byteIndex in 0 until 4) {
                val currentOffset = offset + byteIndex
                if (currentOffset >= bytes.size) break
                val mask = ((word ushr (byteIndex * 8)) and 0xffL).toInt()
                bytes[currentOffset] = (bytes[currentOffset].toInt() xor mask).toByte()
            }
            offset += 4
            block++
        }
        if (bytes.size < 4 || bytes[0] != 'm'.code.toByte() || bytes[1] != 'v'.code.toByte() ||
            bytes[2] != 'm'.code.toByte() || bytes[3] != '1'.code.toByte()
        ) return null
        return bytes.copyOfRange(4, bytes.size).toString(Charsets.UTF_8)
    }

    fun parseDirectStreams(mediaId: Long, encrypted: String, seed: String): List<AddonStream> {
        val plaintext = decrypt(mediaId, encrypted, seed) ?: return emptyList()
        return runCatching {
            val root = JsonParser.parseString(plaintext).asJsonObject
            val sources = root.getAsJsonArray("sources") ?: return emptyList()
            sources.mapNotNull { element ->
                val source = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val rawUrl = source.get("url")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                val url = rawUrl.toHttpUrlOrNull()
                    ?.takeIf { it.isHttps && it.host.isNotBlank() && it.username.isEmpty() && it.password.isEmpty() }
                    ?: return@mapNotNull null
                val providerQuality = source.get("quality")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.takeIf(String::isNotBlank)?.take(32)
                val qualityLabel = providerQuality ?: "resolution not reported"
                val qualityDescription = providerQuality?.let { "Provider-advertised quality: $it." }
                    ?: "The provider did not report a resolution."
                AddonStream(
                    name = "$qualityLabel · FVSTREAM 6 · Direct · English (provider label)",
                    title = "$qualityDescription English is FlixVision's provider label; actual audio/video tracks must be verified in the player.",
                    url = url.toString(),
                    headers = mapOf(
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                        "Accept-Language" to "en-US,en;q=0.9",
                        "Origin" to ORIGIN,
                        "Referer" to "$ORIGIN/",
                        "User-Agent" to USER_AGENT,
                    ),
                )
            }.distinctBy { it.url }
        }.getOrDefault(emptyList())
    }

    private fun createState(mediaId: Long, seed: String): CipherState {
        var seedHash = 2_166_136_261L
        seed.forEach { char -> seedHash = ((seedHash xor char.code.toLong()) * 16_777_619L) and UINT_MASK }
        seedHash = mix32(seedHash)
        var value = mix32((mediaId xor GOLDEN) and UINT_MASK)
        value = mix32((value xor seedHash) and UINT_MASK)

        val keys = LongArray(61)
        val initialized = BooleanArray(61)
        repeat(8) { index ->
            val slot = (value % 61L).toInt()
            value = (value + GOLDEN) and UINT_MASK
            value = rotateLeft32(value, (index and 7) + 7)
            keys[slot] = mix32(value) xor value
            keys[slot] = keys[slot] and UINT_MASK
            initialized[slot] = true
            value = mix32((value + slot) and UINT_MASK)
        }
        value = mix32((value xor 2_779_096_485L) and UINT_MASK)
        return CipherState(keys, initialized, value)
    }

    private fun mix32(input: Long): Long {
        var value = input and UINT_MASK
        value = value xor (value ushr 16)
        value = (value * 2_246_822_507L) and UINT_MASK
        value = value xor (value ushr 13)
        value = (value * 3_266_489_909L) and UINT_MASK
        value = value xor (value ushr 16)
        return value and UINT_MASK
    }

    private fun rotateLeft32(input: Long, shift: Int): Long {
        val amount = shift and 31
        val value = input and UINT_MASK
        return if (amount == 0) value else ((value shl amount) or (value ushr (32 - amount))) and UINT_MASK
    }

    private data class CipherState(val keys: LongArray, val initialized: BooleanArray, var current: Long)
}
