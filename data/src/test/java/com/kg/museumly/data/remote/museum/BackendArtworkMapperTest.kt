package com.kg.museumly.data.remote.museum

import com.kg.museumly.data.remote.cleveland.ClevelandTextCleaner
import com.kg.museumly.data.testutil.sampleDto
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackendArtworkMapperTest {

    private val raw = "Zhang holds <em>loom stone</em> &amp; a slab."

    @Test
    fun `the id is source and sourceId`() {
        assertEquals("cleveland:74228", BackendArtworkMapper.toDomain(sampleDto("cleveland", "74228")).id)
        assertEquals("met:436105", BackendArtworkMapper.toDomain(sampleDto("met", "436105")).id)
    }

    @Test
    fun `wall text is cleaned for cleveland only`() {
        val cleveland = BackendArtworkMapper.toDetail(
            sampleDto("cleveland").copy(description = raw, didYouKnow = raw)
        )
        val met = BackendArtworkMapper.toDetail(
            sampleDto("met").copy(description = raw, didYouKnow = raw)
        )

        assertEquals(ClevelandTextCleaner.wallText(raw), cleveland.description)
        assertEquals(ClevelandTextCleaner.wallText(raw), cleveland.didYouKnow)
        assertEquals(raw, met.description)
        assertEquals(raw, met.didYouKnow)
    }

    @Test
    fun `null fields stay null`() {
        val artwork = BackendArtworkMapper.toDomain(sampleDto().copy(imageWidth = 10))
        val detail = BackendArtworkMapper.toDetail(sampleDto("cleveland"))

        assertNull(artwork.artist)
        assertNull(artwork.aspectRatio)
        assertNull(detail.description)
        assertNull(detail.highResImageUrl)
    }

    @Test
    fun `aspect ratio comes from both sides`() {
        val dto = sampleDto().copy(imageWidth = 300, imageHeight = 200)
        assertEquals(1.5f, BackendArtworkMapper.toDomain(dto).aspectRatio)
    }

    @Test(expected = SerializationException::class)
    fun `a missing field breaks decoding instead of passing as null`() {
        Json.decodeFromString<ArtworkDto>(
            """{"source":"met","sourceId":"1","title":"t","imageSmallUrl":"u"}"""
        )
    }
}
