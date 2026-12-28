package com.kg.museumly.data.remote.museumly


import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.DeletionStoreInterface
import com.kg.museumly.domain.ProfileStoreInterface
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import javax.inject.Inject
import android.util.Log
import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.first
import java.io.IOException
private const val BEARER: String = "Bearer "
private const val MAX_PROBLEM_BYTES: Long = 64 * 1024L
private const val TAG: String = "SessionAuthenticator"
/** OkHttp calls this after a 401. A returned request is sent again; null passes the 401 on. */
class SessionAuthenticator @Inject constructor(
    private val refresher: SessionRefresher,
    private val store: AuthTokenStoreInterface,
    private val json: Json,
    private val deletionStore: DeletionStoreInterface,
    private val profileStore: ProfileStoreInterface,
): Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        // No token was sent: login, or a public path.
        val header: String = response.request.header("Authorization") ?: return null
        val sentToken: String = header.removePrefix(BEARER)

        // peekBody copies the body, so the caller can still read it.
        val code: String? = readProblemCode(json, response.peekBody(MAX_PROBLEM_BYTES).string())
        if (code == "USER_NOT_FOUND") {
            // The account is gone, so a new token can't help. Null passes the 401 on.
            runBlocking { endDeletedAccount(sentToken) }
            return null
        }
        if (code != "UNAUTHORIZED" || response.priorResponse?.code == 401) {
            return null
        }
        val freshToken: String = refresher.freshToken(sentToken) ?: return null
        // AuthInterceptor doesn't run for this second try, so set the header here.
        return response.request.newBuilder()
            .header("Authorization", BEARER + freshToken)
            .build()
    }

    /**
     * Saves a record first and closes the session second. finishLocalWork cleans the phone later.
     * Never clean from here: a sync may hold its lock while it waits for this very request.
     */
    private suspend fun endDeletedAccount(sentToken: String) {
        try {
            val session: AuthSession? = store.session.first()
            // The answer is about the user of the sent token. Bora may be signed in by now.
            if (session != null && session.userId == readJwtSubject(sentToken)) {
                saveAlreadyDeleted(session)
            }
        } catch (e: IOException) {
            // Keep the session open: the next request gets the same answer and tries again.
            Log.w(TAG, "Deleted account not saved: ${e.javaClass.simpleName}")
            return
        }
        // Closes only the session that uses this token.
        store.clearIf(sentToken)
    }

    private suspend fun saveAlreadyDeleted(session: AuthSession) {
        val cached: UserProfile? = profileStore.profile.first()
        // The cached profile can belong to someone else. Then save no email and no photo.
        var email: String? = null
        var photoUrl: String? = null
        if (cached != null && cached.id == session.userId) {
            email = cached.email
            photoUrl = cached.pictureUrl
        }
        deletionStore.addAlreadyDeleted(session, email, photoUrl)
    }
}