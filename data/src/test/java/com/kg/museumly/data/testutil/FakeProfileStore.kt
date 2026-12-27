package com.kg.museumly.data.testutil

import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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

    override suspend fun save(profile: UserProfile) {
        state.value = profile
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
