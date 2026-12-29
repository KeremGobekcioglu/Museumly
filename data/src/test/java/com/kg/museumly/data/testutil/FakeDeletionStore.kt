package com.kg.museumly.data.testutil

import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

enum class StoreWrite { ADD, ALREADY_DELETED, REPLACE_CREDENTIALS, RETRY_TIME, CLEANUP, REMINDER, REMOVE, REMOVE_REMINDER }

fun credentialsOf(session: AuthSession): DeletionCredentials {
    return DeletionCredentials(session.accessToken, session.refreshToken, session.refreshExpiresAt)
}

/** The same store, but its records can't be read. */
class UnreadableDeletionStore(store: FakeDeletionStore) : DeletionStoreInterface by store {
    override val records: Flow<List<DeletionRecord>> = flow { throw IOException("unreadable") }
}

/** Follows the interface's comments. Successful writes go to the shared event list. */
class FakeDeletionStore(private val events: MutableList<String>) : DeletionStoreInterface {
    override val records: MutableStateFlow<List<DeletionRecord>> = MutableStateFlow(emptyList())
    val savedCredentials: MutableMap<String, DeletionCredentials> = ConcurrentHashMap()

    /** Return true to make that write fail like a full disk would. */
    @Volatile
    var failWhen: (write: StoreWrite, userId: String) -> Boolean = { _, _ -> false }

    /** Runs right after a record is saved, before add returns. */
    @Volatile
    var afterAdd: () -> Unit = {}

    fun record(userId: String): DeletionRecord? {
        return records.value.find { it.userId == userId }
    }

    /** Sets up a record from an earlier launch. Not an event. */
    fun seed(
        session: AuthSession,
        state: DeletionState = DeletionState.DELETION_PENDING,
        serverConfirmed: Boolean = false,
        credentials: DeletionCredentials? = credentialsOf(session),
    ) {
        put(
            DeletionRecord(
                userId = session.userId,
                googleSub = session.googleSub,
                email = "${session.userId}@example.com",
                photoUrl = photoOf(session.userId),
                state = state,
                serverConfirmed = serverConfirmed,
            )
        )
        if (credentials != null && state == DeletionState.DELETION_PENDING) {
            savedCredentials[session.userId] = credentials
        }
    }

    override suspend fun add(session: AuthSession, email: String?, photoUrl: String?) {
        failIfAsked(StoreWrite.ADD, session.userId)
        put(DeletionRecord(session.userId, session.googleSub, email, photoUrl, DeletionState.DELETION_PENDING))
        savedCredentials[session.userId] = credentialsOf(session)
        events.add("record saved ${session.userId}")
        afterAdd()
    }

    override suspend fun addAlreadyDeleted(session: AuthSession, email: String?, photoUrl: String?) {
        failIfAsked(StoreWrite.ALREADY_DELETED, session.userId)
        val existing: DeletionRecord? = record(session.userId)
        if (existing != null && existing.state != DeletionState.REMINDER) {
            return
        }
        put(
            DeletionRecord(
                userId = session.userId,
                googleSub = session.googleSub,
                email = email,
                photoUrl = photoUrl,
                state = DeletionState.CLEANUP_PENDING,
                serverConfirmed = true,
            )
        )
        events.add("already deleted saved ${session.userId}")
    }

    override suspend fun credentials(userId: String): DeletionCredentials? {
        return savedCredentials[userId]
    }

    override suspend fun replaceCredentialsIf(
        userId: String,
        expectedRefreshToken: String,
        newCredentials: DeletionCredentials,
    ): Boolean {
        failIfAsked(StoreWrite.REPLACE_CREDENTIALS, userId)
        if (savedCredentials[userId]?.refreshToken != expectedRefreshToken) {
            return false
        }
        savedCredentials[userId] = newCredentials
        events.add("new tokens saved $userId")
        return true
    }

    override suspend fun setRetryNotBefore(userId: String, time: Instant) {
        failIfAsked(StoreWrite.RETRY_TIME, userId)
        change(userId) { it.copy(retryNotBefore = time) }
    }

    override suspend fun markCleanup(userId: String, serverConfirmed: Boolean) {
        failIfAsked(StoreWrite.CLEANUP, userId)
        change(userId) { it.copy(state = DeletionState.CLEANUP_PENDING, serverConfirmed = serverConfirmed) }
        savedCredentials.remove(userId)
        events.add("cleanup saved $userId confirmed=$serverConfirmed")
    }

    override suspend fun markReminder(userId: String) {
        failIfAsked(StoreWrite.REMINDER, userId)
        change(userId) { it.copy(state = DeletionState.REMINDER, photoUrl = null) }
        savedCredentials.remove(userId)
        events.add("reminder saved $userId")
    }

    override suspend fun remove(userId: String) {
        failIfAsked(StoreWrite.REMOVE, userId)
        records.update { current: List<DeletionRecord> -> current.filter { it.userId != userId } }
        savedCredentials.remove(userId)
        events.add("record removed $userId")
    }

    override suspend fun removeReminder(userId: String) {
        failIfAsked(StoreWrite.REMOVE_REMINDER, userId)
        val before: List<DeletionRecord> = records.getAndUpdate { current: List<DeletionRecord> ->
            current.filter { it.userId != userId || it.state != DeletionState.REMINDER }
        }
        if (before.any { it.userId == userId && it.state == DeletionState.REMINDER }) {
            events.add("reminder removed $userId")
        }
    }

    private fun put(record: DeletionRecord) {
        records.update { current: List<DeletionRecord> ->
            current.filter { it.userId != record.userId } + record
        }
    }

    private fun change(userId: String, edit: (DeletionRecord) -> DeletionRecord) {
        records.update { current: List<DeletionRecord> ->
            current.map { if (it.userId == userId) edit(it) else it }
        }
    }

    private fun failIfAsked(write: StoreWrite, userId: String) {
        if (failWhen(write, userId)) {
            throw IOException("disk full")
        }
    }
}
