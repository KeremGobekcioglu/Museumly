package com.kg.museumly.data.sync

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.room.withTransaction
import com.kg.museumly.data.local.ArtworkDetailMapper
import com.kg.museumly.data.local.ArtworkEntity
import com.kg.museumly.data.local.ArtworkMapper
import com.kg.museumly.data.local.GUEST_USER_ID
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.currentUserId
import com.kg.museumly.data.local.detail.ArtworkDetailEntity
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoriteState
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.ShareState
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.sync.PendingChange
import com.kg.museumly.data.local.sync.SyncVersionEntity
import com.kg.museumly.data.remote.museum.BackendArtworkMapper
import com.kg.museumly.data.remote.museumly.AccountChangedException
import com.kg.museumly.data.remote.museumly.ChangeKind
import com.kg.museumly.data.remote.museumly.ChangeOp
import com.kg.museumly.data.remote.museumly.ExpectedOwner
import com.kg.museumly.data.remote.museumly.LibraryApi
import com.kg.museumly.data.remote.museumly.LibraryChangeDto
import com.kg.museumly.data.remote.museumly.LibraryChangesRequest
import com.kg.museumly.data.remote.museumly.LibraryChangesResponse
import com.kg.museumly.data.remote.museumly.LibraryDto
import com.kg.museumly.data.remote.museumly.LibraryEntryDto
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.GuestTransfer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.collections.iterator

enum class SyncResult { SUCCESS, RETRY, FAILURE }

private const val TAG = "FavoritesAndShares"

// Each accepted batch bumps the server version, even if local acknowledgements never match.
private const val MAX_PUSH_ROUNDS = 10

