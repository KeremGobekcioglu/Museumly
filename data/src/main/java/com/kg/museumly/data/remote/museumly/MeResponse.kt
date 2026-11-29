// Studio's in-editor lint flags the plugin-generated serializer of every
// @Serializable class in this library module. Gradle lint and the compiler don't.
@file:Suppress("UnsafeOptInUsageError")
package com.kg.museumly.data.remote.museumly

import com.kg.museumly.domain.model.UserProfile
import kotlinx.serialization.Serializable
import java.time.Instant

// GET /me body (user-endpoint-guideline.md). Nullable fields arrive as null, not missing.
@Serializable
data class MeResponse(
    val id: String,
    val email: String,
    val memberNumber: Int,
    val displayName: String? = null,
    val pictureUrl: String? = null,
    val createdAt: String,
)

// Instant.parse handles the microseconds in "2026-11-29T20:11:19.841887Z".
fun MeResponse.toUserProfile(): UserProfile = UserProfile(
    id = id,
    email = email,
    memberNumber = memberNumber,
    displayName = displayName?.takeIf { it.isNotBlank() },
    pictureUrl = pictureUrl?.takeIf { it.isNotBlank() },
    createdAt = Instant.parse(createdAt),
)

fun UserProfile.toMeResponse(): MeResponse = MeResponse(
    id = id,
    email = email,
    memberNumber = memberNumber,
    displayName = displayName,
    pictureUrl = pictureUrl,
    createdAt = createdAt.toString(),
)
