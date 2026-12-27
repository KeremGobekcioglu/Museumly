package com.kg.museumly.data

import coil3.ImageLoader
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.ProfileStoreInterface
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalAccountDataCleanerImpl @Inject constructor(
    private val database: MuseumDatabase,
    private val profileStore: ProfileStoreInterface,
    private val imageLoader: ImageLoader,
) : LocalAccountDataCleaner {

    override suspend fun clean(userId: String, photoUrl: String?) {
        TODO("Account deletion, step 2")
    }
}
