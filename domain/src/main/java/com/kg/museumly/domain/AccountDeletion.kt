package com.kg.museumly.domain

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
    /** userId is the account shown in the dialog. */
    suspend fun request(userId: String): DeletionResult

    /** No network. Finishes what a killed app left behind. Runs before the first sync. */
    suspend fun finishLocalWork()

    /** One attempt per pending record. Called once per online foreground launch. */
    suspend fun retryPending()
}