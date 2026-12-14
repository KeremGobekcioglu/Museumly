package com.kg.museumly.domain.model

/** An artwork with its server position in one list. Positions are 1-based and can have gaps. */
data class PlacedArtwork(
    val position: Int,
    val artwork: Artwork,
)
