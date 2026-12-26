package com.kg.museumly.domain.model

import java.time.Instant

/** Everything one sign-in gives us. Always saved and replaced as a whole. */
data class AuthSession(
    val userId: String,
    val googleSub: String,
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: Instant,
) {
    // The generated toString would print both tokens into any log line.
    override fun toString(): String {
        return "AuthSession(userId=$userId)"
    }
}