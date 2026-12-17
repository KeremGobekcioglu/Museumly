package com.kg.museumly.data.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.kg.museumly.data.BuildConfig
import com.kg.museumly.domain.LibrarySyncScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class WorkManagerLibrarySyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : LibrarySyncScheduler {

    // All sync requests share one name so rapid changes replace pending work.
    private companion object {
        const val WORK_NAME = "library-sync-request"
        const val CHANGE_DELAY_SECONDS = 2L
        const val TAG = "LibrarySyncScheduler"
    }

    override fun requestNow() {
        enqueue(
            delaySeconds = 0L,
            reason = "immediate"
        )
    }

    override fun requestAfterChange() {
        enqueue(
            delaySeconds = CHANGE_DELAY_SECONDS,
            reason = "local change"
        )
    }

    private fun enqueue(delaySeconds: Long, reason: String)
    {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<LibrarySyncRequestWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .build()

        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "Requesting sync: reason=$reason, delay=${delaySeconds}s"
            )
        }

        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}