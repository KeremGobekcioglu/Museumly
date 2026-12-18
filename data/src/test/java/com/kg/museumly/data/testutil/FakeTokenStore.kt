package com.kg.museumly.data.testutil

import com.kg.museumly.data.local.tokenWithPayload
import com.kg.museumly.domain.AuthTokenStoreInterface
import kotlinx.coroutines.flow.MutableStateFlow

class FakeTokenStore : AuthTokenStoreInterface {
    override val token = MutableStateFlow<String?>(null)

    suspend fun signIn(user: String) {
        save(tokenWithPayload("""{"sub":"$user","exp":4102444800}"""))
    }

    override suspend fun save(token: String) { this.token.value = token }
    override suspend fun clear() { token.value = null }
    override suspend fun clearIf(expected: String) { token.compareAndSet(expected, null) }
}
