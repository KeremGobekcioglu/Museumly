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

/**
 * Protects isSignedIn (a stored token only counts while its exp is in the future)
 * and what login reports when /me fails. exp = 1 and the year 2100 avoid a clock.
 */
class AuthRepositoryImplTest {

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
        return AuthRepositoryImpl(mockk<MuseumlyApi>(), FakeTokenStore(stored), mockk<ProfileRepository>())
    }

    private fun loginRepo(store: FakeTokenStore, me: ApiResult<UserProfile>): AuthRepositoryImpl {
        val api: MuseumlyApi = mockk {
            coEvery { loginWithGoogle(any()) } returns LoginResponse(tokenWithExp(4102444800L))
        }
        val profiles: ProfileRepository = mockk {
            coEvery { clear() } just Runs
            coEvery { refresh() } returns me
        }
        return AuthRepositoryImpl(api, store, profiles)
    }

    @Test
    fun login_rejectedMe_returnsFalseAndLeavesNoToken() = runTest {
        val store: FakeTokenStore = FakeTokenStore(null)

        val signedIn: Boolean = loginRepo(store, ApiResult.Rejected("HTTP 401")).loginWithGoogle("id")

        assertFalse(signedIn)
        assertNull(store.state.value)
    }

    @Test
    fun login_failedMe_stillSucceeds() = runTest {
        val store: FakeTokenStore = FakeTokenStore(null)
        val failed: ApiResult<UserProfile> = ApiResult.Failed(IOException("offline"))

        assertTrue(loginRepo(store, failed).loginWithGoogle("id"))
    }

    @Test
    fun expiredToken_isNotSignedIn() = runTest {
        assertFalse(repoWith(tokenWithExp(1L)).isSignedIn.first())
    }

    @Test
    fun futureToken_isSignedIn() = runTest {
        assertTrue(repoWith(tokenWithExp(4102444800L)).isSignedIn.first())
    }
}