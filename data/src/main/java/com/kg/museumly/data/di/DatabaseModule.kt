package com.kg.museumly.data.di

import android.content.Context
import androidx.room.Room
import com.kg.museumly.data.local.ArtworkDao
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.MIGRATION_9_10
import com.kg.museumly.data.local.detail.ArtworkDetailDao
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.placement.PlacementDao
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.sync.FavoritesAndSharesDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /**
     * 9 → 10 is a real migration that keeps favorites. Any other version jump
     * still wipes every table; replace that before release.
     */
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context) : MuseumDatabase
    {
        return Room.databaseBuilder(
                context,
                MuseumDatabase::class.java,
                "museum_db"
            ).addMigrations(MIGRATION_9_10)
            .fallbackToDestructiveMigration(true)
            .build()
    }

    @Provides
    fun provideArtworkDao(db: MuseumDatabase) : ArtworkDao
    {
        return db.artworkDao()
    }

    @Provides
    fun provideArtworkDetailDao(db: MuseumDatabase) : ArtworkDetailDao
    {
        return db.artworkDetailDao()
    }

    @Provides
    fun provideFavoritesDao(db: MuseumDatabase) : FavoritesDao
    {
        return db.favoritesDao()
    }

    @Provides
    fun providePlacementDao(db: MuseumDatabase) : PlacementDao
    {
        return db.placementDao()
    }

    @Provides
    fun provideSharesDao(db: MuseumDatabase) : SharesDao
    {
        return db.sharesDao()
    }

    @Provides
    fun provideFavoritesAndSharesDao(db: MuseumDatabase): FavoritesAndSharesDao {
        return db.favoritesAndSharesDao()
    }
}
