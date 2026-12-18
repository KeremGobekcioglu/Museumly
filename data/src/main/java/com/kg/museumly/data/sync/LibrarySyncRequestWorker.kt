package com.kg.museumly.data.sync


import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import androidx.work.await
import com.kg.museumly.data.BuildConfig

@HiltWorker
class LibrarySyncRequestWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters
) : CoroutineWorker(context,parameters)
{
    override suspend fun doWork(): Result {
        if (BuildConfig.DEBUG) {
            Log.d(
                "LibrarySyncRequest",
                "Starting request, attempt=$runAttemptCount"
            )
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val syncRequest = OneTimeWorkRequestBuilder<LibrarySyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                30,
                TimeUnit.SECONDS
            )
            .build()

        val workManager = WorkManager.getInstance(applicationContext)
        workManager.enqueue(syncRequest).await()
        if (BuildConfig.DEBUG) {
            Log.d("LibrarySyncRequest", "Sync worker enqueued")
        }

        return Result.success()
    }

}