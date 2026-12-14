package com.kg.museumly.data.remote.museum

import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** The backend's fixed lists. Send `after` or `before`, never both; null ones are left out. */
interface ArtworkListApi {

    @GET("artwork-lists/{listId}")
    suspend fun list(
        @Path("listId") listId: String,
        @Query("after") after: Int?,
        @Query("before") before: Int?,
        @Query("size") size: Int,
    ): ListPageDto

    @GET("artwork-lists/{listId}/eras/{eraId}")
    suspend fun eraList(
        @Path("listId") listId: String,
        @Path("eraId") eraId: String,
        @Query("after") after: Int?,
        @Query("before") before: Int?,
        @Query("size") size: Int,
    ): ListPageDto

    @GET("artworks/{source}/{sourceId}")
    suspend fun artwork(
        @Path("source") source: String,
        @Path("sourceId") sourceId: String,
    ): ArtworkDto
}
