package com.kg.museumly.domain

import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/** Every write is one atomic step. A failed write throws IOException and changes nothing. */
interface DeletionStoreInterface
{
    val records: Flow<List<DeletionRecord>>

    /** Saves DELETION_PENDING with this session's tokens. Replaces this user's older record. */
    suspend fun add(session: AuthSession, email: String?, photoUrl: String?)

    /**
     * The server says this account no longer exists.
     * Saves CLEANUP_PENDING(serverConfirmed = true), without tokens. A REMINDER of this user is replaced.
     * Does nothing for DELETION_PENDING or CLEANUP_PENDING: that deletion is already on its way.
     */
    suspend fun addAlreadyDeleted(session: AuthSession, email: String?, photoUrl: String?)

    /** Null when there are none, or when they can't be decrypted. */
    suspend fun credentials(userId: String) : DeletionCredentials?

    /** False when the stored refresh token is no longer the expected one. */
    suspend fun replaceCredentialsIf(
        userId: String,
        expectedRefreshToken: String,
        newCredentials: DeletionCredentials
    ) : Boolean

    suspend fun setRetryNotBefore(userId: String, time: Instant)

    /** DELETION_PENDING -> CLEANUP_PENDING. Drops the tokens in the same write. */
    suspend fun markCleanup(userId: String, serverConfirmed: Boolean)

    /** Any state -> REMINDER. Drops the tokens and photoUrl in the same write. */
    suspend fun markReminder(userId: String)

    suspend fun remove(userId: String)

    /** Removes this user's record only while it is a REMINDER. Checked inside the write. */
    suspend fun removeReminder(userId: String)
}
