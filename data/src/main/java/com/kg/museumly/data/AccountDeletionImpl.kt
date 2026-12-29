package com.kg.museumly.data

import android.util.Log
import com.kg.museumly.data.remote.museumly.DeletionApi
import com.kg.museumly.data.remote.museumly.RefreshApi
import com.kg.museumly.data.remote.museumly.SessionRefresher
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.NetworkMonitor
import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import android.database.SQLException
import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.data.remote.museumly.RefreshRequest
import com.kg.museumly.data.remote.museumly.RefreshResponse
import com.kg.museumly.data.remote.museumly.readProblemCode
import com.kg.museumly.data.sync.LibrarySyncExecution
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import retrofit2.Response
import java.io.InterruptedIOException
import java.time.DateTimeException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.milliseconds
import com.kg.museumly.domain.model.DeletionState
private const val TAG: String = "AccountDeletion"
// Waits after the first and the second timeout.
private val QUICK_REPEAT_WAITS_MS: List<Long> = listOf(1_000L, 2_000L)

/** What an answer to DELETE /me means for us. */
private enum class DeleteAnswer { DELETED, UNAUTHORIZED, TIMEOUT, OTHER }

/**
 * Deletes an account on the server, then its data on this phone.
 * Each step is saved to disk first, so a killed app can continue later.
 *
 * ```
 * user confirms
 *   -> save the row and its tokens (DELETION_PENDING)
 *   -> close the session
 *   -> send DELETE /me (timeout: again after 1 s and 2 s)
 *        deleted (204, USER_NOT_FOUND) -> CLEANUP_PENDING -> clean the phone -> remove the row
 *        token expired                 -> refresh, send once more
 *            refresh refused           -> CLEANUP_PENDING -> clean the phone -> keep a REMINDER
 *        no clear answer (5xx, offline)-> row stays, one new attempt at the next app launch
 * ```
 *
 * The row has its own copy of the tokens: the session is already closed when DELETE is sent,
 * and another user may have signed in by then.
 */
