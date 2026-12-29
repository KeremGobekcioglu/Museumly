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
    /**
     * Signed in means local data has an owner, so this can never disagree with currentUserId().
     * - save(session) emits true, even once its access token has expired.
     * - clear() emits false, and so does reaching refreshExpiresAt.
     * - The nav graph, the favorites prompt and profile all collect this one flow. Nobody sets a boolean by hand.
     */
    override val isSignedIn: Flow<Boolean> = authTokenStore.currentUserId().map { userId: String ->
        return@map userId != GUEST_USER_ID
    }

    override val signedInUserId: Flow<String?>
        get() {
            TODO("Account deletion, step 4")
        }

    override suspend fun finishDeletion(): DeletionResult {
        TODO("Account deletion, step 4")
    }

    override suspend fun signInAnyway(): LoginResult {
        TODO("Account deletion, step 4")
    }

    override suspend fun loginWithGoogle(idToken: String): LoginResult {
        val response : LoginResponse = try {
            museumlyApi.loginWithGoogle(GoogleLoginRequest(idToken))
        } catch (e: HttpException) {
            Log.e(TAG, "Backend rejected login: ${e.code()}")
            return LoginResult.FAILED
        } catch (e: IOException) {
            Log.e(TAG, "Network error during login", e)
            return LoginResult.FAILED
        } catch (e: SerializationException) {
            // Class name only: the message can quote the response, tokens included.
            Log.e(TAG, "Unreadable login response: ${e.javaClass.simpleName}")
            return LoginResult.FAILED
        }
        val session: AuthSession? = response.toAuthSession()
        if (session == null) {
            Log.e(TAG, "Login response has unusable values")
            return LoginResult.FAILED
        }
        // Drop the previous account's cached profile before the new token is live.
        profileRepository.clear()
        try {
            authTokenStore.save(session)
        } catch (e: IOException) {
            Log.e(TAG, "Could not save the session: ${e.javaClass.simpleName}")
            return LoginResult.FAILED
        }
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