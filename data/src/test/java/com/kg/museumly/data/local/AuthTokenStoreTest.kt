package com.kg.museumly.data.local

import androidx.datastore.core.DataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AuthTokenStoreTest {

    @get:Rule
    val folder: TemporaryFolder = TemporaryFolder()

    private lateinit var file: File

    @Before
    fun setUp() {
        AeadConfig.register()
        file = File(folder.root, AUTH_SESSION_FILE)
    }

    private fun newKey(): Aead {
        return KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun session(accessToken: String): AuthSession {
        return AuthSession(
            userId = "user-1",
            googleSub = "google-1",
            accessToken = accessToken,
            refreshToken = "refresh-of-$accessToken",
            refreshExpiresAt = Instant.parse("2100-01-01T00:00:00.123456789Z"),
        )
    }

    /** Closes the store afterwards: DataStore allows one open instance per file. */
    private fun withStore(key: Aead, block: suspend (AuthTokenStore) -> Unit) {
        runBlocking {
            val scope = CoroutineScope(Dispatchers.IO + Job())
            try {
                val dataStore: DataStore<AuthSession?> = createAuthSessionStore(file, key, scope = scope)
                block(AuthTokenStore(dataStore))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
    }

    @Test
    fun savedSession_isReadBackWholeAfterReopening() {
        val key: Aead = newKey()
        withStore(key) { store: AuthTokenStore -> store.save(session("a")) }

        withStore(key) { store: AuthTokenStore ->
            assertEquals(session("a"), store.session.first())
            assertEquals("a", store.token.first())
        }
    }

    @Test
    fun differentKey_startsSignedOutAndCanSaveAgain() {
        withStore(newKey()) { store: AuthTokenStore -> store.save(session("a")) }

        withStore(newKey()) { store: AuthTokenStore ->
            assertNull(store.session.first())
            store.save(session("b"))
            assertEquals(session("b"), store.session.first())
        }
    }

    @Test
    fun clearIf_oldToken_keepsNewerSession() {
        withStore(newKey()) { store: AuthTokenStore ->
            store.save(session("old"))
            store.save(session("new"))

            store.clearIf("old")

            assertEquals(session("new"), store.session.first())
        }
    }
}
