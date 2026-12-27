package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.di.NetworkModule
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Protects DELETE /me on the wire: one call is one request, with the given bearer only. */
class DeletionApiTest {
    private val server = MockWebServer()
    private lateinit var api: DeletionApi

    @Before
    fun setUp() {
        server.start()
        // Route the production Retrofit service to the local server only.
        val localClient: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val target = server.url(chain.request().url.encodedPath)
            chain.proceed(chain.request().newBuilder().url(target).build())
        }.build()
        api = NetworkModule.provideDeletionApi(localClient, NetworkModule.provideJson())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun takeRequest(): RecordedRequest {
        return checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
    }

    // A1
    @Test
    fun deleteMe_carriesOnlyTheGivenBearer() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        val response: Response<Unit> = api.deleteMe("Bearer ali-token")

        assertEquals(204, response.code())
        val request: RecordedRequest = takeRequest()
        assertEquals("DELETE /me HTTP/1.1", request.requestLine)
        assertEquals(listOf("Bearer ali-token"), request.headers.values("Authorization"))
    }

    // A1
    @Test
    fun unauthorized_isReturnedAfterOneRequest() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"UNAUTHORIZED"}"""))
        server.enqueue(MockResponse().setResponseCode(204))

        val response: Response<Unit> = api.deleteMe("Bearer ali-token")

        assertEquals(401, response.code())
        assertEquals("""{"code":"UNAUTHORIZED"}""", response.errorBody()?.string())
        assertEquals(1, server.requestCount)
    }

    // A1
    @Test
    fun lostConnection_isNotSentAgain() = runBlocking {
        // OkHttp resends by itself only when a reused connection breaks, so open one first.
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteMe("Bearer ali-token")

        var failed = false
        try {
            api.deleteMe("Bearer ali-token")
        } catch (e: IOException) {
            failed = true
        }

        assertTrue("A lost answer was hidden", failed)
        assertEquals(2, server.requestCount)
        takeRequest()
        assertEquals("The connection was not reused", 1, takeRequest().sequenceNumber)
    }
}
