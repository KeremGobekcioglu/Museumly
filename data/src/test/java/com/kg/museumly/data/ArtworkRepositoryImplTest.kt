package com.kg.museumly.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.sync.FavoritesAndSharesSyncer
import com.kg.museumly.data.testutil.FakeArtworkListApi
import com.kg.museumly.data.testutil.FakeLibraryApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sampleDto
import com.kg.museumly.data.testutil.sessionFor
import com.kg.museumly.data.remote.museum.ArtworkDto
import com.kg.museumly.data.remote.museum.ListItemDto
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.LoadOutcome
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.Era
import com.kg.museumly.domain.model.Section
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.milliseconds
import com.kg.museumly.data.testutil.RecordingLibrarySyncScheduler
import android.database.sqlite.SQLiteException
/**
 * Protects paging by server position: gaps, both directions, the ends, the
 * resume after a wipe, and the section a work is filed under. Real in-memory
 * Room, a fake server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkRepositoryImplTest {

    private lateinit var database: MuseumDatabase
    private val api = FakeArtworkListApi()
    private val tokens = FakeTokenStore()
    private lateinit var syncer: FavoritesAndSharesSyncer
    private val scheduler = RecordingLibrarySyncScheduler()
    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MuseumDatabase::class.java,
        ).allowMainThreadQueries().build()
        syncer = FavoritesAndSharesSyncer(
            database, database.favoritesDao(), database.sharesDao(), tokens, FakeLibraryApi()
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun repository(tokenStore: AuthTokenStoreInterface = tokens): ArtworkRepositoryImpl {
        return ArtworkRepositoryImpl(
            database = database,
            artworkDao = database.artworkDao(),
            artworkDetailDao = database.artworkDetailDao(),
            api = api,
            seedSource = SeedSource(),
            favoritesDao = database.favoritesDao(),
            placementDao = database.placementDao(),
            sharesDao = database.sharesDao(),
            favoritesAndSharesDao = database.favoritesAndSharesDao(),
            syncer = syncer,
            tokenStore = tokenStore,
            syncScheduler = scheduler
        )
    }
    private fun checkWhenScheduled(
        check: suspend () -> Unit
    ) {
        scheduler.onAfterChange = {
            assertFalse(database.inTransaction())

            runBlocking {
                check()
            }
        }
    }
    private suspend fun ArtworkRepositoryImpl.positions(section: Section): List<Int> {
        return feed(section).first().map { it.position }
    }

    private suspend fun sectionOf(id: String): String? = database.artworkDao().byId(id)?.sectionId

    @Test
    fun `pages continue after the last held position, not last plus one`() = runTest {
        api.put("asia", listOf(2, 5, 9, 14, 15))
        val repository = repository()

        repository.loadMore(Section.ASIA, size = 2)
        repository.loadMore(Section.ASIA, size = 2)

        assertEquals(listOf(2, 5, 9, 14), repository.positions(Section.ASIA))
        assertEquals(
            listOf("asia after=0 before=null size=2", "asia after=5 before=null size=2"),
            api.requests,
        )
    }

    @Test
    fun `hasMore false ends the list without another request`() = runTest {
        api.put("asia", listOf(1, 2))
        val repository = repository()

        assertEquals(LoadOutcome.Loaded, repository.loadMore(Section.ASIA, size = 20))
        assertTrue(repository.isExhausted(Section.ASIA))
        assertEquals(LoadOutcome.Exhausted, repository.loadMore(Section.ASIA, size = 20))
        assertEquals(1, api.requests.size)
    }

    @Test
    fun `a new process asks once more and sees works appended since`() = runTest {
        api.put("asia", listOf(1, 2))
        repository().loadMore(Section.ASIA)
        api.put("asia", listOf(1, 2, 3))

        val restarted = repository()
        assertFalse(restarted.isExhausted(Section.ASIA))
        restarted.loadMore(Section.ASIA)

        assertEquals(listOf(1, 2, 3), restarted.positions(Section.ASIA))
    }

    @Test
    fun `an empty list is exhausted`() = runTest {
        val repository = repository()

        assertEquals(LoadOutcome.Exhausted, repository.loadMore(Section.ASIA, era = Era.Y2000))
        assertTrue(repository.isExhausted(Section.ASIA, Era.Y2000))
        // Per list: the feed did not run out.
        assertFalse(repository.isExhausted(Section.ASIA))
    }

    @Test
    fun `a failed load writes nothing and can be asked again`() = runTest {
        api.put("asia", listOf(1))
        api.failing = true
        val repository = repository()

        assertTrue(repository.loadMore(Section.ASIA) is LoadOutcome.Failed)
        assertEquals(0, repository.count(Section.ASIA))

        api.failing = false
        assertEquals(LoadOutcome.Loaded, repository.loadMore(Section.ASIA))
    }

    @Test
    fun `an empty list resumes at the saved position with the page before it`() = runTest {
        api.put("asia", (1..400).filter { it % 2 == 0 })
        val repository = repository()

        repository.loadMore(Section.ASIA, size = 3, resumeAt = 100)

        assertEquals(listOf(94, 96, 98, 100, 102, 104), repository.positions(Section.ASIA))
        assertEquals("asia after=99 before=null size=3", api.requests[0])
        assertEquals("asia after=null before=100 size=3", api.requests[1])
    }

    @Test
    fun `a saved position past the end falls back to the last page`() = runTest {
        api.put("asia", listOf(1, 2, 3))
        val repository = repository()

        repository.loadMore(Section.ASIA, size = 2, resumeAt = 50)

        assertEquals(listOf(2, 3), repository.positions(Section.ASIA))
    }

    @Test
    fun `loadBefore walks back to the start and then stops asking`() = runTest {
        api.put("asia", listOf(3, 4, 8, 9))
        val repository = repository()
        repository.loadMore(Section.ASIA, size = 2, resumeAt = 9)
        assertEquals(listOf(4, 8, 9), repository.positions(Section.ASIA))

        assertEquals(LoadOutcome.Loaded, repository.loadBefore(Section.ASIA, size = 2))
        assertEquals(listOf(3, 4, 8, 9), repository.positions(Section.ASIA))

        // Position 3 is the first one (1 and 2 are gaps): the server already said so.
        val asked: Int = api.requests.size
        assertEquals(LoadOutcome.Exhausted, repository.loadBefore(Section.ASIA, size = 2))
        assertEquals(asked, api.requests.size)
    }

    @Test
    fun `loadBefore does nothing on an empty list or at position 1`() = runTest {
        api.put("asia", listOf(1, 2))
        val repository = repository()

        assertEquals(LoadOutcome.Exhausted, repository.loadBefore(Section.ASIA))
        repository.loadMore(Section.ASIA)
        assertEquals(LoadOutcome.Exhausted, repository.loadBefore(Section.ASIA))
        assertEquals(1, api.requests.size)
    }

    @Test
    fun `size is kept inside what the server accepts`() = runTest {
        repository().loadMore(Section.ASIA, size = 200)

        assertEquals("asia after=0 before=null size=50", api.requests.single())
    }

    @Test
    fun `an era load uses the era list and leaves the feed alone`() = runTest {
        api.put("asia/1600s", listOf(1, 2))
        val repository = repository()

        repository.loadMore(Section.ASIA, size = 3, era = Era.Y1600)

        assertEquals(2, repository.count(Section.ASIA, Era.Y1600))
        assertEquals(0, repository.count(Section.ASIA))
    }

    @Test
    fun `loaded in asia first, then in featured, keeps asia`() = runTest {
        api.put("asia", listOf(1), prefix = "w")
        api.put("featured", listOf(1), prefix = "w")
        val repository = repository()

        repository.loadMore(Section.ASIA)
        repository.loadMore(Section.FEATURED)

        assertEquals("asia", sectionOf("met:w1"))
    }

    @Test
    fun `loaded in featured first, then in asia, becomes asia`() = runTest {
        api.put("asia", listOf(1), prefix = "w")
        api.put("featured", listOf(1), prefix = "w")
        val repository = repository()

        repository.loadMore(Section.FEATURED)
        assertEquals("featured", sectionOf("met:w1"))
        repository.loadMore(Section.ASIA)

        assertEquals("asia", sectionOf("met:w1"))
    }

    @Test
    fun `detail comes from Room without a request, from the server when Room lacks it`() = runTest {
        api.put("asia", listOf(1), prefix = "w")
        val repository = repository()
        repository.loadMore(Section.ASIA)
        api.requests.clear()

        assertNotNull(repository.artworkWithDetail("met:w1"))
        assertTrue(api.requests.isEmpty())

        assertNotNull(repository.artworkWithDetail("cleveland:74228"))
        assertEquals(listOf("artwork cleveland/74228"), api.requests)

        api.failing = true
        assertNull(repository.artworkWithDetail("met:unknown"))
    }

    @Test
    fun `a favorite opened from detail appears in All before its section loads`() = runTest {
        val repository = repository()
        val id = "met:w1"
        assertNotNull(repository.artworkWithDetail(id))
        repository.setFavorite(id, true)

        assertEquals(listOf(id), repository.getFavorites(null).first().map { it.id })
        assertEquals("featured", sectionOf(id))
        assertTrue(repository.getFavorites(Section.ASIA).first().isEmpty())
        assertTrue(repository.positions(Section.FEATURED).isEmpty())

        api.put("asia", listOf(1), prefix = "w")
        repository.loadMore(Section.ASIA)
        assertEquals(listOf(id), repository.getFavorites(Section.ASIA).first().map { it.id })
    }

    @Test
    fun `a detail fetched without a list can be reopened offline`() = runTest {
        val repository = repository()
        val id = "cleveland:74228"
        val fetched = repository.artworkWithDetail(id)
        assertNotNull(fetched)

        api.failing = true
        assertEquals(fetched, repository.artworkWithDetail(id))
        assertEquals(listOf("artwork cleveland/74228"), api.requests)
    }

    @Test
    fun `fetching a missing detail keeps the known section and measured ratio`() = runTest {
        val repository = repository()
        val artwork = BackendArtworkMapper.toDomain(sampleDto())
        database.artworkDao().insertAll(listOf(ArtworkMapper.toEntity(artwork, "asia")))
        repository.rememberAspectRatio(artwork.id, 1.5f)

        val fetched = repository.artworkWithDetail(artwork.id)

        assertEquals(1.5f, fetched?.artwork?.aspectRatio)
        assertEquals(1.5f, repository.byId(artwork.id)?.aspectRatio)
        assertEquals("asia", sectionOf(artwork.id))
        assertNotNull(database.artworkDetailDao().getById(artwork.id))
    }

    @Test
    fun `setFavorite does not wait for a load in flight`() = runBlocking {
        val repository = repository()
        repository.artworkWithDetail("met:1")
        api.gate = CompletableDeferred()
        val load: Job = launch(Dispatchers.Default) { repository.loadMore(Section.ASIA) }

        val finished: Unit? = withTimeoutOrNull(2_000.milliseconds) {
            repository.setFavorite("met:1", true)
        }

        assertNotNull("setFavorite waited for the load to finish", finished)
        api.gate?.complete(Unit)
        load.join()
        assertEquals(setOf("met:1"), repository.getFavoritesIds().first())
    }

    @Test
    fun `a load stuck on one list does not hold up another`() = runBlocking {
        api.put("european", listOf(1))
        val gate = CompletableDeferred<Unit>()
        api.listGates["asia"] = gate
        val repository = repository()
        val stuck: Job = launch(Dispatchers.Default) { repository.loadMore(Section.ASIA) }
        // Only once Asia holds its lock does the check mean anything.
        api.blocked.await()

        val outcome: LoadOutcome? = withTimeoutOrNull(2_000.milliseconds) {
            repository.loadMore(Section.EUROPEAN)
        }

        assertEquals(LoadOutcome.Loaded, outcome)
        assertTrue(stuck.isActive)
        gate.complete(Unit)
        stuck.join()
    }

    @Test
    fun `guest favorite committed after sign-in hand-over reaches the account`() =
        runBlocking {
            checkWhenScheduled {
                assertNull(
                    database.favoritesDao().row("", "met:1")
                )

                assertEquals(
                    FavoriteState.PENDING_ADD,
                    database.favoritesDao().row("alice", "met:1")?.state
                )
            }

            tapAcrossSignIn {
                setFavorite("met:1", true)
            }

            assertNull(database.favoritesDao().row("", "met:1"))

            assertEquals(
                FavoriteState.PENDING_ADD,
                database.favoritesDao().row("alice", "met:1")?.state
            )

            assertEquals(1, scheduler.afterChangeRequests)
            assertEquals(0, scheduler.nowRequests)
        }

    @Test
    fun `guest share committed after sign-in hand-over reaches the account`() =
        runBlocking {
            checkWhenScheduled {
                assertNull(
                    database.sharesDao().row("", "met:1")
                )

                assertEquals(
                    ShareState.PENDING_ADD,
                    database.sharesDao().row("alice", "met:1")?.state
                )
            }

            tapAcrossSignIn {
                markShared("met:1")
            }

            assertNull(database.sharesDao().row("", "met:1"))

            assertEquals(
                ShareState.PENDING_ADD,
                database.sharesDao().row("alice", "met:1")?.state
            )

            assertEquals(1, scheduler.afterChangeRequests)
            assertEquals(0, scheduler.nowRequests)
        }

    private suspend fun tapAcrossSignIn(tap: suspend ArtworkRepositoryImpl.() -> Unit) {
        repository().artworkWithDetail("met:1")
        // Freeze the tap's first owner snapshot while sign-in finishes its transfer.
        val delayedStore = object : AuthTokenStoreInterface by tokens {
            override val session = flow {
                val captured = tokens.session.value
                if (captured == null) {
                    tokens.signIn("alice")
                    syncer.transferGuestRows("alice")
                }
                emit(captured)
            }
        }
        repository(delayedStore).tap()
    }

    @Test
    fun `guest removal deletes the row while signed-in removal waits for sync`() = runBlocking {
        val repository = repository()
        val id = "met:1"
        repository.artworkWithDetail(id)
        repository.setFavorite(id, true)
        repository.setFavorite(id, false)
        assertNull(database.favoritesDao().row("", id))

        tokens.signIn("alice")
        repository.setFavorite(id, true)
        assertEquals(FavoriteState.PENDING_ADD, database.favoritesDao().row("alice", id)?.state)
        repository.setFavorite(id, false)
        assertEquals(FavoriteState.PENDING_REMOVE, database.favoritesDao().row("alice", id)?.state)
        assertEquals(0, repository.favoritesCount())
        assertNull(repository.getFavoriteById(id))
        repository.setFavorite(id, true)
        assertEquals(FavoriteState.PENDING_ADD, database.favoritesDao().row("alice", id)?.state)
        assertEquals(id, repository.getFavoriteById(id)?.id)
    }

    @Test
    fun `a favorite made after the access token expired still belongs to the user`() = runBlocking {
        val repository = repository()
        repository.artworkWithDetail("met:1")
        tokens.signIn("alice", accessExpiresAtSeconds = 1L)

        repository.setFavorite("met:1", true)

        assertEquals(FavoriteState.PENDING_ADD, database.favoritesDao().row("alice", "met:1")?.state)
        assertNull(database.favoritesDao().row("", "met:1"))
    }

    @Test
    fun `active grids and profile ids follow account switches without deleting rows`() = runBlocking {
        val repository = repository()
        val id = "met:1"
        repository.artworkWithDetail(id)
        tokens.signIn("alice")
        repository.setFavorite(id, true)
        repository.markShared(id)

        repository.getFavoritesIds().test {
            assertEquals(setOf(id), awaitItem())
            tokens.signIn("bob")
            assertEquals(emptySet<String>(), awaitItem())
            assertTrue(repository.getSharedIds().first().isEmpty())
            assertTrue(repository.getFavorites(null).first().isEmpty())
            assertTrue(repository.getShared(null).first().isEmpty())
            assertEquals(0, repository.favoritesCount())
            tokens.clear()
            assertEquals(emptySet<String>(), awaitItem())
            assertTrue(repository.getSharedIds().first().isEmpty())
            tokens.signIn("alice")
            assertEquals(setOf(id), awaitItem())
            assertEquals(setOf(id), repository.getSharedIds().first())
            assertEquals(listOf(id), repository.getShared(null).first().map { it.id })
            assertEquals(listOf(id), repository.getFavorites(null).first().map { it.id })
        }
    }

    @Test
    fun `re-sharing queues an add after the latest pending favorite even if the clock went back`() = runBlocking {
        val repository = repository()
        val id = "met:1"
        repository.artworkWithDetail(id)
        tokens.signIn("alice")
        val future = 4102444800000L
        database.favoritesDao().upsert(FavoriteEntity("alice", id, future))
        database.sharesDao().upsert(ShareEntity("alice", id, 1L, ShareState.SYNCED))

        repository.markShared(id)
        assertEquals(ShareEntity("alice", id, future + 1), database.sharesDao().row("alice", id))
        repository.setFavorite(id, false)
        assertEquals(future + 2, database.favoritesDao().row("alice", id)?.favoritedAt)
    }

    @Test
    fun `missing artworks cannot create orphan favorites or shares`() = runTest {
        val repository = repository()
        repository.setFavorite("met:missing", true)
        repository.markShared("met:missing")
        assertTrue(repository.getFavoritesIds().first().isEmpty())
        assertTrue(repository.getSharedIds().first().isEmpty())
        assertTrue(api.requests.isEmpty())
    }

    @Test
    fun `favorites are newest first and filtered by section`() = runTest {
        api.put("asia", listOf(1), prefix = "a")
        api.put("european", listOf(1), prefix = "e")
        val repository = repository()
        repository.loadMore(Section.ASIA)
        repository.loadMore(Section.EUROPEAN)
        database.favoritesDao().upsert(FavoriteEntity("", "met:a1", favoritedAt = 100))
        database.favoritesDao().upsert(FavoriteEntity("", "met:e1", favoritedAt = 200))

        assertEquals(listOf("met:e1", "met:a1"), repository.getFavorites(null).first().map { it.id })
        assertEquals(listOf("met:a1"), repository.getFavorites(Section.ASIA).first().map { it.id })
    }

    @Test
    fun `a measured aspect ratio survives the same work arriving again`() = runTest {
        api.put("asia", listOf(1), prefix = "w")
        api.put("european", listOf(1), prefix = "w")
        val repository = repository()
        repository.loadMore(Section.ASIA)
        repository.rememberAspectRatio("met:w1", 1.5f)

        repository.loadMore(Section.EUROPEAN)

        assertEquals(1.5f, database.artworkDao().byId("met:w1")?.aspectRatio)
    }

    @Test
    fun `a cached work without a ratio takes the size the server sends later`() = runTest {
        api.put("asia", listOf(1), prefix = "w")
        val sized: ArtworkDto = sampleDto(sourceId = "w1").copy(imageWidth = 300, imageHeight = 200)
        api.lists["european"] = listOf(ListItemDto(1, sized))
        val repository = repository()
        repository.loadMore(Section.ASIA)
        assertEquals(null, database.artworkDao().byId("met:w1")?.aspectRatio)

        repository.loadMore(Section.EUROPEAN)

        assertEquals(1.5f, database.artworkDao().byId("met:w1")?.aspectRatio)
    }

    @Test
    fun `the timeline takes three works per era`() = runTest {
        api.put("asia/1700s", listOf(1, 2, 3, 4), prefix = "a")
        api.put("asia/2000s", listOf(1), prefix = "b")
        val repository = repository()
        repository.loadMore(Section.ASIA, era = Era.Y2000)

        repository.loadTimeline()

        val stops = repository.timelineStops().first()
        assertEquals(3, stops.size)
        assertTrue(stops.all { it.era == Era.Y1700 })
        assertTrue(api.requests.any { it == "asia/1700s after=0 before=null size=3" })
        assertEquals(1, api.requests.count { it.startsWith("asia/2000s") })
    }

    @Test
    fun `signed-in favorite and removal request sync after commit`() =
        runBlocking {
            val repository = repository()
            val id = "met:1"

            repository.artworkWithDetail(id)
            tokens.signIn("alice")

            checkWhenScheduled {
                assertEquals(
                    FavoriteState.PENDING_ADD,
                    database.favoritesDao().row("alice", id)?.state
                )
            }

            repository.setFavorite(id, true)

            assertEquals(1, scheduler.afterChangeRequests)

            checkWhenScheduled {
                assertEquals(
                    FavoriteState.PENDING_REMOVE,
                    database.favoritesDao().row("alice", id)?.state
                )
            }

            repository.setFavorite(id, false)

            assertEquals(2, scheduler.afterChangeRequests)
            assertEquals(0, scheduler.nowRequests)
        }

    @Test
    fun `signed-in share and re-share request sync after commit`() =
        runBlocking {
            val repository = repository()
            val id = "met:1"

            repository.artworkWithDetail(id)
            tokens.signIn("alice")

            var previousTime = 0L

            checkWhenScheduled {
                val row = checkNotNull(
                    database.sharesDao().row("alice", id)
                )

                assertEquals(ShareState.PENDING_ADD, row.state)
                assertTrue(row.sharedAt > previousTime)

                previousTime = row.sharedAt
            }

            repository.markShared(id)
            assertEquals(1, scheduler.afterChangeRequests)

            repository.markShared(id)
            assertEquals(2, scheduler.afterChangeRequests)

            assertEquals(0, scheduler.nowRequests)
        }

    @Test
    fun `guest edits never request synchronization`() = runBlocking {
        val repository = repository()
        val id = "met:1"

        repository.artworkWithDetail(id)

        repository.setFavorite(id, true)
        repository.markShared(id)
        repository.setFavorite(id, false)

        assertNull(database.favoritesDao().row("", id))
        assertNotNull(database.sharesDao().row("", id))

        assertEquals(0, scheduler.afterChangeRequests)
        assertEquals(0, scheduler.nowRequests)
    }

    @Test
    fun `missing artwork and no-op removal do not request sync`() =
        runBlocking {
            val repository = repository()

            tokens.signIn("alice")

            repository.setFavorite("met:missing", true)
            repository.markShared("met:missing")

            repository.artworkWithDetail("met:1")
            repository.setFavorite("met:1", false)

            assertEquals(0, scheduler.afterChangeRequests)
            assertEquals(0, scheduler.nowRequests)
        }
    @Test
    fun `failed favorite transaction does not request sync`() =
        runBlocking {
            val repository = repository()
            val id = "met:1"

            repository.artworkWithDetail(id)
            tokens.signIn("alice")

            database.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_favorite
            AFTER INSERT ON favorites
            BEGIN
                SELECT RAISE(ABORT, 'favorite write failed');
            END
        """.trimIndent())

            var failed = false

            try {
                repository.setFavorite(id, true)
            } catch (_: SQLiteException) {
                failed = true
            }

            assertTrue(failed)
            assertNull(database.favoritesDao().row("alice", id))
            assertEquals(0, scheduler.afterChangeRequests)
            assertEquals(0, scheduler.nowRequests)
        }

    private enum class Tap { FAVORITE, UNFAVORITE, SHARE }

    // T1
    @Test
    fun `a tap that outlives the session writes nothing when nobody is signed in`() = runBlocking {
        assertLateTapsChangeNothing(next = null)
    }

    // T1
    @Test
    fun `a tap that outlives the session writes nothing when Bora is signed in`() = runBlocking {
        assertLateTapsChangeNothing(next = "bora")
    }

    /** Every tap with and without rows of Ali. Compared as a whole, so one run shows every wrong case. */
    private suspend fun assertLateTapsChangeNothing(next: String?) {
        repository().artworkWithDetail("met:1")
        val expected: MutableMap<String, List<Any>> = mutableMapOf()
        val actual: MutableMap<String, List<Any>> = mutableMapOf()
        for (tap: Tap in Tap.entries) {
            for (hasRows: Boolean in listOf(false, true)) {
                for (owner: String in listOf("ali", "bora", "")) {
                    database.favoritesDao().deleteAllOf(owner)
                    database.sharesDao().deleteAllOf(owner)
                }
                if (hasRows) {
                    database.favoritesDao().upsert(FavoriteEntity("ali", "met:1", 5L, FavoriteState.SYNCED))
                    database.sharesDao().upsert(ShareEntity("ali", "met:1", 6L, ShareState.SYNCED))
                }
                val name = "$tap, rows before: $hasRows"
                expected[name] = libraryState()

                tapWhileAlisSessionCloses(tap, next)

                actual[name] = libraryState()
            }
        }
        assertEquals(expected, actual)
    }

    /** Rows of everybody, then the number of requested syncs. */
    private suspend fun libraryState(): List<Any> {
        val state: MutableList<Any> = mutableListOf()
        for (owner: String in listOf("ali", "bora", "")) {
            state.addAll(database.favoritesDao().rowsForOwner(owner))
            state.addAll(database.sharesDao().rowsForOwner(owner))
        }
        state.add(scheduler.afterChangeRequests + scheduler.nowRequests)
        return state
    }

    private suspend fun tapWhileAlisSessionCloses(tap: Tap, next: String?) {
        tokens.signIn("ali")
        // The first owner read still answers Ali, every later one sees the next session.
        val delayedStore = object : AuthTokenStoreInterface by tokens {
            override val session = flow {
                val captured: AuthSession? = tokens.session.value
                if (captured?.userId == "ali") {
                    tokens.session.value = if (next == null) null else sessionFor(next)
                }
                emit(captured)
            }
        }
        val repository: ArtworkRepositoryImpl = repository(delayedStore)
        when (tap) {
            Tap.FAVORITE -> repository.setFavorite("met:1", true)
            Tap.UNFAVORITE -> repository.setFavorite("met:1", false)
            Tap.SHARE -> repository.markShared("met:1")
        }
    }
}
