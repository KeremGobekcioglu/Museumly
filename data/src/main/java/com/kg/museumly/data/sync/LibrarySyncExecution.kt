package com.kg.museumly.data.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibrarySyncExecution @Inject constructor(
    private val syncer: FavoritesAndSharesSyncer
) {
    private val mutex: Mutex = Mutex()
    suspend fun sync() : SyncResult
    {
        return mutex.withLock {
            syncer.sync()
        }
    }

    /** Runs the action while no sync is running. The action must not call sync(): that would wait for itself. */
    suspend fun <T> whileNoSync(action: suspend () -> T): T {
        TODO("Account deletion, step 3")
    }
}