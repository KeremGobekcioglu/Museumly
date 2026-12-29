package com.kg.museumly.data.testutil

import com.kg.museumly.data.remote.museumly.GoogleLoginRequest
import com.kg.museumly.data.remote.museumly.LoginResponse
import com.kg.museumly.data.remote.museumly.LogoutRequest
import com.kg.museumly.data.remote.museumly.MeResponse
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.data.remote.museumly.toMeResponse
import com.kg.museumly.domain.model.AuthSession
import retrofit2.Response
import java.util.Collections

/** The server's login: it signs in [account] and answers /me for it. */
class FakeMuseumlyApi(@Volatile var account: AuthSession) : MuseumlyApi {
    /** "login", "me" and "logout", in order. */
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var meAnswer: suspend () -> MeResponse = { profileFor(account.userId).toMeResponse() }

    override suspend fun loginWithGoogle(loginRequest: GoogleLoginRequest): LoginResponse {
        requests.add("login")
        return LoginResponse(
            accessToken = account.accessToken,
            refreshToken = account.refreshToken,
            refreshExpiresAt = account.refreshExpiresAt.toString(),
            googleSub = account.googleSub,
        )
    }

    override suspend fun getMe(): MeResponse {
        requests.add("me")
        return meAnswer()
    }

    override suspend fun logout(request: LogoutRequest): Response<Unit> {
        requests.add("logout")
        return Response.success(Unit)
    }
}
