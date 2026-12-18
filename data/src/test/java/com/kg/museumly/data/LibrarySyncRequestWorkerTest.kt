package com.kg.museumly.data
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.common.util.concurrent.SettableFuture
import com.kg.museumly.data.sync.LibrarySyncRequestWorker
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LibrarySyncRequestWorkerTest {

    private val params = mockk<WorkerParameters>(relaxed = true)

    @Test
    fun `request worker waits for enqueue confirmation`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val workManager = mockk<WorkManager>()
        val operation = mockk<Operation>()

        val confirmation =
            SettableFuture.create<Operation.State.SUCCESS>()

        every { operation.result } returns confirmation

        every {
            workManager.enqueue(any<OneTimeWorkRequest>())
        } returns operation

        mockkObject(WorkManager.Companion)

        try {
            every {
                WorkManager.getInstance(context)
            } returns workManager

            val worker = LibrarySyncRequestWorker(context, params)

            val result = async { worker.doWork() }

            testScheduler.runCurrent()

            verify(exactly = 1) {
                workManager.enqueue(any<OneTimeWorkRequest>())
            }
            // enqueue is not confirmed yet.
            assertFalse(result.isCompleted)

            confirmation.set(mockk<Operation.State.SUCCESS>())

            testScheduler.runCurrent()

            assertEquals(WorkResult.success(), result.await())
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }
}