package com.kg.museumly.data.local

import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

internal const val GUEST_USER_ID = ""

/**
 * The owner of local data. Follows the login session, so an expired access token changes nothing.
 * A new session or sign-out cancels the previous session's timer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun AuthTokenStoreInterface.currentUserId(
    nowMillis: () -> Long = System::currentTimeMillis
): Flow<String> {
    return session.transformLatest { stored: AuthSession? ->
        if (stored == null) {
            emit(GUEST_USER_ID)
            return@transformLatest
        }
        val now: Instant = Instant.ofEpochMilli(nowMillis())
        val remaining: Duration = java.time.Duration.between(now, stored.refreshExpiresAt).toKotlinDuration()
        if (!remaining.isPositive()) {
            emit(GUEST_USER_ID)
            return@transformLatest
        }

        emit(stored.userId)
        // DataStore does not emit when time alone ends the session.
        delay(remaining)
        emit(GUEST_USER_ID)
    }.distinctUntilChanged()
}
