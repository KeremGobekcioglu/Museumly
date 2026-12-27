package com.kg.museumly.data.testutil

import com.kg.museumly.domain.LocalAccountDataCleaner
import com.kg.museumly.domain.NetworkMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class FakeLocalAccountDataCleaner(private val events: MutableList<String>) : LocalAccountDataCleaner {
    /** Every user id passed in, also when the run failed. */
    val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The photo of every request, in the same order. */
    val photoUrls: MutableList<String?> = Collections.synchronizedList(mutableListOf())

    /** By user id: cleaning that user throws this. */
    val failures: MutableMap<String, Exception> = ConcurrentHashMap()

    override suspend fun clean(userId: String, photoUrl: String?) {
        requested.add(userId)
        photoUrls.add(photoUrl)
        failures[userId]?.let { throw it }
        events.add("cleaned $userId")
    }
}

class FakeNetworkMonitor : NetworkMonitor {
    override val isOnline: MutableStateFlow<Boolean> = MutableStateFlow(true)
}

class MovableClock(@Volatile var now: Instant) : Clock() {
    override fun instant(): Instant {
        return now
    }

    override fun getZone(): ZoneId {
        return ZoneOffset.UTC
    }

    override fun withZone(zone: ZoneId): Clock {
        return this
    }
}
