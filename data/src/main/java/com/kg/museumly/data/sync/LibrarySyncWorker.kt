package com.kg.museumly.data.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kg.museumly.data.BuildConfig
import com.kg.museumly.domain.AccountDeletion
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
@HiltWorker
class LibrarySyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val execution: LibrarySyncExecution,
    private val accountDeletion: AccountDeletion,
) : CoroutineWorker(context, params)
{
    override suspend fun doWork(): Result {
        if (BuildConfig.DEBUG) {
            Log.d("LibrarySyncWorker", "Starting sync, attempt=$runAttemptCount")
        }
        val result = execution.sync()
        if (BuildConfig.DEBUG) {
            Log.d("LibrarySyncWorker", "Sync result=$result")
        }
        return when(result)
        {
            SyncResult.SUCCESS -> Result.success()
            SyncResult.RETRY -> Result.retry()
            SyncResult.FAILURE -> Result.failure()
        }
    }
}