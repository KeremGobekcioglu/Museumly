package com.kg.museumly.data

import android.util.Log
import com.kg.museumly.data.local.GUEST_USER_ID
import com.kg.museumly.data.local.currentUserId
import com.kg.museumly.data.remote.museumly.GoogleLoginRequest
import com.kg.museumly.data.remote.museumly.LoginResponse
import com.kg.museumly.data.remote.museumly.LogoutRequest
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.data.remote.museumly.toAuthSession
import com.kg.museumly.domain.AccountDeletion
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.DeletionResult
import com.kg.museumly.domain.LibrarySyncScheduler
import com.kg.museumly.domain.LoginResult
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.AuthSession
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject


private const val TAG: String = "AuthRepository"


class AuthRepositoryImpl @Inject constructor(
    private val museumlyApi: MuseumlyApi,
    private val authTokenStore: AuthTokenStoreInterface,
    private val profileRepository: ProfileRepository,
    private val syncScheduler: LibrarySyncScheduler,
    private val accountDeletion: AccountDeletion,
) : AuthRepository
{
    // A login that waits for the answer to ASK_TO_FINISH. Only in memory: it was never opened.
    // Atomic, so that only one of the two answers can take it out.
    private val waitingLogin: AtomicReference<AuthSession?> = AtomicReference(null)

    /**
     * Signed in means local data has an owner, so this can never disagree with currentUserId().
     * - save(session) emits true, even once its access token has expired.
     * - clear() emits false, and so does reaching refreshExpiresAt.
     * - The nav graph, the favorites prompt and profile all collect this one flow. Nobody sets a boolean by hand.
     */
    override val isSignedIn: Flow<Boolean> = authTokenStore.currentUserId().map { userId: String ->
        return@map userId != GUEST_USER_ID
    }

    override val signedInUserId: Flow<String?> = authTokenStore.currentUserId().map { userId: String ->
        if (userId == GUEST_USER_ID) {
            return@map null
        }
        return@map userId
    }

    override suspend fun finishDeletion(): DeletionResult {
        // Taken out before anything else, so it works only once, also when we turn out to be offline.
        val session: AuthSession = waitingLogin.getAndSet(null) ?: return DeletionResult.NEEDS_SIGN_IN
        return accountDeletion.requestWith(session)
    }

    override suspend fun signInAnyway(): LoginResult {
        val session: AuthSession = waitingLogin.getAndSet(null) ?: return LoginResult.FAILED
        // Not through guardLogin: the reminder is still there, so it would only ask again.
        if (!openSession(session)) {
            return LoginResult.FAILED
        }
        return finishLogin()
    }

    override suspend fun loginWithGoogle(idToken: String): LoginResult {
        // First step: from now on nobody may answer the question of an older login.
        waitingLogin.set(null)
        var answered: AuthSession? = null
        val result: LoginResult = accountDeletion.guardLogin(
            login = {
                answered = askServer(idToken)
                return@guardLogin answered
            },
            open = { session: AuthSession ->
                return@guardLogin openSession(session)
            },
        )
        // From here on the deletion lock is free again. retryPending needs it, and /me may take long.
        if (result == LoginResult.ASK_TO_FINISH) {
            waitingLogin.set(answered)
        }
        if (result == LoginResult.STILL_DELETING) {
            // The user is waiting for this deletion right now, so don't leave it for the next visit.
            accountDeletion.retryPending()
        }
        if (result == LoginResult.SIGNED_IN) {
            return finishLogin()
        }
        return result
    }

    /** Asks the server only, saves nothing. Null when there is no usable answer. */
    private suspend fun askServer(idToken: String): AuthSession? {
        val response : LoginResponse = try {
            museumlyApi.loginWithGoogle(GoogleLoginRequest(idToken))
        } catch (e: HttpException) {
            Log.e(TAG, "Backend rejected login: ${e.code()}")
            return null
        } catch (e: IOException) {
            Log.e(TAG, "Network error during login: ${e.javaClass.simpleName}")
            return null
        } catch (e: SerializationException) {
            // Class name only: the message can quote the response, tokens included.
            Log.e(TAG, "Unreadable login response: ${e.javaClass.simpleName}")
            return null
        }
        val session: AuthSession? = response.toAuthSession()
        if (session == null) {
            Log.e(TAG, "Login response has unusable values")
        }
        return session
    }

    /** From here on the user is signed in. False when the phone could not save it. */
    private suspend fun openSession(session: AuthSession): Boolean {
        try {
            // Drop the previous account's cached profile before the new token is live.
            profileRepository.clear()
            authTokenStore.save(session)
        } catch (e: IOException) {
            Log.e(TAG, "Could not save the session: ${e.javaClass.simpleName}")
            return false
        }
        return true
    }

    /** What every sign-in does after its session was opened. */
    private suspend fun finishLogin(): LoginResult {
        // The backend updates name/photo on every sign-in, so fetch now.
        val refreshed: ApiResult<UserProfile> = profileRepository.refresh()
        // Rejected won't fix itself, so don't stay half signed in. Failed keeps the good token.
        if (refreshed is ApiResult.Rejected) {
            signOut()
            return LoginResult.FAILED
        }
        syncScheduler.requestNow()
        return LoginResult.SIGNED_IN
    }

    override suspend fun signOut() {

        // Read it before deleting it: the server needs the refresh token.
        val session: AuthSession? = authTokenStore.session.first()
        // Phone first, so sign-out is instant and works offline.
        authTokenStore.clear()
        profileRepository.clear()
        if (session != null) {
            endServerSession(session.refreshToken)
        }
    }

    /**
     * One try. If it fails, the server session stays valid until it expires.
     *
     * Why NonCancellable? ProfileViewModel starts the sign-out in viewModelScope.
     * If that screen closes, its coroutines are cancelled, and the request would be too.
     * This line lets it finish. It can't hang, because your client stops every request after 10 seconds.
     */
    private suspend fun endServerSession(refreshToken: String)
    {
        try {
            // Leaving the Profile screen must not cancel this request.
            withContext(NonCancellable)
            {
                val response: Response<Unit> = museumlyApi.logout(LogoutRequest(refreshToken))
                if (!response.isSuccessful) {
                    Log.w(TAG, "Logout answered HTTP ${response.code()}")
                }
            }
        }
        catch (e: IOException)
        {
            Log.w(TAG, "Logout did not reach the server: ${e.javaClass.simpleName}")
        }
    }
}