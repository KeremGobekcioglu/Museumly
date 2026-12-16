package com.kg.museumly.data.local.sync

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "library_sync")
data class SyncVersionEntity(
    @PrimaryKey val owner: String,
    val version: Long
)
