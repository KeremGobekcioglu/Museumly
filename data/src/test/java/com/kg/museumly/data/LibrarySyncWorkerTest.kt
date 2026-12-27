package com.kg.museumly.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.LibrarySyncWorker
import com.kg.museumly.data.sync.SyncResult
import com.kg.museumly.domain.AccountDeletion
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config


@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LibrarySyncWorkerTest {

    private val execution = mockk<LibrarySyncExecution>()
    private val accountDeletion = mockk<AccountDeletion>(relaxed = true)
    private val params = mockk<WorkerParameters>(relaxed = true)

    @Test
    fun `worker maps every sync result to the correct work result`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val cases = listOf(
            SyncResult.SUCCESS to WorkResult.success(),
            SyncResult.RETRY to WorkResult.retry(),
            SyncResult.FAILURE to WorkResult.failure()
        )

        for ((syncResult, expected) in cases) {
            coEvery { execution.sync() } returns syncResult

            val worker = LibrarySyncWorker(context, params, execution, accountDeletion)

            val actual = worker.doWork()

            assertEquals(syncResult.name, expected, actual)
        }
    }

    // U1
    @Test
    fun `local deletion work runs before and after the sync`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cases: Map<SyncResult, WorkResult> = mapOf(
            SyncResult.SUCCESS to WorkResult.success(),
            SyncResult.RETRY to WorkResult.retry(),
            SyncResult.FAILURE to WorkResult.failure(),
        )
        for ((syncResult: SyncResult, expected: WorkResult) in cases) {
            val events: MutableList<String> = mutableListOf()
            coEvery { accountDeletion.finishLocalWork() } coAnswers {
                events.add("local work started")
                yield()
                events.add("local work ended")
            }
            coEvery { execution.sync() } coAnswers {
                events.add("sync started")
                yield()
                events.add("sync ended")
                syncResult
            }

            val actual: WorkResult = LibrarySyncWorker(context, params, execution, accountDeletion).doWork()

            assertEquals(
                listOf(
                    "local work started", "local work ended",
                    "sync started", "sync ended",
                    "local work started", "local work ended",
                ),
                events,
            )
            assertEquals(expected, actual)
        }
    }
}
