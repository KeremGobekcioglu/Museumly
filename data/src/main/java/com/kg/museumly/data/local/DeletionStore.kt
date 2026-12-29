package com.kg.museumly.data.local

import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.google.crypto.tink.Aead
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.DeletionCredentials
import com.kg.museumly.domain.model.DeletionRecord
import com.kg.museumly.domain.model.DeletionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.time.DateTimeException
import java.time.Instant
import java.util.Base64

// Both backup rule files exclude this name: change them together.
internal const val ACCOUNT_DELETIONS_FILE: String = "account_deletions.json"
private const val TAG: String = "DeletionStore"

/**
 * One account's row in the JSON file. Everything is plain text except [credentials],
 * so the row stays readable when the Keystore key is lost.
 * A new field needs a default value, or older files count as unreadable and are emptied.
 */
@Serializable
private data class StoredDeletion(
    val userId: String,
    val googleSub: String,
    val email: String?,
    val photoUrl: String?,
    val state: DeletionState,
    val serverConfirmed: Boolean,
    // Epoch milliseconds, because Instant has no built-in serializer.
    val retryNotBeforeMillis: Long?,
    // Encrypted, then Base64. Null when there are no tokens.
    val credentials: String?,
)

// The tokens as JSON, before encryption. Never written to the file like this.
// Not a data class: a generated toString would print the tokens.
@Serializable
private class StoredCredentials(
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: String,
)

/** Tells DataStore how to turn the file into a list of rows and back. */
private object StoredDeletionsSerializer : Serializer<List<StoredDeletion>> {
    // An older app version must still read a file that has newer fields.
    private val json: Json = Json { ignoreUnknownKeys = true }
    private val listSerializer: KSerializer<List<StoredDeletion>> =
        ListSerializer(StoredDeletion.serializer())

    // Used when the file does not exist yet.
    override val defaultValue: List<StoredDeletion> = emptyList()

    override suspend fun readFrom(input: InputStream): List<StoredDeletion> {
        val text: String = input.readBytes().decodeToString()
        try {
            return json.decodeFromString(listSerializer, text)
        } catch (e: SerializationException) {
            // No cause attached: its message can quote the file.
            throw CorruptionException("Deletion records are not readable JSON")
        }
    }

    override suspend fun writeTo(t: List<StoredDeletion>, output: OutputStream) {
        output.write(json.encodeToString(listSerializer, t).encodeToByteArray())
    }
}

/** Turns tokens into encrypted text and back. */
private class CredentialsCipher(private val aead: Aead) {

    fun encrypt(userId: String, credentials: DeletionCredentials): String {
        val stored = StoredCredentials(
            accessToken = credentials.accessToken,
            refreshToken = credentials.refreshToken,
            refreshExpiresAt = credentials.refreshExpiresAt.toString(),
        )
        val plain: ByteArray =
            Json.encodeToString(StoredCredentials.serializer(), stored).encodeToByteArray()
        try {
            // The user id is bound to the result: one account's text can't be decrypted as another's.
            val encrypted: ByteArray = aead.encrypt(plain, userId.encodeToByteArray())
            return Base64.getEncoder().encodeToString(encrypted)
        } catch (e: GeneralSecurityException) {
            // The store promises IOException for every failed write.
            throw IOException("Could not encrypt the tokens")
        }
    }

    /** Null when the key is lost or the text is damaged. */
    fun decrypt(userId: String, text: String): DeletionCredentials? {
        try {
            val encrypted: ByteArray = Base64.getDecoder().decode(text)
            val plain: ByteArray = aead.decrypt(encrypted, userId.encodeToByteArray())
            val stored: StoredCredentials =
                Json.decodeFromString(StoredCredentials.serializer(), plain.decodeToString())
            return DeletionCredentials(
                accessToken = stored.accessToken,
                refreshToken = stored.refreshToken,
                refreshExpiresAt = Instant.parse(stored.refreshExpiresAt),
            )
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Tokens can't be decrypted")
            return null
        } catch (e: IllegalArgumentException) {
            // Bad Base64 or bad JSON.
            Log.w(TAG, "Tokens are damaged")
            return null
        } catch (e: DateTimeException) {
            Log.w(TAG, "Tokens have an unreadable expiry")
            return null
        }
    }
}

