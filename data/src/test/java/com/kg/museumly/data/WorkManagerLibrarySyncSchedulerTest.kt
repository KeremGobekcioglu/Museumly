package com.kg.museumly.data
import android.annotation.SuppressLint
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.kg.museumly.data.sync.LibrarySyncRequestWorker
import com.kg.museumly.data.sync.WorkManagerLibrarySyncScheduler
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class WorkManagerLibrarySyncSchedulerTest {
    @SuppressLint("RestrictedApi")
    @Test
    fun `scheduler replaces connected requests with the correct delays`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workManager = mockk<WorkManager>()

        val requests = mutableListOf<OneTimeWorkRequest>()

        mockkObject(WorkManager.Companion)

        try {
            every {
                WorkManager.getInstance(context)
            } returns workManager

            every {
                workManager.enqueueUniqueWork(
                    "library-sync-request",
                    ExistingWorkPolicy.REPLACE,
                    capture(requests)
                )
            } returns mockk()

            val scheduler = WorkManagerLibrarySyncScheduler(context)

            scheduler.requestNow()
            scheduler.requestAfterChange()

            verify(exactly = 2) {
                workManager.enqueueUniqueWork(
                    "library-sync-request",
                    ExistingWorkPolicy.REPLACE,
                    any<OneTimeWorkRequest>()
                )
            }

            assertEquals(2, requests.size)

            assertEquals(0L, requests[0].workSpec.initialDelay)
            assertEquals(2000L, requests[1].workSpec.initialDelay)

            for (request in requests) {
                assertEquals(
                    NetworkType.CONNECTED,
                    request.workSpec.constraints.requiredNetworkType
                )

                assertEquals(
                    LibrarySyncRequestWorker::class.java.name,
                    request.workSpec.workerClassName
                )
            }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }
}