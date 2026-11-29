package com.kg.museumly.domain.model

import java.time.Instant

// The signed-in user as GET /me returns it. Name and photo are copied from Google at each sign-in.
data class UserProfile(
    val id: String,
    val email: String,
    val memberNumber: Int,
    val displayName: String?,
    val pictureUrl: String?,
    val createdAt: Instant,
)