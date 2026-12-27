package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.model.AuthSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Refreshes the session, one request at a time. A second refresh with the same token would end the session. */
@Singleton
class SessionRefresher @Inject constructor(
    private val store: AuthTokenStoreInterface,
    private val api: RefreshApi,
    private val json: Json
) {
    // Only one thread at a time may be inside synchronized(gate).
    private val gate = Any()
    // Counts failed refreshes, so a waiting request can see that the one before it failed.
    private val failures = AtomicInteger(0)

    /** The new access token, or null when the session is over. IOException means: try again later. */
    fun freshToken(rejectedToken: String) : String?
    {
        // Read before the wait, to compare after it.
        val failuresBefore = failures.get()
        synchronized(gate)
        {
            // Read after the wait: another request may have refreshed already.
            val current: AuthSession? = runBlocking { store.session.first() }
            // Signed out, or another account signed in: this request gets no token.
            if (current == null || current.userId != readJwtSubject(rejectedToken)) {
                return null
            }
            // Already refreshed while we waited: use that token, no second server call.
            if (current.accessToken != rejectedToken) {
                return current.accessToken
            }
            // The refresh we waited for failed. Share that result instead of trying one by one.
            if (failures.get() != failuresBefore) {
                throw IOException("A refresh just failed")
            }
            try {
                return refresh(current)
            } catch (e: IOException) {
                failures.incrementAndGet()
                throw e
            }
        }
    }

    /** Asks the server for new tokens and saves them. Call only while holding the gate. */
    private fun refresh(current: AuthSession): String? {
        val response: Response<RefreshResponse> = try {
            api.refresh(RefreshRequest(current.refreshToken)).execute()
        } catch (e: SerializationException) {
            // No cause: its message can quote the tokens.
            throw IOException("Unreadable refresh response")
        }
        if (response.code() == 401) {
            val code: String? = readProblemCode(json, response.errorBody()?.string().orEmpty())
            // Only this code means the session is really over.
            if (code == "INVALID_REFRESH_TOKEN") {
                runBlocking { store.clearIf(current.accessToken) }
                return null
            }
        }
        // 429, 5xx or anything unexpected: keep the session.
        val body: RefreshResponse = response.body()
            ?: throw IOException("Refresh failed: HTTP ${response.code()}")
        val next: AuthSession = body.toSession(current)
            ?: throw IOException("Unusable refresh response")
        val saved: Boolean = runBlocking { store.replaceIf(current.refreshToken, next) }
        // The user signed out or switched account during the call: drop the new tokens.
        if (!saved) {
            return null
        }
        return next.accessToken
    }

    /** Runs the action while no refresh is running. Blocks the thread: call it on Dispatchers.IO. */
    fun <T> whileNoRefresh(action: suspend () -> T): T {
        synchronized(gate) {
            // The action must not call the backend: a 401 there would wait for this same gate.
            return runBlocking { action() }
        }
    }
}