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

private const val BEARER: String = "Bearer "
private const val MAX_PROBLEM_BYTES: Long = 64 * 1024L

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
            // The account is gone, a new token can't help. Library rows stay.
            runBlocking { store.clearIf(sentToken) }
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
}