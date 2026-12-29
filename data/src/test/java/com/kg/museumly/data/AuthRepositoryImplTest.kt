package com.kg.museumly.data

import app.cash.turbine.test
import com.kg.museumly.data.remote.museumly.LoginResponse
import com.kg.museumly.data.remote.museumly.LogoutRequest
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.Base64
import com.kg.museumly.data.testutil.FakeAccountDeletion
import com.kg.museumly.data.testutil.RecordingLibrarySyncScheduler
import com.kg.museumly.data.testutil.sessionFor
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
/**
 * Protects isSignedIn (follows the session's deadline, not the access token's exp)
 * and what login reports when /me fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AuthRepositoryImplTest {

    private val scheduler = RecordingLibrarySyncScheduler()
    private val accountDeletion = FakeAccountDeletion()
    private class FakeTokenStore(stored: AuthSession?) : AuthTokenStoreInterface {
        val state: MutableStateFlow<AuthSession?> = MutableStateFlow(stored)
        override val session: Flow<AuthSession?> = state
        override val token: Flow<String?> = state.map { current: AuthSession? ->
            return@map current?.accessToken
        }
        override suspend fun save(session: AuthSession) {
            state.value = session
        }
        override suspend fun clear() {
            state.value = null
        }
        override suspend fun clearIf(expected: String) {
            state.update { current: AuthSession? ->
                if (current?.accessToken == expected) {
                    return@update null
                }
                return@update current
            }
        }
        override suspend fun replaceIf(expectedRefreshToken: String, newSession: AuthSession): Boolean {
            error("not used here")
        }
    }

    private fun b64(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    }

    private fun tokenWithExp(exp: Long): String {
        return b64("""{"alg":"none"}""") + "." + b64("""{"sub":"user-1","exp":$exp}""") + ".sig"
    }

    private fun loginResponse(): LoginResponse {
        return LoginResponse(
            accessToken = tokenWithExp(4102444800L),
            refreshToken = "refresh-1",
            refreshExpiresAt = "2100-01-01T00:00:00.123456789Z",
            googleSub = "google-1",
        )
    }

    private fun repoWith(stored: AuthSession?): AuthRepositoryImpl {
        return AuthRepositoryImpl(
            mockk<MuseumlyApi>(), FakeTokenStore(stored), mockk<ProfileRepository>(), scheduler, accountDeletion
        )
    }

    private fun loginRepo(store: FakeTokenStore, me: ApiResult<UserProfile>): AuthRepositoryImpl {
        val api: MuseumlyApi = mockk {
            coEvery { loginWithGoogle(any()) } returns loginResponse()
            coEvery { logout(any()) } returns Response.success(Unit)
        }
        val profiles: ProfileRepository = mockk {
            coEvery { clear() } just Runs
            coEvery { refresh() } returns me
        }
        return AuthRepositoryImpl(api, store, profiles, scheduler, accountDeletion)
    }

    @Test
    fun login_rejectedMe_clearsTokenAndDoesNotRequestSync() = runTest {
        val store = FakeTokenStore(null)

        val repository = loginRepo(
            store,
            ApiResult.Rejected("HTTP 401")
        )

        val signedIn = repository.loginWithGoogle("id")

        assertEquals(LoginResult.FAILED, signedIn)
        assertNull(store.state.value)
        assertEquals(0, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }

    @Test
    fun login_failedMe_stillSucceeds() = runTest {
        val store: FakeTokenStore = FakeTokenStore(null)
        val failed: ApiResult<UserProfile> = ApiResult.Failed(IOException("offline"))
        val repository = loginRepo(store,failed)

        val signedIn = repository.loginWithGoogle("id")

        assertEquals(LoginResult.SIGNED_IN, signedIn)
        assertTrue(repository.isSignedIn.first())
        assertEquals(1, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }

    @Test
    fun login_unreadableResponse_returnsFalseAndSavesNothing() = runTest {
        val good: LoginResponse = loginResponse()
        val bodies: List<String> = listOf(
            """{"accessToken":"${good.accessToken}"}""",
            Json.encodeToString(good.copy(accessToken = "not-a-jwt")),
            Json.encodeToString(good.copy(refreshToken = "")),
            Json.encodeToString(good.copy(refreshExpiresAt = "tomorrow")),
        )
        val server = MockWebServer()
        server.start()
        try {
            // The real converter, so this breaks if a missing field ever becomes optional.
            val api: MuseumlyApi = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(Json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MuseumlyApi::class.java)
            for (body: String in bodies) {
                server.enqueue(MockResponse().setBody(body))
                val store = FakeTokenStore(null)
                val repository =
                    AuthRepositoryImpl(api, store, mockk<ProfileRepository>(), scheduler, accountDeletion)

                assertEquals(body, LoginResult.FAILED, repository.loginWithGoogle("id"))
                assertNull(body, store.state.value)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun noSession_isNotSignedIn() = runTest {
        assertFalse(repoWith(null).isSignedIn.first())
    }

    @Test
    fun expiredAccessTokenWithLiveSession_isSignedIn() = runTest {
        assertTrue(repoWith(sessionFor("user-1", accessExpiresAtSeconds = 1L)).isSignedIn.first())
    }

    @Test
    fun sessionPastItsDeadline_isNotSignedInEvenWithAUsableAccessToken() = runTest {
        val ended: AuthSession = sessionFor("user-1", refreshExpiresAt = Instant.ofEpochSecond(1L))
        assertFalse(repoWith(ended).isSignedIn.first())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun isSignedIn_turnsFalseWhenTheDeadlinePasses() = runTest {
        // The deadline comes from the real clock; the wait runs on virtual time.
        val ending: AuthSession = sessionFor("user-1", refreshExpiresAt = Instant.now().plusSeconds(3600))
        repoWith(ending).isSignedIn.test {
            assertTrue(awaitItem())
            testScheduler.advanceTimeBy(3_600_001)
            assertFalse(awaitItem())
        }
    }

    @Test
    fun login_success_requestsSyncOnce() = runTest {
        val store = FakeTokenStore(null)
        val profile = mockk<UserProfile>()

        val repository = loginRepo(
            store,
            ApiResult.Success(profile)
        )

        val signedIn = repository.loginWithGoogle("id")

        assertEquals(LoginResult.SIGNED_IN, signedIn)
        assertEquals(1, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }

    @Test
    fun login_networkFailure_doesNotRequestSync() = runTest {
        val store = FakeTokenStore(null)

        val api = mockk<MuseumlyApi>()

        coEvery {
            api.loginWithGoogle(any())
        } throws IOException("offline")

        val repository = AuthRepositoryImpl(
            api,
            store,
            mockk<ProfileRepository>(),
            scheduler,
            accountDeletion,
        )

        val signedIn = repository.loginWithGoogle("id")

        assertEquals(LoginResult.FAILED, signedIn)
        assertNull(store.state.value)
        assertEquals(0, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }

    private fun signOutRepo(store: FakeTokenStore, api: MuseumlyApi): AuthRepositoryImpl {
        val profiles: ProfileRepository = mockk { coEvery { clear() } just Runs }
        return AuthRepositoryImpl(api, store, profiles, scheduler, accountDeletion)
    }

    @Test
    fun signOut_clearsThePhoneFirst_thenEndsTheServerSession() = runTest {
        val store = FakeTokenStore(sessionFor("user-1"))
        var sentToken: String? = null
        var phoneWasCleared = false
        val api: MuseumlyApi = mockk {
            coEvery { logout(any()) } answers {
                sentToken = firstArg<LogoutRequest>().refreshToken
                phoneWasCleared = store.state.value == null
                Response.success(Unit)
            }
        }

        signOutRepo(store, api).signOut()

        assertEquals("refresh-user-1", sentToken)
        assertTrue(phoneWasCleared)
    }

    @Test
    fun signOut_offline_stillSignsOut() = runTest {
        val store = FakeTokenStore(sessionFor("user-1"))
        val api: MuseumlyApi = mockk { coEvery { logout(any()) } throws IOException("offline") }

        signOutRepo(store, api).signOut()

        assertNull(store.state.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun signOut_leavingTheScreen_stillReachesTheServer() = runTest {
        val serverAnswers = CompletableDeferred<Unit>()
        var finished = false
        val api: MuseumlyApi = mockk {
            coEvery { logout(any()) } coAnswers {
                serverAnswers.await()
                finished = true
                Response.success(Unit)
            }
        }
        val job: Job = launch { signOutRepo(FakeTokenStore(sessionFor("user-1")), api).signOut() }
        runCurrent() // sign-out is now waiting for the server

        job.cancel()
        serverAnswers.complete(Unit)
        job.join()

        assertTrue(finished)
    }
}
