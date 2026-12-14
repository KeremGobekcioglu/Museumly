package com.kg.museumly.domain

import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.ArtworkWithDetail
import com.kg.museumly.domain.model.Era
import com.kg.museumly.domain.model.PlacedArtwork
import com.kg.museumly.domain.model.Section
import com.kg.museumly.domain.model.TimelineStop
import kotlinx.coroutines.flow.Flow

interface ArtworkRepository {

    /**
     * artworks should be served section by section.
     * era == null is the feed; an era is its own list with its own order.
     */
    fun artworks(section: Section, era: Era? = null): Flow<List<Artwork>>
    suspend fun artworkWithDetail(id: String): ArtworkWithDetail?
    suspend fun byId( id: String) : Artwork?

    /** The section's feed with each work's server position. */
    fun feed(section: Section): Flow<List<PlacedArtwork>>

    /**
     * Appends the next page after the last held work, into the section's feed
     * or its era list. On an empty list, resumeAt > 1 starts at that position
     * and also loads the page before it.
     */
    suspend fun loadMore(section: Section, size: Int = 20, era: Era? = null, resumeAt: Int = 0) : LoadOutcome

    /** Prepends the page before the first held work of the feed. Exhausted at the top. */
    suspend fun loadBefore(section: Section, size: Int = 20) : LoadOutcome

    /**
     * now count tracks section by section, and era by era.
     */
    suspend fun count(section: Section, era: Era? = null): Int

    /**
     * name implies.
     */
    fun getFavorites(section: Section?) : Flow<List<Artwork>>

    fun getFavoritesIds() : Flow<Set<String>>

    suspend fun setFavorite(id: String, isFavorite: Boolean)

    suspend fun getFavoriteById(id: String) : Artwork?

    suspend fun favoritesCount() : Int

    /** Artworks the user tapped Share on, most recently shared first. */
    fun getShared(section: Section?) : Flow<List<Artwork>>

    fun getSharedIds() : Flow<Set<String>>

    suspend fun markShared(id: String)

    suspend fun rememberAspectRatio(id: String, ratio: Float)

    /** The works the timeline slides through, oldest first. Empty until loaded once. */
    fun timelineStops(): Flow<List<TimelineStop>>

    /** Fetches the timeline's works once. Does nothing if they are already stored. */
    suspend fun loadTimeline(): LoadOutcome

    /**
     * True once the server said nothing follows this list. Kept in memory only:
     * after a restart it is false until one request finds the end again.
     */
    suspend fun isExhausted(section: Section, era: Era? = null): Boolean
}
