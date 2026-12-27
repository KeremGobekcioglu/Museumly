package com.kg.museumly.data

import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.SyncResult
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.fail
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

    // L1
    @Test
    fun `whileNoSync waits for a running sync`() = runTest {
        val letSyncFinish = CompletableDeferred<Unit>()
        val events: MutableList<String> = mutableListOf()
        coEvery { syncer.sync() } coAnswers {
            events.add("sync started")
            letSyncFinish.await()
            events.add("sync ended")
            SyncResult.SUCCESS
        }
        launch { execution.sync() }
        testScheduler.runCurrent()

        val action: Deferred<String> = async {
            execution.whileNoSync {
                events.add("action")
                "answer"
            }
        }
        testScheduler.runCurrent()
        assertEquals(listOf("sync started"), events)

        letSyncFinish.complete(Unit)
        assertEquals("answer", action.await())
        assertEquals(listOf("sync started", "sync ended", "action"), events)
    }

    // L1
    @Test
    fun `a new sync waits for the action`() = runTest {
        val letActionFinish = CompletableDeferred<Unit>()
        val events: MutableList<String> = mutableListOf()
        coEvery { syncer.sync() } coAnswers {
            events.add("sync")
            SyncResult.SUCCESS
        }
        launch {
            execution.whileNoSync {
                events.add("action started")
                letActionFinish.await()
                events.add("action ended")
            }
        }
        testScheduler.runCurrent()

        val syncing: Deferred<SyncResult> = async { execution.sync() }
        testScheduler.runCurrent()
        assertEquals(listOf("action started"), events)

        letActionFinish.complete(Unit)
        assertEquals(SyncResult.SUCCESS, syncing.await())
        assertEquals(listOf("action started", "action ended", "sync"), events)
    }

    // L1
    @Test
    fun `a failing action reaches the caller and frees the lock`() = runTest {
        coEvery { syncer.sync() } returns SyncResult.SUCCESS
        val failure = IllegalStateException("action failed")

        try {
            execution.whileNoSync<Unit> { throw failure }
            fail("The failure was swallowed")
        } catch (e: IllegalStateException) {
            // Coroutines may copy an exception to add a stack trace.
            assertSame(failure, e.cause ?: e)
        }

        val result: SyncResult? = withTimeoutOrNull(1_000) { execution.sync() }
        assertEquals("The lock is still held", SyncResult.SUCCESS, result)
    }
}
