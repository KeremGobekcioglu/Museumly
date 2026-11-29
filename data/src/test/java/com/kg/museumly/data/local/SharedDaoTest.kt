package com.kg.museumly.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.shared.SharedDao
import com.kg.museumly.data.local.shared.SharedEntity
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
class SharedDaoTest {
    private lateinit var database: MuseumDatabase
    private lateinit var artworkDao: ArtworkDao
    private lateinit var sharedDao: SharedDao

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
        sharedDao = database.sharedDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `getShared puts the most recently shared first`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1"), entity("met:2"), entity("met:3")))
        sharedDao.insert(SharedEntity("met:2", 1000L))
        sharedDao.insert(SharedEntity("met:3", 3000L))
        sharedDao.insert(SharedEntity("met:1", 2000L))

        val shared: List<ArtworkEntity> = sharedDao.getShared(null).first()

        assertEquals(listOf("met:3", "met:1", "met:2"), shared.map { it.id })
    }

    @Test
    fun `sharing again keeps one row and moves it to the top`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1"), entity("met:2")))
        sharedDao.insert(SharedEntity("met:1", 1000L))
        sharedDao.insert(SharedEntity("met:2", 2000L))
        sharedDao.insert(SharedEntity("met:1", 3000L))

        assertEquals(listOf("met:1", "met:2"), sharedDao.getShared(null).first().map { it.id })
        assertEquals(2, sharedDao.observeSharedIds().first().size)
    }

    @Test
    fun `section filter only returns that section`() = runTest {
        artworkDao.insertAll(listOf(entity("met:1", "european"), entity("met:2", "asia")))
        sharedDao.insert(SharedEntity("met:1", 1000L))
        sharedDao.insert(SharedEntity("met:2", 2000L))

        assertEquals(listOf("met:2"), sharedDao.getShared("asia").first().map { it.id })
    }
}
