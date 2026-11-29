package com.kg.museumly.presentation.testutil

import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.LoadOutcome
import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.ArtworkWithDetail
import com.kg.museumly.domain.model.Era
import com.kg.museumly.domain.model.Section
import com.kg.museumly.domain.model.TimelineStop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration.Companion.milliseconds

/**
 * Hand-written ArtworkRepository test double for ScrollViewModelTest. Holds
 * real, inspectable state (a backing StateFlow per section, a call log)
 * instead of stubbed expectations. loadMoreDelayMs/loadMoreThrows let a test
 * put a real suspension point in loadMore() — needed to observe
 * TailState.Loading, which only exists for the duration of a suspended call.
 *
 * loadMoreSections records the section of every loadMore() that started,
 * in call order — including ones later cancelled mid-delay.
 */
class FakeArtworkRepository : ArtworkRepository {

    private val artworksFlows: MutableMap<Section, MutableStateFlow<List<Artwork>>> = HashMap()
    // Keyed by Section?, null = all sections, matching getFavorites(null).
    private val favoritesFlows: MutableMap<Section?, MutableStateFlow<List<Artwork>>> = HashMap()
    private val favoriteIds: MutableStateFlow<Set<String>> = MutableStateFlow(emptySet())
    private val sharedFlows: MutableMap<Section?, MutableStateFlow<List<Artwork>>> = HashMap()
    val sharedIds: MutableStateFlow<Set<String>> = MutableStateFlow(emptySet())

    var countValue: Int = 0
    var loadMoreOutcome: LoadOutcome = LoadOutcome.Loaded
    var loadMoreDelayMs: Long = 0
    var loadMoreThrows: Throwable? = null

    val loadMoreSections: MutableList<Section> = ArrayList()

    val loadMoreCallCount: Int
        get() = loadMoreSections.size

    private fun flowFor(section: Section): MutableStateFlow<List<Artwork>> {
        return artworksFlows.getOrPut(section) { MutableStateFlow(emptyList()) }
    }

    fun setArtworks(items: List<Artwork>, section: Section = Section.EUROPEAN) {
        flowFor(section).value = items
    }

    private fun favoritesFlowFor(section: Section?): MutableStateFlow<List<Artwork>> {
        return favoritesFlows.getOrPut(section) { MutableStateFlow(emptyList()) }
    }

    fun setFavorites(items: List<Artwork>, section: Section? = null) {
        favoritesFlowFor(section).value = items
    }

    override fun artworks(section: Section, era: Era?): Flow<List<Artwork>> {
        return flowFor(section)
    }

    val artworkWithDetailIds: MutableList<String> = ArrayList()

    override suspend fun artworkWithDetail(id: String): ArtworkWithDetail? {
        artworkWithDetailIds.add(id)
        return null
    }

    override suspend fun byId(id: String): Artwork? {
        return null
    }

    override suspend fun loadMore(section: Section, size: Int, era: Era?): LoadOutcome {
        loadMoreSections.add(section)
        if (loadMoreDelayMs > 0) {
            delay(loadMoreDelayMs.milliseconds)
        }
        val throwable = loadMoreThrows
        if (throwable != null) {
            throw throwable
        }
        return loadMoreOutcome
    }

    override suspend fun count(section: Section, era: Era?): Int {
        return countValue
    }

    override fun getFavorites(section: Section?): Flow<List<Artwork>> {
        return favoritesFlowFor(section)
    }

    override fun getFavoritesIds(): Flow<Set<String>> {
        return favoriteIds
    }

    var setFavoriteDelayMs: Long = 0

    override suspend fun setFavorite(id: String, isFavorite: Boolean) {
        delay(setFavoriteDelayMs.milliseconds)
        if (isFavorite) {
            favoriteIds.value = favoriteIds.value + id
        } else {
            favoriteIds.value = favoriteIds.value - id
        }
    }

    override suspend fun rememberAspectRatio(id: String, ratio: Float) {
    }

    override suspend fun getFavoriteById(id: String): Artwork? {
        return null
    }

    override suspend fun favoritesCount(): Int {
        return 0
    }

    private fun sharedFlowFor(section: Section?): MutableStateFlow<List<Artwork>> {
        return sharedFlows.getOrPut(section) { MutableStateFlow(emptyList()) }
    }

    fun setShared(items: List<Artwork>, section: Section? = null) {
        sharedFlowFor(section).value = items
    }

    override fun getShared(section: Section?): Flow<List<Artwork>> {
        return sharedFlowFor(section)
    }

    override fun getSharedIds(): Flow<Set<String>> {
        return sharedIds
    }

    override suspend fun markShared(id: String) {
        sharedIds.value = sharedIds.value + id
    }

    private val timelineStopsFlow: MutableStateFlow<List<TimelineStop>> = MutableStateFlow(emptyList())

    var loadTimelineOutcome: LoadOutcome = LoadOutcome.Loaded
    var loadTimelineCallCount: Int = 0

    fun setTimelineStops(stops: List<TimelineStop>) {
        timelineStopsFlow.value = stops
    }

    override fun timelineStops(): Flow<List<TimelineStop>> {
        return timelineStopsFlow
    }

    override suspend fun loadTimeline(): LoadOutcome {
        loadTimelineCallCount += 1
        return loadTimelineOutcome
    }

    var exhaustedValue: Boolean = false

    override suspend fun isExhausted(section: Section, era: Era?): Boolean {
        return exhaustedValue
    }
}
