package com.kg.museumly.data.testutil

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.local.sync.SyncVersionEntity
import com.kg.museumly.data.remote.museum.BackendArtworkMapper

const val GUEST: String = ""

/** What rowsOf answers for an owner without any row. */
val NO_ROWS: List<Any?> = listOf(emptySet<Any>(), emptySet<Any>(), null)

/** Real Room in memory, with the artwork met:1. */
suspend fun createLibrary(): MuseumDatabase {
    val database: MuseumDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseumDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    val work = BackendArtworkMapper.toDomain(sampleDto(sourceId = "1"))
    database.artworkDao().insertAll(listOf(ArtworkMapper.toEntity(work, "asia")))
    return database
}

/** One favorite and one share. A guest never syncs, so only accounts get a sync version. */
suspend fun MuseumDatabase.fillLibrary(owner: String) {
    favoritesDao().upsert(FavoriteEntity(owner, "met:1", 1L, FavoriteState.PENDING_ADD))
    sharesDao().upsert(ShareEntity(owner, "met:1", 2L, ShareState.PENDING_ADD))
    if (owner != GUEST) {
        favoritesAndSharesDao().saveVersion(SyncVersionEntity(owner, 3L))
    }
}

/** Favorites, shares, sync version. */
suspend fun MuseumDatabase.rowsOf(owner: String): List<Any?> {
    return listOf(
        favoritesDao().rowsForOwner(owner).toSet(),
        sharesDao().rowsForOwner(owner).toSet(),
        favoritesAndSharesDao().version(owner),
    )
}
