package com.eggplant.fgo

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp")
class EggplantScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun homeAndMissingGameDialog() {
        compose.onNodeWithText("UI & Game Data (English)").assertIsDisplayed()
        compose.onNodeWithText("Story (English)").assertIsDisplayed()
        compose.onAllNodesWithText("Install")[0].performClick()
        val message = "Fate/Grand Order JP was not found on this device."
        compose.waitUntil(5000) {
            runCatching { compose.onNodeWithText(message).assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("UI & Game Data (English)").assertIsDisplayed()
    }

    @Test fun topRightInfoOpensAboutAndDrawerOpensGuide() {
        // Top-right ⓘ button opens About & Credits directly
        compose.onNodeWithContentDescription("About & Credits").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Quick Navigation").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        // ☰ drawer opens white menu with How to Use, Restore Original JP, About & Credits
        compose.onNodeWithContentDescription("Open menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Restore Original JP").assertIsDisplayed()
        compose.onNodeWithText("How to Use").performClick()
        compose.waitForIdle()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Show device tips").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Show device tips").performScrollTo().performClick()
        compose.onNodeWithText("Samsung · Keep Shizuku out of Sleeping apps.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Story (English)").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Story (English)").assertIsDisplayed()
    }
}
