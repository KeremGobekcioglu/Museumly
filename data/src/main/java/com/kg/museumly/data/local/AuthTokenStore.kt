package com.kg.museumly.data.local

import androidx.datastore.core.DataStore
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Null in the store means signed out. */
@Singleton
class AuthTokenStore @Inject constructor(
    private val sessionStore: DataStore<AuthSession?>
) : AuthTokenStoreInterface {

    override val session: Flow<AuthSession?> = sessionStore.data

    override val token: Flow<String?> = session.map { current: AuthSession? ->
        return@map current?.accessToken
    }

    override suspend fun save(session: AuthSession) {
        sessionStore.updateData { session }
    }

    override suspend fun clear() {
        sessionStore.updateData { null }
    }

    override suspend fun clearIf(expected: String) {
        sessionStore.updateData { current: AuthSession? ->
            if (current?.accessToken == expected) {
                return@updateData null
            }
            return@updateData current
        }
    }

    /** Saves the refreshed session, unless the user signed out or switched account during the refresh. */
    override suspend fun replaceIf(expectedRefreshToken: String, newSession: AuthSession): Boolean {
        val stored: AuthSession? = sessionStore.updateData {
            // current = what is saved right now. Whatever this block returns gets saved.
            current: AuthSession? ->
                if(current?.refreshToken == expectedRefreshToken)
                {
                    return@updateData newSession
                }
            // The session changed meanwhile: save the same value again, so nothing changes.
            return@updateData current
        }
        // stored = what is saved now. True only if it is the new session.
        return stored?.refreshToken == newSession.refreshToken
    }
}
