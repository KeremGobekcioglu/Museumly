package com.kg.museumly.app

import androidx.lifecycle.LifecycleOwner
import com.kg.museumly.ForegroundSyncObserver
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LibrarySyncScheduler
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.NetworkMonitor
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionRecord
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundSyncObserverTest {

    private val authRepository = mockk<AuthRepository>()
    private val scheduler = mockk<LibrarySyncScheduler>(
        relaxed = true
    )
    private val owner = mockk<LifecycleOwner>()
    private val events: MutableList<String> = mutableListOf()
    private val online: MutableStateFlow<Boolean> = MutableStateFlow(true)
    private val networkMonitor = object : NetworkMonitor {
        override val isOnline: StateFlow<Boolean> = online
    }
    private val accountDeletion = object : AccountDeletion {
        override suspend fun request(userId: String): DeletionResult {
            error("The observer must not start a deletion")
        }

        override suspend fun finishLocalWork() {
            events.add("local work started")
            yield()
            events.add("local work ended")
        }

        override suspend fun retryPending() {
            events.add("retry")
        }

        // The observer uses none of these.
        override val notices: Flow<List<DeletionRecord>> = flowOf(emptyList())

        override suspend fun dismissReminder(userId: String) {
            error("not used here")
        }

        override suspend fun guardLogin(
            login: suspend () -> AuthSession?,
            open: suspend (AuthSession) -> Boolean,
        ): LoginResult {
            error("not used here")
        }

        override suspend fun requestWith(session: AuthSession): DeletionResult {
            error("not used here")
        }
    }

    @Test
    fun `signed-in foreground entry requests sync once`() = runTest {
        every {
            authRepository.isSignedIn
        } returns flowOf(true)

        val observer = ForegroundSyncObserver(
            authRepository,
            scheduler,
            accountDeletion,
            networkMonitor,
            this
        )

        observer.onStart(owner)

        testScheduler.runCurrent()

        verify(exactly = 1) {
            scheduler.requestNow()
        }

        verify(exactly = 0) {
            scheduler.requestAfterChange()
        }
    }

    @Test
    fun `guest foreground entry does not request sync`() = runTest {
        every {
            authRepository.isSignedIn
        } returns flowOf(false)

        val observer = ForegroundSyncObserver(
            authRepository,
            scheduler,
            accountDeletion,
            networkMonitor,
            this
        )

        observer.onStart(owner)

        testScheduler.runCurrent()

        verify(exactly = 0) {
            scheduler.requestNow()
        }

        verify(exactly = 0) {
            scheduler.requestAfterChange()
        }
    }

    private fun TestScope.observerFor(signedIn: Boolean): ForegroundSyncObserver {
        every { authRepository.isSignedIn } returns flowOf(signedIn)
        every { scheduler.requestNow() } answers { events.add("sync requested") }
        return ForegroundSyncObserver(
            authRepository,
            scheduler,
            accountDeletion,
            networkMonitor,
            // Work that is still waiting at the end must not keep the test open.
            backgroundScope,
        )
    }

    // U2
    @Test
    fun `start finishes local work, requests a sync, then retries deletions`() = runTest {
        observerFor(signedIn = true).onStart(owner)
        testScheduler.runCurrent()

        assertEquals(
            listOf("local work started", "local work ended", "sync requested", "retry"),
            events,
        )
    }

    // U2
    @Test
    fun `guest start does the same without a sync request`() = runTest {
        observerFor(signedIn = false).onStart(owner)
        testScheduler.runCurrent()

        assertEquals(listOf("local work started", "local work ended", "retry"), events)
    }

    // U3
    @Test
    fun `offline start retries once when the internet comes`() = runTest {
        online.value = false
        observerFor(signedIn = true).onStart(owner)
        testScheduler.runCurrent()
        val offlineEvents: List<String> = listOf("local work started", "local work ended", "sync requested")
        assertEquals(offlineEvents, events)

        // The second round is another change from offline to online in the same visit.
        for (round: Int in 1..2) {
            online.value = true
            testScheduler.runCurrent()
            assertEquals("Round $round", offlineEvents + "retry", events)
            online.value = false
            testScheduler.runCurrent()
        }
    }

    // U4
    @Test
    fun `stop while offline cancels the retry and the next start runs everything`() = runTest {
        online.value = false
        val observer: ForegroundSyncObserver = observerFor(signedIn = true)
        observer.onStart(owner)
        testScheduler.runCurrent()
        val offlineEvents: List<String> = listOf("local work started", "local work ended", "sync requested")

        observer.onStop(owner)
        online.value = true
        testScheduler.runCurrent()
        assertEquals(offlineEvents, events)

        observer.onStart(owner)
        testScheduler.runCurrent()
        assertEquals(offlineEvents + offlineEvents + "retry", events)
    }
}
