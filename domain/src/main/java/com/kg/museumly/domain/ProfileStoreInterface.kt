package com.kg.museumly.domain

import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

interface ProfileStoreInterface {
    val profile: Flow<UserProfile?>
    suspend fun save(profile: UserProfile)

    /** Saves only if isAllowed answers true. It is asked inside the write. False when nothing was saved. */
    suspend fun saveIf(profile: UserProfile, isAllowed: suspend () -> Boolean): Boolean

    suspend fun clear()

    /** Clears the cached profile only if it belongs to this user. */
    suspend fun clearIf(userId: String)
}
