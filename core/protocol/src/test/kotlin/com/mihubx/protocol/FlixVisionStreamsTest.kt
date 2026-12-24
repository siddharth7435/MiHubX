package com.mihubx.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlixVisionStreamsTest {
    @Test
    fun buildsFlixVisionMovieAndEpisodePages() {
        assertEquals(
            "https://fli.cx/watch/the-movie-2024",
            FlixVisionStreams.watchPageUrl("The Movie!", "2024", "movie", 1, 1),
        )
        assertEquals(
            "https://fli.cx/watch/show-name/s2e7",
            FlixVisionStreams.watchPageUrl("Show Name", null, "tv", 2, 7),
        )
    }

    @Test
    fun onlyAcceptsSameOriginHttpsDirectSourceRoutes() {
        val page = "https://fli.cx/watch/title-2024"
        val streams = FlixVisionStreams.parseDirectStreams(
            """
                <script>const source='/api/s/abc123?token=one&amp;quality=1080p';</script>
                <script>const other='https://fli.cx/api/s/abc123?token=one&amp;quality=1080p';</script>
                <script>const hostile='https://evil.example/api/s/steal';</script>
                <script>const cleartext='http://fli.cx/api/s/insecure';</script>
            """.trimIndent(),
            page,
        )

        assertEquals(1, streams.size)
        val stream = streams.single()
        assertEquals("https://fli.cx/api/s/abc123?token=one&quality=1080p", stream.url)
        assertEquals("https://fli.cx/watch/title-2024", stream.headers["Referer"])
        assertTrue(stream.name.orEmpty().contains("FVSTREAM 5"))
        assertTrue(stream.name.orEmpty().contains("1080p"))
        assertTrue(stream.title.orEmpty().contains("Provider-reported quality"))
        assertTrue(stream.title.orEmpty().contains("unverified"))
        assertEquals(4, StreamAdvisoryRanker.rank(stream, "FVSTREAM 5").resolution)
    }

    @Test
    fun buildsAndParsesTheUnnumberedFvstreamPlayAndPlaylistFlow() {
        assertEquals(
            "https://trinstor297undoint.com/play/tt1234567",
            FlixVisionStreams.normalWatchPageUrl("tt1234567", "tv", 2, 8),
        )
        assertNull(FlixVisionStreams.normalWatchPageUrl("tmdb:42", "movie", 0, 0))

        val request = FlixVisionStreams.parseNormalPlayRequest(
            "<script>const source = {\"file\":\"/ajax/movie?id=42\",\"key\":\"csrf\",\"host\":\"allmovieland.you\",\"href\":\"/watch\"};</script>",
        )
        assertEquals("/ajax/movie?id=42", request?.dataPath)
        assertEquals("csrf", request?.csrfToken)
        assertEquals("allmovieland.you", request?.apiHost)

        val movieItems = FlixVisionStreams.parseNormalPlaylist(
            """[{"file":"english-file","id":"a","title":"English"},{"file":"hindi-file","id":"b","title":"Hindi"},{"file":"../unsafe","id":"x","title":"Bad"}]""",
            "movie", 0, 0,
        )
        assertEquals(listOf("English", "Hindi"), movieItems.map { it.title })
        val episodeItems = FlixVisionStreams.parseNormalPlaylist(
            """[{"id":"1","folder":[{"episode":"8","folder":[{"file":"s1e8","id":"1","title":"English"}]},{"episode":"9","folder":[{"file":"s1e9","id":"2","title":"English"}]}]},{"id":"2","folder":[{"episode":"8","folder":[{"file":"s2e8","id":"3","title":"English"}]}]}]""",
            "tv", 2, 8,
        )
        assertEquals(listOf("s2e8"), episodeItems.map { it.file })
    }

    @Test
    fun exposesNativeEmbedCandidatesWithoutCallingThemDirectStreams() {
        val candidates = FlixVisionStreams.legacyCandidates("A Show", "tt1234567", "tv", 2, 8)
        assertEquals(6, candidates.size)
        assertTrue(candidates.any { it.name.orEmpty().contains("FVSTREAM 3") && it.url == "https://vixsrc.to/api/tv/tt1234567/2/8" })
        assertTrue(candidates.any { it.name.orEmpty().contains("FVSTREAM 7") && it.url == "https://play.xpass.top/e/tv/tt1234567/2/8?autostart=true" })
        assertTrue(candidates.all { it.behaviorHints?.get("mihubxNativeEmbed")?.asBoolean == true })
        assertTrue(candidates.none { it.url.orEmpty().startsWith("http://") })
    }

    @Test
    fun extractsOnlyExplicitSecurePlaylistMediaReferences() {
        val streams = FlixVisionStreams.parsePlaylistMedia(
            """<video src="https://cdn.example/live.m3u8?token=ok"></video><source src="http://cdn.example/insecure.mp4"><i>https://user:pass@cdn.example/private.mp4</i>""",
            "https://play.xpass.top/e/movie/tt1234567",
            "FVSTREAM 7",
        )
        assertEquals(1, streams.size)
        assertEquals("https://cdn.example/live.m3u8?token=ok", streams.single().url)
        assertEquals("https://play.xpass.top/e/movie/tt1234567", streams.single().headers["Referer"])
        assertTrue(streams.single().title.orEmpty().contains("unverified"))
    }

    @Test
    fun rejectsNonFlixVisionPageReferersAndMalformedTitles() {
        assertTrue(FlixVisionStreams.parseDirectStreams("/api/s/a", "https://evil.example/watch/x").isEmpty())
        assertNull(FlixVisionStreams.watchPageUrl("!!!", null, "movie", 1, 1))
        assertNull(FlixVisionStreams.watchPageUrl("Title", null, "tv", 0, 0))
    }
}
