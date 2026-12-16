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
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.testutil.FakeTokenStore
import com.kg.museumly.data.testutil.sampleDto
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FavoritesAndSharesSyncerTest {
    private lateinit var database: MuseumDatabase
    private lateinit var favorites: FavoritesDao
    private lateinit var shares: SharesDao
    private lateinit var syncer: FavoritesAndSharesSyncer
    private val tokens = FakeTokenStore()
    private val id = "met:1"

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MuseumDatabase::class.java
        ).allowMainThreadQueries().build()
        favorites = database.favoritesDao()
        shares = database.sharesDao()
        syncer = FavoritesAndSharesSyncer(database, favorites, shares, tokens)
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
        val failing = FavoritesAndSharesSyncer(database, favorites, failingShares, tokens)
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
}
