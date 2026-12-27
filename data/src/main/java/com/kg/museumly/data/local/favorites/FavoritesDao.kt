package com.kg.museumly.data.local.favorites

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.kg.museumly.data.local.ArtworkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoritesDao {
    @Query("SELECT artworkId FROM favorites WHERE owner = :owner AND state != 'PENDING_REMOVE'")
    fun observeFavoriteIds(owner: String): Flow<List<String>>

    @Query("""
        SELECT artworks.* FROM artworks
        INNER JOIN favorites ON favorites.artworkId = artworks.id
        WHERE favorites.owner = :owner AND favorites.state != 'PENDING_REMOVE'
          AND (:sectionId IS NULL OR artworks.sectionId = :sectionId)
        ORDER BY favorites.favoritedAt DESC
    """)
    fun getFavorites(owner: String, sectionId: String?): Flow<List<ArtworkEntity>>

    @Query("SELECT COUNT(*) FROM favorites WHERE owner = :owner AND state != 'PENDING_REMOVE'")
    suspend fun count(owner: String): Int

    @Query("""
        SELECT artworks.* FROM artworks
        INNER JOIN favorites ON favorites.artworkId = artworks.id
        WHERE favorites.owner = :owner AND artworks.id = :id AND favorites.state != 'PENDING_REMOVE'
    """)
    suspend fun favoriteArtwork(owner: String, id: String): ArtworkEntity?

    // Sync needs to see pending removals too.
    @Query("SELECT * FROM favorites WHERE owner = :owner AND artworkId = :id")
    suspend fun row(owner: String, id: String): FavoriteEntity?

    @Query("SELECT * FROM favorites WHERE owner = :owner")
    suspend fun rowsForOwner(owner: String): List<FavoriteEntity>

    @Query("DELETE FROM favorites WHERE owner = :owner AND artworkId = :id AND state = 'SYNCED'")
    suspend fun deleteSynced(owner: String, id: String)

    @Upsert
    suspend fun upsert(item: FavoriteEntity)
    // Return the affected row count so missing favorites don't trigger sync.
    @Query("""
        UPDATE favorites SET state = 'PENDING_REMOVE', favoritedAt = :at
        WHERE owner = :owner AND artworkId = :id
    """)
    suspend fun markPendingRemove(owner: String, id: String, at: Long) : Int

    @Query("""
        UPDATE favorites SET state = 'SYNCED'
        WHERE owner = :owner AND artworkId = :id AND state = 'PENDING_ADD' AND favoritedAt = :at
    """)
    suspend fun confirmAdd(owner: String, id: String, at: Long)

    @Query("""
        DELETE FROM favorites
        WHERE owner = :owner AND artworkId = :id AND state = 'PENDING_REMOVE' AND favoritedAt = :at
    """)
    suspend fun confirmRemoval(owner: String, id: String, at: Long)

    @Query("DELETE FROM favorites WHERE owner = :owner AND artworkId = :id")
    suspend fun remove(owner: String, id: String)

    @Query("SELECT * FROM favorites WHERE owner = ''")
    suspend fun guestRows(): List<FavoriteEntity>

    @Query("DELETE FROM favorites WHERE owner = ''")
    suspend fun deleteGuestRows()

    @Query("DELETE FROM favorites WHERE owner = :owner")
    suspend fun deleteAllOf(owner: String)
}
