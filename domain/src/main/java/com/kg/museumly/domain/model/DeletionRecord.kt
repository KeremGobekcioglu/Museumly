package com.kg.museumly.domain.model

import java.time.Instant

enum class DeletionState {
    /** The user confirmed. The server has not given a final answer yet. */
    DELETION_PENDING,
    /** Final answer received. Local data still has to be removed. */
    CLEANUP_PENDING,
    /** We can't try again by ourselves. Only a note for the Profile screen. */
    REMINDER
}

/** One per account. Holds no tokens, so it stays readable when the Keystore key is lost. */
data class DeletionRecord(
    val userId: String,
    val googleSub: String,
    val email: String?,
    /** To remove the photo from the image cache, even if the profile is already gone. */
    val photoUrl: String?,
    val state: DeletionState,
    /** True only after 204 or USER_NOT_FOUND. */
    val serverConfirmed: Boolean = false,
    /** From a 429 answer: don't send before this time. */
    val retryNotBefore: Instant? = null,
)

/** The deleted account's own tokens. Never the active session's. */
data class DeletionCredentials(
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: Instant,
) {
    // The generated toString would print both tokens.
    override fun toString(): String {
        return "DeletionCredentials"
    }
}