package com.kg.museumly.presentation.feature.profile.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kg.museumly.domain.DeletionResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compares with the literal texts, not the string ids: a wrong id must fail here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DeletionSheetsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val calls: MutableList<String> = mutableListOf()

    // B1
    @Test
    fun confirmSheet_namesTheAccountAndSaysWhatHappens() {
        composeRule.setContent {
            ConfirmDeletionContent(email = "ali@gmail.com", onConfirm = {}, onCancel = {})
        }

        composeRule.onNodeWithText("Delete your account?").assertIsDisplayed()
        val lines: List<String> = listOf(
            "The Museumly account ali@gmail.com will be deleted for good. This can't be undone.",
            "Your profile, favorites and shares",
            "Changes that aren't synced yet",
            "Your Google account stays",
            "If the connection drops, we finish it the next time you open the app online, " +
                "even if another account is signed in.",
        )
        for (line: String in lines) {
            // Substring: a bullet in front of a line is fine.
            composeRule.onNodeWithText(line, substring = true).assertIsDisplayed()
        }
    }

    // B1
    @Test
    fun confirmSheet_eachButtonCallsOnlyItsOwnCallback() {
        composeRule.setContent {
            ConfirmDeletionContent(
                email = "ali@gmail.com",
                onConfirm = { calls.add("confirm") },
                onCancel = { calls.add("cancel") },
            )
        }

        composeRule.onNodeWithText("Delete account").performClick()
        composeRule.runOnIdle { assertEquals(listOf("confirm"), calls) }

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.runOnIdle { assertEquals(listOf("confirm", "cancel"), calls) }
    }

    // B3
    @Test
    fun resultSheet_tellsWhatReallyHappened() {
        val texts: Map<DeletionResult, Pair<String, String>> = mapOf(
            DeletionResult.DELETED to Pair(
                "Your account was deleted",
                "You can keep browsing as a guest.",
            ),
            DeletionResult.UNCONFIRMED to Pair(
                "Not confirmed yet",
                "We couldn't confirm whether your account was deleted. " +
                    "We'll try again the next time you open the app online.",
            ),
            DeletionResult.REMOVED_FROM_DEVICE_ONLY to Pair(
                "Not confirmed",
                "We removed your data from this device. " +
                    "We couldn't confirm whether your Museumly account was deleted.",
            ),
            DeletionResult.NEEDS_SIGN_IN to Pair(
                "Sign in to finish",
                "We couldn't send the request. Sign in with this account again to finish the deletion.",
            ),
            DeletionResult.OFFLINE to Pair(
                "You're offline",
                "Nothing was deleted. Connect to the internet and try again.",
            ),
            DeletionResult.ACCOUNT_CHANGED to Pair(
                "Nothing was deleted",
                "This account isn't signed in any more.",
            ),
            DeletionResult.NOT_SAVED to Pair(
                "Nothing was deleted",
                "Something went wrong on this phone. Try again.",
            ),
        )
        var shown: DeletionResult by mutableStateOf(DeletionResult.DELETED)
        composeRule.setContent { DeletionResultContent(result = shown, onClose = {}) }

        // All entries, so a new result without a text fails here.
        for (result: DeletionResult in DeletionResult.entries) {
            composeRule.runOnIdle { shown = result }
            val (title: String, body: String) = texts.getValue(result)

            composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(body).assertIsDisplayed()
            val success: Int = if (result == DeletionResult.DELETED) 1 else 0
            composeRule.onAllNodesWithText("Your account was deleted").assertCountEquals(success)
        }
    }

    // B3
    @Test
    fun resultSheet_itsButtonClosesIt() {
        composeRule.setContent {
            DeletionResultContent(result = DeletionResult.DELETED, onClose = { calls.add("close") })
        }

        composeRule.onNodeWithText("OK").performClick()

        composeRule.runOnIdle { assertEquals(listOf("close"), calls) }
    }
}
