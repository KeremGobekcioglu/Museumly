package com.kg.museumly.data

import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.data.remote.museumly.toMeResponse
import com.kg.museumly.data.testutil.FakeMuseumlyApi
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeRefreshApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.awaitDuring
import com.kg.museumly.data.testutil.createLibrary
import com.kg.museumly.data.testutil.errorAnswer
import com.kg.museumly.data.testutil.fillLibrary
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.data.testutil.rowsOf
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Protects that the cached profile only ever belongs to the signed-in user, however the login ended. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileOwnerTest {
    private val ali: AuthSession = sessionFor("ali")

    private class Phone(session: AuthSession?, profile: UserProfile? = profileFor("ali")) {
        val tokens = FakeTokenStore()
        val profiles = FakeProfileStore(profile)
        val api = FakeMuseumlyApi(sessionFor("ali"))
        val repository = ProfileRepositoryImpl(api, profiles, tokens)

        init {
            tokens.session.value = session
        }
    }

    /** Runs observeOwner until the test ends, like the app does. */
    private fun TestScope.observeOwner(phone: Phone) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { phone.repository.observeOwner() }
        runCurrent()
    }

    // X1
    @Test
    fun refusedRefresh_closesTheSessionFirstAndKeepsTheRows() = runBlocking {
        val phone = Phone(ali)
        val refreshApi = FakeRefreshApi()
        refreshApi.answer = { errorAnswer(401, "INVALID_REFRESH_TOKEN") }
        val refresher = SessionRefresher(phone.tokens, refreshApi, NetworkModule.provideJson())
        val database: MuseumDatabase = createLibrary()
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(20_000) {
                database.fillLibrary("ali")
                val rows: List<Any?> = database.rowsOf("ali")
                // Unconfined: runs inside the write itself, so it sees the session of that moment.
                val sessionAtRemoval = CompletableDeferred<AuthSession?>()
                background.launch(Dispatchers.Unconfined) {
                    phone.profiles.state.collect { cached: UserProfile? ->
                        if (cached == null) {
                            sessionAtRemoval.complete(phone.tokens.session.value)
                        }
                    }
                }
                val observing: Deferred<Unit> = background.async { phone.repository.observeOwner() }

                assertNull(background.async { refresher.freshToken(ali.accessToken) }.await())

                assertNull(awaitDuring(observing) { sessionAtRemoval.await() })
                assertNull(phone.tokens.session.value)
                assertEquals(rows, database.rowsOf("ali"))
            }
        } finally {
            background.cancel()
            database.close()
        }
    }

    // X2
    @Test
    fun deadlineWhileTheAppRuns_removesTheProfile() = runTest {
        val deadline: Instant = Instant.now().plusMillis(500)
        val phone = Phone(sessionFor("ali", refreshExpiresAt = deadline))
        observeOwner(phone)

        // Virtual time wakes the flow, but a check inside the write reads the real clock.
        // Both have to be past the deadline, as they are on a real phone.
        while (Instant.now().isBefore(deadline)) {
            Thread.sleep(10)
        }
        testScheduler.advanceTimeBy(501)
        runCurrent()

        assertNull(phone.profiles.state.value)
    }

    // X2
    @Test
    fun deadlineBeforeTheStart_removesTheProfile() = runTest {
        val phone = Phone(sessionFor("ali", refreshExpiresAt = Instant.ofEpochSecond(1L)))

        observeOwner(phone)

        assertNull(phone.profiles.state.value)
    }

    // X3
    @Test
    fun atTheStart_onlyTheSignedInUsersProfileStays() = runTest {
        val guest = Phone(session = null)
        observeOwner(guest)
        assertNull(guest.profiles.state.value)

        val signedIn = Phone(ali)
        observeOwner(signedIn)
        assertEquals(profileFor("ali"), signedIn.profiles.state.value)
    }

    // X4
    @Test
    fun newSignInRightBeforeTheWrite_keepsItsProfile() = runTest {
        for (next: String in listOf("ali", "bora")) {
            val phone = Phone(ali)
            observeOwner(phone)
            val newProfile: UserProfile = profileFor(next).copy(memberNumber = 8)
            var reachedTheWrite = false
            phone.profiles.beforeWrite = {
                reachedTheWrite = true
                phone.tokens.session.value = sessionFor(next).copy(refreshToken = "R2")
                phone.profiles.state.value = newProfile
            }

            phone.tokens.clear()
            runCurrent()

            assertTrue("$next: the ended login was not noticed", reachedTheWrite)
            assertEquals(newProfile, phone.profiles.state.value)
        }
    }

    // X5
    @Test
    fun loginThatEndsDuringMe_leavesNothingCached() = runTest {
        val phone = Phone(ali)
        observeOwner(phone)
        val meRequested = CompletableDeferred<Unit>()
        val letMeAnswer = CompletableDeferred<Unit>()
        phone.api.meAnswer = {
            meRequested.complete(Unit)
            letMeAnswer.await()
            profileFor("ali").toMeResponse()
        }
        val refreshing: Deferred<ApiResult<UserProfile>> = async { phone.repository.refresh() }
        meRequested.await()

        phone.tokens.clear()
        runCurrent()
        letMeAnswer.complete(Unit)

        assertTrue(refreshing.await() is ApiResult.Failed)
        runCurrent()
        assertNull(phone.profiles.state.value)
    }

    // X6
    @Test
    fun expiredAccessToken_removesNothing() = runTest {
        val phone = Phone(sessionFor("ali", accessExpiresAtSeconds = 1L))
        observeOwner(phone)
        assertEquals(profileFor("ali"), phone.profiles.state.value)

        // Its refresh replaces the tokens, not the user.
        assertTrue(phone.tokens.replaceIf("refresh-ali", ali.copy(refreshToken = "R2")))
        runCurrent()
        assertEquals(profileFor("ali"), phone.profiles.state.value)
    }

    // X6
    @Test
    fun failedWrite_doesNotEndTheWatching() = runTest {
        val phone = Phone(ali)
        observeOwner(phone)
        phone.profiles.failOnClearUnless = true
        phone.tokens.clear()
        runCurrent()

        phone.profiles.failOnClearUnless = false
        phone.tokens.signIn("bora")
        runCurrent()

        assertNull(phone.profiles.state.value)
    }
}
