package com.kg.museumly.data.local

import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.testutil.awaitDuring
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileStoreTest {

    // C3
    @Test
    fun clearIf_onlyClearsThatUsersProfile() = runTest {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        val ali: UserProfile = profileFor("ali", "https://example.org/ali.jpg")
        store.saveIf(ali) { true }

        store.clearIf("bora")
        assertEquals(ali, store.profile.first())

        store.clearIf("ali")
        assertNull(store.profile.first())
    }

    // P2
    @Test
    fun clearIf_waitsForASaveThatIsStillAsking() = runBlocking {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        withTimeout(10_000) {
            store.clear()
            val asked = CompletableDeferred<Unit>()
            val letAnswer = CompletableDeferred<Unit>()
            val saving: Deferred<Boolean> = async(Dispatchers.IO) {
                store.saveIf(profileFor("ali")) {
                    asked.complete(Unit)
                    letAnswer.await()
                    true
                }
            }
            asked.await()

            val clearing: Job = launch(Dispatchers.IO) { store.clearIf("ali") }
            // Correct code can never finish here, so the short wait can't make the test flaky.
            val clearedTooEarly: Boolean = withTimeoutOrNull(300) { clearing.join() } != null
            letAnswer.complete(Unit)

            assertTrue(saving.await())
            clearing.join()
            assertFalse("clearIf did not wait for the save", clearedTooEarly)
            assertNull(store.profile.first())
        }
    }

    // P2
    @Test
    fun saveIf_notAllowed_keepsTheOldCache() = runBlocking {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        store.clear()
        store.saveIf(profileFor("ali")) { true }

        assertFalse(store.saveIf(profileFor("bora")) { false })
        assertEquals(profileFor("ali"), store.profile.first())

        assertTrue(store.saveIf(profileFor("bora")) { true })
        assertEquals(profileFor("bora"), store.profile.first())
    }

    // X7
    @Test
    fun clearUnless_asksInsideTheWrite() = runBlocking {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        withTimeout(10_000) {
            store.clear()
            store.saveIf(profileFor("ali")) { true }
            val asked = CompletableDeferred<String>()
            val letAnswer = CompletableDeferred<Unit>()
            // Its own job: a failure must reach the test through awaitDuring.
            val clearing: Deferred<Unit> = async(Dispatchers.IO + SupervisorJob()) {
                store.clearUnless { userId: String ->
                    asked.complete(userId)
                    letAnswer.await()
                    false
                }
            }
            assertEquals("ali", awaitDuring(clearing) { asked.await() })

            // Bora's sign-in must wait, or this old answer would remove her profile.
            val saving: Deferred<Boolean> = async(Dispatchers.IO) { store.saveIf(profileFor("bora")) { true } }
            // Correct code can never finish here, so the short wait can't make the test flaky.
            val savedTooEarly: Boolean = withTimeoutOrNull(300) { saving.await() } != null
            letAnswer.complete(Unit)

            clearing.await()
            assertTrue(saving.await())
            assertFalse("The save did not wait for clearUnless", savedTooEarly)
            assertEquals(profileFor("bora"), store.profile.first())
        }
    }

    // X7
    @Test
    fun clearUnless_followsTheAnswer() = runBlocking {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        store.clear()
        store.saveIf(profileFor("ali")) { true }

        store.clearUnless { true }
        assertEquals(profileFor("ali"), store.profile.first())

        store.clearUnless { false }
        assertNull(store.profile.first())

        // Now it is empty.
        val asked: MutableList<String> = mutableListOf()
        store.clearUnless { userId: String -> asked.add(userId) }
        assertEquals(emptyList<String>(), asked)
        assertNull(store.profile.first())
    }

    // X7
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun clearUnless_removesAnUnreadableCache() = runBlocking {
        val store = ProfileStore(ApplicationProvider.getApplicationContext(), NetworkModule.provideJson())
        // Same file, other field names: like a cache from another app version.
        val otherFormat = ProfileStore(
            ApplicationProvider.getApplicationContext(),
            Json { namingStrategy = JsonNamingStrategy.SnakeCase },
        )
        store.clear()
        otherFormat.saveIf(profileFor("ali")) { true }
        assertNull(store.profile.first())
        assertEquals(profileFor("ali"), otherFormat.profile.first())

        store.clearUnless { true }

        assertNull(otherFormat.profile.first())
    }
}
