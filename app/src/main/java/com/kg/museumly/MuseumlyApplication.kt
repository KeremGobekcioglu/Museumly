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

@HiltAndroidApp
class Museumly : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var guestTransfer: GuestTransfer
    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch { guestTransfer.observeSignIns() }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return imageLoader
    }
}