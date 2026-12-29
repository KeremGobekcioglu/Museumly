package com.kg.museumly.data.testutil

import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.time.Instant
import java.util.Collections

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
class FakeTokenStore(
    private val events: MutableList<String> = mutableListOf(),
) : AuthTokenStoreInterface {
    override val session: MutableStateFlow<AuthSession?> = MutableStateFlow(null)
    override val token: Flow<String?> = session.map { current: AuthSession? ->
        return@map current?.accessToken
    }

    /** While true, closing the session fails like a full disk would. */
    @Volatile
    var failOnClose: Boolean = false

    /** Every session passed to save. signIn is only test setup and does not count. */
    val saved: MutableList<AuthSession> = Collections.synchronizedList(mutableListOf())

    val accessToken: String?
        get() {
            return session.value?.accessToken
        }

    fun signIn(user: String, accessExpiresAtSeconds: Long = FAR_FUTURE_SECONDS) {
        session.value = sessionFor(user, accessExpiresAtSeconds)
    }

    override suspend fun save(session: AuthSession) {
        saved.add(session)
        this.session.value = session
    }

    override suspend fun clear() {
        failIfAsked()
        val previous: AuthSession? = session.getAndUpdate { null }
        if (previous != null) {
            events.add("session closed ${previous.userId}")
        }
    }

    override suspend fun clearIf(expected: String) {
        failIfAsked()
        val previous: AuthSession? = session.getAndUpdate { current: AuthSession? ->
            if (current?.accessToken == expected) {
                return@getAndUpdate null
            }
            return@getAndUpdate current
        }
        if (previous?.accessToken == expected) {
            events.add("session closed ${previous.userId}")
        }
    }

    private fun failIfAsked() {
        if (failOnClose) {
            throw IOException("disk full")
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
