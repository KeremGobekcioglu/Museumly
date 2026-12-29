package com.kg.museumly.presentation.feature.profile

import app.cash.turbine.test
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import com.kg.museumly.domain.model.UserProfile
import com.kg.museumly.presentation.testutil.FakeAccountDeletion
import com.kg.museumly.presentation.testutil.FakeArtworkRepository
import com.kg.museumly.presentation.testutil.MainDispatcherRule
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Protects what the ticket shows: signed out never shows a cached profile, signed in
 * formats member no./date, nulls stay null, and /me is refreshed only when signed in.
 * Also the delete button and the cards for deletions that aren't confirmed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val signedIn = MutableStateFlow(false)
    private val profile = MutableStateFlow<UserProfile?>(null)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC)

    /** Who is signed in while signedIn is true. */
    private val userId = MutableStateFlow("id")
    private val signedInUser: Flow<String?> =
        combine(signedIn, userId) { isSignedIn: Boolean, id: String -> if (isSignedIn) id else null }

    private val authRepository: AuthRepository = mockk {
        every { isSignedIn } returns signedIn
        every { signedInUserId } returns signedInUser
    }
    private val profileRepository: ProfileRepository = mockk {
        every { profile } returns this@ProfileViewModelTest.profile
        coEvery { refresh() } returns ApiResult.Failed(RuntimeException())
    }
    private val artworks = FakeArtworkRepository()
    private val accountDeletion = FakeAccountDeletion()

    private fun viewModel() =
        ProfileViewModel(authRepository, profileRepository, artworks, accountDeletion, clock)

    private val ada = UserProfile(
        id = "id", email = "a@b.c", memberNumber = 412,
        displayName = "Ada Lovelace", pictureUrl = null,
        createdAt = Instant.parse("2026-11-01T08:00:00.123456Z"),
    )

    @Test
    fun signedOut_hidesCachedProfile_andSkipsRefresh() = runTest {
        profile.value = ada
        val vm = viewModel()
        vm.state.test {
            val state: ProfileUiState = expectMostRecentItem()
            assertFalse(state.isSignedIn)
            assertNull(state.name)
            assertEquals("29 Nov", state.visitDay)
        }
        coVerify(exactly = 0) { profileRepository.refresh() }
    }

    @Test
    fun signedIn_formatsTicketFields_andRefreshes() = runTest {
        signedIn.value = true
        profile.value = ada
        val vm = viewModel()
        vm.state.test {
            val state: ProfileUiState = expectMostRecentItem()
            assertTrue(state.isSignedIn)
            assertEquals("Ada Lovelace", state.name)
            assertEquals("0412", state.memberNumber)
            assertEquals("November 2026", state.memberSince)
            assertNull(state.photoUrl)
        }
        coVerify(exactly = 1) { profileRepository.refresh() }
    }

    @Test
    fun signedIn_withoutCache_showsEmptyFields() = runTest {
        signedIn.value = true
        val vm = viewModel()
        vm.state.test {
            val state: ProfileUiState = expectMostRecentItem()
            assertTrue(state.isSignedIn)
            assertNull(state.memberNumber)
            assertNull(state.memberSince)
        }
    }

    @Test
    fun favoritesClicked_emitsOpenFavorites() = runTest {
        val vm = viewModel()
        vm.effects.test {
            vm.onIntent(ProfileIntent.FavoritesClicked)
            assertEquals(ProfileEffect.OpenFavorites, awaitItem())
        }
    }

    @Test
    fun sharedClicked_emitsOpenShared() = runTest {
        val vm = viewModel()
        vm.effects.test {
            vm.onIntent(ProfileIntent.SharedClicked)
            assertEquals(ProfileEffect.OpenShared, awaitItem())
        }
    }

    @Test
    fun signOutClicked_signsOut() = runTest {
        coEvery { authRepository.signOut() } just Runs
        val vm = viewModel()

        vm.onIntent(ProfileIntent.SignOutClicked)

        coVerify(exactly = 1) { authRepository.signOut() }
    }

    @Test
    fun sharedCount_followsShareHistory() = runTest {
        val vm = viewModel()
        vm.state.test {
            assertEquals(0, expectMostRecentItem().sharedCount)
            artworks.markShared("met:1")
            artworks.markShared("met:2")
            artworks.markShared("met:1")
            assertEquals(2, expectMostRecentItem().sharedCount)
        }
    }

    // --- Delete account ---

    private val bora: UserProfile = ada.copy(id = "bora", email = "bora@b.c")

    private fun signIn(user: UserProfile) {
        profile.value = user
        userId.value = user.id
        signedIn.value = true
    }

    private fun signOut() {
        signedIn.value = false
        profile.value = null
    }

    /** Profile is on screen until the test ends. */
    private fun TestScope.openProfile(): ProfileViewModel {
        val vm: ProfileViewModel = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    /** The state once everything that can run has run. */
    private fun TestScope.after(vm: ProfileViewModel, vararg intents: ProfileIntent): ProfileUiState {
        for (intent: ProfileIntent in intents) {
            vm.onIntent(intent)
            runCurrent()
        }
        runCurrent()
        return vm.state.value
    }

    // B1
    @Test
    fun deleteClicked_asksWithTheCachedEmail() = runTest {
        signIn(ada)
        val vm: ProfileViewModel = openProfile()

        val asked: ProfileUiState = after(vm, ProfileIntent.DeleteClicked)
        assertTrue(asked.showDeleteSheet)
        assertEquals("a@b.c", asked.deleteEmail)
        assertFalse(asked.isDeleting)

        val cancelled: ProfileUiState = after(vm, ProfileIntent.DeleteCancelled)
        assertFalse(cancelled.showDeleteSheet)
        assertFalse(cancelled.isDeleting)
        assertEquals(emptyList<String>(), accountDeletion.requested)
    }

    // B1
    @Test
    fun deleteConfirmed_requestsTheAccountOfTheSheet() = runTest {
        for (boraSignsIn: Boolean in listOf(false, true)) {
            accountDeletion.requested.clear()
            accountDeletion.answer = { CompletableDeferred<DeletionResult>().await() }
            signIn(ada)
            val vm: ProfileViewModel = openProfile()
            after(vm, ProfileIntent.DeleteClicked)
            if (boraSignsIn) {
                signIn(bora)
            }

            val state: ProfileUiState = after(vm, ProfileIntent.DeleteConfirmed)

            assertEquals("Bora signs in: $boraSignsIn", listOf("id"), accountDeletion.requested)
            assertFalse(state.showDeleteSheet)
            assertTrue(state.showWorkingSheet)
            assertTrue(state.isDeleting)
            assertNull(state.deletionResult)
        }
    }

    // B2
    @Test
    fun whileDeleting_moreTapsDoNothing() = runTest {
        accountDeletion.answer = { CompletableDeferred<DeletionResult>().await() }
        signIn(ada)
        val vm: ProfileViewModel = openProfile()
        after(vm, ProfileIntent.DeleteClicked, ProfileIntent.DeleteConfirmed)

        val state: ProfileUiState = after(
            vm,
            ProfileIntent.DeleteConfirmed,
            ProfileIntent.DeleteClicked,
            ProfileIntent.DeleteConfirmed,
        )

        assertEquals(1, accountDeletion.requested.size)
        assertFalse(state.showDeleteSheet)
        assertTrue(state.isDeleting)
    }

    // B2
    @Test
    fun result_appearsWithTheWorkingSheetOpenOrClosed() = runTest {
        for (closesTheSheet: Boolean in listOf(false, true)) {
            val name = "Working sheet closed: $closesTheSheet"
            val letAnswer = CompletableDeferred<DeletionResult>()
            accountDeletion.answer = { letAnswer.await() }
            signIn(ada)
            val vm: ProfileViewModel = openProfile()
            after(vm, ProfileIntent.DeleteClicked, ProfileIntent.DeleteConfirmed)
            if (closesTheSheet) {
                val hidden: ProfileUiState = after(vm, ProfileIntent.WorkingSheetClosed)
                assertFalse(hidden.showWorkingSheet)
                assertTrue(hidden.isDeleting)
                assertNull(hidden.deletionResult)
            }

            // The session closes before the answer comes, as in the real flow.
            signOut()
            letAnswer.complete(DeletionResult.UNCONFIRMED)
            val done: ProfileUiState = after(vm)
            assertEquals(name, DeletionResult.UNCONFIRMED, done.deletionResult)
            assertFalse(name, done.isDeleting)
            assertFalse(name, done.showWorkingSheet)

            val closed: ProfileUiState = after(vm, ProfileIntent.DeletionResultClosed)
            assertNull(name, closed.deletionResult)
        }
    }

    // B4
    @Test
    fun deleteClicked_withoutACachedProfile_loadsItFirst() = runTest {
        signedIn.value = true
        val vm: ProfileViewModel = openProfile()
        val letLoad = CompletableDeferred<Unit>()
        coEvery { profileRepository.refresh() } coAnswers {
            letLoad.await()
            profile.value = ada
            ApiResult.Success(ada)
        }

        assertFalse("Opened without an email", after(vm, ProfileIntent.DeleteClicked).showDeleteSheet)
        letLoad.complete(Unit)

        val state: ProfileUiState = after(vm)
        assertTrue(state.showDeleteSheet)
        assertEquals("a@b.c", state.deleteEmail)
        assertFalse(state.showLoadError)
        after(vm, ProfileIntent.DeleteConfirmed)
        assertEquals(listOf("id"), accountDeletion.requested)
    }

    // B4
    @Test
    fun deleteClicked_failedLoad_showsAnError() = runTest {
        val failures: List<ApiResult<UserProfile>> =
            listOf(ApiResult.Failed(RuntimeException()), ApiResult.Rejected("HTTP 404"))
        for (failure: ApiResult<UserProfile> in failures) {
            signedIn.value = true
            coEvery { profileRepository.refresh() } returns failure
            val vm: ProfileViewModel = openProfile()

            val state: ProfileUiState = after(vm, ProfileIntent.DeleteClicked)
            assertTrue("$failure", state.showLoadError)
            assertFalse("$failure", state.showDeleteSheet)
            assertEquals("$failure", emptyList<String>(), accountDeletion.requested)

            assertFalse("$failure", after(vm, ProfileIntent.LoadErrorClosed).showLoadError)
        }
    }

    // --- Cards for deletions that aren't confirmed ---

    private fun record(user: String, email: String?, state: DeletionState): DeletionRecord {
        return DeletionRecord(userId = user, googleSub = "google-$user", email = email, photoUrl = null, state = state)
    }

    // N4
    @Test
    fun noticeWebClicked_onlyOpensThePage() = runTest {
        accountDeletion.notices.value = listOf(record("id", "a@b.c", DeletionState.REMINDER))
        val vm: ProfileViewModel = openProfile()

        vm.effects.test {
            vm.onIntent(ProfileIntent.NoticeWebClicked)
            assertEquals(ProfileEffect.OpenDeletionPage, awaitItem())
        }

        assertEquals(emptyList<String>(), accountDeletion.dismissed)
        assertEquals(1, vm.state.value.notices.size)
    }

    // N4
    @Test
    fun noticeDismissed_dismissesOnlyThatOne() = runTest {
        accountDeletion.notices.value = listOf(
            record("id", "a@b.c", DeletionState.REMINDER),
            record("bora", "bora@b.c", DeletionState.REMINDER),
        )
        val vm: ProfileViewModel = openProfile()

        after(vm, ProfileIntent.NoticeDismissed("bora"))

        assertEquals(listOf("bora"), accountDeletion.dismissed)
    }

    // N5
    @Test
    fun notices_knowWhoIsSignedIn() = runTest {
        // Bora's record has the same email text, so only the id can tell them apart.
        accountDeletion.notices.value = listOf(
            record("id", "a@b.c", DeletionState.REMINDER),
            record("bora", "a@b.c", DeletionState.DELETION_PENDING),
        )
        val vm: ProfileViewModel = openProfile()
        fun expected(isGuest: Boolean, signedInId: String?): List<DeletionNotice> {
            return listOf(
                DeletionNotice("id", "a•••@b.c", isPending = false, isGuest, isSameUser = signedInId == "id"),
                DeletionNotice("bora", "a•••@b.c", isPending = true, isGuest, isSameUser = signedInId == "bora"),
            )
        }
        assertEquals(expected(isGuest = true, signedInId = null), after(vm).notices)

        signIn(ada)
        assertEquals(expected(isGuest = false, signedInId = "id"), after(vm).notices)

        // The cached profile is not there yet, for example right after the login.
        profile.value = null
        assertEquals(expected(isGuest = false, signedInId = "id"), after(vm).notices)

        signIn(ada.copy(id = "cem"))
        assertEquals(expected(isGuest = false, signedInId = "cem"), after(vm).notices)

        signIn(bora)
        assertEquals(expected(isGuest = false, signedInId = "bora"), after(vm).notices)

        signOut()
        assertEquals(expected(isGuest = true, signedInId = null), after(vm).notices)
    }

    // N7
    @Test
    fun notices_areHiddenWhileDeleting() = runTest {
        val letAnswer = CompletableDeferred<DeletionResult>()
        accountDeletion.answer = { letAnswer.await() }
        accountDeletion.notices.value = listOf(record("bora", "bora@b.c", DeletionState.REMINDER))
        signIn(ada)
        val vm: ProfileViewModel = openProfile()
        val before: List<DeletionNotice> = after(vm).notices
        assertEquals(1, before.size)

        val deleting: ProfileUiState = after(vm, ProfileIntent.DeleteClicked, ProfileIntent.DeleteConfirmed)
        assertTrue(deleting.isDeleting)
        assertEquals(emptyList<DeletionNotice>(), deleting.notices)

        letAnswer.complete(DeletionResult.OFFLINE)
        assertEquals(before, after(vm).notices)
    }
}
