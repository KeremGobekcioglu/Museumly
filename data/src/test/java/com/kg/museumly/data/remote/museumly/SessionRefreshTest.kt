package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.data.testutil.FakeDeletionStore
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Protects the session refresh through the real OkHttp chain, against a local fake server. */
class SessionRefreshTest {
    private val server = MockWebServer()
    private val tokens = FakeTokenStore()
    private val json: Json = NetworkModule.provideJson()
    private val newToken: String = tokenWithPayload("""{"sub":"alice","exp":4102444800}""")
    private val refreshCalls = AtomicInteger(0)
    private val libraryCalls = AtomicInteger(0)

    private var refreshAnswer: () -> MockResponse = { rotated() }
    private var libraryAnswer: (RecordedRequest) -> MockResponse = { request: RecordedRequest ->
        if (request.getHeader("Authorization") == "Bearer $newToken") {
            MockResponse().setBody("""{"version":1,"favorites":[],"shares":[]}""")
        } else {
            problem(401, "UNAUTHORIZED")
        }
    }
    private lateinit var api: LibraryApi

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/auth/refresh") {
                    refreshCalls.incrementAndGet()
                    return refreshAnswer()
                }
                libraryCalls.incrementAndGet()
                return libraryAnswer(request)
            }
        }
        server.start()
        tokens.signIn("alice", accessExpiresAtSeconds = 1L)
        // Route the production Retrofit services to the local server only.
        val localClient = OkHttpClient.Builder().addInterceptor { chain ->
            val target = server.url(chain.request().url.encodedPath)
            chain.proceed(chain.request().newBuilder().url(target).build())
        }.build()
        val refresher = SessionRefresher(tokens, NetworkModule.provideRefreshApi(localClient, json), json)
        val client = NetworkModule.provideMuseumlyOkHttpClient(
            localClient,
            AuthInterceptor(tokens),
            SessionAuthenticator(
                refresher, tokens, json, FakeDeletionStore(mutableListOf()), FakeProfileStore(null)
            ),
        )
        api = NetworkModule.provideLibraryApi(client, json)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun problem(status: Int, code: String): MockResponse {
        return MockResponse().setResponseCode(status).setBody("""{"status":$status,"code":"$code"}""")
    }

    private fun rotated(): MockResponse {
        return MockResponse().setBody(
            """{"accessToken":"$newToken","refreshToken":"R2","refreshExpiresAt":"2100-01-01T00:00:00Z"}"""
        )
    }

    private suspend fun pull(): Int {
        return api.getLibrary(ExpectedOwner("alice"), null).code()
    }

    /** Holds the first five answers until all five requests are in, so they get their 401 together. */
    private fun pullFiveAtOnce(): List<Result<Int>> {
        val barrier = CyclicBarrier(5)
        val normal: (RecordedRequest) -> MockResponse = libraryAnswer
        libraryAnswer = { request: RecordedRequest ->
            if (request.getHeader("Authorization") != "Bearer $newToken") {
                barrier.await(5, TimeUnit.SECONDS)
            }
            normal(request)
        }
        return runBlocking {
            List(5) { async(Dispatchers.IO) { runCatching { pull() } } }.awaitAll()
        }
    }

    @Test
    fun fiveExpiredRequests_shareOneRefresh() {
        val results: List<Result<Int>> = pullFiveAtOnce()

        assertEquals(List(5) { 200 }, results.map { it.getOrNull() })
        assertEquals(1, refreshCalls.get())
        assertEquals("R2", tokens.session.value?.refreshToken)
    }

    @Test
    fun fiveExpiredRequests_shareOneFailureAndKeepTheSession() {
        refreshAnswer = { MockResponse().setResponseCode(503).setHeadersDelay(500, TimeUnit.MILLISECONDS) }

        val results: List<Result<Int>> = pullFiveAtOnce()

        assertTrue(results.all { it.exceptionOrNull() is IOException })
        assertEquals(1, refreshCalls.get())
        assertEquals("refresh-alice", tokens.session.value?.refreshToken)
    }

    @Test
    fun rejectedRefresh_endsTheSession() = runBlocking {
        refreshAnswer = { problem(401, "INVALID_REFRESH_TOKEN") }

        assertEquals(401, pull())
        assertNull(tokens.session.value)
    }

    @Test
    fun signOutDuringRefresh_isNotUndone() = runBlocking {
        refreshAnswer = {
            tokens.session.value = null
            rotated()
        }

        pull()

        assertNull(tokens.session.value)
    }

    @Test
    fun deletedUser_endsTheSessionWithoutARefresh() = runBlocking {
        libraryAnswer = { problem(401, "USER_NOT_FOUND") }

        assertEquals(401, pull())
        assertEquals(0, refreshCalls.get())
        assertNull(tokens.session.value)
    }

    @Test
    fun secondUnauthorized_stopsAfterOneRetry() = runBlocking {
        libraryAnswer = { problem(401, "UNAUTHORIZED") }

        assertEquals(401, pull())
        assertEquals(1, refreshCalls.get())
        assertEquals(2, libraryCalls.get())
        assertEquals("R2", tokens.session.value?.refreshToken)
    }
}
