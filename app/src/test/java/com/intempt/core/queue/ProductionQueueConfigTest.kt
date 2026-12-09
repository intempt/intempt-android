package com.intempt.core.queue

import androidx.test.core.app.ApplicationProvider
import com.intempt.core.FAKE_SOURCE_TOKEN
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProductionQueueConfigTest {
    @Test
    fun `the queue config the SDK builds carries the Source authorization of the runtime token`() {
        val config = productionQueueConfig(ApplicationProvider.getApplicationContext(), FAKE_SOURCE_TOKEN)

        assertEquals("Source $FAKE_SOURCE_TOKEN", config.authorization)
    }
}
