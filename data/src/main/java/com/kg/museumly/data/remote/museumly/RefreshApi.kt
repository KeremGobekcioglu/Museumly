package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.domain.model.AuthSession
import kotlinx.serialization.Serializable
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST
import java.time.Instant
import java.time.format.DateTimeParseException

// Not data classes: a generated toString would print the tokens.
@Serializable
class RefreshRequest(val refreshToken: String)

@Serializable
class RefreshResponse(
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: String,
)

interface RefreshApi {

    @POST("auth/refresh")
    fun refresh(@Body request: RefreshRequest): Call<RefreshResponse>
}

/** Same owner and googleSub, new tokens. Null when the answer is unusable or for someone else. */
fun RefreshResponse.toSession(current: AuthSession): AuthSession? {
    if (refreshToken.isBlank() || readJwtSubject(accessToken) != current.userId) {
        return null
    }
    val expiresAt: Instant = try {
        Instant.parse(refreshExpiresAt)
    } catch (e: DateTimeParseException) {
        return null
    }
    return current.copy(
        accessToken = accessToken,
        refreshToken = refreshToken,
        refreshExpiresAt = expiresAt,
    )
}

