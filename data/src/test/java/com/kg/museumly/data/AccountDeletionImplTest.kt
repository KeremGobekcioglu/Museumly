package com.kg.museumly.data

import android.database.sqlite.SQLiteException
import app.cash.turbine.test
import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.data.remote.museumly.DeletionApi
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.RefreshResponse
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.SyncResult
import com.kg.museumly.data.testutil.FakeDeletionApi
import com.kg.museumly.data.testutil.FakeDeletionStore
import com.kg.museumly.data.testutil.FakeLocalAccountDataCleaner
import com.kg.museumly.data.testutil.FakeNetworkMonitor
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeRefreshApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.MovableClock
import com.kg.museumly.data.testutil.StoreWrite
import com.kg.museumly.data.testutil.UnreadableDeletionStore
import com.kg.museumly.data.testutil.awaitDuring
import com.kg.museumly.data.testutil.credentialsOf
import com.kg.museumly.data.testutil.errorAnswer
import com.kg.museumly.data.testutil.photoOf
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import com.kg.museumly.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val NOW: Instant = Instant.parse("2026-12-27T10:00:00Z")

/**
 * Protects the deletion flow: what is saved, sent and cleaned, and in which order.
 * Robolectric because the implementation may call android.util.Log.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountDeletionImplTest {
    private val json: Json = NetworkModule.provideJson()
    private val syncer: FavoritesAndSharesSyncer = mockk { coEvery { sync() } returns SyncResult.SUCCESS }
    private val alice: AuthSession = sessionFor("alice")
    private val bora: AuthSession = sessionFor("bora")
    private val newToken: String = tokenWithPayload("""{"sub":"alice","exp":4102444801}""")
    private val newPair = DeletionCredentials(newToken, "R2", Instant.parse("2100-01-02T00:00:00Z"))

    /** One phone and its server. Tests with several cases build one per case. */
    private inner class Phone(
        session: AuthSession? = alice,
        profile: UserProfile? = profileFor("alice"),
    ) {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val store = FakeDeletionStore(events)
        val tokens = FakeTokenStore(events)
        val profiles = FakeProfileStore(profile)
        val refreshApi = FakeRefreshApi(events)
        val deletionApi = FakeDeletionApi(events)
        val cleaner = FakeLocalAccountDataCleaner(events)
        val network = FakeNetworkMonitor()
        val clock = MovableClock(NOW)
        val refresher = SessionRefresher(tokens, refreshApi, json)
        val librarySync = LibrarySyncExecution(syncer)
        val deletion: AccountDeletionImpl = deletionWith(refreshApi, deletionApi)

        init {
            tokens.session.value = session
        }

        fun deletionWith(
            refresh: RefreshApi,
            delete: DeletionApi,
            deletionStore: DeletionStoreInterface = store,
        ): AccountDeletionImpl {
            return AccountDeletionImpl(
                deletionStore = deletionStore,
                tokenStore = tokens,
                profileStore = profiles,
                refresher = refresher,
                refreshApi = refresh,
                deletionApi = delete,
                cleaner = cleaner,
                networkMonitor = network,
                json = json,
                clock = clock,
                librarySync = librarySync,
            )
        }

        /** Answers the requests in this order. One more request than answers fails the test. */
        fun serverAnswers(vararg answers: () -> Response<Unit>) {
            val left: MutableList<() -> Response<Unit>> = answers.toMutableList()
            deletionApi.answer = {
                check(left.isNotEmpty()) { "One DELETE too many" }
                left.removeAt(0).invoke()
            }
        }

        fun assertNothingSent(message: String? = null) {
            assertEquals(message, emptyList<String>(), deletionApi.bearers)
            assertEquals(message, emptyList<String>(), refreshApi.sentTokens)
        }

        /** Still pending with these tokens, and no local row was touched. */
        fun assertStillPending(message: String, credentials: DeletionCredentials = credentialsOf(alice)) {
            assertEquals(message, DeletionState.DELETION_PENDING, store.record("alice")?.state)
            assertEquals(message, credentials, store.savedCredentials["alice"])
            assertEquals(message, emptyList<String>(), cleaner.requested)
        }
    }

    private fun deleted(): Response<Unit> {
        return Response.success<Unit>(204, null)
    }

    private fun userNotFound(): Response<Unit> {
        return errorAnswer(401, "USER_NOT_FOUND")
    }

    private fun unauthorized(): Response<Unit> {
        return errorAnswer(401, "UNAUTHORIZED")
    }

    private fun timedOut(): Response<Unit> {
        throw SocketTimeoutException("timeout")
    }

    private fun rotated(): Response<RefreshResponse> {
        return Response.success(
            RefreshResponse(newPair.accessToken, newPair.refreshToken, newPair.refreshExpiresAt.toString())
        )
    }

    private fun refreshRefused(): Response<RefreshResponse> {
        return errorAnswer(401, "INVALID_REFRESH_TOKEN")
    }

    private fun bearer(session: AuthSession): String {
        return "Bearer ${session.accessToken}"
    }

    // --- Starting ---

    // D1
    @Test
    fun request_offline_startsNothing() = runTest {
        val phone = Phone()
        phone.network.isOnline.value = false

        assertEquals(DeletionResult.OFFLINE, phone.deletion.request("alice"))

        assertEquals(alice, phone.tokens.session.value)
        assertEquals(emptyList<String>(), phone.events)
    }

    // D1
    @Test
    fun request_withoutThatUsersSession_startsNothing() = runTest {
        for (session: AuthSession? in listOf(null, bora)) {
            val phone = Phone(session = session)

            assertEquals(DeletionResult.ACCOUNT_CHANGED, phone.deletion.request("alice"))

            assertEquals(session, phone.tokens.session.value)
            assertEquals(emptyList<String>(), phone.events)
        }
    }

    // D2
    @Test
    fun request_recordNotSaved_keepsTheSessionAndSendsNothing() = runTest {
        val phone = Phone()
        phone.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.ADD }

        assertEquals(DeletionResult.NOT_SAVED, phone.deletion.request("alice"))

        assertEquals(alice, phone.tokens.session.value)
        assertEquals(emptyList<String>(), phone.events)
    }

    // D3, D7
    @Test
    fun request_finalAnswer_runsEveryStepInOrder() = runTest {
        val finalAnswers: List<() -> Response<Unit>> = listOf({ deleted() }, { userNotFound() })
        for (answer: () -> Response<Unit> in finalAnswers) {
            val phone = Phone()
            phone.serverAnswers(answer)

            assertEquals(DeletionResult.DELETED, phone.deletion.request("alice"))

            assertEquals(
                listOf(
                    "record saved alice",
                    "session closed alice",
                    "DELETE sent",
                    "cleanup saved alice confirmed=true",
                    "cleaned alice",
                    "record removed alice",
                ),
                phone.events,
            )
            assertEquals(listOf(bearer(alice)), phone.deletionApi.bearers)
            assertEquals(listOf<String?>(photoOf("alice")), phone.cleaner.photoUrls)
            assertEquals(emptyList<DeletionRecord>(), phone.store.records.value)
        }
    }

    // D3, D11
    @Test
    fun request_onTheWire_neverLogsOutAndRefreshesWithoutABearer() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"UNAUTHORIZED"}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"accessToken":"$newToken","refreshToken":"R2","refreshExpiresAt":"2100-01-02T00:00:00Z"}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(204))
            // Route the production Retrofit services to the local server only.
            val localClient: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
                val target = server.url(chain.request().url.encodedPath)
                chain.proceed(chain.request().newBuilder().url(target).build())
            }.build()
            val phone = Phone()
            val deletion: AccountDeletionImpl = phone.deletionWith(
                NetworkModule.provideRefreshApi(localClient, json),
                NetworkModule.provideDeletionApi(localClient, json),
            )

            assertEquals(DeletionResult.DELETED, deletion.request("alice"))

            assertEquals(3, server.requestCount)
            val first: RecordedRequest = server.takeRequest()
            val refresh: RecordedRequest = server.takeRequest()
            val second: RecordedRequest = server.takeRequest()
            assertEquals("DELETE /me", "${first.method} ${first.path}")
            assertEquals(bearer(alice), first.getHeader("Authorization"))
            assertEquals("POST /auth/refresh", "${refresh.method} ${refresh.path}")
            assertNull(refresh.getHeader("Authorization"))
            assertEquals("""{"refreshToken":"refresh-alice"}""", refresh.body.readUtf8())
            assertEquals("DELETE /me", "${second.method} ${second.path}")
            assertEquals("Bearer $newToken", second.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    // D3
    @Test
    fun request_savesEmailAndPhotoOnlyFromThisUsersProfile() = runTest {
        for (profile: UserProfile? in listOf(profileFor("alice"), profileFor("bora"), null)) {
            val own: Boolean = profile?.id == "alice"
            val phone = Phone(profile = profile)
            // Not final, so the record stays readable.
            phone.serverAnswers({ errorAnswer(503) })

            phone.deletion.request("alice")

            assertEquals(
                DeletionRecord(
                    userId = "alice",
                    googleSub = "google-alice",
                    email = if (own) "alice@example.com" else null,
                    photoUrl = if (own) photoOf("alice") else null,
                    state = DeletionState.DELETION_PENDING,
                ),
                phone.store.record("alice"),
            )
        }
    }

    // D4
    @Test
    fun request_duringARefresh_savesTheRefreshedTokens() = runBlocking {
        val phone = Phone()
        val refreshStarted = CountDownLatch(1)
        val letRefreshFinish = CountDownLatch(1)
        phone.refreshApi.answer = {
            refreshStarted.countDown()
            letRefreshFinish.await(10, TimeUnit.SECONDS)
            rotated()
        }
        val recordSaved = CountDownLatch(1)
        phone.store.afterAdd = { recordSaved.countDown() }
        phone.serverAnswers({ errorAnswer(503) })
        val refreshing: Deferred<String?> = async(Dispatchers.IO) {
            phone.refresher.freshToken(alice.accessToken)
        }
        refreshStarted.await(10, TimeUnit.SECONDS)

        val requesting: Deferred<DeletionResult> = async(Dispatchers.IO) { phone.deletion.request("alice") }
        // Correct code can never open this latch, so the short wait can't make the test flaky.
        val savedTooEarly: Boolean = recordSaved.await(300, TimeUnit.MILLISECONDS)
        letRefreshFinish.countDown()

        assertEquals(DeletionResult.UNCONFIRMED, requesting.await())
        assertEquals(newToken, refreshing.await())
        assertFalse("The record was saved during the refresh", savedTooEarly)
        assertEquals(newPair, phone.store.savedCredentials["alice"])
        assertEquals(listOf("Bearer $newToken"), phone.deletionApi.bearers)
        assertNull(phone.tokens.session.value)
    }

    // D5
    @Test
    fun sessionThatDoesNotClose_blocksSendingUntilItIsGone() = runTest {
        val phone = Phone()
        phone.tokens.failOnClose = true

        assertEquals(DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))
        phone.deletion.retryPending()

        phone.assertNothingSent()
        phone.assertStillPending("session still open")

        phone.tokens.failOnClose = false
        phone.tokens.session.value = null
        phone.deletion.retryPending()

        assertEquals(listOf(bearer(alice)), phone.deletionApi.bearers)
        assertNull(phone.store.record("alice"))
    }

    // D6
    @Test
    fun callerCancelledRightAfterTheSave_everythingStillRuns() = runTest {
        val phone = Phone()
        val caller: Job = launch(start = CoroutineStart.LAZY) { phone.deletion.request("alice") }
        phone.store.afterAdd = { caller.cancel() }

        caller.join()

        awaitNoRecords(phone)
        assertEquals(listOf(bearer(alice)), phone.deletionApi.bearers)
        assertEquals(listOf("alice"), phone.cleaner.requested)
        assertNull(phone.tokens.session.value)
    }

    // D6
    @Test
    fun callerCancelledDuringDelete_theAnswerStillCounts() = runTest {
        val phone = Phone()
        val sent = CompletableDeferred<Unit>()
        val letServerAnswer = CompletableDeferred<Unit>()
        phone.deletionApi.answer = {
            sent.complete(Unit)
            letServerAnswer.await()
            deleted()
        }
        val caller: Job = launch { phone.deletion.request("alice") }
        sent.await()

        caller.cancel()
        letServerAnswer.complete(Unit)
        caller.join()

        awaitNoRecords(phone)
        assertEquals(1, phone.deletionApi.bearers.size)
        assertEquals(listOf("alice"), phone.cleaner.requested)
    }

    /** Real time limit: the work may go on in a scope that virtual time doesn't control. */
    private suspend fun awaitNoRecords(phone: Phone) {
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { phone.store.records.first { it.isEmpty() } }
        }
    }

    // --- Answers to DELETE ---

    // D8
    @Test
    fun timeouts_areTriedThreeTimesInAll() = runTest {
        val phone = Phone()
        val sentAt: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        phone.deletionApi.answer = {
            sentAt.add(currentTime)
            throw InterruptedIOException("timeout")
        }

        assertEquals(DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))

        assertEquals(listOf(0L, 1_000L, 3_000L), sentAt)
        assertEquals(List(3) { bearer(alice) }, phone.deletionApi.bearers)
        phone.assertStillPending("three timeouts")
    }

    // D8
    @Test
    fun finalAnswerAfterATimeout_counts() = runTest {
        val phone = Phone()
        phone.serverAnswers({ timedOut() }, { deleted() })
        assertEquals(DeletionResult.DELETED, phone.deletion.request("alice"))
        assertEquals(1_000L, currentTime)
        assertNull(phone.store.record("alice"))

        // The first DELETE worked and only its answer was lost.
        val other = Phone()
        other.serverAnswers({ timedOut() }, { timedOut() }, { userNotFound() })
        assertEquals(DeletionResult.DELETED, other.deletion.request("alice"))
        assertEquals(4_000L, currentTime)
        assertNull(other.store.record("alice"))
    }

    // D8
    @Test
    fun retryPending_timeout_isNotRepeated() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice)
        phone.deletionApi.answer = { timedOut() }

        phone.deletion.retryPending()

        assertEquals(listOf(bearer(alice)), phone.deletionApi.bearers)
        assertEquals("Waited before giving up", 0L, currentTime)
        phone.assertStillPending("timeout")
    }

    // D8, D11
    @Test
    fun unauthorizedAfterATimeout_refreshesAndSendsOnceMore() = runTest {
        val confirmed = Phone()
        confirmed.serverAnswers({ timedOut() }, { unauthorized() }, { deleted() })
        confirmed.refreshApi.answer = { rotated() }
        assertEquals(DeletionResult.DELETED, confirmed.deletion.request("alice"))
        assertEquals(
            listOf(bearer(alice), bearer(alice), "Bearer $newToken"),
            confirmed.deletionApi.bearers,
        )
        assertEquals(listOf("refresh-alice"), confirmed.refreshApi.sentTokens)
        assertNull(confirmed.store.record("alice"))

        val timedOutAgain = Phone()
        timedOutAgain.serverAnswers({ timedOut() }, { unauthorized() }, { timedOut() })
        timedOutAgain.refreshApi.answer = { rotated() }
        assertEquals(DeletionResult.UNCONFIRMED, timedOutAgain.deletion.request("alice"))
        assertEquals(3, timedOutAgain.deletionApi.bearers.size)
        assertEquals(1, timedOutAgain.refreshApi.sentTokens.size)
        timedOutAgain.assertStillPending("timeout after the refresh", newPair)
        // One second per phone: only the first timeout is followed by a wait.
        assertEquals(2_000L, currentTime)
    }

    // D9
    @Test
    fun answerThatIsNotFinal_isNotRepeatedAndKeepsTheRecord() = runTest {
        val cases: Map<String, () -> Response<Unit>> = mapOf(
            "connection lost" to { throw IOException("reset") },
            "500" to { errorAnswer(500) },
            "503" to { errorAnswer(503, "UNAVAILABLE") },
            "200" to { Response.success(Unit) },
            "400" to { errorAnswer(400, "BAD_REQUEST") },
            "403" to { errorAnswer(403, "FORBIDDEN") },
            "404" to { errorAnswer(404, "NOT_FOUND") },
            "401 with an unknown code" to { errorAnswer(401, "SOMETHING_NEW") },
            "401 that is not JSON" to { errorAnswer(401) },
        )
        for ((name: String, answer: () -> Response<Unit>) in cases) {
            val phone = Phone()
            phone.deletionApi.answer = { answer() }

            assertEquals(name, DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))

            assertEquals(name, 1, phone.deletionApi.bearers.size)
            assertEquals(name, emptyList<String>(), phone.refreshApi.sentTokens)
            phone.assertStillPending(name)
        }
        assertEquals("Waited before giving up", 0L, currentTime)
    }

    // D10
    @Test
    fun tooManyRequests_nextTryWaitsUntilTheGivenTime() = runTest {
        // Both headers mean two minutes after NOW.
        for (header: String in listOf("120", "Sun, 27 Dec 2026 10:02:00 GMT")) {
            val phone = Phone()
            phone.serverAnswers({ errorAnswer(429, "RATE_LIMITED", retryAfter = header) }, { deleted() })
            val retryAt: Instant = NOW.plusSeconds(120)

            assertEquals(header, DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))
            assertEquals(header, retryAt, phone.store.record("alice")?.retryNotBefore)
            phone.assertStillPending(header)

            phone.clock.now = retryAt.minusMillis(1)
            phone.deletion.retryPending()
            assertEquals(header, 1, phone.deletionApi.bearers.size)

            phone.clock.now = retryAt.plusSeconds(1)
            phone.deletion.retryPending()
            assertEquals(header, 2, phone.deletionApi.bearers.size)
            assertNull(header, phone.store.record("alice"))
        }
    }

    // D10
    @Test
    fun tooManyRequests_withoutAUsableTime_savesNoTime() = runTest {
        for (header: String? in listOf(null, "", "soon", "99999999999999999999")) {
            val phone = Phone()
            phone.serverAnswers({ errorAnswer(429, "RATE_LIMITED", retryAfter = header) })

            assertEquals(header, DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))

            assertNull(header, phone.store.record("alice")?.retryNotBefore)
            phone.assertStillPending("Retry-After: $header")
        }
    }

    // D11
    @Test
    fun expiredToken_savesTheNewPairBeforeTheSecondDelete() = runTest {
        val phone = Phone()
        phone.serverAnswers({ unauthorized() }, { deleted() })
        phone.refreshApi.answer = { rotated() }

        assertEquals(DeletionResult.DELETED, phone.deletion.request("alice"))

        assertEquals(
            listOf(
                "record saved alice",
                "session closed alice",
                "DELETE sent",
                "refresh sent",
                "new tokens saved alice",
                "DELETE sent",
                "cleanup saved alice confirmed=true",
                "cleaned alice",
                "record removed alice",
            ),
            phone.events,
        )
        assertEquals(listOf(bearer(alice), "Bearer $newToken"), phone.deletionApi.bearers)
        assertEquals(listOf("refresh-alice"), phone.refreshApi.sentTokens)
    }

    // D11
    @Test
    fun secondDeleteWithoutAFinalAnswer_endsTheAttempt() = runTest {
        val cases: Map<String, () -> Response<Unit>> = mapOf(
            "unauthorized again" to { unauthorized() },
            "timeout" to { timedOut() },
        )
        for ((name: String, answer: () -> Response<Unit>) in cases) {
            val phone = Phone()
            phone.serverAnswers({ unauthorized() }, answer)
            phone.refreshApi.answer = { rotated() }

            assertEquals(name, DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))

            assertEquals(name, 2, phone.deletionApi.bearers.size)
            assertEquals(name, 1, phone.refreshApi.sentTokens.size)
            phone.assertStillPending(name, newPair)
        }
    }

    // D12
    @Test
    fun refusedRefresh_cleansThePhoneAndLeavesAReminder() = runTest {
        val phone = Phone()
        phone.serverAnswers({ unauthorized() })
        phone.refreshApi.answer = { refreshRefused() }

        assertEquals(DeletionResult.REMOVED_FROM_DEVICE_ONLY, phone.deletion.request("alice"))

        assertEquals(
            listOf(
                "record saved alice",
                "session closed alice",
                "DELETE sent",
                "refresh sent",
                "cleanup saved alice confirmed=false",
                "cleaned alice",
                "reminder saved alice",
            ),
            phone.events,
        )
        // Cleaned before the reminder drops the photo.
        assertEquals(listOf<String?>(photoOf("alice")), phone.cleaner.photoUrls)
        assertEquals(
            DeletionRecord("alice", "google-alice", "alice@example.com", null, DeletionState.REMINDER),
            phone.store.record("alice"),
        )
    }

    // D13
    @Test
    fun refreshThatFails_isNotRepeatedAndKeepsTheOldTokens() = runTest {
        val expiry = "2100-01-02T00:00:00Z"
        val cases: Map<String, () -> Response<RefreshResponse>> = mapOf(
            "timeout" to { throw SocketTimeoutException("timeout") },
            "connection lost" to { throw IOException("reset") },
            "503" to { errorAnswer(503) },
            "429" to { errorAnswer(429, "RATE_LIMITED", retryAfter = "120") },
            "401 with another code" to { errorAnswer(401, "UNAUTHORIZED") },
            "unreadable body" to { throw SerializationException("not JSON") },
            "unreadable expiry" to { Response.success(RefreshResponse(newToken, "R2", "soon")) },
            "another user's token" to { Response.success(RefreshResponse(bora.accessToken, "R2", expiry)) },
        )
        for ((name: String, answer: () -> Response<RefreshResponse>) in cases) {
            val phone = Phone()
            phone.serverAnswers({ unauthorized() })
            phone.refreshApi.answer = answer

            assertEquals(name, DeletionResult.UNCONFIRMED, phone.deletion.request("alice"))

            assertEquals(name, 1, phone.refreshApi.sentTokens.size)
            assertEquals(name, 1, phone.deletionApi.bearers.size)
            phone.assertStillPending(name)
            val retryAt: Instant? = if (name == "429") NOW.plusSeconds(120) else null
            assertEquals(name, retryAt, phone.store.record("alice")?.retryNotBefore)
        }
    }

    // D14
    @Test
    fun request_withAnotherUsersToken_needsSignIn() = runTest {
        val phone = Phone(session = alice.copy(accessToken = bora.accessToken))

        assertEquals(DeletionResult.NEEDS_SIGN_IN, phone.deletion.request("alice"))

        phone.assertNothingSent()
        assertEquals(DeletionState.REMINDER, phone.store.record("alice")?.state)
        assertEquals(emptyList<String>(), phone.cleaner.requested)
    }

    // D14
    @Test
    fun retryPending_withUnusableTokens_leavesOnlyAReminder() = runTest {
        val cases: Map<String, DeletionCredentials?> = mapOf(
            "missing" to null,
            "another user's token" to credentialsOf(alice).copy(accessToken = bora.accessToken),
            "not a JWT" to credentialsOf(alice).copy(accessToken = "garbage"),
        )
        for ((name: String, credentials: DeletionCredentials?) in cases) {
            val phone = Phone(session = null)
            phone.store.seed(alice, credentials = credentials)

            phone.deletion.retryPending()

            phone.assertNothingSent(name)
            assertEquals(name, DeletionState.REMINDER, phone.store.record("alice")?.state)
            assertEquals(name, emptyList<String>(), phone.cleaner.requested)
        }
    }

    // --- Continuing later ---

    // D15
    @Test
    fun finishLocalWork_completesOnlyTheCleanups() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        phone.store.seed(bora, DeletionState.CLEANUP_PENDING, serverConfirmed = false)
        phone.store.seed(sessionFor("cem"), DeletionState.REMINDER)
        phone.store.seed(sessionFor("deniz"), DeletionState.DELETION_PENDING)
        val cem: DeletionRecord? = phone.store.record("cem")
        val deniz: DeletionRecord? = phone.store.record("deniz")

        phone.deletion.finishLocalWork()

        assertNull(phone.store.record("alice"))
        assertEquals(DeletionState.REMINDER, phone.store.record("bora")?.state)
        assertEquals(cem, phone.store.record("cem"))
        assertEquals(deniz, phone.store.record("deniz"))
        assertEquals(credentialsOf(sessionFor("deniz")), phone.store.savedCredentials["deniz"])
        assertEquals(listOf("alice", "bora"), phone.cleaner.requested.sorted())
        assertEquals(setOf<String?>(photoOf("alice"), photoOf("bora")), phone.cleaner.photoUrls.toSet())
        assertTrue(phone.events.indexOf("cleaned alice") < phone.events.indexOf("record removed alice"))
        assertTrue(phone.events.indexOf("cleaned bora") < phone.events.indexOf("reminder saved bora"))
        phone.assertNothingSent()
    }

    // D15
    @Test
    fun finishLocalWork_failedCleaner_doesNotStopTheOthers() = runTest {
        for (failure: Exception in listOf(IOException("disk full"), SQLiteException("locked"))) {
            val phone = Phone(session = null)
            phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
            phone.store.seed(bora, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
            val before: DeletionRecord? = phone.store.record("alice")
            phone.cleaner.failures["alice"] = failure

            phone.deletion.finishLocalWork()

            assertEquals(before, phone.store.record("alice"))
            assertNull(phone.store.record("bora"))

            phone.cleaner.failures.clear()
            phone.deletion.finishLocalWork()
            assertNull(phone.store.record("alice"))
        }
    }

    // D15
    @Test
    fun finishLocalWork_failedWrite_doesNotStopTheOthers() = runTest {
        // A confirmed record ends with a removal, an unconfirmed one with a reminder.
        for (confirmed: Boolean in listOf(true, false)) {
            val phone = Phone(session = null)
            phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = confirmed)
            phone.store.seed(bora, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
            val before: DeletionRecord? = phone.store.record("alice")
            phone.store.failWhen = { _: StoreWrite, userId: String -> userId == "alice" }

            phone.deletion.finishLocalWork()

            assertEquals(before, phone.store.record("alice"))
            assertNull(phone.store.record("bora"))

            phone.store.failWhen = { _: StoreWrite, _: String -> false }
            phone.deletion.finishLocalWork()
            val state: DeletionState? = if (confirmed) null else DeletionState.REMINDER
            assertEquals(state, phone.store.record("alice")?.state)
        }
    }

    // D15, D16
    @Test
    fun finishLocalWork_sessionThatDoesNotClose_doesNotStopTheOthers() = runTest {
        val phone = Phone()
        phone.store.seed(alice)
        phone.store.seed(bora, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        phone.tokens.failOnClose = true

        phone.deletion.finishLocalWork()

        assertEquals(DeletionState.DELETION_PENDING, phone.store.record("alice")?.state)
        assertEquals(credentialsOf(alice), phone.store.savedCredentials["alice"])
        assertEquals(listOf("bora"), phone.cleaner.requested)
        assertNull(phone.store.record("bora"))

        phone.tokens.failOnClose = false
        phone.deletion.finishLocalWork()
        assertNull(phone.tokens.session.value)
    }

    // D16
    @Test
    fun finishLocalWork_closesOnlyTheSessionOfTheRecord() = runTest {
        val phone = Phone()
        phone.store.seed(alice)
        phone.deletion.finishLocalWork()
        assertNull(phone.tokens.session.value)
        phone.assertStillPending("same session")
        phone.assertNothingSent()

        val newerSession: AuthSession = alice.copy(accessToken = newToken, refreshToken = "R2")
        val other = Phone(session = newerSession)
        other.store.seed(alice)
        other.deletion.finishLocalWork()
        assertEquals(newerSession, other.tokens.session.value)
        other.assertStillPending("newer session")
    }

    // D17
    @Test
    fun retryPending_leavesTheSignedInUserAlone() = runTest {
        val direct = Phone(session = bora, profile = profileFor("bora"))
        direct.store.seed(alice)
        direct.serverAnswers({ deleted() })
        direct.deletion.retryPending()
        assertEquals(listOf(bearer(alice)), direct.deletionApi.bearers)
        assertOnlyAliceIsGone(direct)

        val refreshed = Phone(session = bora, profile = profileFor("bora"))
        refreshed.store.seed(alice)
        refreshed.serverAnswers({ unauthorized() }, { deleted() })
        refreshed.refreshApi.answer = { rotated() }
        refreshed.deletion.retryPending()
        assertEquals(listOf(bearer(alice), "Bearer $newToken"), refreshed.deletionApi.bearers)
        assertEquals(listOf("refresh-alice"), refreshed.refreshApi.sentTokens)
        assertOnlyAliceIsGone(refreshed)
    }

    private fun assertOnlyAliceIsGone(phone: Phone) {
        assertEquals(bora, phone.tokens.session.value)
        assertFalse(phone.events.contains("session closed bora"))
        assertEquals(listOf("alice"), phone.cleaner.requested)
        assertNull(phone.store.record("alice"))
    }

    // D18
    @Test
    fun retryPending_triesEveryPendingRecordOnce() = runTest {
        val phone = Phone(session = null)
        val deniz: AuthSession = sessionFor("deniz")
        phone.store.seed(alice)
        phone.store.seed(sessionFor("cem"), DeletionState.REMINDER)
        phone.store.seed(bora)
        phone.store.seed(deniz, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        phone.store.seed(sessionFor("emre"))
        phone.deletionApi.answer = { sent: String ->
            if (sent == bearer(alice)) {
                throw IOException("reset")
            }
            deleted()
        }
        // Bora's answer arrives but can't be saved.
        phone.store.failWhen = { _: StoreWrite, userId: String -> userId == "bora" }

        phone.deletion.retryPending()

        val expected: Set<String> = setOf(bearer(alice), bearer(bora), bearer(sessionFor("emre")))
        assertEquals(3, phone.deletionApi.bearers.size)
        assertEquals(expected, phone.deletionApi.bearers.toSet())
        assertEquals(DeletionState.DELETION_PENDING, phone.store.record("alice")?.state)
        assertEquals(DeletionState.DELETION_PENDING, phone.store.record("bora")?.state)
        assertEquals(DeletionState.REMINDER, phone.store.record("cem")?.state)
        assertEquals(DeletionState.CLEANUP_PENDING, phone.store.record("deniz")?.state)
        assertNull(phone.store.record("emre"))
    }

    // D18
    @Test
    fun retryPending_offline_sendsNothing() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice)
        phone.network.isOnline.value = false

        phone.deletion.retryPending()

        phone.assertNothingSent()
        phone.assertStillPending("offline")
    }

    /** Holds every DELETE until the test lets the server answer. The account exists only once. */
    private inner class HeldServer(phone: Phone) {
        val firstSent = CompletableDeferred<Unit>()
        val letAnswer = CompletableDeferred<Unit>()
        private val secondSent = CompletableDeferred<Unit>()

        init {
            phone.deletionApi.answer = {
                val isFirst: Boolean = firstSent.complete(Unit)
                if (!isFirst) {
                    secondSent.complete(Unit)
                }
                letAnswer.await()
                if (isFirst) deleted() else userNotFound()
            }
        }

        /** Correct code never sends a second one here, so the short wait can't make a test flaky. */
        suspend fun secondArrivesBeforeTheAnswer(): Boolean {
            return withContext(Dispatchers.Default) {
                withTimeoutOrNull(300) { secondSent.await() } != null
            }
        }
    }

    // D18
    @Test
    fun retryDuringARequest_sendsTheRecordOnce() = runTest {
        val phone = Phone()
        val server = HeldServer(phone)

        val requesting: Deferred<DeletionResult> = async { phone.deletion.request("alice") }
        server.firstSent.await()
        val retrying: Job = launch { phone.deletion.retryPending() }
        val sentTwice: Boolean = server.secondArrivesBeforeTheAnswer()
        server.letAnswer.complete(Unit)

        assertEquals(DeletionResult.DELETED, requesting.await())
        retrying.join()
        assertFalse("Two requests at the same time", sentTwice)
        assertEquals(1, phone.deletionApi.bearers.size)
        assertEquals(listOf("alice"), phone.cleaner.requested)
        assertEquals(emptyList<DeletionRecord>(), phone.store.records.value)
    }

    // D18
    @Test
    fun requestDuringARetry_waitsForItsAnswer() = runTest {
        // Alice signed in again while her older deletion is still pending.
        val phone = Phone(session = alice.copy(accessToken = newToken, refreshToken = "R2"))
        phone.store.seed(alice)
        val server = HeldServer(phone)

        val retrying: Job = launch { phone.deletion.retryPending() }
        server.firstSent.await()
        val requesting: Deferred<DeletionResult> = async { phone.deletion.request("alice") }
        val sentTwice: Boolean = server.secondArrivesBeforeTheAnswer()
        server.letAnswer.complete(Unit)

        assertEquals(DeletionResult.DELETED, requesting.await())
        retrying.join()
        assertFalse("Two requests at the same time", sentTwice)
        assertNull(phone.tokens.session.value)
        assertEquals(emptyList<DeletionRecord>(), phone.store.records.value)
    }

    // D18
    @Test
    fun overlappingRetries_sendTheRecordOnce() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice)
        val server = HeldServer(phone)

        val first: Job = launch { phone.deletion.retryPending() }
        server.firstSent.await()
        val second: Job = launch { phone.deletion.retryPending() }
        val sentTwice: Boolean = server.secondArrivesBeforeTheAnswer()
        server.letAnswer.complete(Unit)
        first.join()
        second.join()

        assertFalse("Two requests at the same time", sentTwice)
        // The second call must not work on a record that is already gone, or bring it back.
        assertEquals(1, phone.deletionApi.bearers.size)
        assertEquals(emptyList<DeletionRecord>(), phone.store.records.value)
    }

    // D19
    @Test
    fun answerThatCannotBeSaved_isReportedWithoutCleaning() = runTest {
        val confirmed = Phone()
        confirmed.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.CLEANUP }
        confirmed.serverAnswers({ deleted() })
        assertEquals(DeletionResult.DELETED, confirmed.deletion.request("alice"))
        confirmed.assertStillPending("confirmed")

        val refused = Phone()
        refused.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.CLEANUP }
        refused.serverAnswers({ unauthorized() })
        refused.refreshApi.answer = { refreshRefused() }
        assertEquals(DeletionResult.UNCONFIRMED, refused.deletion.request("alice"))
        refused.assertStillPending("refused")
    }

    // D19
    @Test
    fun failedCleanup_isFinishedByALaterLaunch() = runTest {
        for (failure: Exception in listOf(IOException("disk full"), SQLiteException("locked"))) {
            val confirmed = Phone()
            confirmed.cleaner.failures["alice"] = failure
            assertEquals(DeletionResult.DELETED, confirmed.deletion.request("alice"))
            assertEquals(DeletionState.CLEANUP_PENDING, confirmed.store.record("alice")?.state)
            assertEquals(true, confirmed.store.record("alice")?.serverConfirmed)

            confirmed.cleaner.failures.clear()
            confirmed.deletion.finishLocalWork()
            assertTrue(confirmed.events.contains("cleaned alice"))
            assertNull(confirmed.store.record("alice"))

            val refused = Phone()
            refused.cleaner.failures["alice"] = failure
            refused.serverAnswers({ unauthorized() })
            refused.refreshApi.answer = { refreshRefused() }
            assertEquals(DeletionResult.UNCONFIRMED, refused.deletion.request("alice"))
            assertEquals(DeletionState.CLEANUP_PENDING, refused.store.record("alice")?.state)
            assertEquals(false, refused.store.record("alice")?.serverConfirmed)

            refused.cleaner.failures.clear()
            refused.deletion.finishLocalWork()
            assertTrue(refused.events.contains("cleaned alice"))
            assertEquals(DeletionState.REMINDER, refused.store.record("alice")?.state)
        }
    }

    // D19
    @Test
    fun newPairThatIsNotSaved_isNeverUsed() = runTest {
        val diskFull = Phone()
        diskFull.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.REPLACE_CREDENTIALS }
        diskFull.serverAnswers({ unauthorized() })
        diskFull.refreshApi.answer = { rotated() }
        assertEquals(DeletionResult.UNCONFIRMED, diskFull.deletion.request("alice"))
        assertEquals(1, diskFull.deletionApi.bearers.size)
        diskFull.assertStillPending("write failed")

        // The stored pair changes during the refresh, so the store answers false.
        val replaced = Phone()
        val otherPair: DeletionCredentials = credentialsOf(alice).copy(refreshToken = "other")
        replaced.serverAnswers({ unauthorized() })
        replaced.refreshApi.answer = {
            replaced.store.savedCredentials["alice"] = otherPair
            rotated()
        }
        assertEquals(DeletionResult.UNCONFIRMED, replaced.deletion.request("alice"))
        assertEquals(1, replaced.deletionApi.bearers.size)
        replaced.assertStillPending("write refused", otherPair)
    }

    // D19
    @Test
    fun otherFailedWrites_keepTheLastSavedState() = runTest {
        val notRemoved = Phone()
        notRemoved.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.REMOVE }
        assertEquals(DeletionResult.DELETED, notRemoved.deletion.request("alice"))
        assertEquals(DeletionState.CLEANUP_PENDING, notRemoved.store.record("alice")?.state)

        val noReminder = Phone()
        noReminder.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.REMINDER }
        noReminder.serverAnswers({ unauthorized() })
        noReminder.refreshApi.answer = { refreshRefused() }
        assertEquals(DeletionResult.UNCONFIRMED, noReminder.deletion.request("alice"))
        assertEquals(DeletionState.CLEANUP_PENDING, noReminder.store.record("alice")?.state)

        val noRetryTime = Phone()
        noRetryTime.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.RETRY_TIME }
        noRetryTime.serverAnswers({ errorAnswer(429, "RATE_LIMITED", retryAfter = "120") })
        assertEquals(DeletionResult.UNCONFIRMED, noRetryTime.deletion.request("alice"))
        noRetryTime.assertStillPending("retry time not saved")
    }

    // D20
    @Test
    fun expiredRefreshTime_doesNotStopTheRetry() = runTest {
        val old: AuthSession = sessionFor("alice", refreshExpiresAt = NOW.minusSeconds(86_400))
        val direct = Phone(session = null)
        direct.store.seed(old)
        direct.serverAnswers({ deleted() })
        direct.deletion.retryPending()
        assertEquals(listOf(bearer(old)), direct.deletionApi.bearers)
        assertNull(direct.store.record("alice"))

        val refreshed = Phone(session = null)
        refreshed.store.seed(old)
        refreshed.serverAnswers({ unauthorized() }, { deleted() })
        refreshed.refreshApi.answer = { rotated() }
        refreshed.deletion.retryPending()
        assertEquals(listOf("refresh-alice"), refreshed.refreshApi.sentTokens)
        assertEquals(listOf(bearer(old), "Bearer $newToken"), refreshed.deletionApi.bearers)
        assertNull(refreshed.store.record("alice"))
    }

    // --- The sync lock and a deletion on another phone ---

    // L3
    @Test
    fun syncLock_isFreeDuringDeleteAndTheWaitsAfterATimeout() = runTest {
        val phone = Phone()
        val syncs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        suspend fun syncDuring(moment: String) {
            val result: SyncResult? = withTimeoutOrNull(100) { phone.librarySync.sync() }
            syncs.add("$moment: $result")
        }
        phone.deletionApi.answer = {
            val number: Int = phone.deletionApi.bearers.size
            syncDuring("DELETE $number")
            if (number < 3) {
                launch {
                    // Inside the wait of 1 s or 2 s that follows.
                    delay(500)
                    syncDuring("wait $number")
                }
            }
            timedOut()
        }

        phone.deletion.request("alice")

        assertEquals(
            listOf(
                "DELETE 1: SUCCESS", "wait 1: SUCCESS",
                "DELETE 2: SUCCESS", "wait 2: SUCCESS",
                "DELETE 3: SUCCESS",
            ),
            syncs,
        )
    }

    // R7
    @Test
    fun finishLocalWork_closesTheDeletedUsersSessionBeforeCleaning() = runTest {
        val open = Phone()
        open.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        open.deletion.finishLocalWork()
        assertEquals(listOf("session closed alice", "cleaned alice", "record removed alice"), open.events)
        assertNull(open.tokens.session.value)

        val other = Phone(session = bora, profile = profileFor("bora"))
        other.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        other.deletion.finishLocalWork()
        assertEquals(listOf("cleaned alice", "record removed alice"), other.events)
        assertEquals(bora, other.tokens.session.value)
    }

    // R7
    @Test
    fun finishLocalWork_deletedUsersSessionDoesNotClose_isNotCleanedYet() = runTest {
        val phone = Phone()
        phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        phone.store.seed(bora, DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        val before: DeletionRecord? = phone.store.record("alice")
        phone.tokens.failOnClose = true

        phone.deletion.finishLocalWork()

        assertEquals(listOf("bora"), phone.cleaner.requested)
        assertEquals(before, phone.store.record("alice"))
        assertNull(phone.store.record("bora"))

        phone.tokens.failOnClose = false
        phone.deletion.finishLocalWork()
        assertNull(phone.tokens.session.value)
        assertNull(phone.store.record("alice"))
    }

    // --- A login meets a record ---

    /** Alice signs in again and gets her old account. */
    private val aliceAgain: AuthSession = alice.copy(accessToken = newToken, refreshToken = "R2")

    /** Alice signs in again, but her old account is gone: same Google account, new user id. */
    private val newAlice: AuthSession = sessionFor("alice2").copy(googleSub = alice.googleSub)

    /** One login like the real one: the server answers with this session, then it is saved. */
    private suspend fun loginAs(phone: Phone, session: AuthSession?, opens: Boolean = true): LoginResult {
        return phone.deletion.guardLogin(
            login = {
                phone.events.add("login sent")
                session
            },
            open = { opened: AuthSession ->
                phone.events.add("opened ${opened.userId}")
                if (opens) {
                    phone.tokens.session.value = opened
                }
                opens
            },
        )
    }

    /**
     * For tests that would hang when a lock is never given back.
     * Work goes into the given scope: a NonCancellable deadlock can't be cancelled, only left behind.
     */
    private fun bounded(block: suspend (background: CoroutineScope) -> Unit) {
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            runBlocking {
                withTimeout(20_000) { block(background) }
            }
        } finally {
            background.cancel()
        }
    }

    // K1
    @Test
    fun login_withoutARecordOfThatGoogleAccount_isOpened() = runTest {
        val empty = Phone(session = null)
        assertEquals(LoginResult.SIGNED_IN, loginAs(empty, alice))
        assertEquals(listOf("login sent", "opened alice"), empty.events)
        assertEquals(alice, empty.tokens.session.value)

        val others = Phone(session = null)
        others.store.seed(bora)
        others.store.seed(sessionFor("cem"), DeletionState.REMINDER)
        others.store.seed(sessionFor("deniz"), DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        val before: List<DeletionRecord> = others.store.records.value

        assertEquals(LoginResult.SIGNED_IN, loginAs(others, alice))

        assertEquals(listOf("login sent", "opened alice"), others.events)
        assertEquals(alice, others.tokens.session.value)
        assertEquals(before, others.store.records.value)
        assertEquals(credentialsOf(bora), others.store.savedCredentials["bora"])
        assertEquals(emptyList<String>(), others.cleaner.requested)
        others.assertNothingSent()
    }

    // K1
    @Test
    fun login_thatCannotBeSaved_fails() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(bora, DeletionState.REMINDER)
        val before: List<DeletionRecord> = phone.store.records.value

        assertEquals(LoginResult.FAILED, loginAs(phone, alice, opens = false))

        assertEquals(before, phone.store.records.value)
    }

    // K2
    @Test
    fun login_withANewUserId_cleansTheOldOneBeforeOpening() = runTest {
        val cases: List<Pair<DeletionState, Boolean>> = listOf(
            DeletionState.DELETION_PENDING to false,
            DeletionState.REMINDER to false,
            DeletionState.CLEANUP_PENDING to false,
            DeletionState.CLEANUP_PENDING to true,
        )
        for ((state: DeletionState, confirmed: Boolean) in cases) {
            val name = "$state confirmed=$confirmed"
            val phone = Phone(session = null, profile = null)
            phone.store.seed(alice, state, confirmed)

            assertEquals(name, LoginResult.SIGNED_IN, loginAs(phone, newAlice))

            val steps: List<String> = listOf("cleaned alice", "record removed alice", "opened alice2")
            assertEquals(name, steps, phone.events.filter { it in steps })
            assertFalse(name, phone.events.contains("reminder saved alice"))
            assertEquals(name, emptyList<DeletionRecord>(), phone.store.records.value)
            // Never the new id: that would delete the account she just signed in to.
            assertEquals(name, listOf("alice"), phone.cleaner.requested)
            assertEquals(name, newAlice, phone.tokens.session.value)
            phone.assertNothingSent(name)
        }
    }

    // K2
    @Test
    fun login_withANewUserId_worksWhenTheOldOneCannotBeCleaned() = runTest {
        val failures: Map<String, (Phone) -> Unit> = mapOf(
            "mark" to { phone: Phone ->
                phone.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.CLEANUP }
            },
            "clean, disk full" to { phone: Phone -> phone.cleaner.failures["alice"] = IOException("disk full") },
            "clean, database locked" to { phone: Phone -> phone.cleaner.failures["alice"] = SQLiteException("locked") },
            "remove" to { phone: Phone ->
                phone.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.REMOVE }
            },
        )
        for ((name: String, breakIt: (Phone) -> Unit) in failures) {
            val phone = Phone(session = null, profile = null)
            phone.store.seed(alice)
            breakIt(phone)

            assertEquals(name, LoginResult.SIGNED_IN, loginAs(phone, newAlice))

            assertEquals(name, newAlice, phone.tokens.session.value)
            phone.assertNothingSent(name)
            // Not cleaned and no record: then her old rows would stay on the phone for good.
            assertTrue(name, phone.events.contains("cleaned alice") || phone.store.record("alice") != null)

            // The next visit finishes it and leaves the new account alone.
            phone.store.failWhen = { _: StoreWrite, _: String -> false }
            phone.cleaner.failures.clear()
            phone.deletionApi.answer = { userNotFound() }
            phone.deletion.finishLocalWork()
            phone.deletion.retryPending()
            assertNull(name, phone.store.record("alice"))
            assertEquals(name, setOf("alice"), phone.cleaner.requested.toSet())
            assertEquals(name, newAlice, phone.tokens.session.value)
        }
    }

    // K3
    @Test
    fun login_withAReminder_asksAndOpensNothing() = runTest {
        for (current: AuthSession? in listOf(null, bora)) {
            val phone = Phone(session = current)
            phone.store.seed(alice, DeletionState.REMINDER)
            val before: DeletionRecord? = phone.store.record("alice")

            assertEquals(LoginResult.ASK_TO_FINISH, loginAs(phone, aliceAgain))

            assertEquals(listOf("login sent"), phone.events)
            assertEquals(before, phone.store.record("alice"))
            assertEquals(current, phone.tokens.session.value)
            phone.assertNothingSent()
        }
    }

    // K6
    @Test
    fun login_whileTheDeletionIsPending_isRefusedAndKeepsTheRecordsTokens() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice)
        val before: DeletionRecord? = phone.store.record("alice")

        assertEquals(LoginResult.STILL_DELETING, loginAs(phone, aliceAgain))

        assertEquals(listOf("login sent"), phone.events)
        assertEquals(before, phone.store.record("alice"))
        assertEquals(credentialsOf(alice), phone.store.savedCredentials["alice"])
        assertNull(phone.tokens.session.value)
    }

    // K7
    @Test
    fun login_withAnUnconfirmedCleanup_cleansFirstAndThenAsks() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = false)

        assertEquals(LoginResult.ASK_TO_FINISH, loginAs(phone, aliceAgain))

        assertEquals(listOf("login sent", "cleaned alice", "reminder saved alice"), phone.events)
        assertEquals(DeletionState.REMINDER, phone.store.record("alice")?.state)
        assertNull(phone.tokens.session.value)
        phone.assertNothingSent()
    }

    // K7
    @Test
    fun login_withAnUnconfirmedCleanupThatFails_failsAndKeepsTheRecord() = runTest {
        for (failure: Exception in listOf(IOException("disk full"), SQLiteException("locked"))) {
            val phone = Phone(session = null)
            phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = false)
            val before: DeletionRecord? = phone.store.record("alice")
            phone.cleaner.failures["alice"] = failure

            assertEquals(LoginResult.FAILED, loginAs(phone, aliceAgain))

            assertEquals(listOf("login sent"), phone.events)
            assertEquals(before, phone.store.record("alice"))
            assertNull(phone.tokens.session.value)
        }
    }

    // K7
    @Test
    fun login_withAConfirmedCleanup_cleansAndFails() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.CLEANUP_PENDING, serverConfirmed = true)

        assertEquals(LoginResult.FAILED, loginAs(phone, aliceAgain))

        assertEquals(listOf("login sent", "cleaned alice", "record removed alice"), phone.events)
        assertEquals(emptyList<DeletionRecord>(), phone.store.records.value)
        assertNull(phone.tokens.session.value)
        phone.assertNothingSent()
    }

    // K8
    @Test
    fun loginDuringADelete_waitsForItsAnswer() = bounded { background: CoroutineScope ->
        val phone = Phone()
        val server = HeldServer(phone)
        val deleting: Deferred<DeletionResult> = background.async { phone.deletion.request("alice") }
        server.firstSent.await()

        val loginStarted = CompletableDeferred<Unit>()
        val loggingIn: Deferred<LoginResult> = background.async {
            phone.deletion.guardLogin(
                login = {
                    loginStarted.complete(Unit)
                    bora
                },
                open = { true },
            )
        }
        // Correct code can never start here, so the short wait can't make the test flaky.
        val startedTooEarly: Boolean = withTimeoutOrNull(300) {
            awaitDuring(loggingIn) { loginStarted.await() }
        } != null
        server.letAnswer.complete(Unit)

        assertEquals(DeletionResult.DELETED, deleting.await())
        assertEquals(LoginResult.SIGNED_IN, loggingIn.await())
        assertFalse("The login asked the server during the DELETE", startedTooEarly)
    }

    // K8
    @Test
    fun retryDuringALogin_waitsUntilTheSessionIsSaved() = bounded { background: CoroutineScope ->
        for (moment: String in listOf("asking the server", "saving")) {
            val phone = Phone(session = null)
            phone.store.seed(alice)
            val deleteSent = CompletableDeferred<Unit>()
            phone.deletionApi.answer = {
                deleteSent.complete(Unit)
                deleted()
            }
            val reached = CompletableDeferred<Unit>()
            val goOn = CompletableDeferred<Unit>()
            suspend fun holdDuring(current: String) {
                if (current == moment) {
                    reached.complete(Unit)
                    goOn.await()
                }
            }
            val loggingIn: Deferred<LoginResult> = background.async {
                phone.deletion.guardLogin(
                    login = {
                        holdDuring("asking the server")
                        bora
                    },
                    open = {
                        holdDuring("saving")
                        true
                    },
                )
            }
            awaitDuring(loggingIn) { reached.await() }

            val retrying: Deferred<Unit> = background.async { phone.deletion.retryPending() }
            // Correct code can never send here, so the short wait can't make the test flaky.
            val sentTooEarly: Boolean = withTimeoutOrNull(300) { deleteSent.await() } != null
            goOn.complete(Unit)

            assertEquals(moment, LoginResult.SIGNED_IN, loggingIn.await())
            retrying.await()
            assertFalse("DELETE was sent while the login was $moment", sentTooEarly)
            assertEquals(moment, listOf(bearer(alice)), phone.deletionApi.bearers)
            assertNull(moment, phone.store.record("alice"))
        }
    }

    // K9
    @Test
    fun loginThatEndsEarly_changesNothingAndFreesTheLock() = bounded { background: CoroutineScope ->
        for (ending: String in listOf("null", "throws", "cancelled")) {
            val phone = Phone(session = null)
            phone.store.seed(alice)
            val before: List<DeletionRecord> = phone.store.records.value
            val started = CompletableDeferred<Unit>()
            val loggingIn: Deferred<LoginResult> = background.async {
                phone.deletion.guardLogin(
                    login = {
                        started.complete(Unit)
                        when (ending) {
                            "throws" -> throw IllegalStateException("login broke")
                            "cancelled" -> awaitCancellation()
                            else -> null
                        }
                    },
                    open = { opened: AuthSession -> phone.events.add("opened ${opened.userId}") },
                )
            }
            when (ending) {
                "null" -> assertEquals(LoginResult.FAILED, loggingIn.await())
                "throws" -> try {
                    loggingIn.await()
                } catch (e: IllegalStateException) {
                    // The caller may see it: the rule is only about the records and the lock.
                }
                else -> {
                    awaitDuring(loggingIn) { started.await() }
                    loggingIn.cancel()
                    loggingIn.join()
                }
            }

            assertEquals(ending, emptyList<String>(), phone.events)
            assertEquals(ending, before, phone.store.records.value)
            assertEquals(ending, credentialsOf(alice), phone.store.savedCredentials["alice"])
            // A lock that is still held would make this wait forever.
            val next: Deferred<LoginResult> = background.async { loginAs(phone, bora) }
            assertEquals(ending, LoginResult.SIGNED_IN, next.await())
        }
    }

    // K9
    @Test
    fun login_withUnreadableRecords_failsAndOpensNothing() = runTest {
        val phone = Phone(session = null)
        val deletion: AccountDeletionImpl =
            phone.deletionWith(phone.refreshApi, phone.deletionApi, UnreadableDeletionStore(phone.store))
        val opened: MutableList<AuthSession> = mutableListOf()

        val result: LoginResult = deletion.guardLogin(
            login = { alice },
            open = { session: AuthSession -> opened.add(session) },
        )

        assertEquals(LoginResult.FAILED, result)
        assertEquals(emptyList<AuthSession>(), opened)
    }

    // --- Finishing a deletion with a new login ---

    // K4
    @Test
    fun requestWith_savesTheNewTokensAndOpensNoSession() = runTest {
        val signedIn: Map<AuthSession?, UserProfile?> = mapOf(null to null, bora to profileFor("bora"))
        for ((current: AuthSession?, profile: UserProfile?) in signedIn) {
            val phone = Phone(session = current, profile = profile)
            phone.store.seed(alice, DeletionState.REMINDER)
            var recordAtDelete: DeletionRecord? = null
            var tokensAtDelete: DeletionCredentials? = null
            phone.deletionApi.answer = {
                recordAtDelete = phone.store.record("alice")
                tokensAtDelete = phone.store.savedCredentials["alice"]
                deleted()
            }

            assertEquals(DeletionResult.DELETED, phone.deletion.requestWith(aliceAgain))

            assertEquals(DeletionState.DELETION_PENDING, recordAtDelete?.state)
            // From the reminder: the profile on the phone is not hers.
            assertEquals("alice@example.com", recordAtDelete?.email)
            assertEquals(credentialsOf(aliceAgain), tokensAtDelete)
            assertEquals(listOf(bearer(aliceAgain)), phone.deletionApi.bearers)
            // The same steps as request, without "session closed".
            assertEquals(
                listOf(
                    "record saved alice",
                    "DELETE sent",
                    "cleanup saved alice confirmed=true",
                    "cleaned alice",
                    "record removed alice",
                ),
                phone.events,
            )
            assertEquals(current, phone.tokens.session.value)
            assertEquals(emptyList<AuthSession>(), phone.tokens.saved)
            assertEquals(profile, phone.profiles.state.value)
        }
    }

    // K4
    @Test
    fun requestWith_timeouts_areTriedThreeTimesInAll() = runTest {
        val phone = Phone(session = null, profile = null)
        phone.store.seed(alice, DeletionState.REMINDER)
        val sentAt: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        phone.deletionApi.answer = {
            sentAt.add(currentTime)
            timedOut()
        }

        assertEquals(DeletionResult.UNCONFIRMED, phone.deletion.requestWith(aliceAgain))

        assertEquals(listOf(0L, 1_000L, 3_000L), sentAt)
        phone.assertStillPending("three timeouts", credentialsOf(aliceAgain))
    }

    // K4
    @Test
    fun requestWith_thatCannotStart_keepsTheReminder() = runTest {
        val cases: Map<DeletionResult, (Phone) -> Unit> = mapOf(
            DeletionResult.OFFLINE to { phone: Phone -> phone.network.isOnline.value = false },
            DeletionResult.NOT_SAVED to { phone: Phone ->
                phone.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.ADD }
            },
        )
        for ((expected: DeletionResult, breakIt: (Phone) -> Unit) in cases) {
            val phone = Phone(session = null, profile = null)
            phone.store.seed(alice, DeletionState.REMINDER)
            val before: DeletionRecord? = phone.store.record("alice")
            breakIt(phone)

            assertEquals(expected, phone.deletion.requestWith(aliceAgain))

            assertEquals("$expected", before, phone.store.record("alice"))
            assertEquals("$expected", emptyList<String>(), phone.events)
        }
    }

    // K4
    @Test
    fun requestWith_callerCancelledRightAfterTheSave_everythingStillRuns() = runTest {
        val phone = Phone(session = null, profile = null)
        phone.store.seed(alice, DeletionState.REMINDER)
        val caller: Deferred<DeletionResult> =
            async(SupervisorJob(), CoroutineStart.LAZY) { phone.deletion.requestWith(aliceAgain) }
        phone.store.afterAdd = { caller.cancel() }

        caller.join()

        assertEquals("The record was never saved", "record saved alice", phone.events.firstOrNull())
        awaitNoRecords(phone)
        assertEquals(listOf(bearer(aliceAgain)), phone.deletionApi.bearers)
        assertEquals(listOf("alice"), phone.cleaner.requested)
    }

    // --- The card on Profile ---

    // N1
    @Test
    fun notices_showOpenDeletionsAndFollowChanges() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice)
        phone.store.seed(bora, DeletionState.REMINDER)
        phone.store.seed(sessionFor("cem"), DeletionState.CLEANUP_PENDING, serverConfirmed = false)
        phone.store.seed(sessionFor("deniz"), DeletionState.CLEANUP_PENDING, serverConfirmed = true)

        phone.deletion.notices.test {
            assertEquals(listOf(phone.store.record("alice"), phone.store.record("bora")), awaitItem())

            phone.store.markReminder("alice")
            assertEquals(listOf(phone.store.record("alice"), phone.store.record("bora")), awaitItem())

            phone.store.markCleanup("bora", serverConfirmed = true)
            assertEquals(listOf(phone.store.record("alice")), awaitItem())

            phone.store.remove("alice")
            assertEquals(emptyList<DeletionRecord>(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    // N1
    @Test
    fun notices_unreadableRecords_areEmpty() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.REMINDER)
        val deletion: AccountDeletionImpl =
            phone.deletionWith(phone.refreshApi, phone.deletionApi, UnreadableDeletionStore(phone.store))

        assertEquals(emptyList<DeletionRecord>(), deletion.notices.first())
    }

    // N2
    @Test
    fun dismissReminder_removesOnlyThatReminder() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.REMINDER)
        phone.store.seed(bora, DeletionState.REMINDER)
        phone.store.seed(sessionFor("cem"))
        phone.store.seed(sessionFor("deniz"), DeletionState.CLEANUP_PENDING, serverConfirmed = false)
        val others: List<DeletionRecord> = phone.store.records.value.filter { it.userId != "alice" }

        for (user: String in listOf("alice", "cem", "deniz")) {
            phone.deletion.dismissReminder(user)
        }

        assertEquals(others, phone.store.records.value)
        assertEquals(credentialsOf(sessionFor("cem")), phone.store.savedCredentials["cem"])
        assertEquals(emptyList<String>(), phone.cleaner.requested)
        phone.assertNothingSent()
    }

    // N2
    @Test
    fun dismissReminder_failedWrite_isNotThrown() = runTest {
        val phone = Phone(session = null)
        phone.store.seed(alice, DeletionState.REMINDER)
        phone.store.failWhen = { write: StoreWrite, _: String -> write == StoreWrite.REMOVE_REMINDER }

        phone.deletion.dismissReminder("alice")

        assertEquals(DeletionState.REMINDER, phone.store.record("alice")?.state)
    }
}
