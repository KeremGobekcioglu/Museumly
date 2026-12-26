package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.data.testutil.sampleDto
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class LibraryApiTest {
    private val server = MockWebServer()
    private val tokens = FakeTokenStore()
    private val alice = ExpectedOwner("alice")
    private val add = LibraryChangeDto(ChangeKind.FAVORITE, ChangeOp.ADD, "met", "123")
    private lateinit var api: LibraryApi

    @Before
    fun setUp() {
        server.start()
        runBlocking { tokens.signIn("alice") }
        // Route the production Retrofit service to the local server only.
        val localClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val target = server.url(request.url.encodedPath)
            chain.proceed(request.newBuilder().url(target).build())
        }.build()
        val client = NetworkModule.provideMuseumlyOkHttpClient(localClient, AuthInterceptor(tokens))
        api = NetworkModule.provideLibraryApi(client, NetworkModule.provideJson())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun initialPullSendsBearerWithoutVersionAndDecodesBothLists() = runBlocking {
        val artwork = Json.encodeToString(sampleDto())
        val at = "2026-12-16T10:00:00.123Z"
        server.enqueue(MockResponse().setHeader("ETag", "\"8\"").setBody("""
            {
              "version": 8,
              "favorites": [{"artwork": $artwork, "sectionId": "asia", "at": "$at"}],
              "shares": [{"artwork": $artwork, "sectionId": "featured", "at": "$at"}]
            }
        """))

        val response = api.getLibrary(alice, null)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/me/library", request.path)
        assertEquals("Bearer " + tokens.accessToken, request.getHeader("Authorization"))
        assertNull(request.getHeader("If-None-Match"))
        assertEquals("\"8\"", response.headers()["ETag"])
        val snapshot = requireNotNull(response.body())
        assertEquals(8L, snapshot.version)
        assertEquals(LibraryEntryDto(sampleDto(), "asia", at), snapshot.favorites.single())
        assertEquals(LibraryEntryDto(sampleDto(), "featured", at), snapshot.shares.single())
    }

    @Test
    fun conditionalPullPreservesQuotesAndExposesEmpty304() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))
        val response = api.getLibrary(alice, "\"8\"")
        assertEquals("\"8\"", server.takeRequest().getHeader("If-None-Match"))
        assertEquals(304, response.code())
        assertNull(response.body())
    }

    @Test
    fun postSendsOnlyOrderedChangeFieldsAndDecodesIndexedRejections() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"version":9,"rejected":[
              {"index":1,"kind":"share","op":"add","source":"met","sourceId":"456","reason":"ARTWORK_NOT_FOUND"}
            ]}
        """))
        val changes = listOf(
            add,
            LibraryChangeDto(ChangeKind.SHARE, ChangeOp.ADD, "met", "456"),
            add.copy(op = ChangeOp.REMOVE)
        )

        val response = api.postChanges(alice, LibraryChangesRequest(changes))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/me/library/changes", request.path)
        assertEquals("Bearer " + tokens.accessToken, request.getHeader("Authorization"))
        val expected = Json.parseToJsonElement("""
            {"changes":[
              {"kind":"favorite","op":"add","source":"met","sourceId":"123"},
              {"kind":"share","op":"add","source":"met","sourceId":"456"},
              {"kind":"favorite","op":"remove","source":"met","sourceId":"123"}
            ]}
        """)
        assertEquals(expected, Json.parseToJsonElement(request.body.readUtf8()))
        val result = requireNotNull(response.body())
        assertEquals(9L, result.version)
        assertEquals(
            RejectedChangeDto(1, ChangeKind.SHARE, ChangeOp.ADD, "met", "456", "ARTWORK_NOT_FOUND"),
            result.rejected.single()
        )
    }

    @Test
    fun batchAcceptsOneThroughOneHundredChanges() {
        LibraryChangesRequest(listOf(add))
        LibraryChangesRequest(List(100) { add })
        assertThrows(IllegalArgumentException::class.java) { LibraryChangesRequest(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { LibraryChangesRequest(List(101) { add }) }
    }

    @Test
    fun shareRemovalCannotBeConstructed() {
        assertThrows(IllegalArgumentException::class.java) {
            add.copy(kind = ChangeKind.SHARE, op = ChangeOp.REMOVE)
        }
    }

    @Test
    fun previousAccountBatchNeverLeavesThePhone() {
        runBlocking { tokens.signIn("bob") }
        val bobToken = tokens.accessToken
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(AccountChangedException::class.java) {
            runBlocking { api.postChanges(alice, LibraryChangesRequest(listOf(add))) }
        }
        assertEquals(0, server.requestCount)
        assertEquals(bobToken, tokens.accessToken)
    }

    @Test
    fun pullStopsLocallyAfterSignOutOrExpiry() {
        for (stored in listOf(null, sessionFor("alice", accessExpiresAtSeconds = 1L))) {
            tokens.session.value = stored
            server.enqueue(MockResponse().setResponseCode(401))
            assertThrows(AccountChangedException::class.java) {
                runBlocking { api.getLibrary(alice, null) }
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun libraryUnauthorizedResponseClearsTokenAndExposes401() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        val response = api.getLibrary(alice, null)
        assertEquals(401, response.code())
        assertNull(tokens.accessToken)
    }
}
