package com.kg.museumly.data

import android.util.Log
import com.kg.museumly.data.local.currentUserId
import com.kg.museumly.data.remote.museumly.MuseumlyApi
import com.kg.museumly.data.remote.museumly.toUserProfile
import com.kg.museumly.domain.ApiResult
import com.kg.museumly.domain.AuthTokenStoreInterface
import com.kg.museumly.domain.ProfileRepository
import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import java.io.IOException
import java.time.format.DateTimeParseException
import javax.inject.Inject

private const val TAG: String = "ProfileRepository"

class ProfileRepositoryImpl @Inject constructor(
    private val museumlyApi: MuseumlyApi,
    private val profileStore: ProfileStoreInterface,
    private val authTokenStore: AuthTokenStoreInterface,
) : ProfileRepository {

    override val profile: Flow<UserProfile?> = profileStore.profile

    // On failure the cache is left as it is: a stale ticket beats an empty one.
    override suspend fun refresh(): ApiResult<UserProfile> {
        val profile: UserProfile = try {
            museumlyApi.getMe().toUserProfile()
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            Log.e(TAG, "/me failed: ${e.code()}")
            // On a 401 SessionAuthenticator already refreshed or ended the session if it could; 429 and 5xx may pass on retry.
            return if (e.code() == 429 || e.code() in 500..599) ApiResult.Failed(e) else ApiResult.Rejected("HTTP ${e.code()}")
        } catch (e: IOException) {
            Log.e(TAG, "Network error on /me", e)
            return ApiResult.Failed(e)
        } catch (e: SerializationException) {
            Log.e(TAG, "Unreadable /me body", e)
            return ApiResult.Rejected("Unreadable body")
        } catch (e: DateTimeParseException) {
            Log.e(TAG, "Bad createdAt from /me", e)
            return ApiResult.Rejected("Bad createdAt")
        }
        // The user may have signed out or switched account while /me was loading.
        val saved: Boolean = profileStore.saveIf(profile) {
            // Runs inside the write: is this profile still the signed-in user's?
            return@saveIf profile.id == authTokenStore.currentUserId().first()
        }
        if (!saved) {
            return ApiResult.Failed(IllegalStateException("Account changed during /me"))
        }
        return ApiResult.Success(profile)
    }

    override suspend fun clear() {
        profileStore.clear()
    }

    // Sign-out, a refused refresh, the deadline of the session or a deletion: all of them change the owner,
    // so this one place covers every way a login can end. Favorites and shares are not touched.
    override suspend fun observeOwner() {
        authTokenStore.currentUserId().collect {
            // The value only says that something changed. Who is signed in is asked again inside the write.
            removeProfileOfOthers()
        }
    }

    private suspend fun removeProfileOfOthers() {
        try {
            profileStore.clearUnless { cachedUserId: String ->
                // Read now, not earlier: Ali may have signed in again before this write runs.
                return@clearUnless cachedUserId == authTokenStore.currentUserId().first()
            }
        } catch (e: IOException) {
            // Not thrown, or the collecting would end. The next change of the owner tries again.
            Log.w(TAG, "Profile of an ended login not removed: ${e.javaClass.simpleName}")
        }
    }
}
