package com.kg.museumly.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per artwork, whatever lists it appears in. Which lists it is in,
 * and at what position, live in PlacementEntity.
 *
 * @PrimaryKey val id: String — a String because it's "met:436535".
 * Met object 436535 and Cleveland object 436535 are different artworks,
 * so an Int would collide once you add providers.
 *
 * sectionId filters favorites and shares. Feed loading can replace "featured"
 * with a real section. A library snapshot can set any section, including "featured".
 */
@Entity(
    tableName = "artworks",
    indices = [Index("sectionId"), Index("providerId")]
)
data class ArtworkEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val sectionId: String,          // Section.id, e.g. "asia"
    val title: String,
    val artist: String?,
    val year: String?,
    val yearStart: Int?,
    val imageUrl: String,
    val aspectRatio: Float?,
    val classification: String?,
    val department: String?
)
