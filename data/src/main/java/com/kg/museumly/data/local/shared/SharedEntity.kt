package com.kg.museumly.data.local.shared

import androidx.room.Entity
import androidx.room.PrimaryKey

// One row per shared artwork; re-sharing overwrites sharedAt so it moves to the top.
@Entity(
    tableName = "shared"
)
data class SharedEntity(
    @PrimaryKey val artworkId: String,
    val sharedAt: Long
)
