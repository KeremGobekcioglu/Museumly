package com.kg.museumly.data.remote.museumly

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Tag
import java.io.IOException

// Retrofit stores this tag on the local request. It never goes over the wire.
class ExpectedOwner(val userId: String)

class AccountChangedException : IOException("The active account changed before dispatch")

interface LibraryApi {
    @GET("me/library")
    suspend fun getLibrary(
        @Tag owner: ExpectedOwner,
        @Header("If-None-Match") ifNoneMatch: String?
    ): Response<LibraryDto>

    @POST("me/library/changes")
    suspend fun postChanges(
        @Tag owner: ExpectedOwner,
        @Body request: LibraryChangesRequest
    ): Response<LibraryChangesResponse>
}
