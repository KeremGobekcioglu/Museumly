package com.kg.museumly.data.local

import com.kg.museumly.data.local.detail.ArtworkDetailEntity
import com.kg.museumly.domain.model.ArtworkDetail

object ArtworkDetailMapper {
    fun toEntity(id: String, detail: ArtworkDetail): ArtworkDetailEntity {
        return ArtworkDetailEntity(
            id = id,
            medium = detail.medium,
            dimensions = detail.dimensions,
            creditLine = detail.creditLine,
            culture = detail.culture,
            period = detail.period,
            highResImageUrl = detail.highResImageUrl,
            artistBio = detail.artistBio,
            description = detail.description,
            didYouKnow = detail.didYouKnow,
        )
    }

    fun toDomain(entity: ArtworkDetailEntity): ArtworkDetail {
        return ArtworkDetail(
            medium = entity.medium,
            dimensions = entity.dimensions,
            creditLine = entity.creditLine,
            culture = entity.culture,
            period = entity.period,
            highResImageUrl = entity.highResImageUrl,
            artistBio = entity.artistBio,
            description = entity.description,
            didYouKnow = entity.didYouKnow,
        )
    }
}