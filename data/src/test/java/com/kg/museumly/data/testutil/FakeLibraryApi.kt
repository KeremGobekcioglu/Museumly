package com.kg.museumly.data.testutil

import com.kg.museumly.data.remote.museumly.ExpectedOwner
import com.kg.museumly.data.remote.museumly.LibraryApi
import com.kg.museumly.data.remote.museumly.LibraryChangesRequest
import com.kg.museumly.data.remote.museumly.LibraryChangesResponse
import com.kg.museumly.data.remote.museumly.LibraryDto
import retrofit2.Response

class FakeLibraryApi : LibraryApi {
    data class Pull(val owner: String, val ifNoneMatch: String?)

    val requests = mutableListOf<LibraryChangesRequest>()
    val owners = mutableListOf<String>()
    val pulls = mutableListOf<Pull>()
    var onPull: suspend () -> Response<LibraryDto> = {
        error("Unexpected pull")
    }
    var onPush: suspend (LibraryChangesRequest) -> Response<LibraryChangesResponse> = {
        error("Unexpected push")
    }

    override suspend fun postChanges(
        owner: ExpectedOwner,
        request: LibraryChangesRequest
    ): Response<LibraryChangesResponse> {
        owners.add(owner.userId)
        requests.add(request)
        return onPush(request)
    }

    override suspend fun getLibrary(owner: ExpectedOwner, ifNoneMatch: String?): Response<LibraryDto> {
        pulls.add(Pull(owner.userId, ifNoneMatch))
        return onPull()
    }
}
