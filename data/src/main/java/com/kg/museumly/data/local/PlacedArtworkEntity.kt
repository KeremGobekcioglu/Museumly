package com.kg.museumly.data.local

import androidx.room.Embedded

data class PlacedArtworkEntity(
    @Embedded val artwork: ArtworkEntity,
    val position: Int,
)
