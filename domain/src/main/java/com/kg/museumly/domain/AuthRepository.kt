package com.kg.museumly.domain

import kotlinx.coroutines.flow.Flow

enum class LoginResult {
    SIGNED_IN,
    FAILED,
    /** This account's deletion is still pending. Nothing was saved. */
    STILL_DELETING,
    /** A REMINDER exists for this account. The login waits in memory for finishDeletion or signInAnyway. */
    ASK_TO_FINISH
}

interface AuthRepository {
    val isSignedIn: Flow<Boolean>
    /** The signed-in user's id. Null for a guest. */
    val signedInUserId: Flow<String?>
    suspend fun loginWithGoogle(idToken: String): LoginResult
    /** Answer to ASK_TO_FINISH: delete the account with the waiting login. */
    suspend fun finishDeletion(): DeletionResult
    /** Answer to ASK_TO_FINISH: ordinary sign-in with the waiting login. The reminder stays. */
    suspend fun signInAnyway(): LoginResult
    suspend fun signOut()
}
