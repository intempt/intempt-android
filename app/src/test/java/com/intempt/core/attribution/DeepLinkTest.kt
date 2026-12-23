@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core.attribution

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.intempt.core.autocapture.deepLink.DeepLinkTracker
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.IntemptEventManagerService
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.services.StorageManagerService
import com.intempt.core.services.UtilsService
import com.intempt.core.services.eventPool.EventPoolManagerService
import com.intempt.core.types.DispatchEventProps
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** `Deep link opened`: only the allow-listed parameters leave the device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DeepLinkTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var config: ConfigManagerService
    private lateinit var eventPool: EventPoolManagerService
    private lateinit var tracker: DeepLinkTracker

    @Before
    fun setUp() {
        config = ConfigManagerService(context)
        val logger = LoggerManagerService(config)
        val utils = UtilsService(logger)
        val storage = StorageManagerService(context, utils, Dispatchers.Unconfined)
        storage.ensureProfileId()
        eventPool = mock()
        whenever(eventPool.dispatchEvent(any(), any())).thenReturn(true)
        tracker =
            DeepLinkTracker(
                context,
                eventPool,
                IntemptEventManagerService(context, storage, utils, config),
                config,
                utils,
            )
    }

    private fun view(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link))

    private fun data(link: String): Map<*, *>? = DeepLinkTracker.parse(Uri.parse(link))

    @Test
    fun `keeps each listed parameter and strips the rest`() {
        val data =
            data(
                "https://u:p@shop.example/a/b?gclid=g&gbraid=gb&wbraid=wb&fbclid=f&utm_source=s&utm_medium=m" +
                    "&utm_campaign=c&utm_content=k&utm_term=t&email=x#frag",
            )

        assertEquals(
            mapOf(
                "url" to "https://shop.example/a/b",
                "gclid" to "g",
                "gbraid" to "gb",
                "wbraid" to "wb",
                "fbclid" to "f",
                "utm_source" to "s",
                "utm_medium" to "m",
                "utm_campaign" to "c",
                "utm_content" to "k",
            ),
            data,
        )
    }

    @Test
    fun `a link with no listed parameter, or an opaque one, gives nothing`() {
        assertNull(data("https://shop.example/a?utm_term=t&q=1"))
        assertNull(data("mailto:a@b.example?gclid=g"))
    }

    @Test
    fun `a value over 512 characters is dropped, not cut`() {
        assertNull(data("myapp://open?gclid=" + "a".repeat(513)))
        assertEquals("a".repeat(512), data("myapp://open?gclid=" + "a".repeat(512))!!["gclid"])
    }

    @Test
    fun `sends Deep link opened once per intent`() {
        val intent = view("myapp://open?gclid=abc")

        assertTrue(tracker.handle(intent))
        assertTrue(tracker.handle(intent))

        val props = argumentCaptor<DispatchEventProps>()
        verify(eventPool, times(1)).dispatchEvent(props.capture(), any())
        assertEquals("Deep link opened", props.firstValue.eventName)
    }

    @Test
    fun `ignores a non-VIEW intent and a null one`() {
        assertFalse(tracker.handle(null))
        assertFalse(tracker.handle(Intent(Intent.ACTION_SEND, Uri.parse("myapp://open?gclid=abc"))))
        verify(eventPool, never()).dispatchEvent(any(), any())
    }

    @Test
    fun `opted out sends nothing`() {
        config.isUserOptIn = false

        assertFalse(tracker.handle(view("myapp://open?gclid=abc")))
        verify(eventPool, never()).dispatchEvent(any(), any())
    }
}
