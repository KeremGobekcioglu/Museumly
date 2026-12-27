package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.testutil.FakeDeletionStore
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.StoreWrite
import com.kg.museumly.data.testutil.localClientFor
import com.kg.museumly.data.testutil.photoOf
import com.kg.museumly.data.testutil.problemResponse
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.util.Collections

/**
 * Protects what a 401 leaves behind when the account was deleted on another phone.
 * Robolectric because the implementation may call android.util.Log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeletedElsewhereTest {
    private val json: Json = NetworkModule.provideJson()
    private val server = MockWebServer()
    private val paths: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val tokens = FakeTokenStore(events)
    private val store = FakeDeletionStore(events)
    private val profiles = FakeProfileStore(profileFor("ali"))
    private lateinit var api: LibraryApi

    @Volatile
    private var libraryAnswer: () -> MockResponse = { problemResponse(401, "USER_NOT_FOUND") }

    @Volatile
    private var refreshAnswer: () -> MockResponse = { MockResponse().setResponseCode(503) }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths.add(request.path)
                if (request.path == "/auth/refresh") {
                    return refreshAnswer()
                }
                return libraryAnswer()
            }
        }
        server.start()
        tokens.signIn("ali")
        val localClient: OkHttpClient = localClientFor(server)
        val refresher = SessionRefresher(tokens, NetworkModule.provideRefreshApi(localClient, json), json)
        val client: OkHttpClient = NetworkModule.provideMuseumlyOkHttpClient(
            localClient,
            AuthInterceptor(tokens),
            SessionAuthenticator(refresher, tokens, json, store, profiles),
        )
        api = NetworkModule.provideLibraryApi(client, json)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private suspend fun pullAsAli(): Response<LibraryDto> {
        return api.getLibrary(ExpectedOwner("ali"), null)
    }

    // R2
    @Test
    fun userNotFound_savesTheRecordBeforeTheSessionCloses() = runBlocking {
        for (profile: UserProfile? in listOf(profileFor("ali"), profileFor("bora"), null)) {
            val own: Boolean = profile?.id == "ali"
            events.clear()
            paths.clear()
            store.records.value = emptyList()
            profiles.state.value = profile
            tokens.signIn("ali")

            assertEquals(401, pullAsAli().code())

            assertEquals(listOf("already deleted saved ali", "session closed ali"), events)
            assertEquals(
                DeletionRecord(
                    userId = "ali",
                    googleSub = "google-ali",
                    email = if (own) "ali@example.com" else null,
                    photoUrl = if (own) photoOf("ali") else null,
                    state = DeletionState.CLEANUP_PENDING,
                    serverConfirmed = true,
                ),
                store.record("ali"),
            )
            assertEquals(listOf<String?>("/me/library"), paths)
        }
    }

    // R3
    @Test
    fun recordNotSaved_keepsTheSessionAndPassesThe401On() = runBlocking {
        store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.ALREADY_DELETED }

        val response: Response<LibraryDto> = pullAsAli()

        assertEquals(401, response.code())
        assertEquals("USER_NOT_FOUND", readProblemCode(json, response.errorBody()?.string().orEmpty()))
        // The next request gets the same 401, so nothing is lost.
        assertEquals("ali", tokens.session.value?.userId)
        assertEquals(emptyList<String>(), events)
    }

    // R4
    @Test
    fun answerForAli_whileBoraIsSignedIn_changesNothing() = runBlocking {
        libraryAnswer = {
            tokens.signIn("bora")
            problemResponse(401, "USER_NOT_FOUND")
        }

        assertEquals(401, pullAsAli().code())

        assertEquals("bora", tokens.session.value?.userId)
        assertEquals(emptyList<String>(), events)
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
    }

    // R5
    @Test
    fun refusedRefresh_savesNoRecord() = runBlocking {
        libraryAnswer = { problemResponse(401, "UNAUTHORIZED") }
        refreshAnswer = { problemResponse(401, "INVALID_REFRESH_TOKEN") }

        assertEquals(401, pullAsAli().code())

        assertTrue(paths.contains("/auth/refresh"))
        // Closed, but the account may still exist.
        assertEquals(listOf("session closed ali"), events)
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
    }

    // R5
    @Test
    fun otherOrMissingCode_savesNoRecord() = runBlocking {
        val answers: Map<String, MockResponse> = mapOf(
            "another code" to problemResponse(401, "SOMETHING_NEW"),
            "no code" to MockResponse().setResponseCode(401).setBody("""{"status":401}"""),
            "not JSON" to MockResponse().setResponseCode(401).setBody("<html>"),
            "empty" to MockResponse().setResponseCode(401),
        )
        for ((name: String, answer: MockResponse) in answers) {
            libraryAnswer = { answer }

            assertEquals(name, 401, pullAsAli().code())

            assertEquals(name, "ali", tokens.session.value?.userId)
            assertEquals(name, emptyList<String>(), events)
            assertEquals(name, emptyList<DeletionRecord>(), store.records.value)
        }
    }
}
