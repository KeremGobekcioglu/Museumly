package com.kg.museumly.data

import android.util.Log
import com.kg.museumly.data.local.isJwtUsable
import com.kg.museumly.data.remote.museumly.GoogleLoginRequest
import com.kg.museumly.data.remote.museumly.LoginResponse
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthRepository
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.LibrarySyncScheduler
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject


private const val TAG: String = "AuthRepository"


class AuthRepositoryImpl @Inject constructor(
    private val museumlyApi: MuseumlyApi,
    private val authTokenStore: AuthTokenStoreInterface,
    private val profileRepository: ProfileRepository,
    private val syncScheduler: LibrarySyncScheduler
) : AuthRepository
{
    /**
     * The flow runs like this:
     * - save(token) writes the file, so token emits the new string and isSignedIn emits true.
     * save() no longer always means true: a stored but expired token now emits false.
     * - clear() removes the key, so token emits null and isSignedIn emits false.
     * - The nav graph, the favorites prompt and profile all collect this one flow. Nobody sets a boolean by hand.
     */
    override val isSignedIn: Flow<Boolean> = authTokenStore.token.map { token: String? ->
        if (token == null) {
            return@map false
        }
        val nowSeconds: Long = System.currentTimeMillis() / 1000
        return@map isJwtUsable(token, nowSeconds)
    }
    override suspend fun loginWithGoogle(idToken: String): Boolean {
        val response : LoginResponse = try {
            museumlyApi.loginWithGoogle(GoogleLoginRequest(idToken))
        } catch (e: HttpException) {
            Log.e(TAG, "Backend rejected login: ${e.code()}")
            return false
        } catch (e: IOException) {
            Log.e(TAG, "Network error during login", e)
            return false
        }
        // Drop the previous account's cached profile before the new token is live.
        profileRepository.clear()
        authTokenStore.save(response.accessToken)
        // The backend updates name/photo on every sign-in, so fetch now.
        val refreshed: ApiResult<UserProfile> = profileRepository.refresh()
        // Rejected won't fix itself, so don't stay half signed in. Failed keeps the good token.
        if (refreshed is ApiResult.Rejected) {
            signOut()
            return false
        }
        syncScheduler.requestNow()
        return true
    }

    override suspend fun signOut() {
        authTokenStore.clear()
        profileRepository.clear()
    }
}