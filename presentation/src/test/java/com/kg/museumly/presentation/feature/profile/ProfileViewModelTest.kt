package com.kg.museumly.presentation.feature.profile

import app.cash.turbine.test
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.UserProfile
import com.kg.museumly.presentation.testutil.FakeArtworkRepository
import com.kg.museumly.presentation.testutil.MainDispatcherRule
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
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
 */
class ProfileViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val signedIn = MutableStateFlow(false)
    private val profile = MutableStateFlow<UserProfile?>(null)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC)

    private val authRepository: AuthRepository = mockk { every { isSignedIn } returns signedIn }
    private val profileRepository: ProfileRepository = mockk {
        every { profile } returns this@ProfileViewModelTest.profile
        coEvery { refresh() } returns ApiResult.Failed(RuntimeException())
    }
    private val artworks = FakeArtworkRepository()

    private fun viewModel() = ProfileViewModel(authRepository, profileRepository, artworks, clock)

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
}
