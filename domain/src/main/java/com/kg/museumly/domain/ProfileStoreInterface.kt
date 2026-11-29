package com.kg.museumly.domain

import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

interface ProfileStoreInterface {
    val profile: Flow<UserProfile?>
    suspend fun save(profile: UserProfile)
    suspend fun clear()
}
