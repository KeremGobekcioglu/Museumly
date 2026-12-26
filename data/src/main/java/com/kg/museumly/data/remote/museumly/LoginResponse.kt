// Studio's in-editor lint flags the plugin-generated serializer of every
// @Serializable class in this library module. Gradle lint and the compiler don't.
@file:Suppress("UnsafeOptInUsageError")
package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.local.readJwtExpiry
import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.domain.model.AuthSession
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.format.DateTimeParseException

@Serializable
data class LoginResponse(
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: String,
    val googleSub: String,
) {
    // The generated toString would print both tokens into any log line.
    override fun toString(): String {
        return "LoginResponse"
    }
}

/** Null when a field is unusable: a session without an owner or deadline must never be saved. */
fun LoginResponse.toAuthSession(): AuthSession? {
    val userId: String? = readJwtSubject(accessToken)
    // Our backend always sets both. A token without them is not a real login answer.
    if (userId == null || readJwtExpiry(accessToken) == null) {
        return null
    }
    if (refreshToken.isBlank() || googleSub.isBlank()) {
        return null
    }
    val expiresAt: Instant = try {
        Instant.parse(refreshExpiresAt)
    } catch (e: DateTimeParseException) {
        return null
    }
    return AuthSession(userId, googleSub, accessToken, refreshToken, expiresAt)
}