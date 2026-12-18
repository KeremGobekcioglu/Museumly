package com.kg.museumly.data

import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.SyncResult
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertTrue
class LibrarySyncExecutionTest {

    private val syncer = mockk<FavoritesAndSharesSyncer>()
    private val execution = LibrarySyncExecution(syncer)

    @Test
    fun `two sync calls never overlap`() = runTest {
        val release = CompletableDeferred<Unit>()
        var calls = 0

        coEvery { syncer.sync() } coAnswers {
            calls++
            release.await()
            SyncResult.SUCCESS
        }

        val first = launch { execution.sync() }
        val second = launch { execution.sync() }

        testScheduler.runCurrent()

        assertEquals(1, calls)

        release.complete(Unit)

        first.join()
        second.join()

        assertEquals(2, calls)
    }

    @Test
    fun `cancelling a waiting coroutine never starts another sync`() = runTest {
        val release = CompletableDeferred<Unit>()
        var calls = 0

        coEvery { syncer.sync() } coAnswers {
            calls++
            release.await()
            SyncResult.SUCCESS
        }

        val first = launch { execution.sync() }
        val second = launch { execution.sync() }

        testScheduler.runCurrent()

        assertEquals(1, calls)

        second.cancelAndJoin()

        release.complete(Unit)
        first.join()

        testScheduler.runCurrent()

        assertEquals(1, calls)
    }

    @Test
    fun `cancelling a running sync releases the mutex`() = runTest {
        var calls = 0

        coEvery { syncer.sync() } coAnswers {
            calls++

            if (calls == 1) {
                awaitCancellation()
            }

            SyncResult.SUCCESS
        }

        val first = launch { execution.sync() }
        val second = launch { execution.sync() }

        testScheduler.runCurrent()

        assertEquals(1, calls)

        first.cancelAndJoin()

        testScheduler.runCurrent()

        assertEquals(2, calls)
        assertTrue(second.isCompleted)
    }
}