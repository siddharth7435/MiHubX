package com.mihubx.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mihubx.app.data.ContinueWatchingEntry
import com.mihubx.app.data.ContinueWatchingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContinueWatchingStoreTest {
    @Test
    fun progressPersistsByStableEpisodeIdAndCanBeRemoved() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("mihubx_continue_watching", 0).edit().clear().commit()
        val store = ContinueWatchingStore(context)
        val first = ContinueWatchingEntry(
            progressId = "series:tt1234567:2:4",
            title = "Example Series",
            mediaType = "tv",
            tmdbId = 42L,
            imdbId = "tt1234567",
            posterUrl = null,
            backdropUrl = null,
            overview = null,
            year = "2024",
            seasonNumber = 2,
            episodeNumber = 4,
            episodeTitle = "The Test",
            positionMs = 31_000L,
            durationMs = 2_700_000L,
        )

        store.put(first)
        assertEquals(first.progressId, store.all().single().progressId)
        assertEquals(42L, store.all().single().toMediaRef().tmdbId)

        store.put(first.copy(positionMs = 71_000L, updatedAt = first.updatedAt + 1))
        assertEquals(1, store.all().size)
        assertEquals(71_000L, store.all().single().positionMs)
        assertNull(store.remove(first.progressId).firstOrNull())
    }
}
