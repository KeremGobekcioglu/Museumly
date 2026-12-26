package com.kg.museumly.data.local

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.kg.museumly.domain.model.AuthSession
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.time.DateTimeException
import java.time.Instant

// Not a data class: a generated toString would print the tokens.
@Serializable
private class StoredAuthSession(
    val userId: String,
    val googleSub: String,
    val accessToken: String,
    val refreshToken: String,
    val refreshExpiresAt: String,
)

/** The plain JSON form. AeadSerializer encrypts it before it reaches the disk. */
internal object AuthSessionSerializer : Serializer<AuthSession?> {
    private val storedSerializer: KSerializer<StoredAuthSession?> = StoredAuthSession.serializer().nullable

    override val defaultValue: AuthSession? = null

    override suspend fun readFrom(input: InputStream): AuthSession? {
        val text: String = input.readBytes().decodeToString()
        try {
            val stored: StoredAuthSession = Json.decodeFromString(storedSerializer, text) ?: return null
            return AuthSession(
                userId = stored.userId,
                googleSub = stored.googleSub,
                accessToken = stored.accessToken,
                refreshToken = stored.refreshToken,
                refreshExpiresAt = Instant.parse(stored.refreshExpiresAt),
            )
        } catch (e: SerializationException) {
            // No cause attached: its message can quote the tokens.
            throw CorruptionException("Session is not readable JSON")
        } catch (e: DateTimeException) {
            throw CorruptionException("Session has an unreadable expiry")
        }
    }

    override suspend fun writeTo(t: AuthSession?, output: OutputStream) {
        var stored: StoredAuthSession? = null
        if (t != null) {
            stored = StoredAuthSession(
                userId = t.userId,
                googleSub = t.googleSub,
                accessToken = t.accessToken,
                refreshToken = t.refreshToken,
                refreshExpiresAt = t.refreshExpiresAt.toString(),
            )
        }
        output.write(Json.encodeToString(storedSerializer, stored).encodeToByteArray())
    }
}