/**
 * Keeps the account deletions that are not finished yet, one row per account.
 * Every write goes through updateData, which runs one write at a time and saves all or nothing.
 */
private class DeletionStore(
    private val dataStore: DataStore<List<StoredDeletion>>,
    private val cipher: CredentialsCipher
) : DeletionStoreInterface
{

    /** A copy of the list without this account's row. */
    private fun without(current: List<StoredDeletion>, userId: String): MutableList<StoredDeletion> {
        val rest: MutableList<StoredDeletion> = mutableListOf()
        for (item: StoredDeletion in current) {
            if (item.userId != userId) {
                rest.add(item)
            }
        }
        return rest
    }

    /** File rows to domain records. The tokens are left out on purpose. */
    private fun toRecords(stored: List<StoredDeletion>): List<DeletionRecord> {
        val records: MutableList<DeletionRecord> = mutableListOf()
        for (item: StoredDeletion in stored) {
            var retryNotBefore: Instant? = null
            if (item.retryNotBeforeMillis != null) {
                retryNotBefore = Instant.ofEpochMilli(item.retryNotBeforeMillis)
            }
            records.add(
                DeletionRecord(
                    userId = item.userId,
                    googleSub = item.googleSub,
                    email = item.email,
                    photoUrl = item.photoUrl,
                    state = item.state,
                    serverConfirmed = item.serverConfirmed,
                    retryNotBefore = retryNotBefore,
                )
            )
        }
        return records
    }

    override val records: Flow<List<DeletionRecord>> =
        dataStore.data.map {
            stored: List<StoredDeletion> ->
                return@map toRecords(stored)
        }

    override suspend fun add(session: AuthSession, email: String?, photoUrl: String?) {
        val credentials = DeletionCredentials(
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            refreshExpiresAt = session.refreshExpiresAt
        )

        // Built from zero, so nothing from an older row (state, retry time) stays.
        val added = StoredDeletion(
            userId = session.userId,
            googleSub = session.googleSub,
            email = email,
            photoUrl = photoUrl,
            state = DeletionState.DELETION_PENDING,
            serverConfirmed = false,
            retryNotBeforeMillis = null,
            credentials = encrypt(session.userId, credentials),
        )

        dataStore.updateData {
            current: List<StoredDeletion> ->
                // Remove the old row first: an account never has two.
                val next: MutableList<StoredDeletion> = without(current, session.userId)
                next.add(added)
                return@updateData next
        }
    }

    // writes "this account is gone, clean the phone". It leaves a running deletion alone,
    // because that one works under its own lock.
    override suspend fun addAlreadyDeleted(session: AuthSession, email: String?, photoUrl: String?) {
        // The server already gave its final answer, so no tokens are needed.
        val added = StoredDeletion(
            userId = session.userId,
            googleSub = session.googleSub,
            email = email,
            photoUrl = photoUrl,
            state = DeletionState.CLEANUP_PENDING,
            serverConfirmed = true,
            retryNotBeforeMillis = null,
            credentials = null,
        )

        dataStore.updateData { current: List<StoredDeletion> ->
            for (item: StoredDeletion in current) {
                // A deletion of this account is already running. It works on this row, so don't touch it.
                if (item.userId == session.userId && item.state != DeletionState.REMINDER) {
                    return@updateData current
                }
            }
            // No row, or only a REMINDER: now we know the account is gone, so replace it.
            val next: MutableList<StoredDeletion> = without(current, session.userId)
            next.add(added)
            return@updateData next
        }
    }

    override suspend fun credentials(userId: String): DeletionCredentials? {
        for(item: StoredDeletion in dataStore.data.first())
        {
            if(item.userId == userId && item.credentials != null)
            {
                // Keystore is slow on first use
                return withContext(Dispatchers.IO) {
                    cipher.decrypt(userId,item.credentials)
                }
            }
        }
        return null
    }

    /** Edits one account's row and keeps the others. Does nothing when there is no such row. */
    private suspend fun change(userId: String, edit: (StoredDeletion) -> StoredDeletion)
    {
        dataStore.updateData {
            current: List<StoredDeletion> ->
                val next: MutableList<StoredDeletion> = mutableListOf()
                for(item: StoredDeletion in current)
                {
                    if(item.userId == userId)
                    {
                        next.add(edit(item))
                    }
                    else
                    {
                        next.add(item)
                    }
                }
            return@updateData next
        }
    }

    override suspend fun replaceCredentialsIf(
        userId: String,
        expectedRefreshToken: String,
        newCredentials: DeletionCredentials,
    ): Boolean {
        // Encrypted before the write starts, to keep the write short.
        val encrypted: String = encrypt(userId, newCredentials)
        var replaced = false
        change(userId) { item: StoredDeletion ->
            var result: StoredDeletion = item
            if (item.credentials != null) {
                // Another refresh may have saved newer tokens. Don't overwrite those.
                // Compared inside the write, so nothing can change in between.
                val stored: DeletionCredentials? = cipher.decrypt(userId, item.credentials)
                if (stored?.refreshToken == expectedRefreshToken) {
                    replaced = true
                    result = item.copy(credentials = encrypted)
                }
            }
            result
        }
        return replaced
    }

    override suspend fun setRetryNotBefore(userId: String, time: Instant) {
        change(userId) { item: StoredDeletion ->
            item.copy(retryNotBeforeMillis = time.toEpochMilli())
        }
    }

    override suspend fun markCleanup(userId: String, serverConfirmed: Boolean) {
        change(userId) { item: StoredDeletion ->
            item.copy(
                // The server gave its final answer, so the tokens are not needed any more.
                state = DeletionState.CLEANUP_PENDING,
                serverConfirmed = serverConfirmed,
                credentials = null,
            )
        }
    }

    override suspend fun markReminder(userId: String) {
        change(userId) { item: StoredDeletion ->
            item.copy(state = DeletionState.REMINDER, photoUrl = null, credentials = null)
        }
    }

    override suspend fun remove(userId: String) {
        dataStore.updateData { current: List<StoredDeletion> ->
            return@updateData without(current, userId)
        }
    }

    override suspend fun removeReminder(userId: String) {
        dataStore.updateData { current: List<StoredDeletion> ->
            for (item: StoredDeletion in current) {
                // Checked inside the write: a new login may have turned the reminder into a running deletion.
                if (item.userId == userId && item.state == DeletionState.REMINDER) {
                    return@updateData without(current, userId)
                }
            }
            // No record, or one that is still needed: its tokens have to stay.
            return@updateData current
        }
    }

    /** On the IO thread, because the Keystore can be slow. */
    private suspend fun encrypt(userId: String, credentials: DeletionCredentials): String {
        return withContext(Dispatchers.IO) { cipher.encrypt(userId, credentials) }
    }
}

/**
 * Builds the store. Create it only once per file: DataStore fails when two are open.
 * [aead] is the key that encrypts the tokens.
 */
internal fun createDeletionStore(
    file: File,
    aead: Aead,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
): DeletionStoreInterface {
    val dataStore: DataStore<List<StoredDeletion>> = DataStoreFactory.create(
        serializer = StoredDeletionsSerializer,
        // A damaged file can't be recovered: start empty instead of crashing.
        corruptionHandler = ReplaceFileCorruptionHandler { e: CorruptionException ->
            Log.w(TAG, "Deletion records unreadable, starting empty: ${e.javaClass.simpleName}")
            emptyList()
        },
        scope = scope,
        produceFile = { file },
    )
    return DeletionStore(dataStore, CredentialsCipher(aead))
}