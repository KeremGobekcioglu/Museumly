package com.kg.museumly.data

import com.kg.museumly.data.remote.museumly.DeletionApi
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.NetworkMonitor
import com.kg.museumly.domain.ProfileStoreInterface
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccountDeletionImpl @Inject constructor(
    private val deletionStore: DeletionStoreInterface,
    private val tokenStore: AuthTokenStoreInterface,
    private val profileStore: ProfileStoreInterface,
    private val refresher: SessionRefresher,
    private val refreshApi: RefreshApi,
    private val deletionApi: DeletionApi,
    private val cleaner: LocalAccountDataCleaner,
    private val networkMonitor: NetworkMonitor,
    private val json: Json,
    private val clock: java.time.Clock,
) : AccountDeletion {

    override suspend fun request(userId: String): DeletionResult {
        TODO("Account deletion, step 2")
    }

    override suspend fun finishLocalWork() {
        TODO("Account deletion, step 2")
    }

    override suspend fun retryPending() {
        TODO("Account deletion, step 2")
    }
}
