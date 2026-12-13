package com.kg.museumly.data.remote.museum

import com.kg.museumly.data.remote.cleveland.ClevelandTextCleaner
import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.ArtworkDetail

/** Backend artwork → domain, for both museums. Never rejects: the server filtered already. */
object BackendArtworkMapper {

    fun toDomain(dto: ArtworkDto): Artwork {
        return Artwork(
            // Favorites are stored by this id, so the shape must not change.
            id = dto.source + ":" + dto.sourceId,
            title = dto.title,
            artist = dto.artist,
            year = dto.objectDate,
            imageUrl = dto.imageSmallUrl,
            aspectRatio = aspectRatio(dto.imageWidth, dto.imageHeight),
            yearStart = dto.beginYear,
            classification = dto.classification,
            department = dto.department,
        )
    }

    fun toDetail(dto: ArtworkDto): ArtworkDetail {
        var description: String? = dto.description
        var didYouKnow: String? = dto.didYouKnow
        // The server sends Cleveland's wall text raw.
        if (dto.source == "cleveland") {
            description = ClevelandTextCleaner.wallText(description)
            didYouKnow = ClevelandTextCleaner.wallText(didYouKnow)
        }
        return ArtworkDetail(
            medium = dto.medium,
            dimensions = dto.dimensions,
            creditLine = dto.creditLine,
            culture = dto.culture,
            period = dto.period,
            highResImageUrl = dto.imageUrl,
            artistBio = dto.artistBio,
            description = description,
            didYouKnow = didYouKnow,
        )
    }

    private fun aspectRatio(width: Int?, height: Int?): Float? {
        if (width == null || height == null) return null
        return width.toFloat() / height
    }
}
