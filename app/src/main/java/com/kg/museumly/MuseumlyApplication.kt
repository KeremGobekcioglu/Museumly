package com.kg.museumly

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.WorkerFactory
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.kg.museumly.domain.GuestTransfer
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.lifecycle.ProcessLifecycleOwner
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.LibrarySyncScheduler
import com.kg.museumly.domain.NetworkMonitor
import com.kg.museumly.domain.ProfileRepository
@HiltAndroidApp
class Museumly : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var guestTransfer: GuestTransfer
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var authRepository: AuthRepository
    @Inject lateinit var syncScheduler: LibrarySyncScheduler
    @Inject lateinit var accountDeletion: AccountDeletion
    @Inject lateinit var networkMonitor: NetworkMonitor
    @Inject lateinit var profileRepository: ProfileRepository

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            // First close a session that a killed app left open for a deleted account.
            // Otherwise guest rows could move into that account and be deleted with it.
            accountDeletion.finishLocalWork()
            guestTransfer.observeSignIns()
        }
        // Its own launch: observeSignIns never returns, so nothing after it would run.
        applicationScope.launch {
            profileRepository.observeOwner()
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            ForegroundSyncObserver(
                authRepository,
                syncScheduler,
                accountDeletion,
                networkMonitor,
                applicationScope
            )
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return imageLoader
    }
}