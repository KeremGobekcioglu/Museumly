package com.kg.museumly.data

import androidx.room.withTransaction
import com.kg.museumly.data.local.GUEST_USER_ID
import com.kg.museumly.data.local.MuseumDatabase
import com.kg.museumly.data.local.currentUserId
import com.kg.museumly.data.local.favorites.FavoriteEntity
import com.kg.museumly.data.local.favorites.FavoritesDao
import com.kg.museumly.data.local.shares.ShareEntity
import com.kg.museumly.data.local.shares.SharesDao
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.GuestTransfer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FavoritesAndSharesSyncer @Inject constructor(
    private val database: MuseumDatabase,
    private val favoritesDao: FavoritesDao,
    private val sharesDao: SharesDao,
    tokenStore: AuthTokenStoreInterface
) : GuestTransfer {
    private val currentUserId = tokenStore.currentUserId()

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

        database.withTransaction {
            // The account may have changed while this transfer waited for Room.
            if (currentUserId.first() != userId) return@withTransaction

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
        }
    }
}
