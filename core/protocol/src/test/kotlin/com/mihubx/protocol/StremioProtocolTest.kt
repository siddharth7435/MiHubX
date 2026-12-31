package com.mihubx.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StremioProtocolTest {
    @Test fun parsesTorrentioManifestAndHonorsIdPrefixes() {
        val manifest = ManifestParser.parse(
            """{"id":"com.stremio.torrentio.addon","version":"0.0.15","name":"Torrentio","description":"Streams","catalogs":[],"resources":[{"name":"stream","types":["movie","series","anime"],"idPrefixes":["tt","kitsu"]}],"types":["movie","series","anime","other"],"behaviorHints":{"configurable":true,"configurationRequired":false}}""",
        )
        val parsed = assertIs<ManifestParseResult.Valid>(manifest).manifest
        assertTrue(parsed.supports("stream", "movie", "tt0133093"))
        assertTrue(parsed.supports("stream", "series", "tt0903747:1:1"))
        assertFalse(parsed.supports("stream", "movie", "tmdb:603"))
        assertFalse(parsed.supports("catalog", "movie"))
    }

    @Test fun parsesResourceSpecificSubtitleCapabilities() {
        val parsed = assertIs<ManifestParseResult.Valid>(ManifestParser.parse(
            """{"id":"community.plaviohd","name":"PlavioHD","version":"1.9.325","types":["movie","series"],"idPrefixes":["tmdb:","tt"],"resources":["stream",{"name":"subtitles","types":["movie","series"],"idPrefixes":["tt"]}],"catalogs":[],"behaviorHints":{"configurable":true}}""",
        )).manifest
        assertTrue(parsed.supports("stream", "movie", "tmdb:603"))
        assertTrue(parsed.supports("subtitles", "series", "tt0903747:1:1"))
        assertFalse(parsed.supports("subtitles", "series", "tmdb:1396:1:1"))
    }

    @Test fun buildsRoutesWithoutDroppingConfiguredPrefix() {
        val manifest = "https://example.org/u/opaque/manifest.json"
        val url = assertNotNull(StremioRoutes.resourceUrl(manifest, "stream", "series", "tt1234567:2:4"))
        assertEquals("/u/opaque/stream/series/tt1234567:2:4.json", url.encodedPath)
        val catalog = assertNotNull(StremioRoutes.catalogUrl(manifest, "movie", "top", mapOf("search" to "A New Hope", "skip" to "20")))
        assertTrue(catalog.encodedPath.startsWith("/u/opaque/catalog/movie/top/search=A%20New%20Hope&skip=20.json"))
    }

    @Test fun parsesAndBuildsNativeAddonConfiguration() {
        val manifest = assertIs<ManifestParseResult.Valid>(ManifestParser.parse(
            """{"id":"example.configurable","name":"Example","version":"1","types":["movie"],"resources":["stream"],"catalogs":[],"behaviorHints":{"configurable":true,"configurationRequired":true},"config":[{"key":"apiKey","type":"password","title":"API key","required":true},{"key":"provider","type":"select","options":["one","two"],"default":"two"},{"key":"adult","type":"checkbox","default":"checked"},{"key":"bad","type":"select","options":[]},{"key":"unsafe key","type":"text"}]}""",
        )).manifest
        assertTrue(manifest.configurationRequired)
        assertEquals(listOf("apiKey", "provider", "adult"), manifest.config.map { it.key })
        assertEquals("two", manifest.config[1].defaultValue)
        assertEquals("/addon/configure", StremioRoutes.configurePageUrl("https://example.org/addon/manifest.json")?.encodedPath)

        val configured = assertNotNull(StremioRoutes.configuredManifestUrl(
            "https://example.org/addon/manifest.json",
            manifest.config,
            mapOf("apiKey" to "private-token", "provider" to "two", "adult" to "checked"),
        ))
        assertTrue(configured.encodedPath.endsWith("/manifest.json"))
        val encodedConfig = configured.pathSegments[configured.pathSegments.lastIndex - 1]
        val decoded = com.google.gson.JsonParser.parseString(encodedConfig).asJsonObject
        assertEquals("private-token", decoded.get("apiKey").asString)
        assertEquals("on", decoded.get("adult").asString)
        assertEquals(null, StremioRoutes.configuredManifestUrl(
            "https://example.org/manifest.json", manifest.config, mapOf("provider" to "invalid"),
        ))
    }

    @Test fun parsesTorrentTrackersAndFileHint() {
        val streams = StremioResponseParser.streams(
            """{"streams":[{"name":"Example","infoHash":"0123456789abcdef0123456789abcdef01234567","sources":["tracker:udp://tracker.example:80/announce"],"headers":{"Referer":"https://provider.example/","User-Agent":"MiHubX test"},"externalUrl":"https://provider.example/setup","behaviorHints":{"fileIdx":2}}]}""",
        )
        assertEquals(1, streams.size)
        assertEquals(listOf("tracker:udp://tracker.example:80/announce"), streams.single().sources)
        assertEquals(mapOf("Referer" to "https://provider.example/", "User-Agent" to "MiHubX test"), streams.single().headers)
        assertEquals("https://provider.example/setup", streams.single().externalUrl)
        assertEquals(2, streams.single().behaviorHints?.get("fileIdx")?.asInt)
    }

    @Test fun rejectsNonHttpsAndMalformedManifests() {
        assertEquals(null, StremioRoutes.manifestUrl("http://example.org/manifest.json"))
        assertIs<ManifestParseResult.Invalid>(ManifestParser.parse("not json"))
        assertIs<ManifestParseResult.Invalid>(ManifestParser.parse("""{"id":"x","name":"x","version":"1"}"""))
    }
}
