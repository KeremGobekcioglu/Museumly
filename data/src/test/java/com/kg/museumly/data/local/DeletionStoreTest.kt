package com.kg.museumly.data.local

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.kg.museumly.data.testutil.credentialsOf
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

private const val ALI_PHOTO: String = "https://example.org/ali.jpg"
private const val NEW_PHOTO: String = "https://example.org/ali-new.jpg"
private const val BORA_PHOTO: String = "https://example.org/bora.jpg"

/** Protects the deletion records: they survive restarts and a lost key, and never show a token. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeletionStoreTest {

    @get:Rule
    val folder: TemporaryFolder = TemporaryFolder()

    private lateinit var file: File
    private val ali: AuthSession = session("ali", "a")
    private val bora: AuthSession = session("bora", "b")

    @Before
    fun setUp() {
        AeadConfig.register()
        file = File(folder.root, ACCOUNT_DELETIONS_FILE)
    }

    private fun newKey(): Aead {
        return KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun session(user: String, tokens: String): AuthSession {
        return AuthSession(
            userId = "$user-id",
            googleSub = "$user-google",
            accessToken = "access-of-$tokens",
            refreshToken = "refresh-of-$tokens",
            refreshExpiresAt = Instant.parse("2100-01-01T00:00:00.123456789Z"),
        )
    }

    /** Closes the store afterwards: DataStore allows one open instance per file. */
    private fun withStore(key: Aead, block: suspend (DeletionStoreInterface) -> Unit) {
        runBlocking {
            val scope = CoroutineScope(Dispatchers.IO + Job())
            try {
                block(createDeletionStore(file, key, scope))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
    }

    private suspend fun recordOf(store: DeletionStoreInterface, session: AuthSession): DeletionRecord? {
        return store.records.first().find { it.userId == session.userId }
    }

    private fun pending(session: AuthSession, email: String?, photoUrl: String? = null): DeletionRecord {
        return DeletionRecord(session.userId, session.googleSub, email, photoUrl, DeletionState.DELETION_PENDING)
    }

    // S1
    @Test
    fun recordsAndCredentials_areReadBackWholeAfterReopening() {
        val key: Aead = newKey()
        val retryAt: Instant = Instant.parse("2026-12-27T10:00:00Z")
        withStore(key) { store: DeletionStoreInterface ->
            store.add(bora, null, null)
            store.add(ali, "ali@example.com", ALI_PHOTO)
            store.setRetryNotBefore(ali.userId, retryAt)
        }

        withStore(key) { store: DeletionStoreInterface ->
            assertEquals(2, store.records.first().size)
            assertEquals(
                pending(ali, "ali@example.com", ALI_PHOTO).copy(retryNotBefore = retryAt),
                recordOf(store, ali),
            )
            assertEquals(pending(bora, null), recordOf(store, bora))
            assertEquals(credentialsOf(ali), store.credentials(ali.userId))
            assertEquals(credentialsOf(bora), store.credentials(bora.userId))
        }
    }

    // S1
    @Test
    fun everyWriteForAli_leavesBoraAlone() {
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(bora, "bora@example.com", BORA_PHOTO)
            val writes: List<suspend () -> Unit> = listOf(
                { store.add(ali, null, ALI_PHOTO) },
                { store.replaceCredentialsIf(ali.userId, ali.refreshToken, credentialsOf(session("ali", "a2"))) },
                { store.setRetryNotBefore(ali.userId, Instant.parse("2026-12-27T10:00:00Z")) },
                { store.markCleanup(ali.userId, serverConfirmed = true) },
                { store.markReminder(ali.userId) },
                { store.remove(ali.userId) },
            )
            for ((index: Int, write: suspend () -> Unit) in writes.withIndex()) {
                write()
                assertEquals("write $index", pending(bora, "bora@example.com", BORA_PHOTO), recordOf(store, bora))
                assertEquals("write $index", credentialsOf(bora), store.credentials(bora.userId))
            }
            assertNull(recordOf(store, ali))
        }
    }

    // S1
    @Test
    fun twoAddsAtOnce_bothSurvive() {
        val key: Aead = newKey()
        withStore(key) { store: DeletionStoreInterface ->
            val barrier = CyclicBarrier(2)
            coroutineScope {
                for (session: AuthSession in listOf(ali, bora)) {
                    launch(Dispatchers.IO) {
                        barrier.await(5, TimeUnit.SECONDS)
                        store.add(session, null, null)
                    }
                }
            }
        }

        withStore(key) { store: DeletionStoreInterface ->
            assertEquals(pending(ali, null), recordOf(store, ali))
            assertEquals(pending(bora, null), recordOf(store, bora))
            assertEquals(credentialsOf(ali), store.credentials(ali.userId))
            assertEquals(credentialsOf(bora), store.credentials(bora.userId))
        }
    }

    // S2
    @Test
    fun rawFile_showsTheAccountButNoToken() {
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, "ali@example.com", ALI_PHOTO)
            store.replaceCredentialsIf(ali.userId, ali.refreshToken, credentialsOf(session("ali", "a2")))
        }

        val raw: String = file.readText()
        for (token: String in listOf("access-of-", "refresh-of-")) {
            assertFalse("The file shows $token", raw.contains(token))
        }
        for (identity: String in listOf(ali.userId, ali.googleSub, "ali@example.com")) {
            assertTrue("The file lacks $identity", raw.contains(identity))
        }
    }

    // S3
    @Test
    fun differentKey_keepsTheRecordsWithoutCredentials() {
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, "ali@example.com", ALI_PHOTO)
            store.add(bora, null, null)
            store.markCleanup(bora.userId, serverConfirmed = true)
        }

        withStore(newKey()) { store: DeletionStoreInterface ->
            assertEquals(pending(ali, "ali@example.com", ALI_PHOTO), recordOf(store, ali))
            assertEquals(
                pending(bora, null).copy(state = DeletionState.CLEANUP_PENDING, serverConfirmed = true),
                recordOf(store, bora),
            )
            assertNull(store.credentials(ali.userId))
            // The next step for such a record must work too.
            store.markReminder(ali.userId)
            assertEquals(DeletionState.REMINDER, recordOf(store, ali)?.state)
        }
    }

    // S4
    @Test
    fun replaceCredentialsIf_onlyReplacesTheExpectedPair() {
        val key: Aead = newKey()
        val next: DeletionCredentials = credentialsOf(session("ali", "a2"))
        val late: DeletionCredentials = credentialsOf(session("ali", "a3"))
        withStore(key) { store: DeletionStoreInterface ->
            store.add(ali, null, null)

            assertFalse(store.replaceCredentialsIf(ali.userId, "another token", next))
            assertEquals(credentialsOf(ali), store.credentials(ali.userId))

            assertTrue(store.replaceCredentialsIf(ali.userId, ali.refreshToken, next))
            // The first pair is gone, so an answer that belongs to it comes too late.
            assertFalse(store.replaceCredentialsIf(ali.userId, ali.refreshToken, late))
        }

        withStore(key) { store: DeletionStoreInterface ->
            assertEquals(next, store.credentials(ali.userId))
            assertEquals(pending(ali, null), recordOf(store, ali))
        }
    }

    // S4, S5
    @Test
    fun replaceCredentialsIf_doesNotBringDroppedTokensBack() {
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, null, null)
            store.markCleanup(ali.userId, serverConfirmed = true)

            val replaced: Boolean = store.replaceCredentialsIf(
                ali.userId, ali.refreshToken, credentialsOf(session("ali", "a2"))
            )

            assertFalse(replaced)
            assertNull(store.credentials(ali.userId))
        }
    }

    // S5
    @Test
    fun markCleanup_savesTheAnswerAndDropsTheTokens() {
        for (confirmed: Boolean in listOf(true, false)) {
            file.delete()
            withStore(newKey()) { store: DeletionStoreInterface ->
                store.add(ali, "ali@example.com", ALI_PHOTO)

                store.markCleanup(ali.userId, confirmed)

                assertNull(store.credentials(ali.userId))
                assertEquals(
                    pending(ali, "ali@example.com", ALI_PHOTO)
                        .copy(state = DeletionState.CLEANUP_PENDING, serverConfirmed = confirmed),
                    recordOf(store, ali),
                )
            }
        }
    }

    // S5
    @Test
    fun markReminder_worksFromBothStatesAndDropsTokensAndPhoto() {
        val reminder: DeletionRecord =
            pending(ali, "ali@example.com").copy(state = DeletionState.REMINDER)
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, "ali@example.com", ALI_PHOTO)
            store.markReminder(ali.userId)
            assertNull(store.credentials(ali.userId))
            assertEquals(reminder, recordOf(store, ali))

            store.add(ali, "ali@example.com", ALI_PHOTO)
            store.markCleanup(ali.userId, serverConfirmed = false)
            store.markReminder(ali.userId)
            assertNull(store.credentials(ali.userId))
            assertEquals(reminder, recordOf(store, ali))
        }
    }

    // S6
    @Test
    fun add_replacesAReminderWithAFreshRecord() {
        val again: AuthSession = session("ali", "second-sign-in")
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, "old@example.com", ALI_PHOTO)
            store.setRetryNotBefore(ali.userId, Instant.parse("2026-12-27T10:00:00Z"))
            store.markReminder(ali.userId)

            store.add(again, "new@example.com", NEW_PHOTO)

            assertEquals(listOf(pending(ali, "new@example.com", NEW_PHOTO)), store.records.first())
            assertEquals(credentialsOf(again), store.credentials(ali.userId))
        }
    }

    // S6
    @Test
    fun add_replacesThePhotoOfAPendingRecord() {
        withStore(newKey()) { store: DeletionStoreInterface ->
            store.add(ali, null, ALI_PHOTO)
            store.add(ali, null, NEW_PHOTO)
            assertEquals(NEW_PHOTO, recordOf(store, ali)?.photoUrl)

            store.add(ali, null, null)
            assertEquals(listOf(pending(ali, null)), store.records.first())
        }
    }

    // S7
    @Test
    fun unreadableFile_startsEmptyAndCanSaveAgain() {
        val key: Aead = newKey()
        for (content: String in listOf("not JSON", "[{\"userId\":\"ali", "")) {
            file.writeText(content)
            withStore(key) { store: DeletionStoreInterface ->
                assertEquals("File: '$content'", emptyList<DeletionRecord>(), store.records.first())
                assertNull(store.credentials(ali.userId))
                store.add(ali, "ali@example.com", ALI_PHOTO)
            }

            withStore(key) { store: DeletionStoreInterface ->
                assertEquals(listOf(pending(ali, "ali@example.com", ALI_PHOTO)), store.records.first())
                assertEquals(credentialsOf(ali), store.credentials(ali.userId))
            }
        }
    }

    // R1
    @Test
    fun addAlreadyDeleted_savesAFreshRecordWithoutTokens() {
        val expected: DeletionRecord = pending(ali, "new@example.com", NEW_PHOTO)
            .copy(state = DeletionState.CLEANUP_PENDING, serverConfirmed = true)
        for (hasReminder: Boolean in listOf(false, true)) {
            file.delete()
            val key: Aead = newKey()
            withStore(key) { store: DeletionStoreInterface ->
                store.add(bora, "bora@example.com", BORA_PHOTO)
                if (hasReminder) {
                    store.add(ali, "old@example.com", ALI_PHOTO)
                    store.setRetryNotBefore(ali.userId, Instant.parse("2026-12-27T10:00:00Z"))
                    store.markReminder(ali.userId)
                }

                store.addAlreadyDeleted(ali, "new@example.com", NEW_PHOTO)
            }

            val raw: String = file.readText()
            for (token: String in listOf(ali.accessToken, ali.refreshToken)) {
                assertFalse("The file shows $token", raw.contains(token))
            }
            withStore(key) { store: DeletionStoreInterface ->
                assertEquals(2, store.records.first().size)
                assertEquals("Reminder: $hasReminder", expected, recordOf(store, ali))
                assertNull(store.credentials(ali.userId))
                assertBoraIsUnchanged(store)
            }
        }
    }

    // R1
    @Test
    fun addAlreadyDeleted_leavesARunningDeletionAlone() {
        for (state: DeletionState in listOf(DeletionState.DELETION_PENDING, DeletionState.CLEANUP_PENDING)) {
            file.delete()
            withStore(newKey()) { store: DeletionStoreInterface ->
                store.add(bora, "bora@example.com", BORA_PHOTO)
                store.add(ali, "ali@example.com", ALI_PHOTO)
                store.setRetryNotBefore(ali.userId, Instant.parse("2026-12-27T10:00:00Z"))
                if (state == DeletionState.CLEANUP_PENDING) {
                    store.markCleanup(ali.userId, serverConfirmed = false)
                }
                val record: DeletionRecord? = recordOf(store, ali)
                val credentials: DeletionCredentials? = store.credentials(ali.userId)
                assertEquals(state, record?.state)

                store.addAlreadyDeleted(session("ali", "a2"), "new@example.com", NEW_PHOTO)

                assertEquals(2, store.records.first().size)
                assertEquals(record, recordOf(store, ali))
                assertEquals("$state", credentials, store.credentials(ali.userId))
                assertBoraIsUnchanged(store)
            }
            assertFalse("The file shows a token", file.readText().contains("refresh-of-"))
        }
    }

    // N2
    @Test
    fun removeReminder_removesOnlyThatUsersReminder() {
        val cem: AuthSession = session("cem", "c")
        val deniz: AuthSession = session("deniz", "d")
        val key: Aead = newKey()
        var expected: List<DeletionRecord> = emptyList()
        withStore(key) { store: DeletionStoreInterface ->
            for (user: AuthSession in listOf(ali, bora, cem, deniz)) {
                store.add(user, "${user.userId}@example.com", null)
            }
            store.markReminder(ali.userId)
            store.markReminder(bora.userId)
            store.markCleanup(deniz.userId, serverConfirmed = false)
            expected = store.records.first().filter { it.userId != ali.userId }

            // Cem is DELETION_PENDING and Deniz is CLEANUP_PENDING.
            for (user: AuthSession in listOf(ali, cem, deniz)) {
                store.removeReminder(user.userId)
            }
        }

        withStore(key) { store: DeletionStoreInterface ->
            assertEquals(expected, store.records.first())
            assertEquals(DeletionState.REMINDER, recordOf(store, bora)?.state)
            assertEquals(credentialsOf(cem), store.credentials(cem.userId))
        }
    }

    private suspend fun assertBoraIsUnchanged(store: DeletionStoreInterface) {
        assertEquals(pending(bora, "bora@example.com", BORA_PHOTO), recordOf(store, bora))
        assertEquals(credentialsOf(bora), store.credentials(bora.userId))
    }
}
