package com.kg.museumly.data.di

import com.kg.museumly.data.BuildConfig
import com.kg.museumly.data.remote.museum.ArtworkListApi
import com.kg.museumly.data.remote.museumly.AuthInterceptor
import com.kg.museumly.data.remote.museumly.DeletionApi
import com.kg.museumly.data.remote.museumly.LibraryApi
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.SessionAuthenticator
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlin.jvm.java

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule
{
    @Provides
    @Singleton
    fun provideJson(): Json = Json{
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient() : OkHttpClient
    {
        val logging = HttpLoggingInterceptor()
        logging.level = if (BuildConfig.DEBUG) {
            HttpLoggingInterceptor.Level.BASIC
        } else {
            HttpLoggingInterceptor.Level.NONE
        }
        return OkHttpClient.Builder()
            .addInterceptor(logging)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            // Limit for the whole request.
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @MuseumlyHttpClient
    fun provideMuseumlyOkHttpClient(
        okHttpClient: OkHttpClient,
        authInterceptor: AuthInterceptor,
        sessionAuthenticator: SessionAuthenticator
    ) : OkHttpClient
    {
        return okHttpClient.newBuilder()
            .addInterceptor(authInterceptor)
            .authenticator(sessionAuthenticator)
            .build()
    }

    private fun buildRetrofit(
        baseUrl: String,
        okHttpClient: OkHttpClient,
        json: Json
    ) : Retrofit
    {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }
    @Provides
    @Singleton
    fun provideMuseumlyApi(@MuseumlyHttpClient okHttpClient: OkHttpClient, json: Json): MuseumlyApi {
        val retrofit: Retrofit = buildRetrofit(
            BuildConfig.API_BASE_URL,
            okHttpClient,
            json
        )
        return retrofit.create(MuseumlyApi::class.java)
    }


    @Provides @Singleton
    fun provideLibraryApi(
        @MuseumlyHttpClient okHttpClient: OkHttpClient,
        json: Json,
    ): LibraryApi =
        buildRetrofit(BuildConfig.API_BASE_URL, okHttpClient, json)
            .create(LibraryApi::class.java)

    // Uses the backend client, but AuthInterceptor skips these routes: no token, no 401 handling.
    @Provides @Singleton
    fun provideArtworkListApi(
        @MuseumlyHttpClient okHttpClient: OkHttpClient,
        json: Json,
    ): ArtworkListApi =
        buildRetrofit(BuildConfig.API_BASE_URL, okHttpClient, json)
            .create(ArtworkListApi::class.java)

    // Plain client: no bearer and no authenticator, so a refused refresh can't trigger another one.
    @Provides
    @Singleton
    fun provideRefreshApi(okHttpClient: OkHttpClient, json: Json): RefreshApi {
        // No silent resend: the backend would see the same refresh token twice.
        val client: OkHttpClient = okHttpClient.newBuilder()
            .retryOnConnectionFailure(false)
            .build()
        return buildRetrofit(BuildConfig.API_BASE_URL, client, json).create(RefreshApi::class.java)
    }

    // Plain client: with the active session's token, Bora's account could be deleted instead of Ali's.
    @Provides
    @Singleton
    fun provideDeletionApi(okHttpClient: OkHttpClient, json: Json): DeletionApi {
        // No silent resend: AccountDeletion decides when to try again.
        val client: OkHttpClient = okHttpClient.newBuilder()
            .retryOnConnectionFailure(false)
            .build()
        return buildRetrofit(BuildConfig.API_BASE_URL, client, json).create(DeletionApi::class.java)
    }
}
