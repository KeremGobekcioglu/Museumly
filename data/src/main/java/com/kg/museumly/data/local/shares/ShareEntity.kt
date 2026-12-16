package com.kg.museumly.data.local.shares

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.kg.museumly.data.local.ArtworkEntity

enum class ShareState { PENDING_ADD, SYNCED }

@Entity(
    tableName = "shares",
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
data class ShareEntity(
    val owner: String,
    val artworkId: String,
    val sharedAt: Long,
    val state: ShareState = ShareState.PENDING_ADD
)
