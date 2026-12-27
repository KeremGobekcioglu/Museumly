package com.kg.museumly.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kg.museumly.data.remote.museumly.MeResponse
import com.kg.museumly.data.remote.museumly.toMeResponse
import com.kg.museumly.data.remote.museumly.toUserProfile
import com.kg.museumly.domain.ProfileStoreInterface
import com.kg.museumly.domain.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

// Caches the last /me response as JSON, so the ticket shows offline and without a loading flash.
private val Context.profileStore: DataStore<Preferences> by preferencesDataStore(name = "profile_preferences")

@Singleton
class ProfileStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) : ProfileStoreInterface {

    private val profileKey = stringPreferencesKey("profile_json")

    override val profile: Flow<UserProfile?> = context.profileStore.data.map { prefs ->
        val raw: String = prefs[profileKey] ?: return@map null
        // A cache we can't read (older format) is the same as no cache.
        runCatching { json.decodeFromString<MeResponse>(raw).toUserProfile() }.getOrNull()
    }

    override suspend fun save(profile: UserProfile) {
        context.profileStore.edit { prefs ->
            prefs[profileKey] = json.encodeToString(MeResponse.serializer(), profile.toMeResponse())
        }
    }

    override suspend fun clear() {
        context.profileStore.edit { prefs -> prefs.remove(profileKey) }
    }

    override suspend fun clearIf(userId: String) {
        TODO("Account deletion, step 2")
    }
}
