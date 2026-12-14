package com.kg.museumly.data.testutil

import com.kg.museumly.data.remote.museum.ArtworkDto
import com.kg.museumly.data.remote.museum.ArtworkListApi
import com.kg.museumly.data.remote.museum.ListItemDto
import com.kg.museumly.data.remote.museum.ListPageDto
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException

fun sampleDto(source: String = "met", sourceId: String = "1"): ArtworkDto {
    return ArtworkDto(
        source = source, sourceId = sourceId, title = "Sample $sourceId", artist = null,
        artistBio = null, objectDate = null, beginYear = null, classification = null,
        department = null, medium = null, dimensions = null, creditLine = null,
        culture = null, period = null, imageSmallUrl = "https://example.org/$sourceId.jpg",
        imageUrl = null, imageWidth = null, imageHeight = null, description = null,
        didYouKnow = null,
    )
}

/**
 * Behaves like the server: each list is a set of positions (gaps allowed),
 * paged with after / before. Keys are "asia" and "asia/1600s".
 */
class FakeArtworkListApi : ArtworkListApi {

    val lists: MutableMap<String, List<ListItemDto>> = HashMap()
    val requests: MutableList<String> = ArrayList()
    var failing: Boolean = false

    /** When set, list calls wait for it, so a test can hold a load in the middle. */
    var gate: CompletableDeferred<Unit>? = null

    /** Like gate, but for one list key. blocked completes when a call starts waiting. */
    val listGates: MutableMap<String, CompletableDeferred<Unit>> = HashMap()
    val blocked: CompletableDeferred<Unit> = CompletableDeferred()

    /** One work per position; its sourceId is "<prefix><position>". */
    fun put(listKey: String, positions: Iterable<Int>, prefix: String = "$listKey-") {
        lists[listKey] = positions.map { ListItemDto(it, sampleDto(sourceId = "$prefix$it")) }
    }

    private suspend fun page(listKey: String, after: Int?, before: Int?, size: Int): ListPageDto {
        requests.add("$listKey after=$after before=$before size=$size")
        gate?.await()
        listGates[listKey]?.let {
            blocked.complete(Unit)
            it.await()
        }
        if (failing) throw IOException("offline")
        val all: List<ListItemDto> = lists[listKey].orEmpty()
        if (before != null) {
            val earlier = all.filter { it.position < before }
            return ListPageDto(earlier.takeLast(size), hasMore = earlier.size > size)
        }
        val later = all.filter { it.position > (after ?: 0) }
        return ListPageDto(later.take(size), hasMore = later.size > size)
    }

    override suspend fun list(listId: String, after: Int?, before: Int?, size: Int): ListPageDto {
        return page(listId, after, before, size)
    }

    override suspend fun eraList(listId: String, eraId: String, after: Int?, before: Int?, size: Int): ListPageDto {
        return page("$listId/$eraId", after, before, size)
    }

    override suspend fun artwork(source: String, sourceId: String): ArtworkDto {
        requests.add("artwork $source/$sourceId")
        if (failing) throw IOException("offline")
        return sampleDto(source, sourceId)
    }
}
