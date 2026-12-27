package com.kg.museumly.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.dataStoreFile
import com.google.crypto.tink.Aead
import com.kg.museumly.data.local.ACCOUNT_DELETIONS_FILE
import com.kg.museumly.data.local.AUTH_SESSION_FILE
import com.kg.museumly.data.local.AuthSessionAead
import com.kg.museumly.data.local.AuthTokenStore
import com.kg.museumly.data.local.ProfileStore
import com.kg.museumly.data.local.createAuthSessionStore
import com.kg.museumly.data.local.createDeletionStore
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.AuthSession
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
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

    companion object {
        // Singleton: DataStore allows only one open instance per file.
        @Provides
        @Singleton
        fun provideAuthSessionStore(@ApplicationContext context: Context, aead: Aead): DataStore<AuthSession?> {
            // The old file holds a plain-text token; nothing reads it any more.
            context.dataStoreFile("auth_preferences.preferences_pb").delete()
            return createAuthSessionStore(
                file = context.dataStoreFile(AUTH_SESSION_FILE),
                aead = aead,
            )
        }

        // One instance for both files: two could reset each other's key.
        @Provides
        @Singleton
        fun provideAead(@ApplicationContext context: Context): Aead {
            return AuthSessionAead(context)
        }

        // Singleton: DataStore allows only one open instance per file.
        @Provides
        @Singleton
        fun provideDeletionStore(@ApplicationContext context: Context, aead: Aead): DeletionStoreInterface {
            return createDeletionStore(
                file = context.dataStoreFile(ACCOUNT_DELETIONS_FILE),
                aead = aead,
            )
        }

        @Provides
        @Singleton
        fun provideClock(): Clock {
            return Clock.systemUTC()
        }
    }
}