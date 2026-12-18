package com.kg.museumly.app

import androidx.lifecycle.LifecycleOwner
import com.kg.museumly.ForegroundSyncObserver
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.LibrarySyncScheduler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ForegroundSyncObserverTest {

    private val authRepository = mockk<AuthRepository>()
    private val scheduler = mockk<LibrarySyncScheduler>(
        relaxed = true
    )
    private val owner = mockk<LifecycleOwner>()

    @Test
    fun `signed-in foreground entry requests sync once`() = runTest {
        every {
            authRepository.isSignedIn
        } returns flowOf(true)

        val observer = ForegroundSyncObserver(
            authRepository,
            scheduler,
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
}