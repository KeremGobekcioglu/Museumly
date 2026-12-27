package com.kg.museumly.data.remote.museumly

import retrofit2.Response
import retrofit2.http.DELETE
import retrofit2.http.Header

/** Plain client, like RefreshApi: the active session's token is never added. */
interface DeletionApi {

    @DELETE("me")
    suspend fun deleteMe(@Header("Authorization") bearer: String) : Response<Unit>
}