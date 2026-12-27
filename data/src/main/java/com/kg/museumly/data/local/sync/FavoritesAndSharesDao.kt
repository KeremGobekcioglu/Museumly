package com.kg.museumly.data.local.sync

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

// A snapshot for one request, never persisted separately from the original rows.
data class PendingChange(
    val artworkId: String,
    val atMillis: Long,
    val isShare: Boolean,
    val isRemoval: Boolean
)

@Dao
interface FavoritesAndSharesDao {
    @Query("""
        SELECT artworkId, favoritedAt AS atMillis, 0 AS isShare, state = 'PENDING_REMOVE' AS isRemoval
        FROM favorites WHERE owner = :owner AND state != 'SYNCED'
        UNION ALL
        SELECT artworkId, sharedAt AS atMillis, 1 AS isShare, 0 AS isRemoval
        FROM shares WHERE owner = :owner AND state = 'PENDING_ADD'
        ORDER BY atMillis, artworkId, isShare
        LIMIT :limit
    """)
    suspend fun pendingChanges(owner: String, limit: Int): List<PendingChange>

    @Query("SELECT version FROM library_sync WHERE owner = :owner")
    suspend fun version(owner: String): Long?

    @Upsert
    suspend fun saveVersion(item: SyncVersionEntity)

    @Query("UPDATE library_sync SET version = :version WHERE owner = :owner AND version = :version - 1")
    suspend fun advanceVersion(owner: String, version: Long)

    // Both tables feed the same ordered batch. A second tap can land in the same millisecond.
    @Query("""
        SELECT MAX(atMillis) FROM (
            SELECT MAX(favoritedAt) AS atMillis FROM favorites WHERE owner = :owner AND state != 'SYNCED'
            UNION ALL
            SELECT MAX(sharedAt) AS atMillis FROM shares WHERE owner = :owner AND state != 'SYNCED'
        )
    """)
    suspend fun latestPendingTime(owner: String): Long?

    @Query("DELETE FROM library_sync WHERE owner = :owner")
    suspend fun deleteVersion(owner: String)
}
