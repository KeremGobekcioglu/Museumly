package com.kg.museumly.data

import android.util.Log
import androidx.room.withTransaction
import com.kg.museumly.data.local.GUEST_USER_ID
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.currentUserId
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.data.local.sync.PendingChange
import com.kg.museumly.data.remote.museumly.AccountChangedException
import com.kg.museumly.data.remote.museumly.ChangeKind
import com.kg.museumly.data.remote.museumly.ChangeOp
import com.kg.museumly.data.remote.museumly.ExpectedOwner
import com.kg.museumly.data.remote.museumly.LibraryApi
import com.kg.museumly.data.remote.museumly.LibraryChangeDto
import com.kg.museumly.data.remote.museumly.LibraryChangesRequest
import com.kg.museumly.data.remote.museumly.LibraryChangesResponse
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.GuestTransfer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class SyncResult { SUCCESS, RETRY, FAILURE }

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

    suspend fun sync(): SyncResult {
        // Capture once while holding Room's write lock. Responses belong to this
        // account even if another user signs in before the server replies.
        val owner = prepareOwner() ?: return SyncResult.SUCCESS
        val expectedOwner = ExpectedOwner(owner)
        repeat(MAX_PUSH_ROUNDS) {
            val batch = syncDao.pendingChanges(owner, LibraryChangesRequest.MAX_CHANGES)
            if (batch.isEmpty()) return SyncResult.SUCCESS

            val request = LibraryChangesRequest(batch.map { it.toDto() })
            val response = try {
                api.postChanges(expectedOwner, request)
            } catch (_: AccountChangedException) {
                return SyncResult.SUCCESS
            } catch (_: IOException) {
                return SyncResult.RETRY
            }

            if (response.code() != 200) return httpResult(response.code())
            val result = response.body() ?: return SyncResult.FAILURE
            acknowledge(owner, batch, result)
            // Read again so a newer tap left pending by the conditional writes goes next.
        }
        return if (syncDao.pendingChanges(owner, limit = 1).isEmpty()) SyncResult.SUCCESS else SyncResult.RETRY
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

    private fun httpResult(code: Int): SyncResult = when (code) {
        401 -> SyncResult.SUCCESS
        in 500..599 -> SyncResult.RETRY
        else -> {
            Log.e("FavoritesAndShares", "Push failed with HTTP $code")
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
