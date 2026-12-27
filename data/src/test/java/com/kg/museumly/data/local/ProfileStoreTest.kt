package com.kg.museumly.data.local

import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.di.NetworkModule
import com.kg.museumly.data.testutil.profileFor
import com.kg.museumly.domain.model.UserProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        store.save(ali)

        store.clearIf("bora")
        assertEquals(ali, store.profile.first())

        store.clearIf("ali")
        assertNull(store.profile.first())
    }
}
