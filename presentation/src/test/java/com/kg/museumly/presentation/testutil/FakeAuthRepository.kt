package com.kg.museumly.presentation.testutil

import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LoginResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Every answer can be set and may wait, like a slow server. */
class FakeAuthRepository : AuthRepository {
    override val signedInUserId: MutableStateFlow<String?> = MutableStateFlow(null)
    override val isSignedIn: Flow<Boolean> = signedInUserId.map { userId: String? ->
        return@map userId != null
    }

    /** "login", "finish deletion", "sign in anyway" and "sign out", in order. */
    val calls: MutableList<String> = mutableListOf()

    var loginAnswer: suspend () -> LoginResult = { LoginResult.SIGNED_IN }
    var finishAnswer: suspend () -> DeletionResult = { DeletionResult.DELETED }
    var anywayAnswer: suspend () -> LoginResult = { LoginResult.SIGNED_IN }

    override suspend fun loginWithGoogle(idToken: String): LoginResult {
        calls.add("login")
        return loginAnswer()
    }

    override suspend fun finishDeletion(): DeletionResult {
        calls.add("finish deletion")
        return finishAnswer()
    }

    override suspend fun signInAnyway(): LoginResult {
        calls.add("sign in anyway")
        return anywayAnswer()
    }

    override suspend fun signOut() {
        calls.add("sign out")
    }
}
