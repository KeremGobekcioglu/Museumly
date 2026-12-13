package com.kg.museumly.data.remote.museum

import kotlinx.serialization.Serializable

@Serializable
data class ListPageDto(
    val items: List<ListItemDto>,
    val hasMore: Boolean,
)

@Serializable
data class ListItemDto(
    val position: Int,
    val artwork: ArtworkDto,
)

// No defaults: the server sends every field, null included, so a missing one fails decoding.
@Serializable
data class ArtworkDto(
    val source: String,
    val sourceId: String,
    val title: String,
    val artist: String?,
    val artistBio: String?,
    val objectDate: String?,
    val beginYear: Int?,
    val classification: String?,
    val department: String?,
    val medium: String?,
    val dimensions: String?,
    val creditLine: String?,
    val culture: String?,
    val period: String?,
    val imageSmallUrl: String,
    val imageUrl: String?,
    val imageWidth: Int?,
    val imageHeight: Int?,
    val description: String?,
    val didYouKnow: String?,
)
