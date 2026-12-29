package com.kg.museumly.domain

import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

interface ProfileRepository {
    /** Last profile fetched from /me, cached on the device. Null before the first fetch or after sign-out. */
    val profile: Flow<UserProfile?>
    suspend fun refresh(): ApiResult<UserProfile>
    suspend fun clear()

    /** Runs as long as the app lives: removes the cached profile whenever its user is not signed in. */
    suspend fun observeOwner()
}
