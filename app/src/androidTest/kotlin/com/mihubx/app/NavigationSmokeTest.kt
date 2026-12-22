package com.mihubx.app

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun backReturnsToPreviousTabAndHomeDoesNotImmediatelyExit() {
        compose.onNodeWithTag("nav-search").performClick()
        compose.waitForIdle()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("screen-heading").assertTextEquals("HOME")

        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("You're already at Home.").assertExists()
    }

    @Test
    fun allPrimaryDestinationsOpenFromPhoneNavigation() {
        val destinations = listOf(
            "home" to "HOME",
            "movies" to "MOVIES",
            "series" to "SERIES",
            "discover" to "DISCOVER",
            "search" to "SEARCH",
            "library" to "LIBRARY",
            "add-ons" to "ADD-ONS",
            "settings" to "SETTINGS",
        )
        destinations.forEach { (tag, heading) ->
            val destination = compose.onNodeWithTag("nav-$tag")
            destination.performScrollTo()
            destination.performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("screen-heading").assertTextEquals(heading)
        }
    }
}
