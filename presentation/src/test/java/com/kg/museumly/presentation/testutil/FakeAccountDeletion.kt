package com.kg.museumly.presentation.testutil

import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionRecord
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Collections

/** A phone without records: every login passes. The rest is only written down. */
class FakeAccountDeletion : AccountDeletion {
    override val notices: MutableStateFlow<List<DeletionRecord>> = MutableStateFlow(emptyList())

    /** The user id of every request. */
    val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val requestedWith: MutableList<AuthSession> = Collections.synchronizedList(mutableListOf())
    val dismissed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var localWorkRuns: Int = 0
        private set

    @Volatile
    var retryRuns: Int = 0
        private set

    /** The answer to request and requestWith. May wait, like a slow server. */
    @Volatile
    var answer: suspend () -> DeletionResult = { DeletionResult.DELETED }

    override suspend fun request(userId: String): DeletionResult {
        requested.add(userId)
        return answer()
    }

    override suspend fun requestWith(session: AuthSession): DeletionResult {
        requestedWith.add(session)
        return answer()
    }

    override suspend fun finishLocalWork() {
        localWorkRuns++
    }

    override suspend fun retryPending() {
        retryRuns++
    }

    override suspend fun dismissReminder(userId: String) {
        dismissed.add(userId)
    }

    override suspend fun guardLogin(
        login: suspend () -> AuthSession?,
        open: suspend (AuthSession) -> Boolean,
    ): LoginResult {
        val session: AuthSession = login() ?: return LoginResult.FAILED
        if (open(session)) {
            return LoginResult.SIGNED_IN
        }
        return LoginResult.FAILED
    }
}
