package com.kg.museumly.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.local.sync.SyncVersionEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FavoritesAndSharesDaoTest {
    @Test
    fun `a push can advance only its own account from the preceding version`() = runTest {
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MuseumDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val dao = database.favoritesAndSharesDao()
            dao.advanceVersion("alice", 1L)
            assertNull(dao.version("alice"))

            dao.saveVersion(SyncVersionEntity("alice", 5L))
            dao.saveVersion(SyncVersionEntity("bob", 5L))
            dao.advanceVersion("alice", 7L)
            assertEquals(5L, dao.version("alice"))
            dao.advanceVersion("alice", 6L)
            assertEquals(6L, dao.version("alice"))
            assertEquals(5L, dao.version("bob"))
        } finally {
            database.close()
        }
    }
}
