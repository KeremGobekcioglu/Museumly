package com.kg.museumly

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.LibrarySyncScheduler
import com.kg.museumly.domain.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
class ForegroundSyncObserver(
    private val authRepository: AuthRepository,
    private val syncScheduler: LibrarySyncScheduler,
    private val accountDeletion: AccountDeletion,
    private val networkMonitor: NetworkMonitor,
    private val scope: CoroutineScope
) : DefaultLifecycleObserver
{
    // The work of the current visit, so onStop can cancel it.
    private var visit: Job? = null

    // onStart, not onResume: onResume also runs after small interruptions, like a dialog.
    override fun onStart(owner: LifecycleOwner) {
        visit = scope.launch {
            // 1. Finish old cleanups before anything new starts.
            accountDeletion.finishLocalWork()
            // 2. A guest has nothing to sync.
            if (authRepository.isSignedIn.first()) {
                syncScheduler.requestNow()
            }
            // 3. Offline: wait here until the internet comes.
            networkMonitor.isOnline.first { online: Boolean ->
                return@first online
            }
            // 4. Once per visit: send the deletions that got no answer yet.
            accountDeletion.retryPending()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        // Stops the waiting. A DELETE that is already running still finishes: retryPending protects it.
        visit?.cancel()
    }
}