package com.kg.museumly.data.di

import com.kg.museumly.data.local.AuthTokenStore
import com.kg.museumly.data.local.ProfileStore
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.ProfileStoreInterface
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthTokenStoreModule {

    @Binds
    @Singleton
    abstract fun bindAuthTokenStore(impl: AuthTokenStore) : AuthTokenStoreInterface

    @Binds
    @Singleton
    abstract fun bindProfileStore(impl: ProfileStore) : ProfileStoreInterface
}