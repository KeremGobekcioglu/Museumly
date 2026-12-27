package com.kg.museumly.data

import com.kg.museumly.data.remote.museumly.MeResponse
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.data.remote.museumly.toMeResponse
import com.kg.museumly.data.remote.museumly.toUserProfile
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.time.Instant

/**
 * Protects /me handling: a success is mapped and cached, a failure keeps the old cache,
 * and other 4xx vs 429/5xx/IO map to Rejected vs Failed. Robolectric because the repo calls android.util.Log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileRepositoryImplTest {

    private val me = MeResponse(
        id = "a37148d3-08b5-4ee8-82b1-8dd48d52c88d",
        email = "probe@example.com",
        memberNumber = 3322,
        displayName = "Ada Lovelace",
        pictureUrl = null,
        createdAt = "2026-11-29T20:11:19.841887Z",
    )

    private val tokens: FakeTokenStore = FakeTokenStore().apply { signIn(me.id) }

    private fun httpError(code: Int): HttpException =
        HttpException(Response.error<Any>(code, "".toResponseBody()))

    @Test
    fun mapper_keepsMicrosecondsAndNulls() {
        val profile: UserProfile = me.toUserProfile()
        assertEquals(Instant.parse("2026-11-29T20:11:19.841887Z"), profile.createdAt)
        assertNull(profile.pictureUrl)
        // Round trip is what ProfileStore relies on.
        assertEquals(profile, profile.toMeResponse().toUserProfile())
    }

    @Test
    fun mapper_blankNameBecomesNull() {
        assertNull(me.copy(displayName = "  ").toUserProfile().displayName)
    }

    @Test
    fun refresh_success_savesToCache() = runTest {
        val api: MuseumlyApi = mockk { coEvery { getMe() } returns me }
        val store = FakeProfileStore(null)

        val result = ProfileRepositoryImpl(api, store, tokens).refresh()

        assertTrue(result is ApiResult.Success)
        assertEquals(3322, store.state.value?.memberNumber)
    }

    @Test
    fun refresh_401_isRejected_andKeepsCache() = runTest {
        val cached: UserProfile = me.toUserProfile()
        val api: MuseumlyApi = mockk { coEvery { getMe() } throws httpError(401) }
        val store = FakeProfileStore(cached)

        val result = ProfileRepositoryImpl(api, store, tokens).refresh()

        assertTrue(result is ApiResult.Rejected)
        assertEquals(cached, store.state.value)
    }

    @Test
    fun refresh_500_isFailed() = runTest {
        val api: MuseumlyApi = mockk { coEvery { getMe() } throws httpError(500) }
        assertTrue(ProfileRepositoryImpl(api, FakeProfileStore(null), tokens).refresh() is ApiResult.Failed)
    }

    @Test
    fun refresh_429_isFailed() = runTest {
        val api: MuseumlyApi = mockk { coEvery { getMe() } throws httpError(429) }
        assertTrue(ProfileRepositoryImpl(api, FakeProfileStore(null), tokens).refresh() is ApiResult.Failed)
    }

    @Test
    fun refresh_offline_isFailed() = runTest {
        val api: MuseumlyApi = mockk { coEvery { getMe() } throws IOException("offline") }
        assertTrue(ProfileRepositoryImpl(api, FakeProfileStore(null), tokens).refresh() is ApiResult.Failed)
    }

    @Test
    fun refresh_answerForThePreviousAccount_isNotSaved() = runTest {
        val api: MuseumlyApi = mockk {
            coEvery { getMe() } answers {
                tokens.signIn("bob") // the account changes while /me is loading
                me
            }
        }
        val store = FakeProfileStore(null)

        val result = ProfileRepositoryImpl(api, store, tokens).refresh()

        assertTrue(result is ApiResult.Failed)
        assertNull(store.state.value)
    }

    // P1
    @Test
    fun refresh_sessionClosedRightBeforeTheWrite_savesNothing() = runTest {
        for (next: AuthSession? in listOf(null, sessionFor("bora"))) {
            tokens.signIn(me.id)
            val api: MuseumlyApi = mockk { coEvery { getMe() } returns me }
            val store = FakeProfileStore(null)
            store.beforeWrite = { tokens.session.value = next }

            val result: ApiResult<UserProfile> = ProfileRepositoryImpl(api, store, tokens).refresh()

            assertNull("Next session: ${next?.userId}", store.state.value)
            assertTrue("Next session: ${next?.userId}", result is ApiResult.Failed)
        }
    }
}
