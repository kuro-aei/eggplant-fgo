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

    @Test fun homeRendersDynamicRowsAndRefreshAction() {
        compose.onNodeWithContentDescription("Refresh languages").assertIsDisplayed()
        compose.onNodeWithContentDescription("About & Credits").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open menu").assertIsDisplayed()
        compose.onAllNodesWithText("Install").fetchSemanticsNodes().let {
            assert(it.size == 2)
        }
    }

    @Test fun topRightInfoOpensAboutAndDrawerOpensGuide() {
        compose.onNodeWithContentDescription("About & Credits").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Navigation").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Open menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Reset to Original").assertIsDisplayed()
        compose.onNodeWithText("How to Use").performClick()
        compose.waitForIdle()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Device tips").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Device tips").performScrollTo().performClick()
        compose.onNodeWithText("Samsung · Keep Shizuku out of Sleeping apps.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Refresh languages").assertIsDisplayed()
    }
}
