package com.kg.museumly.data

import android.util.Log
import androidx.room.withTransaction
import com.kg.museumly.data.local.ArtworkDao
import com.kg.museumly.data.local.ArtworkDetailMapper
import com.kg.museumly.data.local.ArtworkEntity
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.detail.ArtworkDetailDao
import com.kg.museumly.data.local.detail.ArtworkDetailEntity
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.placement.PlacementDao
import com.kg.museumly.data.local.placement.PlacementEntity
import com.kg.museumly.data.local.shared.SharedDao
import com.kg.museumly.data.local.shared.SharedEntity
import com.kg.museumly.data.remote.museum.ArtworkDto
import com.kg.museumly.data.remote.museum.ArtworkListApi
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.remote.museum.ListItemDto
import com.kg.museumly.data.remote.museum.ListPageDto
import com.kg.museumly.domain.ArtworkRepository
import com.kg.museumly.domain.LoadOutcome
import com.kg.museumly.domain.model.Artwork
import com.kg.museumly.domain.model.ArtworkDetail
import com.kg.museumly.domain.model.ArtworkWithDetail
import com.kg.museumly.domain.model.Era
import com.kg.museumly.domain.model.PlacedArtwork
import com.kg.museumly.domain.model.Section
import com.kg.museumly.domain.model.TimelineStop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One list of artworks and the key its placements are stored under:
 * "european" for the feed, "european@1600s" for an era. Built only here.
 */
private class ListScope(val section: Section, val era: Era?) {
    val listKey: String = if (era == null) section.id else section.id + "@" + era.id
}

