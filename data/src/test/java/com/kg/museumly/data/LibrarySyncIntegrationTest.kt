package com.kg.museumly.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestDriver
import androidx.work.testing.WorkManagerTestInitHelper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.remote.museumly.ChangeKind
import com.kg.museumly.data.remote.museumly.ChangeOp
import com.kg.museumly.data.remote.museumly.LibraryChangeDto
import com.kg.museumly.data.remote.museumly.LibraryChangesResponse
import com.kg.museumly.data.remote.museumly.LibraryDto
import com.kg.museumly.data.remote.museumly.LibraryEntryDto
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.data.sync.LibrarySyncRequestWorker
import com.kg.museumly.data.sync.LibrarySyncWorker
import com.kg.museumly.data.sync.WorkManagerLibrarySyncScheduler
import com.kg.museumly.data.testutil.FakeArtworkListApi
import com.kg.museumly.data.testutil.FakeLibraryApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sampleDto
import com.kg.museumly.domain.AccountDeletion
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LibrarySyncIntegrationTest {
    private val api = FakeLibraryApi()
    private val tokens = FakeTokenStore()
    private lateinit var db: MuseumDatabase
    private lateinit var repo: ArtworkRepositoryImpl
    private lateinit var manager: WorkManager
    private lateinit var driver: TestDriver

    // Share one execution instance across workers, just as Hilt does in the app.
    private fun factory(execution: LibrarySyncExecution) = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): ListenableWorker? = when (workerClassName) {
            LibrarySyncRequestWorker::class.java.name ->
                LibrarySyncRequestWorker(appContext, workerParameters)
            LibrarySyncWorker::class.java.name ->
                LibrarySyncWorker(appContext, workerParameters, execution, mockk<AccountDeletion>(relaxed = true))
            else -> null
        }
    }

    @Before
    fun setUp() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseumDatabase::class.java)
            .allowMainThreadQueries().build()
        val syncer = FavoritesAndSharesSyncer(
            db, db.favoritesDao(), db.sharesDao(), tokens, api
        )
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .setWorkerFactory(factory(LibrarySyncExecution(syncer)))
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        manager = WorkManager.getInstance(context)
        driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        repo = ArtworkRepositoryImpl(
            database = db,
            artworkDao = db.artworkDao(),
            artworkDetailDao = db.artworkDetailDao(),
            api = FakeArtworkListApi(),
            seedSource = SeedSource(),
            favoritesDao = db.favoritesDao(),
            placementDao = db.placementDao(),
            sharesDao = db.sharesDao(),
            favoritesAndSharesDao = db.favoritesAndSharesDao(),
            syncer = syncer,
            syncScheduler = WorkManagerLibrarySyncScheduler(context),
            tokenStore = tokens
        )
        tokens.signIn("alice")
        checkNotNull(repo.artworkWithDetail("met:1"))
        checkNotNull(repo.artworkWithDetail("met:2"))
    }

    @After
    fun tearDown() {
        WorkManagerTestInitHelper.closeWorkDatabase()
        db.close()
    }

    private fun accepted(version: Long = 1L) = Response.success(
        LibraryChangesResponse(version, emptyList())
    )

    private fun snapshot(version: Long, vararg ids: String) = Response.success(
        LibraryDto(version, ids.map {
            LibraryEntryDto(sampleDto(sourceId = it), "asia", "2026-01-01T00:00:00Z")
        }, emptyList())
    )

    private suspend fun expectEnd(id: UUID, expected: WorkInfo.State) {
        val info = manager.getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true }
        assertEquals(expected, info?.state)
    }

    // Finish the unique request, then let its independent sync run without waiting for it.
    private suspend fun startSync(): UUID {
        val request = manager.getWorkInfosForUniqueWorkFlow("library-sync-request")
            .first { list -> list.any { it.state == WorkInfo.State.ENQUEUED } }
            .single { it.state == WorkInfo.State.ENQUEUED }
        driver.setInitialDelayMet(request.id)
        driver.setAllConstraintsMet(request.id)
        expectEnd(request.id, WorkInfo.State.SUCCEEDED)

        val sync = manager.getWorkInfosByTagFlow(LibrarySyncWorker::class.java.name)
            .first { list -> list.any { it.state == WorkInfo.State.ENQUEUED } }
            .single { it.state == WorkInfo.State.ENQUEUED }
        driver.setAllConstraintsMet(sync.id)
        return sync.id
    }

    private fun scenario(block: suspend () -> Unit) = runBlocking {
        withTimeout(15_000) { block() }
    }

    @Test
    fun `favorite goes from pending to uploaded and reconciled`() = scenario {
        val calls = mutableListOf<String>()
        api.onPush = {
            calls.add("POST")
            accepted()
        }
        api.onPull = {
            calls.add("GET")
            // Only the server knows that met:2 is also a favorite.
            snapshot(2L, "1", "2")
        }

        repo.setFavorite("met:1", true)
        val favorites = db.favoritesDao()
        assertEquals(FavoriteState.PENDING_ADD, favorites.row("alice", "met:1")?.state)
        assertTrue(calls.isEmpty())

        expectEnd(startSync(), WorkInfo.State.SUCCEEDED)

        assertEquals(listOf("POST", "GET"), calls)
        assertEquals(
            LibraryChangeDto(ChangeKind.FAVORITE, ChangeOp.ADD, "met", "1"),
            api.requests.single().changes.single()
        )
        assertEquals("alice", api.pulls.single().owner)
        assertEquals(FavoriteState.SYNCED, favorites.row("alice", "met:1")?.state)
        assertEquals(FavoriteState.SYNCED, favorites.row("alice", "met:2")?.state)
        assertEquals(2L, db.favoritesAndSharesDao().version("alice"))
    }

    @Test
    fun `tap during GET is uploaded by a follow-up run`() = scenario {
        val getStarted = CompletableDeferred<Unit>()
        val releaseGet = CompletableDeferred<Unit>()
        api.onPush = { accepted(api.requests.size.toLong()) }
        api.onPull = {
            if (api.pulls.size == 1) {
                getStarted.complete(Unit)
                releaseGet.await()
                snapshot(1L, "1")
            } else {
                snapshot(2L, "1", "2")
            }
        }

        repo.setFavorite("met:1", true)
        val first = startSync()
        getStarted.await()
        val second = try {
            repo.setFavorite("met:2", true)
            val id = startSync()
            // The second worker can start, but the mutex must keep its POST waiting.
            val info = manager.getWorkInfoByIdFlow(id).first {
                it?.state == WorkInfo.State.RUNNING || it?.state?.isFinished == true
            }
            assertEquals(WorkInfo.State.RUNNING, info?.state)
            assertEquals(1, api.requests.size)
            id
        } finally {
            releaseGet.complete(Unit)
        }

        expectEnd(first, WorkInfo.State.SUCCEEDED)
        expectEnd(second, WorkInfo.State.SUCCEEDED)
        assertEquals(listOf("1", "2"), api.requests.map { it.changes.single().sourceId })
        assertEquals(2, api.pulls.size)
        assertEquals(FavoriteState.SYNCED, db.favoritesDao().row("alice", "met:2")?.state)
    }

    @Test
    fun `a failed sync does not block a later sync`() = scenario {
        api.onPush = { Response.error(400, "".toResponseBody()) }
        repo.setFavorite("met:1", true)
        expectEnd(startSync(), WorkInfo.State.FAILED)
        assertTrue(api.pulls.isEmpty())
        assertEquals(FavoriteState.PENDING_ADD, db.favoritesDao().row("alice", "met:1")?.state)

        api.onPush = { accepted() }
        api.onPull = { snapshot(2L, "1", "2") }
        repo.setFavorite("met:2", true)
        expectEnd(startSync(), WorkInfo.State.SUCCEEDED)

        assertEquals(2, api.requests.size)
        assertEquals(listOf("1", "2"), api.requests.last().changes.map { it.sourceId })
        assertEquals(1, api.pulls.size)
        assertTrue(db.favoritesAndSharesDao().pendingChanges("alice", 1).isEmpty())
    }
}
