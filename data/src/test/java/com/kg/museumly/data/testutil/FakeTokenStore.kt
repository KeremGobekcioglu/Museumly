package com.kg.museumly.data.testutil

import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant

// Year 2100, so tests need no clock.
const val FAR_FUTURE_SECONDS: Long = 4102444800L

fun sessionFor(
    user: String,
    accessExpiresAtSeconds: Long = FAR_FUTURE_SECONDS,
    refreshExpiresAt: Instant = Instant.ofEpochSecond(FAR_FUTURE_SECONDS),
): AuthSession {
    return AuthSession(
        userId = user,
        googleSub = "google-$user",
        accessToken = tokenWithPayload("""{"sub":"$user","exp":$accessExpiresAtSeconds}"""),
        refreshToken = "refresh-$user",
        refreshExpiresAt = refreshExpiresAt,
    )
}

/** Like the real store: the session is the only state and the token is read from it. */
class FakeTokenStore : AuthTokenStoreInterface {
    override val session: MutableStateFlow<AuthSession?> = MutableStateFlow(null)
    override val token: Flow<String?> = session.map { current: AuthSession? ->
        return@map current?.accessToken
    }

    val accessToken: String?
        get() {
            return session.value?.accessToken
        }

    fun signIn(user: String, accessExpiresAtSeconds: Long = FAR_FUTURE_SECONDS) {
        session.value = sessionFor(user, accessExpiresAtSeconds)
    }

    override suspend fun save(session: AuthSession) {
        this.session.value = session
    }

    override suspend fun clear() {
        session.value = null
    }

    override suspend fun clearIf(expected: String) {
        session.update { current: AuthSession? ->
            if (current?.accessToken == expected) {
                return@update null
            }
            return@update current
        }
    }

    override suspend fun replaceIf(expectedRefreshToken: String, newSession: AuthSession): Boolean {
        if (session.value?.refreshToken != expectedRefreshToken) {
            return false
        }
        session.value = newSession
        return true
    }
}
