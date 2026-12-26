package com.kg.museumly.data.local

import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.tink.AeadSerializer
import com.google.crypto.tink.Aead
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

// Both backup rule files exclude this name: change them together.
internal const val AUTH_SESSION_FILE: String = "auth_session.json"
private const val TAG: String = "AuthSessionStore"

internal fun createAuthSessionStore(
    file: File,
    aead: Aead,
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
): DataStore<AuthSession?> {
    val serializer: Serializer<AuthSession?> = AeadSerializer(
        aead = aead,
        wrappedSerializer = AuthSessionSerializer,
        associatedData = AUTH_SESSION_FILE.toByteArray(),
    )
    return DataStoreFactory.create(
        serializer = serializer,
        // Lost key or damaged file: start signed out instead of crashing.
        corruptionHandler = ReplaceFileCorruptionHandler { e: CorruptionException ->
            Log.w(TAG, "Session unreadable, starting signed out: ${e.javaClass.simpleName}")
            null
        },
        scope = scope,
        produceFile = { file },
    )
}
