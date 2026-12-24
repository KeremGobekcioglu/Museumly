package com.kg.museumly.domain

import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow

interface AuthTokenStoreInterface
{
    val token: Flow<String?>
    suspend fun save(session: AuthSession)
    suspend fun clear()
    // Atomic, so a token saved by a concurrent login is never removed.
    suspend fun clearIf(expected: String)
}