package com.kg.museumly.data.testutil

import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.MutableStateFlow

class FakeTokenStore : AuthTokenStoreInterface {
    override val token = MutableStateFlow<String?>(null)

    fun signIn(user: String) {
        token.value = tokenWithPayload("""{"sub":"$user","exp":4102444800}""")
    }

    override suspend fun save(session: AuthSession) { token.value = session.accessToken }
    override suspend fun clear() { token.value = null }
    override suspend fun clearIf(expected: String) { token.compareAndSet(expected, null) }
}
