package com.kg.museumly.data

import androidx.room.withTransaction
import coil3.ImageLoader
import coil3.memory.MemoryCache
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalAccountDataCleanerImpl @Inject constructor(
    private val database: MuseumDatabase,
    private val profileStore: ProfileStoreInterface,
    private val imageLoader: ImageLoader,
) : LocalAccountDataCleaner {

    override suspend fun clean(userId: String, photoUrl: String?) {
        // An empty owner means guest in Room.
        require(userId.isNotBlank()) { "Can't clean a blank user id" }
        deleteRows(userId)
        val cached: UserProfile? = profileStore.profile.first()
        if (cached != null && cached.id == userId) {
            removePhoto(cached.pictureUrl)
        }
        removePhoto(photoUrl)
        // Last, because it holds a photo URL that a second run may still need.
        profileStore.clearIf(userId)
    }
    /** All three tables or none. */
    private suspend fun deleteRows(userId: String) {
        database.withTransaction {
            database.favoritesDao().deleteAllOf(userId)
            database.sharesDao().deleteAllOf(userId)
            database.favoritesAndSharesDao().deleteVersion(userId)
        }
    }

    private suspend fun removePhoto(url: String?) {
        if (url == null) {
            return
        }
        val memoryCache: MemoryCache? = imageLoader.memoryCache
        if (memoryCache != null) {
            for (key: MemoryCache.Key in memoryCache.keys) {
                // One URL can be cached under several keys, for example per size.
                if (key.key == url) {
                    memoryCache.remove(key)
                }
            }
        }
        withContext(Dispatchers.IO) {
            imageLoader.diskCache?.remove(url)
        }
    }
}
