package com.kg.museumly.data

import com.kg.museumly.data.remote.museumly.LoginResponse
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.UserProfile
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64
import com.kg.museumly.data.testutil.RecordingLibrarySyncScheduler
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
/**
 * Protects isSignedIn (a stored token only counts while its exp is in the future)
 * and what login reports when /me fails. exp = 1 and the year 2100 avoid a clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AuthRepositoryImplTest {

    private val scheduler = RecordingLibrarySyncScheduler()
    private class FakeTokenStore(stored: String?) : AuthTokenStoreInterface {
        val state: MutableStateFlow<String?> = MutableStateFlow(stored)
        override val token: Flow<String?> = state
        override suspend fun save(token: String) {
            state.value = token
        }
        override suspend fun clear() {
            state.value = null
        }
        override suspend fun clearIf(expected: String) {
            state.compareAndSet(expected, null)
        }
    }

    private fun b64(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    }

    private fun tokenWithExp(exp: Long): String {
        return b64("""{"alg":"none"}""") + "." + b64("""{"exp":$exp}""") + ".sig"
    }

    private fun repoWith(stored: String?): AuthRepositoryImpl {
        return AuthRepositoryImpl(mockk<MuseumlyApi>(), FakeTokenStore(stored), mockk<ProfileRepository>(), scheduler)
    }

    private fun loginRepo(store: FakeTokenStore, me: ApiResult<UserProfile>): AuthRepositoryImpl {
        val api: MuseumlyApi = mockk {
            coEvery { loginWithGoogle(any()) } returns LoginResponse(tokenWithExp(4102444800L))
        }
        val profiles: ProfileRepository = mockk {
            coEvery { clear() } just Runs
            coEvery { refresh() } returns me
        }
        return AuthRepositoryImpl(api, store, profiles, scheduler)
    }

    @Test
    fun login_rejectedMe_clearsTokenAndDoesNotRequestSync() = runTest {
        val store = FakeTokenStore(null)

        val repository = loginRepo(
            store,
            ApiResult.Rejected("HTTP 401")
        )

        val signedIn = repository.loginWithGoogle("id")

        assertFalse(signedIn)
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

        assertTrue(signedIn)
        assertTrue(repository.isSignedIn.first())
        assertEquals(1, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }

    @Test
    fun expiredToken_isNotSignedIn() = runTest {
        assertFalse(repoWith(tokenWithExp(1L)).isSignedIn.first())
    }

    @Test
    fun futureToken_isSignedIn() = runTest {
        assertTrue(repoWith(tokenWithExp(4102444800L)).isSignedIn.first())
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

        assertTrue(signedIn)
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
            scheduler
        )

        val signedIn = repository.loginWithGoogle("id")

        assertFalse(signedIn)
        assertNull(store.state.value)
        assertEquals(0, scheduler.nowRequests)
        assertEquals(0, scheduler.afterChangeRequests)
    }
}