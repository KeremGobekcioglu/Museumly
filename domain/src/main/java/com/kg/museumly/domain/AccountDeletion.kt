package com.kg.museumly.domain

import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionRecord
import kotlinx.coroutines.flow.Flow

enum class DeletionResult {
    // Not started: nothing was sent and nothing changed.
    OFFLINE,
    ACCOUNT_CHANGED,
    NOT_SAVED,

    // Started.
    DELETED,
    /** No final answer. The record and local rows stay, a later launch tries again. */
    UNCONFIRMED,
    /** Refresh was refused. Local data is gone, a reminder stays. */
    REMOVED_FROM_DEVICE_ONLY,
    /** The tokens are unusable. Local rows and a reminder stay. */
    NEEDS_SIGN_IN
}

// this deletes account and handles interaction with server
interface AccountDeletion {
    /** Deletions without a final answer: DELETION_PENDING and REMINDER. Empty when the file can't be read. */
    val notices: Flow<List<DeletionRecord>>

    /** userId is the account shown in the dialog. */
    suspend fun request(userId: String): DeletionResult

    /** No network. Finishes what a killed app left behind. Runs before the first sync. */
    suspend fun finishLocalWork()

    /** One attempt per pending record. Called once per online foreground launch. */
    suspend fun retryPending()

    /** Removes only a REMINDER. Says nothing about the server. */
    suspend fun dismissReminder(userId: String)

    /**
     * Runs one login while no deletion is running.
     * login asks the server, null when it failed.
     * open saves the session, false when it failed. Called only when no record is in the way.
     */
    suspend fun guardLogin(
        login: suspend () -> AuthSession?,
        open: suspend (AuthSession) -> Boolean,
    ): LoginResult

    /** The user signed in again and confirmed. The session was never opened: its tokens go straight into the record. */
    suspend fun requestWith(session: AuthSession): DeletionResult
}
