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

class ForegroundSyncObserver(
    private val authRepository: AuthRepository,
    private val syncScheduler: LibrarySyncScheduler,
    private val accountDeletion: AccountDeletion,
    private val networkMonitor: NetworkMonitor,
    private val scope: CoroutineScope
) : DefaultLifecycleObserver
{
    // if user signed in, sync favorites and shared
    // it is onStart because if we would use onResume when everytime a user switches visibility, we would
    // sync again. start is alright.
    override fun onStart(owner: LifecycleOwner) {
        // reading a flow is suspending so a coroutine is needed.
        scope.launch {
            if(authRepository.isSignedIn.first())
            {
                syncScheduler.requestNow()
            }
        }
    }
}