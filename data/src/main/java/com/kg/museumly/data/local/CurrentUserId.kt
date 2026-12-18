package com.kg.museumly.data.local

import com.kg.museumly.domain.AuthTokenStoreInterface
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val GUEST_USER_ID = ""

/** A new token or sign-out cancels the previous token's expiry timer. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun AuthTokenStoreInterface.currentUserId(
    nowMillis: () -> Long = System::currentTimeMillis
): Flow<String> = token.transformLatest { stored ->
    val now = nowMillis()
    val expiry = stored?.let { usableJwtExpiry(it, now / 1000) }
    val userId = stored?.let(::readJwtSubject)
    if (expiry == null || userId == null) {
        emit(GUEST_USER_ID)
        return@transformLatest
    }

    emit(userId)
    // DataStore does not emit when time alone makes the token unusable.
    delay(expiry.seconds - now.milliseconds)
    emit(GUEST_USER_ID)
}.distinctUntilChanged()
