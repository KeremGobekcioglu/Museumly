package com.kg.museumly.data.local

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.shares.ShareEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Protects share history order (newest first, re-share moves up) and the section filter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharesDaoTest {
    private lateinit var database: MuseumDatabase
    private lateinit var artworkDao: ArtworkDao
    private lateinit var sharesDao: SharesDao

    private fun entity(id: String, sectionId: String = "european"): ArtworkEntity {
        return ArtworkEntity(
            id = id, providerId = "met", sectionId = sectionId, title = "Title $id",
            artist = null, year = null, yearStart = null, imageUrl = "https://example.org/$id.jpg",
            aspectRatio = null, classification = null, department = null,
        )
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            context = ApplicationProvider.getApplicationContext(),
            klass = MuseumDatabase::class.java
        ).allowMainThreadQueries().build()
        artworkDao = database.artworkDao()
        sharesDao = database.sharesDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test(expected = SQLiteConstraintException::class)
    fun `a share requires its artwork`() = runTest {
        sharesDao.upsert(ShareEntity("alice", "met:missing", 1L))
    }

    @Test
    fun `getShares puts the most recently shared first`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1"), entity("met:2"), entity("met:3")))
        sharesDao.upsert(ShareEntity("alice", "met:2", 1000L))
        sharesDao.upsert(ShareEntity("alice", "met:3", 3000L))
        sharesDao.upsert(ShareEntity("alice", "met:1", 2000L))

        val shared: List<ArtworkEntity> = sharesDao.getShares("alice", null).first()

        assertEquals(listOf("met:3", "met:1", "met:2"), shared.map { it.id })
    }

    @Test
    fun `sharing again keeps one row and moves it to the top`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1"), entity("met:2")))
        sharesDao.upsert(ShareEntity("alice", "met:1", 1000L))
        sharesDao.upsert(ShareEntity("alice", "met:2", 2000L))
        sharesDao.upsert(ShareEntity("alice", "met:1", 3000L))

        assertEquals(listOf("met:1", "met:2"), sharesDao.getShares("alice", null).first().map { it.id })
        assertEquals(2, sharesDao.observeShareIds("alice").first().size)
    }

    @Test
    fun `section filter only returns that section`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "european"), entity("met:2", "asia")))
        sharesDao.upsert(ShareEntity("alice", "met:1", 1000L))
        sharesDao.upsert(ShareEntity("alice", "met:2", 2000L))

        assertEquals(listOf("met:2"), sharesDao.getShares("alice", "asia").first().map { it.id })
    }

    @Test
    fun `share history and ids are scoped to the owner`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1"), entity("met:2")))
        sharesDao.upsert(ShareEntity("alice", "met:1", 1L))
        sharesDao.upsert(ShareEntity("bob", "met:1", 2L))
        sharesDao.upsert(ShareEntity("bob", "met:2", 3L))

        assertEquals(listOf("met:1"), sharesDao.observeShareIds("alice").first())
        assertEquals(listOf("met:1"), sharesDao.getShares("alice", null).first().map { it.id })
        assertEquals(1L, sharesDao.row("alice", "met:1")?.sharedAt)
    }
}
