package com.kg.museumly.data

import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.asImage
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import com.kg.museumly.data.local.ArtworkEntity
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.local.sync.SyncVersionEntity
import com.kg.museumly.data.testutil.FakeProfileStore
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val GUEST: String = ""
private const val ALI_PHOTO: String = "https://example.org/ali.jpg"
private const val BORA_PHOTO: String = "https://example.org/bora.jpg"
private const val ARTWORK_IMAGE: String = "https://example.org/met:1.jpg"

/** Protects that a deleted account leaves nothing behind, and that nobody else loses anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalAccountDataCleanerImplTest {

    @get:Rule
    val folder: TemporaryFolder = TemporaryFolder()

    private val artworkIds: List<String> = listOf("met:1", "met:2", "met:3")
    private val profiles = FakeProfileStore(profileFor("ali", ALI_PHOTO))
    private lateinit var database: MuseumDatabase
    private lateinit var imageLoader: ImageLoader
    private lateinit var cleaner: LocalAccountDataCleanerImpl

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MuseumDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        imageLoader = ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(1024L * 1024L).build() }
            .diskCache {
                DiskCache.Builder().directory(folder.root.resolve("images")).maxSizeBytes(1024L * 1024L).build()
            }
            .build()
        cacheImage(ALI_PHOTO)
        cacheImage(BORA_PHOTO)
        cacheImage(ARTWORK_IMAGE)
        cleaner = LocalAccountDataCleanerImpl(database, profiles, imageLoader)
    }

    @After
    fun tearDown() {
        imageLoader.shutdown()
        database.close()
    }

    private fun cacheImage(url: String) {
        val bitmap: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        checkNotNull(imageLoader.memoryCache)[MemoryCache.Key(url)] = MemoryCache.Value(bitmap.asImage())
        val editor: DiskCache.Editor = checkNotNull(checkNotNull(imageLoader.diskCache).openEditor(url))
        editor.metadata.toFile().writeText("metadata")
        editor.data.toFile().writeText("image")
        editor.commit()
    }

    private fun cachesHolding(url: String): List<String> {
        val found: MutableList<String> = mutableListOf()
        if (checkNotNull(imageLoader.memoryCache)[MemoryCache.Key(url)] != null) {
            found.add("memory")
        }
        val snapshot: DiskCache.Snapshot? = checkNotNull(imageLoader.diskCache).openSnapshot(url)
        if (snapshot != null) {
            snapshot.close()
            found.add("disk")
        }
        return found
    }

    /** One row per sync state for each owner. */
    private suspend fun fillLibrary() {
        val artworks: MutableList<ArtworkEntity> = mutableListOf()
        for (id: String in artworkIds) {
            artworks.add(
                ArtworkEntity(
                    id = id, providerId = "met", sectionId = "european", title = "Title $id",
                    artist = null, year = null, yearStart = null, imageUrl = "https://example.org/$id.jpg",
                    aspectRatio = null, classification = null, department = null,
                )
            )
        }
        database.artworkDao().insertAll(artworks)
        for (owner: String in listOf("ali", "bora", GUEST)) {
            database.favoritesDao().upsert(FavoriteEntity(owner, "met:1", 1L, FavoriteState.PENDING_ADD))
            database.favoritesDao().upsert(FavoriteEntity(owner, "met:2", 2L, FavoriteState.SYNCED))
            database.favoritesDao().upsert(FavoriteEntity(owner, "met:3", 3L, FavoriteState.PENDING_REMOVE))
            database.sharesDao().upsert(ShareEntity(owner, "met:1", 1L, ShareState.PENDING_ADD))
            database.sharesDao().upsert(ShareEntity(owner, "met:2", 2L, ShareState.SYNCED))
        }
        database.favoritesAndSharesDao().saveVersion(SyncVersionEntity("ali", 4L))
        database.favoritesAndSharesDao().saveVersion(SyncVersionEntity("bora", 9L))
    }

    /** Favorites, shares, sync version. */
    private suspend fun rowsOf(owner: String): List<Any?> {
        return listOf(
            database.favoritesDao().rowsForOwner(owner).toSet(),
            database.sharesDao().rowsForOwner(owner).toSet(),
            database.favoritesAndSharesDao().version(owner),
        )
    }

    private fun artworkCount(): Int {
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM artworks").use { cursor ->
            cursor.moveToFirst()
            return cursor.getInt(0)
        }
    }

    // C1, C2
    @Test
    fun clean_removesOnlyThisAccountsRows() = runTest {
        fillLibrary()
        val bora: List<Any?> = rowsOf("bora")
        val guest: List<Any?> = rowsOf(GUEST)

        cleaner.clean("ali", ALI_PHOTO)

        assertEquals(listOf<Any?>(emptySet<Any>(), emptySet<Any>(), null), rowsOf("ali"))
        assertEquals(bora, rowsOf("bora"))
        assertEquals(guest, rowsOf(GUEST))
        assertEquals(artworkIds.size, artworkCount())
    }

    // C1
    @Test
    fun oneFailingDelete_undoesTheOthers() = runTest {
        fillLibrary()
        val before: List<Any?> = rowsOf("ali")

        // Each table in turn, so the order of the deletes doesn't matter.
        for (table: String in listOf("favorites", "shares", "library_sync")) {
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER refuse BEFORE DELETE ON $table BEGIN SELECT RAISE(ABORT, 'refused'); END"
            )
            var failed = false
            try {
                cleaner.clean("ali", ALI_PHOTO)
            } catch (e: SQLiteException) {
                failed = true
            }
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse")

            // A swallowed failure would let the caller drop the deletion record too early.
            assertTrue("The failure on $table was hidden", failed)
            assertEquals("Failure on $table", before, rowsOf("ali"))
        }
    }

    // C3
    @Test
    fun ownProfile_isClearedWithItsPhoto() = runTest {
        assertEquals(listOf("memory", "disk"), cachesHolding(ALI_PHOTO))

        cleaner.clean("ali", ALI_PHOTO)

        assertNull(profiles.state.value)
        assertEquals(emptyList<String>(), cachesHolding(ALI_PHOTO))
        assertEquals(listOf("memory", "disk"), cachesHolding(ARTWORK_IMAGE))
    }

    // C3
    @Test
    fun givenPhoto_isRemovedWithoutItsProfile() = runTest {
        // Signed out, or Bora signed in after Ali's deletion started.
        for (cached: UserProfile? in listOf(null, profileFor("bora", BORA_PHOTO))) {
            profiles.state.value = cached
            cacheImage(ALI_PHOTO)

            cleaner.clean("ali", ALI_PHOTO)

            assertEquals(emptyList<String>(), cachesHolding(ALI_PHOTO))
            assertEquals(cached, profiles.state.value)
            assertEquals(listOf("memory", "disk"), cachesHolding(BORA_PHOTO))
            assertEquals(listOf("memory", "disk"), cachesHolding(ARTWORK_IMAGE))
        }
    }

    // C3
    @Test
    fun withoutAGivenPhoto_theOwnProfileNamesIt() = runTest {
        cleaner.clean("ali", null)

        assertNull(profiles.state.value)
        assertEquals(emptyList<String>(), cachesHolding(ALI_PHOTO))
        assertEquals(listOf("memory", "disk"), cachesHolding(BORA_PHOTO))
        assertEquals(listOf("memory", "disk"), cachesHolding(ARTWORK_IMAGE))
    }

    // C3
    @Test
    fun anotherUsersProfile_staysWithItsPhoto() = runTest {
        cleaner.clean("bora", null)

        assertEquals("ali", profiles.state.value?.id)
        assertEquals(listOf("memory", "disk"), cachesHolding(ALI_PHOTO))
    }

    // C4
    @Test
    fun secondRun_changesNothing() = runTest {
        fillLibrary()
        cleaner.clean("ali", ALI_PHOTO)
        // Bora signed in between the two runs.
        profiles.state.value = profileFor("bora")
        val bora: List<Any?> = rowsOf("bora")
        val guest: List<Any?> = rowsOf(GUEST)

        cleaner.clean("ali", ALI_PHOTO)

        assertEquals(bora, rowsOf("bora"))
        assertEquals(guest, rowsOf(GUEST))
        assertEquals("bora", profiles.state.value?.id)
        assertEquals(listOf("memory", "disk"), cachesHolding(ARTWORK_IMAGE))
    }

    // C5
    @Test
    fun blankUserId_isRefusedAndGuestRowsStay() = runTest {
        fillLibrary()
        val guest: List<Any?> = rowsOf(GUEST)

        for (blank: String in listOf("", "  ")) {
            try {
                cleaner.clean(blank, ALI_PHOTO)
                fail("'$blank' was accepted")
            } catch (e: IllegalArgumentException) {
                // Expected.
            }
        }

        assertEquals(guest, rowsOf(GUEST))
        assertNotNull(profiles.state.value)
        assertEquals(listOf("memory", "disk"), cachesHolding(ALI_PHOTO))
    }
}
