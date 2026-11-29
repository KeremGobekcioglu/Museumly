package com.kg.museumly.data.local.shared

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kg.museumly.data.local.ArtworkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedDao
{
    @Query("SELECT artworkId FROM shared")
    fun observeSharedIds() : Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SharedEntity)

    @Query("""
        SELECT artworks.* FROM artworks
         INNER JOIN shared ON shared.artworkId = artworks.id
         WHERE (:sectionId IS NULL OR artworks.sectionId = :sectionId)
         ORDER BY shared.sharedAt DESC
    """)
    fun getShared(sectionId: String?) : Flow<List<ArtworkEntity>>
}
