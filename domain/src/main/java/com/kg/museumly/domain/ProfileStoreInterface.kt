package com.kg.museumly.domain

import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

interface ProfileStoreInterface {
    val profile: Flow<UserProfile?>
    suspend fun save(profile: UserProfile)
    suspend fun clear()

    /** Clears the cached profile only if it belongs to this user. */
    suspend fun clearIf(userId: String)
}
