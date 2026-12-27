package com.kg.museumly.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import coil3.ImageLoader
import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.local.sync.SyncVersionEntity
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.remote.museumly.AuthInterceptor
import com.kg.museumly.data.remote.museumly.LibraryDto
import com.kg.museumly.data.remote.museumly.LibraryEntryDto
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.SessionAuthenticator
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.LibrarySyncWorker
import com.kg.museumly.data.sync.SyncResult
import com.kg.museumly.data.testutil.FakeDeletionStore
import com.kg.museumly.data.testutil.FakeNetworkMonitor
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.MovableClock
import com.kg.museumly.data.testutil.localClientFor
import com.kg.museumly.data.testutil.problemResponse
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.data.testutil.sampleDto
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.model.DeletionRecord
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val GUEST: String = ""

/** Protects a deleted account's rows from a running sync. Real worker, syncer, HTTP client, cleaner and Room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountDeletionSyncTest {
    private val json: Json = NetworkModule.provideJson()
    private val server = MockWebServer()
    private val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val tokens = FakeTokenStore(events)
    private val store = FakeDeletionStore(events)
    private val profiles = FakeProfileStore(profileFor("ali"))

    // Not a child of the test: a deadlocked thread can't be cancelled, only left behind.
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var context: Context
    private lateinit var database: MuseumDatabase
    private lateinit var imageLoader: ImageLoader
    private lateinit var execution: LibrarySyncExecution
    private lateinit var deletion: AccountDeletionImpl

    @Volatile
    private var libraryAnswer: () -> MockResponse = { problemResponse(401, "USER_NOT_FOUND") }

    private val deleteReceived = CompletableDeferred<Unit>()

    @Before
    fun setUp() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val line = "${request.method} ${request.path}"
                requests.add(line)
                if (line == "DELETE /me") {
                    deleteReceived.complete(Unit)
                    return MockResponse().setResponseCode(204)
                }
                return libraryAnswer()
            }
        }
        server.start()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MuseumDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        imageLoader = ImageLoader.Builder(context)
            .memoryCache { null }
            .diskCache { null }
            .build()
        val localClient: OkHttpClient = localClientFor(server)
        val refreshApi: RefreshApi = NetworkModule.provideRefreshApi(localClient, json)
        val refresher = SessionRefresher(tokens, refreshApi, json)
        val client: OkHttpClient = NetworkModule.provideMuseumlyOkHttpClient(
            localClient,
            AuthInterceptor(tokens),
            SessionAuthenticator(refresher, tokens, json, store, profiles),
        )
        val syncer = FavoritesAndSharesSyncer(
            database,
            database.favoritesDao(),
            database.sharesDao(),
            tokens,
            NetworkModule.provideLibraryApi(client, json),
        )
        execution = LibrarySyncExecution(syncer)
        deletion = AccountDeletionImpl(
            deletionStore = store,
            tokenStore = tokens,
            profileStore = profiles,
            refresher = refresher,
            refreshApi = refreshApi,
            deletionApi = NetworkModule.provideDeletionApi(localClient, json),
            cleaner = LocalAccountDataCleanerImpl(database, profiles, imageLoader),
            networkMonitor = FakeNetworkMonitor(),
            json = json,
            clock = MovableClock(Instant.parse("2026-12-28T10:00:00Z")),
            librarySync = execution,
        )
        tokens.signIn("ali")
        for (sourceId: String in listOf("1", "2")) {
            val work = BackendArtworkMapper.toDomain(sampleDto(sourceId = sourceId))
            database.artworkDao().insertAll(listOf(ArtworkMapper.toEntity(work, "asia")))
        }
    }

    @After
    fun tearDown() {
        background.cancel()
        server.shutdown()
        imageLoader.shutdown()
        database.close()
    }

    private suspend fun fillLibrary(owner: String, favorite: FavoriteState) {
        database.favoritesDao().upsert(FavoriteEntity(owner, "met:1", 1L, favorite))
        database.sharesDao().upsert(ShareEntity(owner, "met:1", 2L, ShareState.SYNCED))
        if (owner != GUEST) {
            database.favoritesAndSharesDao().saveVersion(SyncVersionEntity(owner, 3L))
        }
    }

    /** Favorites, shares, sync version. */
    private suspend fun rowsOf(owner: String): List<Any?> {
        return listOf(
            database.favoritesDao().rowsForOwner(owner).toSet(),
            database.sharesDao().rowsForOwner(owner).toSet(),
            database.favoritesAndSharesDao().version(owner),
        )
    }

    private fun scenario(block: suspend () -> Unit) {
        runBlocking {
            withTimeout(20_000) { block() }
        }
    }

    // L2
    @Test
    fun libraryAnswerAfterTheDeletion_bringsNothingBack() = scenario {
        fillLibrary("ali", FavoriteState.SYNCED)
        fillLibrary("bora", FavoriteState.PENDING_ADD)
        val libraryRequested = CompletableDeferred<Unit>()
        val letLibraryAnswer = CountDownLatch(1)
        val entry = LibraryEntryDto(sampleDto(sourceId = "2"), "asia", "2026-01-01T00:00:00Z")
        val snapshot: String = json.encodeToString(
            LibraryDto.serializer(),
            LibraryDto(8L, listOf(entry), listOf(entry)),
        )
        libraryAnswer = {
            libraryRequested.complete(Unit)
            letLibraryAnswer.await(8, TimeUnit.SECONDS)
            MockResponse().setBody(snapshot)
        }
        val syncing: Deferred<SyncResult> = background.async { execution.sync() }
        libraryRequested.await()
        // Only now: the start of a sync moves guest rows to the signed-in account.
        fillLibrary(GUEST, FavoriteState.PENDING_ADD)
        val bora: List<Any?> = rowsOf("bora")
        val guest: List<Any?> = rowsOf(GUEST)

        val deleting: Deferred<DeletionResult> = background.async { deletion.request("ali") }
        deleteReceived.await()
        // Correct code can never finish here, so the short wait can't make the test flaky.
        val finishedTooEarly: Boolean = withTimeoutOrNull(300) { deleting.await() } != null
        letLibraryAnswer.countDown()

        assertEquals(SyncResult.SUCCESS, syncing.await())
        assertEquals(DeletionResult.DELETED, deleting.await())
        assertEquals(listOf<Any?>(emptySet<Any>(), emptySet<Any>(), null), rowsOf("ali"))
        assertFalse("The deletion finished during the sync", finishedTooEarly)
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
        assertEquals(bora, rowsOf("bora"))
        assertEquals(guest, rowsOf(GUEST))
    }

    // R6
    @Test
    fun syncOfAnAccountDeletedElsewhere_cleansThePhoneInOneRun() = scenario {
        // A pending row, so the sync starts with a POST.
        fillLibrary("ali", FavoriteState.PENDING_ADD)
        fillLibrary("bora", FavoriteState.PENDING_ADD)
        val bora: List<Any?> = rowsOf("bora")
        val worker = LibrarySyncWorker(context, mockk<WorkerParameters>(relaxed = true), execution, deletion)

        // In the background, so a deadlock fails the test through its time limit.
        val result: WorkResult = background.async { worker.doWork() }.await()

        assertEquals(WorkResult.success(), result)
        assertEquals(listOf("POST /me/library/changes"), requests)
        assertEquals(listOf<Any?>(emptySet<Any>(), emptySet<Any>(), null), rowsOf("ali"))
        assertEquals(
            listOf("already deleted saved ali", "session closed ali", "record removed ali"),
            events,
        )
        assertEquals(emptyList<DeletionRecord>(), store.records.value)
        assertNull(tokens.session.value)
        assertNull(profiles.state.value)
        assertEquals(bora, rowsOf("bora"))
    }
}
