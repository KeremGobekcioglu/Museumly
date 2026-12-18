package com.kg.museumly.data.local

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.favorites.FavoritesDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FavoritesDaoTest {
    private lateinit var database: MuseumDatabase
    private lateinit var artworkDao: ArtworkDao
    private lateinit var favoritesDao: FavoritesDao

    private fun entity(id: String, providerId: String, sectionId: String = "european"): ArtworkEntity {
        return ArtworkEntity(
            id = id,
            providerId = providerId,
            sectionId = sectionId,
            title = "Title $id",
            artist = null,
            year = null,
            yearStart = null,
            imageUrl = "https://example.org/$id.jpg",
            aspectRatio = null,
            classification = null,
            department = null,
        )
    }

    private fun idsOf(rows: List<ArtworkEntity>): List<String> {
        val result: MutableList<String> = ArrayList()
        for (row in rows) {
            result.add(row.id)
        }
        return result
    }

    @Before
    fun setUp()
    {
        database = Room.inMemoryDatabaseBuilder(
            context = ApplicationProvider.getApplicationContext(),
            klass = MuseumDatabase::class.java
        ).allowMainThreadQueries().build()
        artworkDao = database.artworkDao()
        favoritesDao = database.favoritesDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test(expected = SQLiteConstraintException::class)
    fun `a favorite requires its artwork`() = runTest {
        favoritesDao.upsert(FavoriteEntity("alice", "met:missing", 1L))
    }

    @Test
    fun checkThatInsertWorksAndItemShowsUp() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1000L))
        val ids : List<String> = favoritesDao.observeFavoriteIds("alice").first()
        assertEquals(listOf("met:1"), ids)
    }

    @Test
    fun removeDeletesOnlyGivenId() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met"), entity("met:2", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1000L))
        favoritesDao.upsert(FavoriteEntity("alice", "met:2", 2000L))
        favoritesDao.remove("alice", "met:1")
        assertNull(favoritesDao.row("alice", "met:1"))
        assertNotNull(favoritesDao.row("alice", "met:2"))
        assertEquals(1, favoritesDao.count("alice"))
    }

    @Test
    fun checkThatGetFavoritesOnlyReturnFavorites() = runTest {
        artworkDao.insertAll(
            listOf(
                entity("met:1", "met"),
                entity("met:2", "met"),
                entity("met:3", "met"),
            ),
        )
        favoritesDao.upsert(FavoriteEntity("alice", "met:2", 1000L))
        val favorites = favoritesDao.getFavorites("alice", null).first()
        assertEquals(listOf("met:2"), idsOf(favorites))
    }

    @Test
    fun checkThatSectionFilterWorks() = runTest {
        artworkDao.insertAll(
            listOf(
                entity("met:1", "met", sectionId = "european"),
                entity("met:2", "met", sectionId = "asia"),
            ),
        )
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1000L))
        favoritesDao.upsert(FavoriteEntity("alice", "met:2", 2000L))
        val asia: List<ArtworkEntity> = favoritesDao.getFavorites("alice", "asia").first()
        val all: List<ArtworkEntity> = favoritesDao.getFavorites("alice", null).first()
        assertEquals(listOf("met:2"), idsOf(asia))
        assertEquals(2, all.size)
    }

    @Test
    fun `getFavorites puts the most recently favorited first`() = runTest {
        artworkDao.insertAll(
            listOf(
                entity("met:1", "met"),
                entity("met:2", "met"),
                entity("met:3", "met"),
            ),
        )
        // Favorited in a different order than they were inserted.
        favoritesDao.upsert(FavoriteEntity("alice", "met:2", 1000L))
        favoritesDao.upsert(FavoriteEntity("alice", "met:3", 3000L))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 2000L))

        val favorites: List<ArtworkEntity> = favoritesDao.getFavorites("alice", null).first()

        assertEquals(listOf("met:3", "met:1", "met:2"), idsOf(favorites))
    }

    @Test
    fun `a favorite survives the same artwork being inserted again`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1000L))

        // Same id arrives again: IGNORE keeps the existing row.
        artworkDao.insertAll(listOf(entity("met:1", "met")))

        val favorites: List<ArtworkEntity> = favoritesDao.getFavorites("alice", null).first()

        assertEquals(listOf("met:1"), idsOf(favorites))
    }

    @Test
    fun `inserting the same favorite twice keeps one row`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1000L))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 2000L))

        assertEquals(1, favoritesDao.count("alice"))
        assertEquals(2000L, favoritesDao.row("alice", "met:1")?.favoritedAt)
    }

    @Test
    fun `owners can favorite the same work without seeing each other's changes`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met"), entity("met:2", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1L))
        favoritesDao.upsert(FavoriteEntity("bob", "met:1", 2L))
        favoritesDao.upsert(FavoriteEntity("bob", "met:2", 3L))

        assertEquals(listOf("met:1"), idsOf(favoritesDao.getFavorites("alice", null).first()))
        assertEquals(listOf("met:1"), favoritesDao.observeFavoriteIds("alice").first())
        assertEquals(1, favoritesDao.count("alice"))
        assertNull(favoritesDao.favoriteArtwork("alice", "met:2"))
        favoritesDao.remove("bob", "met:1")
        assertEquals(1L, favoritesDao.row("alice", "met:1")?.favoritedAt)
    }

    @Test
    fun `pending removal stays queued but disappears from every visible query`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "met")))
        favoritesDao.upsert(FavoriteEntity("alice", "met:1", 1L))
        favoritesDao.markPendingRemove("alice", "met:1", 2L)

        assertEquals(
            FavoriteEntity("alice", "met:1", 2L, FavoriteState.PENDING_REMOVE),
            favoritesDao.row("alice", "met:1")
        )
        assertEquals(emptyList<String>(), favoritesDao.observeFavoriteIds("alice").first())
        assertEquals(emptyList<ArtworkEntity>(), favoritesDao.getFavorites("alice", null).first())
        assertEquals(0, favoritesDao.count("alice"))
        assertNull(favoritesDao.favoriteArtwork("alice", "met:1"))
    }
}