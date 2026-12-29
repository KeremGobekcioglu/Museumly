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
import com.kg.museumly.presentation.feature.profile.DeletionNotice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SIGN_IN: String = "Sign in with this account"
private const val WEB: String = "Request deletion on the web"
private const val DISMISS: String = "Dismiss"

/** Compares with the literal texts, not the string ids: a wrong id must fail here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DeletionNoticeCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val calls: MutableList<String> = mutableListOf()
    private var shown: DeletionNotice by mutableStateOf(notice())

    private fun notice(
        maskedEmail: String? = "a•••@gmail.com",
        isPending: Boolean = false,
        isGuest: Boolean = false,
        isSameUser: Boolean = false,
    ): DeletionNotice {
        return DeletionNotice("ali", maskedEmail, isPending, isGuest, isSameUser)
    }

    private fun showCard() {
        composeRule.setContent {
            DeletionNoticeCard(
                notice = shown,
                onSignIn = { calls.add(SIGN_IN) },
                onOpenWeb = { calls.add(WEB) },
                onDismiss = { calls.add(DISMISS) },
            )
        }
    }

    /** The title, the text, and exactly these buttons, each with its own callback. */
    private fun assertCard(notice: DeletionNotice, title: String, body: String, buttons: List<String>) {
        composeRule.runOnIdle {
            shown = notice
            calls.clear()
        }
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(body).assertIsDisplayed()
        for (button: String in listOf(SIGN_IN, WEB, DISMISS)) {
            if (button in buttons) {
                composeRule.onNodeWithText(button).performClick()
            } else {
                composeRule.onAllNodesWithText(button).assertCountEquals(0)
            }
        }
        composeRule.runOnIdle { assertEquals("$notice", buttons, calls) }
    }

    // N1, N5
    @Test
    fun reminder_hasTheRightTextAndButtonsForWhoIsSignedIn() {
        showCard()

        assertCard(
            notice(isGuest = true),
            "Deletion not confirmed",
            "We couldn't confirm the deletion of a•••@gmail.com. Sign in with that Google account to finish it. " +
                "If the account is already gone, signing in creates a new, empty one.",
            listOf(SIGN_IN, WEB, DISMISS),
        )
        assertCard(
            notice(),
            "Deletion not confirmed",
            "We couldn't confirm the deletion of a•••@gmail.com. " +
                "To finish it, sign out and sign in with that account.",
            listOf(WEB, DISMISS),
        )
        assertCard(
            notice(isSameUser = true),
            "Deletion not confirmed",
            "You asked to delete this account, a•••@gmail.com, but we couldn't confirm it. " +
                "Finish it with Delete account below.",
            listOf(WEB, DISMISS),
        )
    }

    // N1, N6
    @Test
    fun pendingDeletion_isOnlyInformation() {
        showCard()
        val cases: List<DeletionNotice> = listOf(
            notice(isPending = true, isGuest = true),
            notice(isPending = true),
            notice(isPending = true, isSameUser = true),
        )
        for (pending: DeletionNotice in cases) {
            assertCard(
                pending,
                "Deletion pending",
                "Deletion of a•••@gmail.com isn't confirmed yet. We try again each time you open the app online.",
                emptyList(),
            )
        }
    }

    // N3
    @Test
    fun withoutAnEmail_theTextStillReadsWell() {
        showCard()

        assertCard(
            notice(maskedEmail = null, isGuest = true),
            "Deletion not confirmed",
            "We couldn't confirm the deletion of your Museumly account. Sign in with that Google account to finish it. " +
                "If the account is already gone, signing in creates a new, empty one.",
            listOf(SIGN_IN, WEB, DISMISS),
        )
        assertCard(
            notice(maskedEmail = null),
            "Deletion not confirmed",
            "We couldn't confirm the deletion of your Museumly account. " +
                "To finish it, sign out and sign in with that account.",
            listOf(WEB, DISMISS),
        )
        assertCard(
            notice(maskedEmail = null, isSameUser = true),
            "Deletion not confirmed",
            "You asked to delete this account, but we couldn't confirm it. Finish it with Delete account below.",
            listOf(WEB, DISMISS),
        )
        assertCard(
            notice(maskedEmail = null, isPending = true, isGuest = true),
            "Deletion pending",
            "Deletion of your Museumly account isn't confirmed yet. We try again each time you open the app online.",
            emptyList(),
        )
    }
}
