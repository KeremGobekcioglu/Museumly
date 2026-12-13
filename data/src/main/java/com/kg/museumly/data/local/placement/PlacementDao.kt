package com.kg.museumly.data.local.placement

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PlacementDao
{
    @Query("SELECT COUNT(*) FROM placements WHERE listKey = :listKey")
    suspend fun count(listKey: String) : Int

    /** 0 for an empty list, which as `after` means "from the start". */
    @Query("SELECT COALESCE(MAX(position), 0) FROM placements WHERE listKey = :listKey")
    suspend fun maxPosition(listKey: String) : Int

    /** 0 for an empty list. */
    @Query("SELECT COALESCE(MIN(position), 0) FROM placements WHERE listKey = :listKey")
    suspend fun minPosition(listKey: String) : Int

    /**
     * replace: the primary key is (listKey, artworkId), so a work already in
     * this list is deleted and inserted again with its new position.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<PlacementEntity>)
}