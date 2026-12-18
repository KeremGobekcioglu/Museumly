package com.kg.museumly.data.local.favorites

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.kg.museumly.data.local.ArtworkEntity

enum class FavoriteState { PENDING_ADD, SYNCED, PENDING_REMOVE }

@Entity(
    tableName = "favorites",
    primaryKeys = ["owner", "artworkId"],
    indices = [Index("artworkId")],
    foreignKeys = [
        ForeignKey(
            entity = ArtworkEntity::class,
            parentColumns = ["id"],
            childColumns = ["artworkId"],
            onDelete = ForeignKey.NO_ACTION
        )
    ]
)
data class FavoriteEntity(
    val owner: String,
    val artworkId: String,
    val favoritedAt: Long,
    val state: FavoriteState = FavoriteState.PENDING_ADD
)