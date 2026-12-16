package com.kg.museumly.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.sync.SyncVersionEntity
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.remote.museumly.AccountChangedException
import com.kg.museumly.data.remote.museumly.ChangeKind
import com.kg.museumly.data.remote.museumly.ChangeOp
import com.kg.museumly.data.remote.museumly.LibraryChangesResponse
import com.kg.museumly.data.remote.museumly.RejectedChangeDto
import com.kg.museumly.data.testutil.FakeLibraryApi
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sampleDto
import com.kg.museumly.domain.AuthTokenStoreInterface
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FavoritesAndSharesSyncerTest {
    private lateinit var database: MuseumDatabase
    private lateinit var favorites: FavoritesDao
    private lateinit var shares: SharesDao
    private lateinit var syncer: FavoritesAndSharesSyncer
    private val tokens = FakeTokenStore()
    private val api = FakeLibraryApi()
    private val versions get() = database.favoritesAndSharesDao()
    private val id = "met:1"

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MuseumDatabase::class.java
        ).allowMainThreadQueries().build()
        favorites = database.favoritesDao()
        shares = database.sharesDao()
        syncer = FavoritesAndSharesSyncer(database, favorites, shares, tokens, api)
        val work = BackendArtworkMapper.toDomain(sampleDto())
        database.artworkDao().insertAll(listOf(ArtworkMapper.toEntity(work, "asia")))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun seedGuest() {
        favorites.upsert(FavoriteEntity("", id, 100L))
        shares.upsert(ShareEntity("", id, 200L))
    }

    @Test
    fun `both guest lists move to the active user and leave other owners alone`() = runBlocking {
        seedGuest()
        val otherFavorite = FavoriteEntity("bob", id, 5L, FavoriteState.SYNCED)
        val otherShare = ShareEntity("bob", id, 6L, ShareState.SYNCED)
        favorites.upsert(otherFavorite)
        shares.upsert(otherShare)
        tokens.signIn("alice")

        syncer.transferGuestRows("alice")

        assertEquals(FavoriteEntity("alice", id, 100L), favorites.row("alice", id))
        assertEquals(ShareEntity("alice", id, 200L), shares.row("alice", id))
        assertTrue(favorites.guestRows().isEmpty())
        assertTrue(shares.guestRows().isEmpty())
        assertEquals(otherFavorite, favorites.row("bob", id))
        assertEquals(otherShare, shares.row("bob", id))
    }

    @Test
    fun `a guest add overrides a later pending removal but keeps the later time`() = runBlocking {
        seedGuest()
        favorites.upsert(FavoriteEntity("alice", id, 300L, FavoriteState.PENDING_REMOVE))
        shares.upsert(ShareEntity("alice", id, 400L, ShareState.SYNCED))
        tokens.signIn("alice")

        syncer.transferGuestRows("alice")

        assertEquals(FavoriteEntity("alice", id, 300L, FavoriteState.PENDING_ADD), favorites.row("alice", id))
        assertEquals(ShareEntity("alice", id, 400L, ShareState.PENDING_ADD), shares.row("alice", id))
    }

    @Test
    fun `a newer guest timestamp replaces an older synced timestamp`() = runBlocking {
        seedGuest()
        favorites.upsert(FavoriteEntity("alice", id, 1L, FavoriteState.SYNCED))
        shares.upsert(ShareEntity("alice", id, 2L, ShareState.SYNCED))
        tokens.signIn("alice")

        syncer.transferGuestRows("alice")

        assertEquals(FavoriteEntity("alice", id, 100L), favorites.row("alice", id))
        assertEquals(ShareEntity("alice", id, 200L), shares.row("alice", id))
    }

    @Test
    fun `transfer to guest does nothing`() = runBlocking {
        seedGuest()
        syncer.transferGuestRows("")
        assertEquals(FavoriteEntity("", id, 100L), favorites.row("", id))
        assertEquals(ShareEntity("", id, 200L), shares.row("", id))
    }

    @Test
    fun `a stale transfer cannot claim guest rows for the previous account`() = runBlocking {
        seedGuest()
        tokens.signIn("bob")
        syncer.transferGuestRows("alice")
        assertNull(favorites.row("alice", id))
        assertNull(shares.row("alice", id))
        assertEquals(1, favorites.guestRows().size)
        assertEquals(1, shares.guestRows().size)
    }

    @Test
    fun `repeating a transfer cannot replay guest adds after sync`() = runBlocking {
        seedGuest()
        tokens.signIn("alice")
        syncer.transferGuestRows("alice")
        favorites.markPendingRemove("alice", id, 300L)
        shares.upsert(ShareEntity("alice", id, 400L, ShareState.SYNCED))

        syncer.transferGuestRows("alice")

        assertEquals(FavoriteState.PENDING_REMOVE, favorites.row("alice", id)?.state)
        assertEquals(ShareState.SYNCED, shares.row("alice", id)?.state)
    }

    @Test
    fun `failure at the end rolls back both lists`() = runBlocking {
        seedGuest()
        tokens.signIn("alice")
        val failingShares = object : SharesDao by shares {
            override suspend fun deleteGuestRows() = error("write failed")
        }
        val failing = FavoritesAndSharesSyncer(database, favorites, failingShares, tokens, api)
        val failure = runCatching { failing.transferGuestRows("alice") }.exceptionOrNull()

        assertEquals("write failed", failure?.message)
        assertNull(favorites.row("alice", id))
        assertNull(shares.row("alice", id))
        assertEquals(1, favorites.guestRows().size)
        assertEquals(1, shares.guestRows().size)
    }

    @Test
    fun `observer transfers on startup and on a later sign-in`() = runBlocking {
        seedGuest()
        tokens.signIn("alice")
        val observer = launch { syncer.observeSignIns() }
        try {
            withTimeout(5000) {
                favorites.observeFavoriteIds("alice").first { id in it }
                tokens.clear()
                seedGuest()
                tokens.signIn("bob")
                shares.observeShareIds("bob").first { id in it }
            }
            assertTrue(favorites.guestRows().isEmpty())
            assertTrue(shares.guestRows().isEmpty())
        } finally {
            observer.cancelAndJoin()
        }
    }

    private suspend fun addArtworks(range: IntRange) {
        database.artworkDao().insertAll(range.map { number ->
            val dto = sampleDto(sourceId = number.toString())
            ArtworkMapper.toEntity(BackendArtworkMapper.toDomain(dto), "asia")
        })
    }

    private fun accepted(version: Long) = Response.success(LibraryChangesResponse(version, emptyList()))

    @Test
    fun `unmatched acknowledgements stop after ten pushes and leave the row pending for retry`() = runBlocking {
        tokens.signIn("alice")
        favorites.upsert(FavoriteEntity("alice", id, 1L))
        val neverMatches = object : FavoritesDao by favorites {
            override suspend fun confirmAdd(owner: String, id: String, at: Long) = Unit
        }
        val stuck = FavoritesAndSharesSyncer(database, neverMatches, shares, tokens, api)
        api.onPush = {
            check(api.requests.size <= 10) { "Unexpected eleventh push" }
            accepted(api.requests.size.toLong())
        }

        assertEquals(SyncResult.RETRY, stuck.sync())
        assertEquals(10, api.requests.size)
        assertEquals(FavoriteState.PENDING_ADD, favorites.row("alice", id)?.state)
    }

    @Test
    fun `a tenth push that empties the queue succeeds without retry`() = runBlocking {
        tokens.signIn("alice")
        shares.upsert(ShareEntity("alice", id, 1L))
        api.onPush = {
            val round = api.requests.size.toLong()
            if (round < 10) shares.upsert(ShareEntity("alice", id, round + 1))
            accepted(round)
        }

        assertEquals(SyncResult.SUCCESS, syncer.sync())
        assertEquals(10, api.requests.size)
        assertEquals(ShareState.SYNCED, shares.row("alice", id)?.state)
    }

    @Test
    fun `guest sync leaves rows local and sends nothing`() = runBlocking {
        seedGuest()
        assertEquals(SyncResult.SUCCESS, syncer.sync())
        assertTrue(api.requests.isEmpty())
        assertEquals(1, favorites.guestRows().size)
        assertEquals(1, shares.guestRows().size)
    }

    @Test
    fun `captured owner receives all acknowledgements even when another user signs in during push`() = runBlocking {
        var ownerReads = 0
        val countedStore = object : AuthTokenStoreInterface by tokens {
            override val token = tokens.token.onStart { ownerReads++ }
        }
        val countedSyncer = FavoritesAndSharesSyncer(database, favorites, shares, countedStore, api)
        addArtworks(2..3)
        for (owner in listOf("alice", "bob")) {
            favorites.upsert(FavoriteEntity(owner, id, 1L))
            favorites.upsert(FavoriteEntity(owner, "met:2", 2L, FavoriteState.PENDING_REMOVE))
            shares.upsert(ShareEntity(owner, id, 3L))
            favorites.upsert(FavoriteEntity(owner, "met:3", 4L))
            shares.upsert(ShareEntity(owner, "met:3", 5L))
            versions.saveVersion(SyncVersionEntity(owner, 8L))
        }
        tokens.signIn("alice")
        api.onPush = { request ->
            assertEquals(1, api.requests.size)
            assertEquals(5, request.changes.size)
            assertEquals(ChangeOp.REMOVE, request.changes[1].op)
            tokens.signIn("bob")
            val rejected = listOf(3, 4).map { index ->
                val item = request.changes[index]
                RejectedChangeDto(index, item.kind, item.op, item.source, item.sourceId, "ARTWORK_NOT_FOUND")
            }
            Response.success(LibraryChangesResponse(9L, rejected))
        }

        assertEquals(SyncResult.SUCCESS, countedSyncer.sync())
        assertEquals(1, ownerReads)
        assertEquals(listOf("alice"), api.owners)
        assertEquals(FavoriteState.SYNCED, favorites.row("alice", id)?.state)
        assertNull(favorites.row("alice", "met:2"))
        assertEquals(ShareState.SYNCED, shares.row("alice", id)?.state)
        assertNull(favorites.row("alice", "met:3"))
        assertNull(shares.row("alice", "met:3"))
        assertEquals(9L, versions.version("alice"))

        assertEquals(FavoriteEntity("bob", id, 1L), favorites.row("bob", id))
        assertEquals(FavoriteEntity("bob", "met:2", 2L, FavoriteState.PENDING_REMOVE), favorites.row("bob", "met:2"))
        assertEquals(ShareEntity("bob", id, 3L), shares.row("bob", id))
        assertEquals(FavoriteEntity("bob", "met:3", 4L), favorites.row("bob", "met:3"))
        assertEquals(ShareEntity("bob", "met:3", 5L), shares.row("bob", "met:3"))
        assertEquals(8L, versions.version("bob"))
    }

    @Test
    fun `a changed favorite and re-share remain pending and are pushed again in the same run`() = runBlocking {
        tokens.signIn("alice")
        seedGuest()
        api.onPush = { request ->
            when (api.requests.size) {
                1 -> {
                    // Same timestamp isolates the state check. Same share state isolates the time check.
                    favorites.markPendingRemove("alice", id, 100L)
                    shares.upsert(ShareEntity("alice", id, 300L))
                    accepted(5L)
                }
                2 -> {
                    assertEquals(FavoriteState.PENDING_REMOVE, favorites.row("alice", id)?.state)
                    assertEquals(ShareState.PENDING_ADD, shares.row("alice", id)?.state)
                    assertEquals(listOf(ChangeOp.REMOVE, ChangeOp.ADD), request.changes.map { it.op })
                    accepted(6L)
                }
                else -> error("Unexpected extra batch")
            }
        }

        assertEquals(SyncResult.SUCCESS, syncer.sync())
        assertEquals(2, api.requests.size)
        assertNull(favorites.row("alice", id))
        assertEquals(ShareEntity("alice", id, 300L, ShareState.SYNCED), shares.row("alice", id))
        assertNull(versions.version("alice"))
    }

    @Test
    fun `a re-favorite during removal survives the old acknowledgement and version gap`() = runBlocking {
        tokens.signIn("alice")
        favorites.upsert(FavoriteEntity("alice", id, 1L, FavoriteState.PENDING_REMOVE))
        versions.saveVersion(SyncVersionEntity("alice", 3L))
        api.onPush = { request ->
            if (api.requests.size == 1) {
                favorites.upsert(FavoriteEntity("alice", id, 2L))
                accepted(5L)
            } else {
                assertEquals(2, api.requests.size)
                assertEquals(ChangeOp.ADD, request.changes.single().op)
                Response.error(503, "".toResponseBody())
            }
        }
        assertEquals(SyncResult.RETRY, syncer.sync())
        assertEquals(FavoriteEntity("alice", id, 2L), favorites.row("alice", id))
        assertEquals(3L, versions.version("alice"))
    }

    @Test
    fun `mixed changes use batches of 100 in ascending time with batch-local rejection indexes`() = runBlocking {
        tokens.signIn("alice")
        addArtworks(2..101)
        for (number in 101 downTo 1) {
            val artworkId = "met:$number"
            if (number % 2 == 0) shares.upsert(ShareEntity("alice", artworkId, number.toLong()))
            else favorites.upsert(FavoriteEntity("alice", artworkId, number.toLong()))
        }
        versions.saveVersion(SyncVersionEntity("alice", 1L))
        api.onPush = {
            when (api.requests.size) {
                1 -> accepted(2L)
                2 -> {
                    val rejected = RejectedChangeDto(0, ChangeKind.FAVORITE, ChangeOp.ADD, "met", "101", "ARTWORK_NOT_FOUND")
                    Response.success(LibraryChangesResponse(3L, listOf(rejected)))
                }
                else -> error("Unexpected extra batch")
            }
        }

        assertEquals(SyncResult.SUCCESS, syncer.sync())
        assertEquals(listOf(100, 1), api.requests.map { it.changes.size })
        val changes = api.requests.flatMap { it.changes }
        assertEquals((1..101).map { it.toString() }, changes.map { it.sourceId })
        assertTrue(changes.all { it.source == "met" })
        assertEquals(ChangeKind.SHARE, changes[1].kind)
        assertEquals(FavoriteState.SYNCED, favorites.row("alice", id)?.state)
        assertNull(favorites.row("alice", "met:101"))
        assertEquals(3L, versions.version("alice"))
    }

    @Test
    fun `unauthorized and changed account stop without retry or acknowledgement`() = runBlocking {
        tokens.signIn("alice")
        favorites.upsert(FavoriteEntity("alice", id, 1L))
        api.onPush = { Response.error(401, "".toResponseBody()) }
        assertEquals(SyncResult.SUCCESS, syncer.sync())
        api.onPush = { throw AccountChangedException() }
        assertEquals(SyncResult.SUCCESS, syncer.sync())
        assertEquals(2, api.requests.size)
        assertEquals(FavoriteState.PENDING_ADD, favorites.row("alice", id)?.state)
    }

    @Test
    fun `network and server errors retry but invalid batch fails without looping`() = runBlocking {
        tokens.signIn("alice")
        favorites.upsert(FavoriteEntity("alice", id, 1L))
        api.onPush = { throw IOException("offline") }
        assertEquals(SyncResult.RETRY, syncer.sync())
        api.onPush = { Response.error(500, "".toResponseBody()) }
        assertEquals(SyncResult.RETRY, syncer.sync())
        api.onPush = { Response.error(400, "".toResponseBody()) }
        assertEquals(SyncResult.FAILURE, syncer.sync())
        assertEquals(3, api.requests.size)
        assertEquals(FavoriteState.PENDING_ADD, favorites.row("alice", id)?.state)
    }
}