@Singleton
class FavoritesAndSharesSyncer @Inject constructor(
    private val database: MuseumDatabase,
    private val favoritesDao: FavoritesDao,
    private val sharesDao: SharesDao,
    tokenStore: AuthTokenStoreInterface,
    private val api: LibraryApi
) : GuestTransfer {
    private val currentUserId = tokenStore.currentUserId()
    private val syncDao = database.favoritesAndSharesDao()

    /** A full account sync can invalidate observed lists. Keep it out of scroll callbacks. */
    suspend fun sync(): SyncResult {
        // Capture once while holding Room's write lock. Responses belong to this
        // account even if another user signs in before the server replies.
        val owner = prepareOwner() ?: return SyncResult.SUCCESS
        return try {
            pushAndPull(owner)
        } catch (_: AccountChangedException) {
            SyncResult.SUCCESS
        } catch (_: IOException) {
            SyncResult.RETRY
        } catch (_: SerializationException) {
            Log.e(TAG, "Malformed library response")
            SyncResult.FAILURE
        }
    }

    private suspend fun pushAndPull(owner: String): SyncResult {
        val expectedOwner = ExpectedOwner(owner)
        repeat(MAX_PUSH_ROUNDS) {
            val batch = syncDao.pendingChanges(owner, LibraryChangesRequest.MAX_CHANGES)
            if (batch.isEmpty()) return pull(owner)

            val request = LibraryChangesRequest(batch.map { it.toDto() })
            val response = api.postChanges(expectedOwner, request)
            if (response.code() != 200) return httpResult("Push", response.code())
            val result = response.body() ?: return SyncResult.FAILURE
            acknowledge(owner, batch, result)
            // Read again so a newer tap left pending by the conditional writes goes next.
        }
        return if (syncDao.pendingChanges(owner, limit = 1).isEmpty()) pull(owner) else SyncResult.RETRY
    }

    private fun PendingChange.toDto() = LibraryChangeDto(
        kind = if (isShare) ChangeKind.SHARE else ChangeKind.FAVORITE,
        op = if (isRemoval) ChangeOp.REMOVE else ChangeOp.ADD,
        source = artworkId.substringBefore(':'),
        sourceId = artworkId.substringAfter(':')
    )

    private suspend fun acknowledge(owner: String, batch: List<PendingChange>, result: LibraryChangesResponse) {
        val rejected = result.rejected.map { it.index }.toSet()
        database.withTransaction {
            batch.forEachIndexed { index, change ->
                val id = change.artworkId
                when {
                    index in rejected -> {
                        if (change.isShare) sharesDao.deleteRejected(owner, id)
                        else favoritesDao.remove(owner, id)
                    }
                    change.isShare -> sharesDao.confirmAdd(owner, id, change.atMillis)
                    change.isRemoval -> favoritesDao.confirmRemoval(owner, id, change.atMillis)
                    else -> favoritesDao.confirmAdd(owner, id, change.atMillis)
                }
            }
            syncDao.advanceVersion(owner, result.version)
        }
    }

    private suspend fun pull(owner: String): SyncResult {
        val etag = syncDao.version(owner)?.let { "\"$it\"" }
        val response = api.getLibrary(ExpectedOwner(owner), etag)
        return when (response.code()) {
            200 -> reconcile(owner, response.body() ?: return SyncResult.FAILURE)
            304 -> {
                Log.d(TAG, "GET /me/library -> 304 Not Modified")
                SyncResult.SUCCESS
            }
            else -> httpResult("Pull", response.code())
        }
    }

    private data class SnapshotEntry(
        val artwork: ArtworkEntity,
        val detail: ArtworkDetailEntity,
        val at: Long
    )

    // Reject the whole snapshot if an entry is invalid. Dropping one would imply a deletion.
    private fun mapEntries(entries: List<LibraryEntryDto>): Map<String, SnapshotEntry>? {
        val mapped = mutableMapOf<String, SnapshotEntry>()
        for (entry in entries) {
            val dto = entry.artwork
            if (dto.source.isBlank() || dto.sourceId.isBlank() || entry.sectionId.isBlank()) return null
            val work = BackendArtworkMapper.toDomain(dto)
            if (work.id in mapped) return null
            val at = try {
                Instant.parse(entry.at).toEpochMilli()
            } catch (_: DateTimeParseException) {
                return null
            } catch (_: ArithmeticException) {
                // An ISO instant may be outside the range of epoch milliseconds.
                return null
            }
            mapped[work.id] = SnapshotEntry(
                ArtworkMapper.toEntity(work, entry.sectionId),
                ArtworkDetailMapper.toEntity(work.id, BackendArtworkMapper.toDetail(dto)),
                at
            )
        }
        return mapped
    }

    private suspend fun reconcile(owner: String, snapshot: LibraryDto): SyncResult {
        if (snapshot.version < 0) return SyncResult.FAILURE
        val favorites = mapEntries(snapshot.favorites) ?: return SyncResult.FAILURE
        val shares = mapEntries(snapshot.shares) ?: return SyncResult.FAILURE

        // Metadata is shared, but each list keeps its own timestamp.
        val entries = (favorites + shares).values
        val artworks = entries.map { it.artwork }
        val details = entries.map { it.detail }
        val artworkDao = database.artworkDao()
        try {
            database.withTransaction {
                artworkDao.insertAll(artworks)
                database.artworkDetailDao().insertAll(details)
                for (artwork in artworks) artworkDao.setServerSection(artwork.id, artwork.sectionId)

                // Read after GET under the write lock so taps during the download win.
                val localFavorites = favoritesDao.rowsForOwner(owner).associateBy { it.artworkId }
                val localShares = sharesDao.rowsForOwner(owner).associateBy { it.artworkId }
                for ((id, entry) in favorites) {
                    val local = localFavorites[id]
                    if (local == null || local.state == FavoriteState.SYNCED) {
                        favoritesDao.upsert(FavoriteEntity(owner, id, entry.at, FavoriteState.SYNCED))
                    }
                }
                for ((id, entry) in shares) {
                    val local = localShares[id]
                    if (local == null || local.state == ShareState.SYNCED) {
                        sharesDao.upsert(ShareEntity(owner, id, entry.at, ShareState.SYNCED))
                    }
                }
                for (id in localFavorites.keys - favorites.keys) favoritesDao.deleteSynced(owner, id)
                for (id in localShares.keys - shares.keys) sharesDao.deleteSynced(owner, id)
                syncDao.saveVersion(SyncVersionEntity(owner, snapshot.version))
            }
        } catch (e: SQLiteException) {
            Log.e(TAG, "Could not save library snapshot", e)
            return SyncResult.FAILURE
        }
        return SyncResult.SUCCESS
    }

    private fun httpResult(operation: String, code: Int): SyncResult = when (code) {
        401 -> SyncResult.SUCCESS
        in 500..599 -> SyncResult.RETRY
        else -> {
            Log.e(TAG, "$operation failed with HTTP $code")
            SyncResult.FAILURE
        }
    }

    override suspend fun observeSignIns() {
        currentUserId.collectLatest { owner -> transferGuestRows(owner) }
    }

    /**
     * Every sign-in transfers guest rows, so a guest row still present at hand-over
     * was written after the last sign-out. The account's previous action happened
     * before that sign-out. The guest add therefore always wins in real time.
     *
     * A device clock change can make the guest add appear older than an account's
     * PENDING_REMOVE. Comparing timestamps to choose the action would then restore
     * the wrong state. Keep the maximum timestamp only for ordering.
     */
    suspend fun transferGuestRows(userId: String) {
        if (userId == GUEST_USER_ID) return

        prepareOwner(expected = userId)
    }

    private suspend fun prepareOwner(expected: String? = null): String? {
        return database.withTransaction {
            val userId = currentUserId.first()
            if (userId == GUEST_USER_ID) return@withTransaction null
            // A sign-in observer or tap may have waited for Room while the account changed.
            if (expected != null && userId != expected) return@withTransaction null

            // Guest rows already reference existing artworks through Room's foreign keys.
            // Only the later time survives a merge. The guest's add always wins.
            for (guest in favoritesDao.guestRows()) {
                val existing = favoritesDao.row(userId, guest.artworkId)
                val at = maxOf(guest.favoritedAt, existing?.favoritedAt ?: guest.favoritedAt)
                favoritesDao.upsert(FavoriteEntity(userId, guest.artworkId, at))
            }
            for (guest in sharesDao.guestRows()) {
                val existing = sharesDao.row(userId, guest.artworkId)
                val at = maxOf(guest.sharedAt, existing?.sharedAt ?: guest.sharedAt)
                sharesDao.upsert(ShareEntity(userId, guest.artworkId, at))
            }
            favoritesDao.deleteGuestRows()
            sharesDao.deleteGuestRows()
            userId
        }
    }
}
