package com.kg.museumly.data.testutil

import com.kg.museumly.data.remote.museumly.DeletionApi
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.RefreshRequest
import com.kg.museumly.data.remote.museumly.RefreshResponse
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.util.Collections

/** An error answer in the backend's format. A null code gives a body that is not JSON. */
fun <T> errorAnswer(status: Int, code: String? = null, retryAfter: String? = null): Response<T> {
    val raw: okhttp3.Response.Builder = okhttp3.Response.Builder()
        .request(Request.Builder().url("http://localhost/").build())
        .protocol(Protocol.HTTP_1_1)
        .code(status)
        .message("test")
    if (retryAfter != null) {
        raw.header("Retry-After", retryAfter)
    }
    val body: String = if (code == null) "<html>" else """{"status":$status,"code":"$code"}"""
    return Response.error(body.toResponseBody(), raw.build())
}

class FakeDeletionApi(private val events: MutableList<String>) : DeletionApi {
    val bearers: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var answer: suspend (bearer: String) -> Response<Unit> = { Response.success<Unit>(204, null) }

    override suspend fun deleteMe(bearer: String): Response<Unit> {
        bearers.add(bearer)
        events.add("DELETE sent")
        return answer(bearer)
    }
}

class FakeRefreshApi(private val events: MutableList<String> = mutableListOf()) : RefreshApi {
    /** The refresh token of every request. */
    val sentTokens: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** May block or throw, like a real call. */
    @Volatile
    var answer: () -> Response<RefreshResponse> = { errorAnswer(503) }

    override fun refresh(request: RefreshRequest): Call<RefreshResponse> {
        return FakeCall {
            sentTokens.add(request.refreshToken)
            events.add("refresh sent")
            answer()
        }
    }
}

/** Works with execute() and with enqueue(), so the tests don't force one of them. */
private class FakeCall<T>(private val send: () -> Response<T>) : Call<T> {
    private var executed: Boolean = false
    private var canceled: Boolean = false

    override fun execute(): Response<T> {
        check(!executed) { "Already executed" }
        executed = true
        return send()
    }

    override fun enqueue(callback: Callback<T>) {
        val response: Response<T> = try {
            execute()
        } catch (e: Exception) {
            callback.onFailure(this, e)
            return
        }
        callback.onResponse(this, response)
    }

    override fun clone(): Call<T> {
        return FakeCall(send)
    }

    override fun isExecuted(): Boolean {
        return executed
    }

    override fun cancel() {
        canceled = true
    }

    override fun isCanceled(): Boolean {
        return canceled
    }

    override fun request(): Request {
        return Request.Builder().url("http://localhost/auth/refresh").build()
    }

    override fun timeout(): Timeout {
        return Timeout.NONE
    }
}
