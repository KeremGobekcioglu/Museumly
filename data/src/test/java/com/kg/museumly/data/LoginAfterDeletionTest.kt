package com.kg.museumly.data

import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import coil3.ImageLoader
import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.testutil.FakeDeletionApi
import com.kg.museumly.data.testutil.FakeDeletionStore
import com.kg.museumly.data.testutil.FakeLibraryApi
import com.kg.museumly.data.testutil.FakeMuseumlyApi
import com.kg.museumly.data.testutil.FakeNetworkMonitor
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeRefreshApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.GUEST
import com.kg.museumly.data.testutil.MovableClock
import com.kg.museumly.data.testutil.NO_ROWS
import com.kg.museumly.data.testutil.RecordingLibrarySyncScheduler
import com.kg.museumly.data.testutil.createLibrary
import com.kg.museumly.data.testutil.credentialsOf
import com.kg.museumly.data.testutil.errorAnswer
import com.kg.museumly.data.testutil.fillLibrary
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.data.testutil.rowsOf
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import java.time.Instant
import java.util.Collections

/**
 * Protects a new login of an account whose deletion isn't confirmed: what is opened, sent and moved.
 * Real repository, deletion, cleaner, syncer and Room, with observeSignIns running as in the app.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginAfterDeletionTest {
    private val json: Json = NetworkModule.provideJson()
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val tokens = FakeTokenStore(events)
    private val store = FakeDeletionStore(events)
    private val profiles = FakeProfileStore(null)
    private val refreshApi = FakeRefreshApi(events)
    private val deletionApi = FakeDeletionApi(events)
    private val scheduler = RecordingLibrarySyncScheduler()
    private val network = FakeNetworkMonitor()

    private val ali: AuthSession = sessionFor("ali")
    /** Ali's next login: the same account with new tokens. */
    private val aliAgain: AuthSession = ali.copy(
        accessToken = tokenWithPayload("""{"sub":"ali","exp":4102444801}"""),
        refreshToken = "R2",
    )
    private val bora: AuthSession = sessionFor("bora")
    private val api = FakeMuseumlyApi(aliAgain)

    // Not a child of the test: a deadlocked thread can't be cancelled, only left behind.
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: MuseumDatabase
    private lateinit var imageLoader: ImageLoader
    private lateinit var syncer: FavoritesAndSharesSyncer
    private lateinit var deletion: AccountDeletionImpl
    private lateinit var repository: AuthRepositoryImpl

    @Before
    fun setUp() = runBlocking {
        database = createLibrary()
        imageLoader = ImageLoader.Builder(ApplicationProvider.getApplicationContext())
            .memoryCache { null }
            .diskCache { null }
            .build()
        syncer = FavoritesAndSharesSyncer(
            database, database.favoritesDao(), database.sharesDao(), tokens, FakeLibraryApi()
        )
        deletion = AccountDeletionImpl(
            deletionStore = store,
            tokenStore = tokens,
            profileStore = profiles,
            refresher = SessionRefresher(tokens, refreshApi, json),
            refreshApi = refreshApi,
            deletionApi = deletionApi,
            cleaner = LocalAccountDataCleanerImpl(database, profiles, imageLoader),
            networkMonitor = network,
            json = json,
            clock = MovableClock(Instant.parse("2026-12-30T10:00:00Z")),
            librarySync = LibrarySyncExecution(syncer),
        )
        repository = AuthRepositoryImpl(
            api, tokens, ProfileRepositoryImpl(api, profiles, tokens), scheduler, deletion
        )
    }

    @After
    fun tearDown() = runBlocking {
        background.cancel()
        // Room must not be closed under a transfer that is still running.
        withTimeoutOrNull(5_000) { background.coroutineContext.job.join() }
        imageLoader.shutdown()
        database.close()
    }

    /** Starts the transfer of guest rows like Museumly.onCreate, then runs the block with a time limit. */
    private fun scenario(block: suspend () -> Unit) {
        background.async { syncer.observeSignIns() }
        runBlocking {
            withTimeout(20_000) { block() }
        }
    }

    /** In the background, so a deadlock fails the test through its time limit. */
    private suspend fun <T> inBackground(call: suspend () -> T): T {
        return background.async { call() }.await()
    }

    private suspend fun login(): LoginResult {
        return inBackground { repository.loginWithGoogle("google token") }
    }

    private fun bearer(session: AuthSession): String {
        return "Bearer ${session.accessToken}"
    }

    /** No session was saved, not even for a moment. So no guest row could move either. */
    private fun assertNothingWasOpened() {
        assertEquals(emptyList<AuthSession>(), tokens.saved)
        assertEquals("Sync requests", 0, scheduler.nowRequests)
        assertEquals("Only the login itself", listOf("login"), api.requests)
    }

    // K2
    @Test
    fun newUserId_getsTheGuestRowsAndTheOldIdLosesItsOwn() = scenario {
        api.account = sessionFor("ali-new").copy(googleSub = ali.googleSub)
        database.fillLibrary("ali")
        database.fillLibrary(GUEST)
        store.seed(ali)

        assertEquals(LoginResult.SIGNED_IN, login())

        // The transfer runs by itself after the session is saved.
        database.favoritesDao().observeFavoriteIds("ali-new").first { it.isNotEmpty() }
        assertEquals(listOf(FavoriteEntity("ali-new", "met:1", 1L)), database.favoritesDao().rowsForOwner("ali-new"))
        assertEquals(1, database.sharesDao().rowsForOwner("ali-new").size)
        assertEquals(NO_ROWS, database.rowsOf(GUEST))
        assertEquals(NO_ROWS, database.rowsOf("ali"))
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
        assertEquals(api.account, tokens.session.value)
        assertEquals("ali-new", profiles.state.value?.id)
        assertEquals(emptyList<String>(), deletionApi.bearers)
    }

    // K3, K4
    @Test
    fun finishDeletion_asGuest_deletesTheAccountAndKeepsTheGuestRows() = scenario {
        database.fillLibrary("ali")
        database.fillLibrary(GUEST)
        store.seed(ali, DeletionState.REMINDER)
        val guest: List<Any?> = database.rowsOf(GUEST)
        val aliRows: List<Any?> = database.rowsOf("ali")
        val reminder: DeletionRecord? = store.record("ali")

        assertEquals(LoginResult.ASK_TO_FINISH, login())

        assertNothingWasOpened()
        assertEquals(guest, database.rowsOf(GUEST))
        assertEquals(aliRows, database.rowsOf("ali"))
        assertEquals(reminder, store.record("ali"))

        assertEquals(DeletionResult.DELETED, inBackground { repository.finishDeletion() })

        assertEquals(listOf(bearer(aliAgain)), deletionApi.bearers)
        assertNothingWasOpened()
        assertNull(tokens.session.value)
        assertEquals(guest, database.rowsOf(GUEST))
        assertEquals(NO_ROWS, database.rowsOf("ali"))
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
    }

    // K3, K4
    @Test
    fun finishDeletion_whileBoraIsSignedIn_leavesHerAlone() = scenario {
        // No guest rows here: with Bora signed in they would already be hers.
        database.fillLibrary("ali")
        database.fillLibrary("bora")
        store.seed(ali, DeletionState.REMINDER)
        tokens.session.value = bora
        profiles.state.value = profileFor("bora")
        val boraRows: List<Any?> = database.rowsOf("bora")

        assertEquals(LoginResult.ASK_TO_FINISH, login())
        assertEquals(bora, tokens.session.value)
        assertEquals(profileFor("bora"), profiles.state.value)

        assertEquals(DeletionResult.DELETED, inBackground { repository.finishDeletion() })

        assertEquals(listOf(bearer(aliAgain)), deletionApi.bearers)
        assertNothingWasOpened()
        assertEquals(bora, tokens.session.value)
        assertEquals(profileFor("bora"), profiles.state.value)
        assertEquals(boraRows, database.rowsOf("bora"))
        assertEquals(NO_ROWS, database.rowsOf("ali"))
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
    }

    // K5
    @Test
    fun signInAnyway_isAnOrdinarySignInAndKeepsTheReminder() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        val reminder: DeletionRecord? = store.record("ali")
        assertEquals(LoginResult.ASK_TO_FINISH, login())

        assertEquals(LoginResult.SIGNED_IN, inBackground { repository.signInAnyway() })

        assertEquals(listOf(aliAgain), tokens.saved)
        assertEquals(aliAgain, tokens.session.value)
        assertEquals(listOf("login", "me"), api.requests)
        assertEquals(profileFor("ali"), profiles.state.value)
        assertEquals(1, scheduler.nowRequests)
        assertEquals(reminder, store.record("ali"))
        assertEquals(emptyList<String>(), deletionApi.bearers)
    }

    // K5
    @Test
    fun signInAnyway_rejectedMe_failsAndSignsOut() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        val reminder: DeletionRecord? = store.record("ali")
        api.meAnswer = { throw HttpException(errorAnswer<Any>(403)) }
        assertEquals(LoginResult.ASK_TO_FINISH, login())

        assertEquals(LoginResult.FAILED, inBackground { repository.signInAnyway() })

        assertNull(tokens.session.value)
        assertNull(profiles.state.value)
        assertEquals(0, scheduler.nowRequests)
        assertEquals(reminder, store.record("ali"))
    }

    // K6
    @Test
    fun stillDeleting_triesTheDeletionOnceMoreAndOpensNothing() = scenario {
        database.fillLibrary(GUEST)
        store.seed(ali)
        val guest: List<Any?> = database.rowsOf(GUEST)
        // No final answer, so a second try would show up as a second DELETE.
        deletionApi.answer = { errorAnswer(503) }

        assertEquals(LoginResult.STILL_DELETING, login())

        assertEquals("With the record's own token", listOf(bearer(ali)), deletionApi.bearers)
        assertNothingWasOpened()
        assertNull(tokens.session.value)
        assertEquals(guest, database.rowsOf(GUEST))
        assertEquals(DeletionState.DELETION_PENDING, store.record("ali")?.state)
        assertEquals(credentialsOf(ali), store.savedCredentials["ali"])
    }

    // K6
    @Test
    fun stillDeleting_isAnsweredAfterTheRetryHasFinished() = scenario {
        store.seed(ali)
        val letServerAnswer = CompletableDeferred<Unit>()
        deletionApi.answer = {
            letServerAnswer.await()
            errorAnswer(503)
        }

        val loggingIn: Deferred<LoginResult> = background.async { repository.loginWithGoogle("google token") }
        // Correct code can never finish here, so the short wait can't make the test flaky.
        val finishedTooEarly: Boolean = withTimeoutOrNull(300) { loggingIn.await() } != null
        letServerAnswer.complete(Unit)

        assertEquals(LoginResult.STILL_DELETING, loggingIn.await())
        assertFalse("The login did not wait for the retry", finishedTooEarly)
        assertEquals(listOf(bearer(ali)), deletionApi.bearers)
    }

    // K10
    @Test
    fun finishDeletion_offline_usesUpTheWaitingLogin() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        val reminder: DeletionRecord? = store.record("ali")
        assertEquals(LoginResult.ASK_TO_FINISH, login())
        network.isOnline.value = false

        assertEquals(DeletionResult.OFFLINE, inBackground { repository.finishDeletion() })

        network.isOnline.value = true
        assertEquals(DeletionResult.NEEDS_SIGN_IN, inBackground { repository.finishDeletion() })
        assertEquals(LoginResult.FAILED, inBackground { repository.signInAnyway() })
        assertEquals(reminder, store.record("ali"))
        assertEquals(emptyList<String>(), deletionApi.bearers)
        assertNothingWasOpened()
    }

    // K10
    @Test
    fun newLogin_replacesTheWaitingOne() = scenario {
        val cem: AuthSession = sessionFor("cem")
        store.seed(ali, DeletionState.REMINDER)
        store.seed(cem, DeletionState.REMINDER)
        val aliReminder: DeletionRecord? = store.record("ali")
        assertEquals(LoginResult.ASK_TO_FINISH, login())
        api.account = cem
        assertEquals(LoginResult.ASK_TO_FINISH, login())

        assertEquals(DeletionResult.DELETED, inBackground { repository.finishDeletion() })

        assertEquals("Only Cem's account", listOf(bearer(cem)), deletionApi.bearers)
        assertEquals(listOf(aliReminder), store.records.value)
        // Ali's login must not come back after Cem's was used.
        assertEquals(DeletionResult.NEEDS_SIGN_IN, inBackground { repository.finishDeletion() })
        assertEquals(1, deletionApi.bearers.size)
    }

    // K10
    @Test
    fun answersWithoutAWaitingLogin_doNothing() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        val reminder: DeletionRecord? = store.record("ali")

        assertEquals(DeletionResult.NEEDS_SIGN_IN, inBackground { repository.finishDeletion() })
        assertEquals(LoginResult.FAILED, inBackground { repository.signInAnyway() })

        assertEquals(emptyList<String>(), events)
        assertEquals(emptyList<String>(), api.requests)
        assertEquals(emptyList<AuthSession>(), tokens.saved)
        assertEquals(0, scheduler.nowRequests)
        assertEquals(reminder, store.record("ali"))
    }

    // K10
    @Test
    fun waitingLogin_isGoneAfterFinishDeletion() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        assertEquals(LoginResult.ASK_TO_FINISH, login())
        assertEquals(DeletionResult.DELETED, inBackground { repository.finishDeletion() })

        assertEquals(DeletionResult.NEEDS_SIGN_IN, inBackground { repository.finishDeletion() })
        assertEquals(LoginResult.FAILED, inBackground { repository.signInAnyway() })

        assertEquals(1, deletionApi.bearers.size)
        assertNothingWasOpened()
    }

    // K10
    @Test
    fun waitingLogin_isGoneAfterSignInAnyway() = scenario {
        store.seed(ali, DeletionState.REMINDER)
        assertEquals(LoginResult.ASK_TO_FINISH, login())
        assertEquals(LoginResult.SIGNED_IN, inBackground { repository.signInAnyway() })

        assertEquals(LoginResult.FAILED, inBackground { repository.signInAnyway() })
        assertEquals(DeletionResult.NEEDS_SIGN_IN, inBackground { repository.finishDeletion() })

        // The first sign-in is still the only one, and it stays open.
        assertEquals(listOf(aliAgain), tokens.saved)
        assertEquals(aliAgain, tokens.session.value)
        assertEquals(1, scheduler.nowRequests)
        assertEquals(emptyList<String>(), deletionApi.bearers)
        assertEquals(DeletionState.REMINDER, store.record("ali")?.state)
    }

    // N5
    @Test
    fun signedInUserId_followsTheSessionAndItsDeadline() = runTest {
        repository.signedInUserId.test {
            assertNull(awaitItem())
            tokens.signIn("ali")
            assertEquals("ali", awaitItem())
            tokens.clear()
            assertNull(awaitItem())

            // The deadline comes from the real clock; the wait runs on virtual time.
            tokens.session.value = sessionFor("bora", refreshExpiresAt = Instant.now().plusSeconds(3600))
            assertEquals("bora", awaitItem())
            testScheduler.advanceTimeBy(3_600_001)
            assertNull(awaitItem())
        }
    }
}
