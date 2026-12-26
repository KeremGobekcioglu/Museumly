package com.kg.museumly.data.local

import app.cash.turbine.test
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sessionFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentUserIdTest {
    private val store: FakeTokenStore = FakeTokenStore()

    @Test
    fun followsSignInAccountSwitchAndSignOut() = runTest {
        store.currentUserId { testScheduler.currentTime }.test {
            assertEquals("", awaitItem())
            store.save(sessionFor("a", refreshExpiresAt = Instant.ofEpochSecond(10)))
            assertEquals("a", awaitItem())
            store.save(sessionFor("b", refreshExpiresAt = Instant.ofEpochSecond(20)))
            assertEquals("b", awaitItem())
            // Past a's deadline: its timer must be gone.
            testScheduler.advanceTimeBy(11_000)
            expectNoEvents()
            store.clear()
            assertEquals("", awaitItem())
        }
    }

    @Test
    fun expiredAccessTokenWithLiveSessionKeepsTheOwner() = runTest {
        store.save(sessionFor("a", accessExpiresAtSeconds = 2, refreshExpiresAt = Instant.ofEpochSecond(100)))
        store.currentUserId { testScheduler.currentTime }.test {
            assertEquals("a", awaitItem())
            // The access token expires while we collect.
            testScheduler.advanceTimeBy(50_000)
            testScheduler.runCurrent()
            expectNoEvents()
        }
        // And for a reader that starts after it expired.
        assertEquals("a", store.currentUserId { 50_000L }.first())
    }

    @Test
    fun sessionAtOrPastItsDeadlineMeansGuest() = runTest {
        store.save(sessionFor("a", refreshExpiresAt = Instant.ofEpochSecond(2)))
        assertEquals("a", store.currentUserId { 1_999L }.first())
        assertEquals("", store.currentUserId { 2_000L }.first())
        assertEquals("", store.currentUserId { 2_001L }.first())
    }

    @Test
    fun switchesToGuestAtDeadlineWithoutAnotherSessionEmission() = runTest {
        store.save(sessionFor("a", refreshExpiresAt = Instant.ofEpochSecond(2)))
        store.currentUserId { 1500L + testScheduler.currentTime }.test {
            assertEquals("a", awaitItem())
            testScheduler.advanceTimeBy(499)
            testScheduler.runCurrent()
            expectNoEvents()
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            assertEquals("", expectMostRecentItem())
        }
        // Only ownership ends. The stored session is left alone.
        assertEquals("a", store.session.value?.userId)
    }

    @Test
    fun rotatedSessionForTheSameUserOnlyMovesTheDeadline() = runTest {
        store.save(sessionFor("a", accessExpiresAtSeconds = 1, refreshExpiresAt = Instant.ofEpochSecond(10)))
        store.currentUserId { testScheduler.currentTime }.test {
            assertEquals("a", awaitItem())
            store.save(sessionFor("a", accessExpiresAtSeconds = 5, refreshExpiresAt = Instant.ofEpochSecond(20)))
            testScheduler.runCurrent()
            expectNoEvents()
            // Past the old deadline.
            testScheduler.advanceTimeBy(15_000)
            testScheduler.runCurrent()
            expectNoEvents()
            testScheduler.advanceTimeBy(5_000)
            testScheduler.runCurrent()
            assertEquals("", expectMostRecentItem())
        }
    }
}
