package com.kg.museumly.data.remote.museumly


import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

interface MuseumlyApi {
    @POST("auth/google")
    suspend fun loginWithGoogle(@Body loginRequest: GoogleLoginRequest): LoginResponse

    // Bearer token is added by AuthInterceptor.
    @GET("me")
    suspend fun getMe(): MeResponse

    // Response, not Unit: an error code here must not throw, sign-out is already done on the phone.
    @POST("auth/logout")
    suspend fun logout(@Body request: LogoutRequest) : Response<Unit>
}