@Singleton
class AccountDeletionImpl @Inject constructor(
    private val deletionStore: DeletionStoreInterface,
    private val tokenStore: AuthTokenStoreInterface,
    private val profileStore: ProfileStoreInterface,
    private val refresher: SessionRefresher,
    private val refreshApi: RefreshApi,
    private val deletionApi: DeletionApi,
    private val cleaner: LocalAccountDataCleaner,
    private val networkMonitor: NetworkMonitor,
    private val json: Json,
    private val clock: java.time.Clock,
    private val librarySync: LibrarySyncExecution,
) : AccountDeletion {

    // Three locks, always asked for in this order, so two of them can never wait for each other:
    // 1. this one: only one request, retry, cleanup or login works at a time.
    //    A Mutex can't be taken twice: a function that holds it must not call another one that takes it.
    // 2. the sync lock in LibrarySyncExecution: no sync writes while we clean.
    // 3. the gate in SessionRefresher: no token refresh while we close the session.
    private val lock: Mutex = Mutex()

    override val notices: Flow<List<DeletionRecord>> = deletionStore.records
        .map { records: List<DeletionRecord> ->
            return@map withoutFinalAnswer(records)
        }
        .catch { e: Throwable ->
            // Profile must open without the cards too. Anything but a failed read is a bug: don't hide it.
            if (e !is IOException) {
                throw e
            }
            Log.w(TAG, "Notices not readable: ${e.javaClass.simpleName}")
            emit(emptyList())
        }

    /**
     * CLEANUP_PENDING is left out: only the phone has work to do there.
     * One that the server never confirmed becomes a REMINDER after that, and then it is shown.
     */
    private fun withoutFinalAnswer(records: List<DeletionRecord>): List<DeletionRecord> {
        val open: MutableList<DeletionRecord> = mutableListOf()
        for (record: DeletionRecord in records) {
            if (record.state != DeletionState.CLEANUP_PENDING) {
                open.add(record)
            }
        }
        return open
    }

    // Without the lock: a tap on Dismiss must not wait for a running DELETE.
    // The store itself checks that it is still a reminder.
    override suspend fun dismissReminder(userId: String) {
        try {
            deletionStore.removeReminder(userId)
        } catch (e: IOException) {
            // The card simply stays, so the user can tap again.
            Log.w(TAG, "Reminder not removed: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun guardLogin(
        login: suspend () -> AuthSession?,
        open: suspend (AuthSession) -> Boolean,
    ): LoginResult {
        // Also around the server call: a DELETE between the server's answer and the save
        // would open a session for an account that is already gone.
        return lock.withLock {
            // Nothing was changed before this line. When login throws, withLock still gives the lock back.
            val session: AuthSession = login() ?: return@withLock LoginResult.FAILED
            // Compared before it is opened: guest rows move into the account as soon as the session is saved.
            val problem: LoginResult? = findProblem(session)
            if (problem != null) {
                return@withLock problem
            }
            if (open(session)) {
                return@withLock LoginResult.SIGNED_IN
            }
            return@withLock LoginResult.FAILED
        }
    }

    /**
     * Compares a login with the records of the same Google account and finishes what can be finished.
     * Null means nothing is in the way. Call only while holding [lock].
     */
    private suspend fun findProblem(session: AuthSession): LoginResult? {
        // Each step reads the records again, because the step before it changes them.
        // Unreadable is not the same as empty: this account may be one that is being deleted.
        val before: List<DeletionRecord> = readRecordsOrNull() ?: return LoginResult.FAILED
        markReplacedAccounts(before, session)

        val marked: List<DeletionRecord> = readRecordsOrNull() ?: return LoginResult.FAILED
        val accountIsGone: Boolean = cleanAccountsOf(marked, session)
        if (accountIsGone) {
            // The server deleted this very account, so its login answer is out of date.
            // The record can be gone by now, that's why this is not decided by the last read below.
            return LoginResult.FAILED
        }

        val left: List<DeletionRecord> = readRecordsOrNull() ?: return LoginResult.FAILED
        for (record: DeletionRecord in left) {
            if (record.userId == session.userId) {
                return when (record.state) {
                    DeletionState.REMINDER -> LoginResult.ASK_TO_FINISH
                    DeletionState.DELETION_PENDING -> LoginResult.STILL_DELETING
                    // The cleaning failed just now. Opening the account would mix new data with the old.
                    DeletionState.CLEANUP_PENDING -> LoginResult.FAILED
                }
            }
        }
        return null
    }

    /**
     * The server keeps one account per Google account. A new user id for the same Google account
     * therefore proves that the old account is gone, whatever its record says.
     */
    private suspend fun markReplacedAccounts(records: List<DeletionRecord>, session: AuthSession) {
        for (record: DeletionRecord in records) {
            if (record.googleSub == session.googleSub && record.userId != session.userId) {
                try {
                    deletionStore.markCleanup(record.userId, serverConfirmed = true)
                } catch (e: IOException) {
                    // The old record stays for the next visit. It must not block the new account.
                    Log.w(TAG, "Replaced account not marked: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Cleans what is ready to be cleaned for this Google account. Other Google accounts are not touched.
     * True when the server already confirmed that the account of this very login is deleted.
     */
    private suspend fun cleanAccountsOf(records: List<DeletionRecord>, session: AuthSession): Boolean {
        var accountIsGone = false
        for (record: DeletionRecord in records) {
            if (record.googleSub == session.googleSub && record.state == DeletionState.CLEANUP_PENDING) {
                if (record.userId == session.userId && record.serverConfirmed) {
                    accountIsGone = true
                }
                // A failure only leaves the record there: the caller reads them again.
                finishCleanup(record)
            }
        }
        return accountIsGone
    }

    // Like request, but there is no session to close: this login was never opened.
    // Whoever is signed in right now, Bora or a guest, must not notice anything.
    override suspend fun requestWith(session: AuthSession): DeletionResult {
        if (!networkMonitor.isOnline.value) {
            return DeletionResult.OFFLINE
        }
        // The user confirmed, so leaving the screen must not stop this.
        return withContext(NonCancellable) {
            lock.withLock {
                // Saved first, so a killed app still knows about it. Not saved means nothing is sent.
                if (!saveLoginToRecord(session)) {
                    return@withLock DeletionResult.NOT_SAVED
                }
                return@withLock attempt(session.userId, quickRepeats = true)
            }
        }
    }

    /** Replaces the reminder with a new record that has this login's tokens. False when that failed. */
    private suspend fun saveLoginToRecord(session: AuthSession): Boolean {
        try {
            var email: String? = null
            for (record: DeletionRecord in deletionStore.records.first()) {
                if (record.userId == session.userId) {
                    // Not from the cached profile: that one belongs to whoever is signed in now.
                    email = record.email
                }
            }
            // No photo: it was removed when the reminder was written.
            deletionStore.add(session, email, photoUrl = null)
            return true
        } catch (e: IOException) {
            Log.w(TAG, "Deletion not saved: ${e.javaClass.simpleName}")
            return false
        }
    }

    // Steps: check online, save the row, close the session, send DELETE.
    override suspend fun request(userId: String): DeletionResult {
        if (!networkMonitor.isOnline.value) {
            return DeletionResult.OFFLINE
        }
        // The user confirmed, so leaving the screen must not stop this.
        return withContext(NonCancellable) {
            // Wait before saving: a running retry could otherwise finish and remove our new row.
            lock.withLock {
                val stopped: DeletionResult? = saveAndCloseSession(userId)
                if (stopped != null) {
                    return@withLock stopped
                }
                // The gate is free again here, so other requests don't wait for this server call.
                return@withLock attempt(userId, quickRepeats = true)
            }
        }
    }

    /** Null means both steps worked and DELETE may be sent. */
    private suspend fun saveAndCloseSession(userId: String): DeletionResult? {
        // The gate blocks its thread, so never on the main thread.
        return withContext(Dispatchers.IO) {
            refresher.whileNoRefresh {
                moveSessionToRecord(userId)
            }
        }
    }

    /** Call only inside the refresh gate, so the saved tokens are the newest ones. */
    private suspend fun moveSessionToRecord(userId: String): DeletionResult? {
        // First try: an error here means nothing happened, the user is still signed in.
        val session: AuthSession?
        try {
            session = tokenStore.session.first()
            if (session == null || session.userId != userId) {
                return DeletionResult.ACCOUNT_CHANGED
            }
            val cached: UserProfile? = profileStore.profile.first()
            // The cached profile can belong to someone else. Then save the row without email and photo.
            var email: String? = null
            var photoUrl: String? = null
            if (cached != null && cached.id == userId) {
                email = cached.email
                photoUrl = cached.pictureUrl
            }
            deletionStore.add(session, email, photoUrl)
        } catch (e: IOException) {
            Log.w(TAG, "Deletion not saved: ${e.javaClass.simpleName}")
            return DeletionResult.NOT_SAVED
        }
        // Second try: the row is saved, so an error here means "continue at a later launch".
        try {
            // clearIf, not clear: a user who signed in just now keeps their session.
            tokenStore.clearIf(session.accessToken)
        } catch (e: IOException) {
            // Never send DELETE while the session is still open.
            Log.w(TAG, "Session not closed: ${e.javaClass.simpleName}")
            return DeletionResult.UNCONFIRMED
        }
        return null
    }

    /**
     * Sends DELETE for one DELETION_PENDING row and handles the answer. Call only while holding [lock].
     * quickRepeats: after a timeout, try again after 1 s and 2 s. Only [request] does this.
     */
    private suspend fun attempt(userId: String, quickRepeats: Boolean): DeletionResult {
        val credentials: DeletionCredentials?
        try {
            credentials = deletionStore.credentials(userId)
            // No tokens, or someone else's: we can't ask the server. The user has to sign in again.
            if (credentials == null || readJwtSubject(credentials.accessToken) != userId) {
                deletionStore.markReminder(userId)
                return DeletionResult.NEEDS_SIGN_IN
            }
        } catch (e: IOException) {
            Log.w(TAG, "Record not readable or not saved: ${e.javaClass.simpleName}")
            return DeletionResult.UNCONFIRMED
        }
        val answer: DeleteAnswer = sendWithRepeats(userId, credentials.accessToken, quickRepeats)
        if (answer == DeleteAnswer.DELETED) {
            return finish(userId, serverConfirmed = true)
        }
        if (answer == DeleteAnswer.UNAUTHORIZED) {
            return refreshAndSendAgain(userId, credentials)
        }
        // TIMEOUT or OTHER: the row stays DELETION_PENDING for the next app launch.
        return DeletionResult.UNCONFIRMED
    }

    /** Repeats only after a timeout. Every other answer would be the same a second later. */
    private suspend fun sendWithRepeats(
        userId: String,
        accessToken: String,
        quickRepeats: Boolean,
    ): DeleteAnswer {
        var answer: DeleteAnswer = sendDelete(userId, accessToken)
        if (quickRepeats) {
            for (waitMs: Long in QUICK_REPEAT_WAITS_MS) {
                if (answer != DeleteAnswer.TIMEOUT) {
                    break
                }
                delay(waitMs.milliseconds)
                answer = sendDelete(userId, accessToken)
            }
        }
        return answer
    }

    /** Exactly one request. */
    private suspend fun sendDelete(userId: String, accessToken: String): DeleteAnswer {
        val response: Response<Unit> = try {
            deletionApi.deleteMe("Bearer $accessToken")
        } catch (e: InterruptedIOException) {
            // OkHttp's timeouts. The server may still have deleted the account.
            return DeleteAnswer.TIMEOUT
        } catch (e: IOException) {
            return DeleteAnswer.OTHER
        }
        if (response.code() == 204) {
            return DeleteAnswer.DELETED
        }
        // Too many requests: remember when we may send again.
        if (response.code() == 429) {
            saveRetryTime(userId, response.headers()["Retry-After"])
        }
        if (response.code() == 401) {
            val code: String? = readProblemCode(json, response.errorBody()?.string().orEmpty())
            // An earlier DELETE worked, but its answer never reached us.
            if (code == "USER_NOT_FOUND") {
                return DeleteAnswer.DELETED
            }
            // The access token expired.
            if (code == "UNAUTHORIZED") {
                return DeleteAnswer.UNAUTHORIZED
            }
        }
        return DeleteAnswer.OTHER
    }

    /**
     * The access token expired: get new tokens, save them, send DELETE one last time.
     * Uses [refreshApi] directly, because SessionRefresher only works for the open session.
     */
    private suspend fun refreshAndSendAgain(
        userId: String,
        old: DeletionCredentials,
    ): DeletionResult {
        val response: Response<RefreshResponse> = try {
            withContext(Dispatchers.IO) {
                refreshApi.refresh(RefreshRequest(old.refreshToken)).execute()
            }
        } catch (e: IOException) {
            return DeletionResult.UNCONFIRMED
        } catch (e: SerializationException) {
            Log.w(TAG, "Unreadable refresh response")
            return DeletionResult.UNCONFIRMED
        }
        if (response.code() == 429) {
            saveRetryTime(userId, response.headers()["Retry-After"])
        }
        if (response.code() == 401) {
            val code: String? = readProblemCode(json, response.errorBody()?.string().orEmpty())
            if (code == "INVALID_REFRESH_TOKEN") {
                // We can never send again, but the user did ask to delete.
                return finish(userId, serverConfirmed = false)
            }
        }
        val next: DeletionCredentials = readNewTokens(userId, response.body())
            ?: return DeletionResult.UNCONFIRMED
        try {
            // Saved before use: the old refresh token no longer works.
            if (!deletionStore.replaceCredentialsIf(userId, old.refreshToken, next)) {
                return DeletionResult.UNCONFIRMED
            }
        } catch (e: IOException) {
            Log.w(TAG, "New tokens not saved: ${e.javaClass.simpleName}")
            return DeletionResult.UNCONFIRMED
        }
        if (sendDelete(userId, next.accessToken) == DeleteAnswer.DELETED) {
            return finish(userId, serverConfirmed = true)
        }
        return DeletionResult.UNCONFIRMED
    }

    /** Null when the answer is unusable or for someone else. */
    private fun readNewTokens(userId: String, body: RefreshResponse?): DeletionCredentials? {
        if (body == null || body.refreshToken.isBlank() || readJwtSubject(body.accessToken) != userId) {
            return null
        }
        try {
            return DeletionCredentials(
                accessToken = body.accessToken,
                refreshToken = body.refreshToken,
                refreshExpiresAt = Instant.parse(body.refreshExpiresAt),
            )
        } catch (e: DateTimeException) {
            return null
        }
    }


    /** The server can't tell us more. Saves that first, then removes the local data. */
    private suspend fun finish(userId: String, serverConfirmed: Boolean): DeletionResult {
        var cleaned = false
        try {
            deletionStore.markCleanup(userId, serverConfirmed)
            for (record: DeletionRecord in deletionStore.records.first()) {
                if (record.userId == userId) {
                    cleaned = cleanUp(record)
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Final answer not saved: ${e.javaClass.simpleName}")
        }
        if (serverConfirmed) {
            return DeletionResult.DELETED
        }
        if (cleaned) {
            return DeletionResult.REMOVED_FROM_DEVICE_ONLY
        }
        return DeletionResult.UNCONFIRMED
    }

    /**
     * For a CLEANUP_PENDING record: the server already gave its final answer, only the phone is left.
     * Call only while holding [lock]. Used at every start and by a login.
     */
    private suspend fun finishCleanup(record: DeletionRecord) {
        // Session first, data second. If the session stays open, the record waits for a later launch.
        if (closeSessionOfDeletedUser(record)) {
            cleanUp(record)
        }
    }

    /** For a CLEANUP_PENDING record. False when something failed: the record stays for a later launch. */
    private suspend fun cleanUp(record: DeletionRecord): Boolean {
        try {
            // A running sync may still write an answer for this user. Wait for it, then remove everything.
            librarySync.whileNoSync {
                cleaner.clean(record.userId, record.photoUrl)
            }
            // The sync lock is free again: the record is not sync's business.
            if (record.serverConfirmed) {
                deletionStore.remove(record.userId)
            } else {
                deletionStore.markReminder(record.userId)
            }
            return true
        } catch (e: IOException) {
            Log.w(TAG, "Cleanup failed: ${e.javaClass.simpleName}")
        } catch (e: SQLException) {
            Log.w(TAG, "Cleanup failed: ${e.javaClass.simpleName}")
        }
        return false
    }

    /** A failed write is only logged: then we may just try again too early. */
    private suspend fun saveRetryTime(userId: String, header: String?) {
        val time: Instant = readRetryAfter(header) ?: return
        try {
            deletionStore.setRetryNotBefore(userId, time)
        } catch (e: IOException) {
            Log.w(TAG, "Retry time not saved: ${e.javaClass.simpleName}")
        }
    }

    /** Seconds or an HTTP date. Null when missing or unreadable. */
    private fun readRetryAfter(header: String?): Instant? {
        val text: String = header?.trim() ?: return null
        val seconds: Int? = text.toIntOrNull()
        if (seconds != null) {
            return clock.instant().plusSeconds(seconds.toLong())
        }
        try {
            return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        } catch (e: DateTimeException) {
            return null
        }
    }

    // Work that needs no server: close a session that is still open for a saved row,
    // and clean the phone for rows whose answer is already known (CLEANUP_PENDING).
    override suspend fun finishLocalWork() {
        // Wait if a request or a retry is running, so we never touch the same record together.
        lock.withLock {
            for (record: DeletionRecord in readRecords()) {
                if (record.state == DeletionState.DELETION_PENDING) {
                    // The app may have died after saving the record, before closing the session.
                    closeLeftoverSession(record.userId)
                }
                if (record.state == DeletionState.CLEANUP_PENDING) {
                    finishCleanup(record)
                }
                // REMINDER: nothing to do, it's only a note for Profile.
            }
        }
    }

    override suspend fun retryPending() {
        // Offline: every request would fail, so keep the records for the next launch.
        if (!networkMonitor.isOnline.value) {
            return
        }
        // Being cancelled between "got new tokens" and "saved them" would lose the new tokens.
        withContext(NonCancellable) {
            lock.withLock {
                for (record: DeletionRecord in readRecords()) {
                    if (mayRetry(record)) {
                        // One DELETE per launch: no repeats after 1 s and 2 s.
                        // The result is not needed: the record itself holds the new state.
                        attempt(record.userId, quickRepeats = false)
                    }
                }
            }
        }
    }

    /** All records, or an empty list when the file can't be read right now. */
    private suspend fun readRecords(): List<DeletionRecord> {
        // Nothing is lost: the file is still there for the next launch.
        return readRecordsOrNull() ?: emptyList()
    }

    /** Null when the file can't be read right now. For callers that must not mistake that for "no records". */
    private suspend fun readRecordsOrNull(): List<DeletionRecord>? {
        try {
            return deletionStore.records.first()
        } catch (e: IOException) {
            Log.w(TAG, "Records not readable: ${e.javaClass.simpleName}")
            return null
        }
    }

    /** True when DELETE may be sent for this record now. */
    private suspend fun mayRetry(record: DeletionRecord): Boolean {
        // CLEANUP_PENDING and REMINDER must never send DELETE again.
        if (record.state != DeletionState.DELETION_PENDING) {
            return false
        }
        // The server said "not before this time" with a 429.
        val notBefore: Instant? = record.retryNotBefore
        if (notBefore != null && clock.instant().isBefore(notBefore)) {
            return false
        }
        try {
            // Never delete an account while the app is still signed in with the same tokens.
            return findLeftoverSession(record.userId) == null
        } catch (e: IOException) {
            // We can't tell, so the safe choice is to wait.
            Log.w(TAG, "Session not checked: ${e.javaClass.simpleName}")
            return false
        }
    }

    /** Finishes the "close the session" step of an earlier request. */
    private suspend fun closeLeftoverSession(userId: String) {
        try {
            // Same two steps as in request: off the main thread, and never during a refresh.
            withContext(Dispatchers.IO) {
                refresher.whileNoRefresh {
                    val leftover: AuthSession? = findLeftoverSession(userId)
                    if (leftover != null) {
                        // clearIf: does nothing if another login was saved in the meantime.
                        tokenStore.clearIf(leftover.accessToken)
                    }
                }
            }
        } catch (e: IOException) {
            // The record stays, and mayRetry blocks DELETE until the session is closed.
            Log.w(TAG, "Leftover session not closed: ${e.javaClass.simpleName}")
        }
    }
    /** False when the session could not be closed. Then don't clean yet: new taps could still be saved. */
    private suspend fun closeSessionOfDeletedUser(record: DeletionRecord): Boolean {
        // Not confirmed: the account may still exist, and Ali may have signed in again.
        if (!record.serverConfirmed) {
            return true
        }
        try {
            // Off the main thread, and never during a token refresh.
            withContext(Dispatchers.IO) {
                refresher.whileNoRefresh {
                    val session: AuthSession? = tokenStore.session.first()
                    // Bora's session stays.
                    if (session != null && session.userId == record.userId) {
                        tokenStore.clearIf(session.accessToken)
                    }
                }
            }
            return true
        } catch (e: IOException) {
            Log.w(TAG, "Session of a deleted user not closed: ${e.javaClass.simpleName}")
            return false
        }
    }
    /** The active session, but only if it still uses the tokens saved in this user's record. */
    private suspend fun findLeftoverSession(userId: String): AuthSession? {
        val session: AuthSession? = tokenStore.session.first()
        // Guest, or someone else is signed in: not a leftover.
        if (session == null || session.userId != userId) {
            return null
        }
        val saved: DeletionCredentials? = deletionStore.credentials(userId)
        // Same user but other tokens: Ali signed in again later. That session must stay.
        if (saved == null || saved.refreshToken != session.refreshToken) {
            return null
        }
        return session
    }
}
