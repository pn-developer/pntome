package dev.pntome.app.ui.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.pntome.app.ui.pairing.PairingContent
import dev.pntome.app.ui.pairing.PairingUiState
import dev.pntome.app.ui.theme.PNTomeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Settings screen (pairing + document buttons) and the document viewer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settingsShowsPairingAndOpensDocuments() {
        val opened = mutableListOf<AppDocument>()
        composeRule.setContent {
            PNTomeTheme(dynamicColor = false) {
                PairingContent(
                    state = PairingUiState.Idle(paired = null),
                    onStartPairing = {},
                    onConfirm = {},
                    onCancel = {},
                    onUnpair = {},
                    onOpenDocument = { opened += it },
                )
            }
        }
        composeRule.onNodeWithText("Settings").assertExists()
        composeRule.onNodeWithText("Pair").assertExists()
        composeRule.onNodeWithText("About").performClick()
        composeRule.onNodeWithText("License").performClick()
        composeRule.onNodeWithText("Help").performClick()
        assertEquals(listOf(AppDocument.ABOUT, AppDocument.LICENSE, AppDocument.HELP), opened)
    }

    @Test
    fun documentRendersBlocksAndGoesBack() {
        var back = 0
        composeRule.setContent {
            PNTomeTheme(dynamicColor = false) {
                DocumentContent(
                    title = "Help",
                    blocks = listOf(DocBlock.Heading("Sync"), DocBlock.Bullet("Tap Sync now.")),
                    onBack = { back++ },
                )
            }
        }
        composeRule.onNodeWithText("Sync").assertExists()
        composeRule.onNodeWithText("Tap Sync now.").assertExists()
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }
}