@Singleton
class ArtworkRepositoryImpl @Inject constructor(
    private val database: MuseumDatabase,
    private val artworkDao: ArtworkDao,
    private val artworkDetailDao: ArtworkDetailDao,
    private val api: ArtworkListApi,
    private val seedSource: SeedSource,
    private val favoritesDao: FavoritesDao,
    private val placementDao: PlacementDao,
    private val sharedDao: SharedDao
) : ArtworkRepository {
    private companion object {
        const val MAX_PAGE_SIZE: Int = 50

        // How many works the timeline shows per era.
        const val TIMELINE_WORKS_PER_ERA: Int = 3
    }

    // One load at a time per list: each reads the list's edge, fetches, then
    // writes. Per list, so a slow timeline or era batch never holds up the feed.
    private val locks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()

    // Lists the server said are finished, at the end and at the start. Memory
    // only on purpose: the server appends works, and a stored flag would hide them.
    private val ended: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val atStart: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun artworks(section: Section, era: Era?): Flow<List<Artwork>> {
        val scope = ListScope(section, era)
        return artworkDao.observeByList(scope.listKey).map { rows: List<ArtworkEntity> ->
            rows.map(ArtworkMapper::toDomain)
        }
    }

    override fun feed(section: Section): Flow<List<PlacedArtwork>> {
        return artworkDao.observePlaced(ListScope(section, null).listKey).map { rows ->
            rows.map { PlacedArtwork(it.position, ArtworkMapper.toDomain(it.artwork)) }
        }
    }

    override suspend fun artworkWithDetail(id: String): ArtworkWithDetail? {
        val artwork: ArtworkEntity? = artworkDao.byId(id)
        val detail: ArtworkDetailEntity? = artworkDetailDao.getById(id)
        if (artwork != null && detail != null) {
            return ArtworkWithDetail(
                ArtworkMapper.toDomain(artwork),
                ArtworkDetailMapper.toDomain(detail)
            )
        }
        // Room doesn't have it: ask the server for this one work.
        val dto: ArtworkDto = try {
            api.artwork(id.substringBefore(':'), id.substringAfter(':'))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("REPO", "artwork $id failed: ${e.message}")
            return null
        }
        val fetched: ArtworkDetail = BackendArtworkMapper.toDetail(dto)
        // Without an artwork row there is no known section to store one under.
        if (artwork != null) {
            artworkDetailDao.insert(detailEntity(id, fetched))
        }
        val shown: Artwork =
            if (artwork != null) ArtworkMapper.toDomain(artwork) else BackendArtworkMapper.toDomain(dto)
        return ArtworkWithDetail(shown, fetched)
    }

    override suspend fun byId(id: String): Artwork? {
        val entity: ArtworkEntity = artworkDao.byId(id) ?: return null
        return ArtworkMapper.toDomain(entity)
    }

    override suspend fun loadMore(section: Section, size: Int, era: Era?, resumeAt: Int): LoadOutcome {
        val scope = ListScope(section, era)
        return lockFor(scope).withLock {
            if (scope.listKey in ended) {
                return@withLock LoadOutcome.Exhausted
            }
            val last: Int = placementDao.maxPosition(scope.listKey)
            if (last == 0 && resumeAt > 1) {
                return@withLock resume(scope, size, resumeAt)
            }
            guarded {
                val page: ListPageDto = fetch(scope, after = last, before = null, size = size)
                if (!page.hasMore) ended.add(scope.listKey)
                store(scope, page.items)
            }
        }
    }

    /**
     * Fills an empty list around a saved position: the page from it, then the
     * page before it. Both are written together so the screen sees one list.
     */
    private suspend fun resume(scope: ListScope, size: Int, position: Int): LoadOutcome {
        return guarded {
            val from: ListPageDto = fetch(scope, after = position - 1, before = null, size = size)
            if (!from.hasMore) ended.add(scope.listKey)
            // Past the end of the list: page back from the saved position instead.
            val first: Int = from.items.firstOrNull()?.position ?: position
            val earlier: List<ListItemDto> = try {
                val page: ListPageDto = fetch(scope, after = null, before = first, size = size)
                if (!page.hasMore) atStart.add(scope.listKey)
                page.items
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // With nothing to show this is the failure; otherwise loadBefore asks again.
                if (from.items.isEmpty()) throw e
                emptyList()
            }
            store(scope, earlier + from.items)
        }
    }

    override suspend fun loadBefore(section: Section, size: Int): LoadOutcome {
        val scope = ListScope(section, null)
        return lockFor(scope).withLock {
            val first: Int = placementDao.minPosition(scope.listKey)
            // Empty list (0) or already at position 1: nothing can come before.
            if (first <= 1 || scope.listKey in atStart) {
                return@withLock LoadOutcome.Exhausted
            }
            guarded {
                val page: ListPageDto = fetch(scope, after = null, before = first, size = size)
                if (!page.hasMore) atStart.add(scope.listKey)
                store(scope, page.items)
            }
        }
    }

    private fun lockFor(scope: ListScope): Mutex {
        return locks.computeIfAbsent(scope.listKey) { Mutex() }
    }

    private suspend fun fetch(scope: ListScope, after: Int?, before: Int?, size: Int): ListPageDto {
        val pageSize: Int = size.coerceIn(1, MAX_PAGE_SIZE)
        val era: Era? = scope.era
        if (era == null) {
            return api.list(scope.section.id, after, before, pageSize)
        }
        return api.eraList(scope.section.id, era.id, after, before, pageSize)
    }

    private suspend fun guarded(block: suspend () -> LoadOutcome): LoadOutcome {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("REPO", "load failed: ${e.message}")
            LoadOutcome.Failed(e.message ?: "Couldn't load artworks")
        }
    }

    /** Writes one page at the server's positions. The caller holds the list's lock. */
    private suspend fun store(scope: ListScope, items: List<ListItemDto>): LoadOutcome {
        if (items.isEmpty()) {
            return LoadOutcome.Exhausted
        }
        val entities: MutableList<ArtworkEntity> = ArrayList()
        val details: MutableList<ArtworkDetailEntity> = ArrayList()
        val placements: MutableList<PlacementEntity> = ArrayList()
        for (item in items) {
            val artwork: Artwork = BackendArtworkMapper.toDomain(item.artwork)
            entities.add(ArtworkMapper.toEntity(artwork, scope.section.id))
            details.add(detailEntity(artwork.id, BackendArtworkMapper.toDetail(item.artwork)))
            placements.add(PlacementEntity(artwork.id, item.position, scope.listKey))
        }
        // One transaction: placements need their artworks, and the screen is told once.
        database.withTransaction {
            artworkDao.insertAll(entities)
            if (scope.section != Section.FEATURED) {
                artworkDao.claimSection(entities.map { it.id }, scope.section.id)
            }
            artworkDetailDao.insertAll(details)
            placementDao.insertAll(placements)
        }
        return LoadOutcome.Loaded
    }

    private fun detailEntity(id: String, detail: ArtworkDetail): ArtworkDetailEntity {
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

    override suspend fun count(section: Section, era: Era?): Int {
        val scope = ListScope(section, era)
        return placementDao.count(scope.listKey)
    }

    override suspend fun isExhausted(section: Section, era: Era?): Boolean {
        return ListScope(section, era).listKey in ended
    }

    override fun getFavorites(section: Section?): Flow<List<Artwork>> {
        return favoritesDao.getFavorites(section?.id).map { rows: List<ArtworkEntity> ->
            val result : MutableList<Artwork> = ArrayList()
            for(row in rows)
            {
                result.add(ArtworkMapper.toDomain(row))
            }
            result
        }
    }

    override fun getFavoritesIds(): Flow<Set<String>> {
        return favoritesDao.observeFavoriteIds().map { it.toSet() }
    }

    override suspend fun setFavorite(id: String, isFavorite: Boolean) {
        /**
         * if isFavorite true, insert. else, remove.
         */
        if(isFavorite)
        {
            val favoriteArtwork = FavoriteEntity(id, System.currentTimeMillis())
            favoritesDao.insert(favoriteArtwork)
        }
        else
        {
            favoritesDao.remove(id)
        }
    }

    override suspend fun favoritesCount(): Int {
        return favoritesDao.count()
    }

    override fun getShared(section: Section?): Flow<List<Artwork>> {
        return sharedDao.getShared(section?.id).map { rows: List<ArtworkEntity> ->
            rows.map(ArtworkMapper::toDomain)
        }
    }

    override fun getSharedIds(): Flow<Set<String>> {
        return sharedDao.observeSharedIds().map { it.toSet() }
    }

    override suspend fun markShared(id: String) {
        sharedDao.insert(SharedEntity(id, System.currentTimeMillis()))
    }

    override suspend fun rememberAspectRatio(id: String, ratio: Float) {
        artworkDao.setAspectRatio(id, ratio)
    }


    override suspend fun getFavoriteById(id: String): Artwork? {
        val favorite = favoritesDao.byId(id) ?: return null
        val entity = artworkDao.byId(id) ?: return null
        return ArtworkMapper.toDomain(entity)
    }

    /**
     * The one section the timeline shows for each era.
     *
     * Each section here must contain the era in Era.erasFor(section).
     * Otherwise the timeline fills a list the era grid of that section
     * never shows.
     *
     * No else branch: a new Era does not compile until it gets a section.
     */
    private fun timelineSectionFor(era: Era): Section {
        return when (era) {
            Era.PREHISTORIC, Era.BC_3000, Era.BC_2000 -> Section.EGYPT_NEAR_EAST
            Era.BC_1000, Era.BC_500, Era.AD_0 -> Section.GREEK_ROMAN
            Era.AD_500 -> Section.AFRICA_OCEANIA_AMERICAS
            Era.AD_1000 -> Section.ASIA
            Era.AD_1200 -> Section.MEDIEVAL
            Era.Y1400 -> Section.EUROPEAN
            Era.Y1500 -> Section.ISLAMIC
            Era.Y1600 -> Section.EUROPEAN
            Era.Y1700 -> Section.ASIA
            Era.Y1800, Era.Y1900 -> Section.EUROPEAN
            Era.Y2000 -> Section.ASIA
        }
    }

    /**
     * The eras the timeline fills and shows: every era except the 2000s,
     * whose timeline list (asia@2000s) is empty on the server.
     */
    private fun timelineEras(): List<Era> {
        val result: MutableList<Era> = ArrayList()
        for (era in Era.entries) {
            if (era != Era.Y2000) {
                result.add(era)
            }
        }
        return result
    }

    /**
     * Fills every era's list up to TIMELINE_WORKS_PER_ERA works, era by era.
     *
     * An era that already holds enough works is skipped without a network
     * call. The rest go through loadMore, so the works land in the normal
     * era list ("european@1600s") and the era grid later continues from them.
     *
     * No lock here: loadMore locks the list itself, and Kotlin's Mutex is not
     * reentrant, so locking it here too would freeze forever.
     *
     * A failed era does not stop the others. Every failure reason is kept
     * and returned together at the end.
     */
    override suspend fun loadTimeline(): LoadOutcome {
        val failures: MutableList<String> = ArrayList()
        for (era in timelineEras()) {
            val section: Section = timelineSectionFor(era)
            val existing: Int = count(section, era)
            if (existing >= TIMELINE_WORKS_PER_ERA) {
                continue
            }
            val outcome: LoadOutcome = loadMore(section, TIMELINE_WORKS_PER_ERA, era)
            if (outcome is LoadOutcome.Failed) {
                failures.add(outcome.reason)
            }
        }
        if (failures.isNotEmpty()) {
            return LoadOutcome.Failed(failures.joinToString("; "))
        }
        return LoadOutcome.Loaded
    }

    /**
     * The first TIMELINE_WORKS_PER_ERA works of every era's list, eras in
     * timeline order, works in list order inside an era. An era with no
     * works adds nothing.
     *
     * One Flow per era, combined, so the timeline updates when any era's
     * list changes.
     */
    override fun timelineStops(): Flow<List<TimelineStop>> {
        val perEra: MutableList<Flow<List<TimelineStop>>> = ArrayList()
        for (era in timelineEras()) {
            val section: Section = timelineSectionFor(era)
            val stops: Flow<List<TimelineStop>> = artworks(section, era).map { artworks: List<Artwork> ->
                val result: MutableList<TimelineStop> = ArrayList()
                for (artwork in artworks) {
                    if (result.size >= TIMELINE_WORKS_PER_ERA) {
                        break
                    }
                    result.add(TimelineStop(artwork, section, era))
                }
                result
            }
            perEra.add(stops)
        }
        return combine(perEra) { lists: Array<List<TimelineStop>> ->
            val result: MutableList<TimelineStop> = ArrayList()
            for (list in lists) {
                result.addAll(list)
            }
            result
        }
    }

}