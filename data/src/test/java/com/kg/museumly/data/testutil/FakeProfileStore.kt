package com.kg.museumly.data.testutil

import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

fun photoOf(user: String): String {
    return "https://example.org/$user.jpg"
}

fun profileFor(user: String, pictureUrl: String? = photoOf(user)): UserProfile {
    return UserProfile(
        id = user,
        email = "$user@example.com",
        memberNumber = 7,
        displayName = user,
        pictureUrl = pictureUrl,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
    )
}

class FakeProfileStore(initial: UserProfile?) : ProfileStoreInterface {
    val state: MutableStateFlow<UserProfile?> = MutableStateFlow(initial)
    override val profile: MutableStateFlow<UserProfile?> = state

    /** Runs at the start of saveIf and clearUnless, like something that happens just before the write. */
    @Volatile
    var beforeWrite: () -> Unit = {}

    /** While true, clearUnless fails like a full disk would. */
    @Volatile
    var failOnClearUnless: Boolean = false

    // Like the real store: a question and its write are one step.
    private val write: Mutex = Mutex()

    override suspend fun saveIf(profile: UserProfile, isAllowed: suspend () -> Boolean): Boolean {
        beforeWrite()
        return write.withLock {
            if (!isAllowed()) {
                return@withLock false
            }
            state.value = profile
            return@withLock true
        }
    }

    override suspend fun clearUnless(isAllowed: suspend (userId: String) -> Boolean) {
        beforeWrite()
        if (failOnClearUnless) {
            throw IOException("disk full")
        }
        write.withLock {
            val cached: UserProfile? = state.value
            if (cached != null && !isAllowed(cached.id)) {
                state.value = null
            }
        }
    }

    override suspend fun clear() {
        state.value = null
    }

    override suspend fun clearIf(userId: String) {
        state.update { current: UserProfile? ->
            if (current?.id == userId) {
                return@update null
            }
            return@update current
        }
    }
}
