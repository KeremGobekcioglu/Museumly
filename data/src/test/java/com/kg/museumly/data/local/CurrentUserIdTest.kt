package com.kg.museumly.data.local

import app.cash.turbine.test
import com.kg.museumly.domain.AuthTokenStoreInterface
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentUserIdTest {
    private val tokens = MutableStateFlow<String?>(null)
    private val store = mockk<AuthTokenStoreInterface> {
        every { token } returns tokens
    }

    @Test
    fun followsSignInAccountSwitchAndSignOut() = runTest {
        store.currentUserId { testScheduler.currentTime }.test {
            assertEquals("", awaitItem())
            tokens.value = tokenWithPayload("""{"sub":"a","exp":10}""")
            assertEquals("a", awaitItem())
            tokens.value = tokenWithPayload("""{"sub":"b","exp":20}""")
            assertEquals("b", awaitItem())
            testScheduler.advanceTimeBy(11_000)
            expectNoEvents()
            tokens.value = null
            assertEquals("", awaitItem())
        }
    }

    @Test
    fun unusableTokenOrMissingSubjectMeansGuest() = runTest {
        val unusableTokens = listOf(
            "garbage",
            tokenWithPayload("""{"sub":"a","exp":1}"""),
            tokenWithPayload("""{"sub":"a"}"""),
            tokenWithPayload("""{"exp":10}""")
        )
        for (token in unusableTokens) {
            tokens.value = token
            assertEquals("", store.currentUserId { 1000L }.first())
        }
    }

    @Test
    fun switchesToGuestAtExpiryWithoutAnotherTokenEmission() = runTest {
        tokens.value = tokenWithPayload("""{"sub":"a","exp":2}""")
        store.currentUserId { 1500L + testScheduler.currentTime }.test {
            assertEquals("a", awaitItem())
            testScheduler.advanceTimeBy(499)
            expectNoEvents()
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            assertEquals("", expectMostRecentItem())
        }
    }
}
