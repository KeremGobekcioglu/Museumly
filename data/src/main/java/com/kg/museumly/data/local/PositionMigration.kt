package com.kg.museumly.data.local

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey

/** Drops, once, the keys saved under the old paging scheme. */
class PositionMigration(
    private val isStale: (Preferences.Key<*>) -> Boolean,
    private val afterwards: () -> Unit = {},
) : DataMigration<Preferences> {

    private val doneKey = booleanPreferencesKey("server_positions")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[doneKey] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val result = currentData.toMutablePreferences()
        for (key in currentData.asMap().keys) {
            if (isStale(key)) result.remove(key)
        }
        result[doneKey] = true
        return result
    }

    override suspend fun cleanUp() = afterwards()
}
