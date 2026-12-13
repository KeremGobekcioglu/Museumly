package com.kg.museumly.data.local

import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.domain.model.Section
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedPositionSourceTest {

    @Test
    fun `the saved position only moves forward`() = runBlocking {
        val source = FeedPositionSource(ApplicationProvider.getApplicationContext())

        source.setFrontier(Section.ASIA, 12)
        source.setFrontier(Section.ASIA, 11)
        assertEquals(12, source.getFrontier(Section.ASIA))

        source.setFrontier(Section.ASIA, 13)
        assertEquals(13, source.getFrontier(Section.ASIA))
    }
}
