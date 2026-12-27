package com.kg.museumly.data.local.shares

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.kg.museumly.data.local.ArtworkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharesDao {
    @Query("SELECT artworkId FROM shares WHERE owner = :owner")
    fun observeShareIds(owner: String): Flow<List<String>>

    @Query("""
        SELECT artworks.* FROM artworks
        INNER JOIN shares ON shares.artworkId = artworks.id
        WHERE shares.owner = :owner
          AND (:sectionId IS NULL OR artworks.sectionId = :sectionId)
        ORDER BY shares.sharedAt DESC
    """)
    fun getShares(owner: String, sectionId: String?): Flow<List<ArtworkEntity>>

    @Query("SELECT * FROM shares WHERE owner = :owner AND artworkId = :id")
    suspend fun row(owner: String, id: String): ShareEntity?

    @Query("SELECT * FROM shares WHERE owner = :owner")
    suspend fun rowsForOwner(owner: String): List<ShareEntity>

    @Query("DELETE FROM shares WHERE owner = :owner AND artworkId = :id AND state = 'SYNCED'")
    suspend fun deleteSynced(owner: String, id: String)

    @Upsert
    suspend fun upsert(item: ShareEntity)

    @Query("""
        UPDATE shares SET state = 'SYNCED'
        WHERE owner = :owner AND artworkId = :id AND state = 'PENDING_ADD' AND sharedAt = :at
    """)
    suspend fun confirmAdd(owner: String, id: String, at: Long)

    @Query("DELETE FROM shares WHERE owner = :owner AND artworkId = :id")
    suspend fun deleteRejected(owner: String, id: String)

    @Query("SELECT * FROM shares WHERE owner = ''")
    suspend fun guestRows(): List<ShareEntity>

    @Query("DELETE FROM shares WHERE owner = ''")
    suspend fun deleteGuestRows()

    @Query("DELETE FROM shares WHERE owner = :owner")
    suspend fun deleteAllOf(owner: String)
}
