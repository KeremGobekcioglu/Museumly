package com.kg.museumly.domain

import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow

interface AuthTokenStoreInterface
{
    // Null means signed out. Decides who owns local data.
    val session: Flow<AuthSession?>
    val token: Flow<String?>
    suspend fun save(session: AuthSession)
    suspend fun clear()
    // Atomic, so a token saved by a concurrent login is never removed.
    suspend fun clearIf(expected: String)

    // Atomic. False when the session changed meanwhile, e.g. the user signed out during a refresh.
    suspend fun replaceIf(expectedRefreshToken: String, newSession: AuthSession): Boolean
}