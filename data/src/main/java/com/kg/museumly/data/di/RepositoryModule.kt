package com.kg.museumly.data.di

import com.kg.museumly.data.AccountDeletionImpl
import com.kg.museumly.data.ArtworkRepositoryImpl
import com.kg.museumly.data.AuthRepositoryImpl
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.LocalAccountDataCleanerImpl
import com.kg.museumly.data.ProfileRepositoryImpl
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.GuestTransfer
import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.ProfileRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import com.kg.museumly.data.sync.WorkManagerLibrarySyncScheduler
import com.kg.museumly.domain.LibrarySyncScheduler

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule
{
    @Binds
    abstract fun bindGuestTransfer(impl: FavoritesAndSharesSyncer): GuestTransfer

    @Binds
    @Singleton
    abstract fun bindArtworkRepository(
        impl: ArtworkRepositoryImpl
    ) : ArtworkRepository

    @Binds
    @Singleton
    abstract fun bindAuthRepository(
        impl: AuthRepositoryImpl
    ) : AuthRepository

    @Binds
    @Singleton
    abstract fun bindProfileRepository(
        impl: ProfileRepositoryImpl
    ) : ProfileRepository

    @Binds
    @Singleton
    abstract fun bindLibrarySyncScheduler(
        impl: WorkManagerLibrarySyncScheduler
    ): LibrarySyncScheduler

    @Binds
    @Singleton
    abstract fun bindAccountDeletion(
        impl: AccountDeletionImpl
    ): AccountDeletion

    @Binds
    @Singleton
    abstract fun bindLocalAccountDataCleaner(
        impl: LocalAccountDataCleanerImpl
    ): LocalAccountDataCleaner
}