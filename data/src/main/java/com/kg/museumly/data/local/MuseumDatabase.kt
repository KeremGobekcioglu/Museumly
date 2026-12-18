package com.kg.museumly.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.kg.museumly.data.local.detail.ArtworkDetailDao
import com.kg.museumly.data.local.detail.ArtworkDetailEntity
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.placement.PlacementDao
import com.kg.museumly.data.local.placement.PlacementEntity
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.sync.FavoritesAndSharesDao
import com.kg.museumly.data.local.sync.SyncVersionEntity

@Database(
    entities = [
        ArtworkEntity::class,
        ArtworkDetailEntity::class,
        PlacementEntity::class,
        FavoriteEntity::class,
        ShareEntity::class,
        SyncVersionEntity::class
    ],
    version = 11,
    exportSchema = true
)
abstract class MuseumDatabase : RoomDatabase()
{
    abstract fun artworkDao() : ArtworkDao
    abstract fun artworkDetailDao() : ArtworkDetailDao

    abstract fun favoritesDao() : FavoritesDao

    abstract fun placementDao() : PlacementDao

    abstract fun sharesDao(): SharesDao

    abstract fun favoritesAndSharesDao(): FavoritesAndSharesDao
}