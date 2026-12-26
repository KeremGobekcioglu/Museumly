package com.kg.museumly.data.remote.museumly

import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Base64

private class FakeAuthTokenStore(initial: String?) : AuthTokenStoreInterface
{
    val state: MutableStateFlow<String?> = MutableStateFlow(initial)
    override val token: Flow<String?> = state
    override val session: Flow<AuthSession?> = state.map { current: String? ->
        if (current == null) {
            return@map null
        }
        return@map AuthSession("user-1", "google-1", current, "refresh-1", Instant.ofEpochSecond(4102444800L))
    }
    override suspend fun save(session: AuthSession) {
        state.value = session.accessToken
    }

    override suspend fun clear() {
        state.value = null
    }

    override suspend fun clearIf(expected: String) {
        state.compareAndSet(expected, null)
    }
}

private fun tokenWithExp(exp: Long): String {
    val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    val header: String = encoder.encodeToString("""{"alg":"none"}""".toByteArray())
    val payload: String = encoder.encodeToString("""{"exp":$exp}""".toByteArray())
    return "$header.$payload.sig"
}

// Year 2100 and 2101: two realistic, different tokens.
private val VALID_TOKEN: String = tokenWithExp(4102444800L)
private val NEWER_TOKEN: String = tokenWithExp(4133980800L)

class AuthInterceptorTest
{
    private lateinit var server: MockWebServer

    @Before
    fun setUp()
    {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown()
    {
        server.shutdown()
    }

    private fun call(store: FakeAuthTokenStore, path: String)
    {
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(store))
            .build()
        val request: Request = Request.Builder()
            .url(server.url(path))
            .build()

        val response: Response = client.newCall(request).execute()
        response.close()
    }

    @Test
    fun storedTokenIsSentAsBearerHeader()
    {
        val store = FakeAuthTokenStore(VALID_TOKEN)
        server.enqueue(MockResponse().setResponseCode(200))

        call(store,"/me")
        val recorded : RecordedRequest = server.takeRequest()
        assertEquals("Bearer $VALID_TOKEN", recorded.getHeader("Authorization"))
    }

    @Test
    fun listAndArtworkPathsGetNoHeaderAndTheirUnauthorizedKeepsTheToken() {
        val store = FakeAuthTokenStore(VALID_TOKEN)
        for (path in listOf("/artwork-lists/asia?size=1", "/artworks/met/1")) {
            server.enqueue(MockResponse().setResponseCode(401))
            call(store, path)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
        assertEquals(VALID_TOKEN, store.state.value)
    }

    @Test
    fun aPathThatOnlyContainsArtworksStillGetsTheToken() {
        val store = FakeAuthTokenStore(VALID_TOKEN)
        server.enqueue(MockResponse().setResponseCode(200))

        call(store, "/me/artworks/met/1")

        assertEquals("Bearer $VALID_TOKEN", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun noTokenMeansNoHeader() {
        val store: FakeAuthTokenStore = FakeAuthTokenStore(null)
        server.enqueue(MockResponse().setResponseCode(200))

        call(store, "/me")

        val recorded: RecordedRequest = server.takeRequest()
        assertNull(recorded.getHeader("Authorization"))
    }

    @Test
    fun authPathGetsNoHeaderAndItsUnauthorizedKeepsTheToken() {
        val store: FakeAuthTokenStore = FakeAuthTokenStore(VALID_TOKEN)
        server.enqueue(MockResponse().setResponseCode(401))

        call(store, "/auth/google")

        val recorded: RecordedRequest = server.takeRequest()
        assertNull(recorded.getHeader("Authorization"))
        assertEquals(VALID_TOKEN, store.state.value)
    }

    @Test
    fun unauthorizedOnProtectedPathClearsTheToken() {
        val store: FakeAuthTokenStore = FakeAuthTokenStore(VALID_TOKEN)
        server.enqueue(MockResponse().setResponseCode(401))

        call(store, "/me")

        assertNull(store.state.value)
    }

    @Test
    fun unauthorizedForAnOldTokenKeepsTheNewOne() {
        val store: FakeAuthTokenStore = FakeAuthTokenStore(VALID_TOKEN)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // The user signs in again while this request is still in flight.
                store.state.value = NEWER_TOKEN
                return MockResponse().setResponseCode(401)
            }
        }

        call(store, "/me")

        assertEquals(NEWER_TOKEN, store.state.value)
    }
}