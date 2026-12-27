package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.data.testutil.FakeRefreshApi
import com.kg.museumly.data.testutil.FakeTokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import retrofit2.Response
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Protects the gate: account deletion and a token refresh never overlap. */
class SessionRefresherGateTest {

    // A gate that stays locked would block forever.
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val tokens = FakeTokenStore()
    private val refreshApi = FakeRefreshApi()
    private val refresher = SessionRefresher(tokens, refreshApi, NetworkModule.provideJson())
    private val newToken: String = tokenWithPayload("""{"sub":"alice","exp":4102444801}""")

    private fun rotated(): Response<RefreshResponse> {
        return Response.success(RefreshResponse(newToken, "R2", "2100-01-01T00:00:00Z"))
    }

    // G1
    @Test
    fun action_waitsForARunningRefreshAndSeesItsTokens() = runBlocking {
        tokens.signIn("alice")
        val oldToken: String = tokens.accessToken.orEmpty()
        val refreshStarted = CountDownLatch(1)
        val letRefreshFinish = CountDownLatch(1)
        refreshApi.answer = {
            refreshStarted.countDown()
            letRefreshFinish.await(10, TimeUnit.SECONDS)
            rotated()
        }
        val refreshing: Deferred<String?> = async(Dispatchers.IO) { refresher.freshToken(oldToken) }
        refreshStarted.await(10, TimeUnit.SECONDS)

        val actionStarted = CountDownLatch(1)
        val seen: Deferred<String?> = async(Dispatchers.IO) {
            refresher.whileNoRefresh {
                actionStarted.countDown()
                tokens.session.first()?.refreshToken
            }
        }
        // Correct code can never open this latch, so the short wait can't make the test flaky.
        val startedTooEarly: Boolean = actionStarted.await(300, TimeUnit.MILLISECONDS)
        letRefreshFinish.countDown()

        assertEquals("R2", seen.await())
        assertEquals(newToken, refreshing.await())
        assertFalse("The action ran during the refresh", startedTooEarly)
    }

    // G2
    @Test
    fun refreshDuringTheAction_waitsAndFindsTheSessionClosed() = runBlocking {
        tokens.signIn("alice")
        val oldToken: String = tokens.accessToken.orEmpty()
        refreshApi.answer = { rotated() }
        val actionStarted = CompletableDeferred<Unit>()
        val letActionFinish = CompletableDeferred<Unit>()
        val action: Deferred<Unit> = async(Dispatchers.IO) {
            refresher.whileNoRefresh {
                actionStarted.complete(Unit)
                letActionFinish.await()
                tokens.clear()
            }
        }
        actionStarted.await()

        val refreshReturned = CountDownLatch(1)
        val refreshing: Deferred<String?> = async(Dispatchers.IO) {
            val token: String? = refresher.freshToken(oldToken)
            refreshReturned.countDown()
            token
        }
        val returnedTooEarly: Boolean = refreshReturned.await(300, TimeUnit.MILLISECONDS)
        letActionFinish.complete(Unit)

        action.await()
        assertNull(refreshing.await())
        assertFalse("The refresh did not wait", returnedTooEarly)
        assertEquals(emptyList<String>(), refreshApi.sentTokens)
    }

    // G3
    @Test
    fun failingAction_reachesTheCallerAndFreesTheGate() = runBlocking {
        tokens.signIn("alice")
        refreshApi.answer = { rotated() }
        val failure = IllegalStateException("action failed")

        try {
            refresher.whileNoRefresh<Unit> { throw failure }
            fail("The failure was swallowed")
        } catch (e: IllegalStateException) {
            // Coroutines may copy an exception to add a stack trace.
            assertSame(failure, e.cause ?: e)
        }

        // Another thread: the one that held the gate could enter again anyway.
        val refreshing: Deferred<String?> = async(Dispatchers.IO) {
            refresher.freshToken(tokens.accessToken.orEmpty())
        }
        assertEquals(newToken, refreshing.await())
    }
}
