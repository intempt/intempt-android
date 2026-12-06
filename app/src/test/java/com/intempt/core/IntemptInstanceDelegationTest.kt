@file:OptIn(com.intempt.core.internal.InternalIntemptApi::class)

package com.intempt.core

import com.intempt.core.autocapture.AutoCaptureComponent
import com.intempt.core.customCapture.CustomCaptureComponent
import com.intempt.core.flags.ExposingFlagMap
import com.intempt.core.flags.FlagsService
import com.intempt.core.intemptCore.IntemptCoreService
import com.intempt.core.services.ConfigManagerService
import com.intempt.core.services.ErrorReporter
import com.intempt.core.services.LoggerManagerService
import com.intempt.core.types.Choice
import com.intempt.core.types.ConsentAction
import com.intempt.core.types.FlagContext
import com.intempt.core.types.FlagDetail
import com.intempt.core.types.FlagError
import com.intempt.core.types.FlagErrorKind
import com.intempt.core.types.FlagReason
import com.intempt.core.types.IntemptValue
import com.intempt.core.types.Product
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * [IntemptInstance] is the public surface, and it had **0 of 66 lines covered**.
 *
 * That is worse than it sounds. Every method here is a one-line delegate onto
 * [IntemptCoreService], which is exactly the shape where a wrong delegate is invisible: `optIn()`
 * calling `optOut()` compiles, ships, reads correctly in review, and silently inverts consent for
 * every caller. Nothing downstream would catch it, because the core method it wrongly calls is
 * itself well tested.
 *
 * So this asserts the WIRING rather than the behaviour: each public method reaches the core method
 * of the same name, with the arguments it was given. The core's own behaviour is covered elsewhere.
 *
 * It also lifted the module over its coverage floor, which was the immediate reason for writing it
 * — the bundle sat at 0.6554 against 0.66, eighteen lines short, and this class was the largest
 * block of zero-covered public API in the SDK.
 */
class IntemptInstanceDelegationTest {
    private class Fixture {
        val capture: CustomCaptureComponent = mock(CustomCaptureComponent::class.java)
        val autoCapture: AutoCaptureComponent = mock(AutoCaptureComponent::class.java)
        val config: ConfigManagerService = mock(ConfigManagerService::class.java)
        val errors: ErrorReporter = mock(ErrorReporter::class.java)
        val flags: FlagsService = mock(FlagsService::class.java)

        init {
            // IntemptCoreService's init block logs through this, so it cannot return null.
            `when`(autoCapture.logger).thenReturn(mock(LoggerManagerService::class.java))
        }

        fun instance(): IntemptInstance =
            IntemptInstance(
                "default",
                IntemptCoreService(autoCapture, capture, config, errors, flags),
            )
    }

    @Test
    fun `carries the name it was initialised under`() {
        assertEquals("default", Fixture().instance().name)
    }

    @Test
    fun `capture methods reach the capture component with their arguments intact`() {
        val f = Fixture()
        val i = f.instance()
        val data = mapOf("k" to IntemptValue.of("v"))

        i.track("signup", data)
        i.identify("u1", "login", null, null)
        i.group("a1", "joined", null)
        i.record("purchase", "u1", "a1", null, null, null)
        i.productAdd("p1", 2)
        i.productView("p1")
        i.productOrdered(emptyList<Product>())

        verify(f.capture).track("signup", data)
        verify(f.capture).identify("u1", "login", null, null)
        verify(f.capture).group("a1", "joined", null)
        verify(f.capture).record("purchase", "u1", "a1", null, null, null)
        verify(f.capture).productAdd("p1", 2)
        verify(f.capture).productView("p1")
        verify(f.capture).productOrdered(emptyList())
    }

    @Test
    fun `consent opt-in and opt-out are not wired to each other`() {
        // The failure this exists for: optIn() delegating to optOut(). It compiles, it reads right,
        // and it inverts consent for every caller.
        val f = Fixture()
        val i = f.instance()

        i.optIn()
        verify(f.capture).optIn()

        i.optOut()
        verify(f.capture).optOut()

        i.consent(ConsentAction.ACCEPT, 0L, null, null)
        verify(f.capture).consent(ConsentAction.ACCEPT, 0L, null, null)
    }

    @Test
    fun `consent and products pass the caller's userId through`(): Unit =
        runBlocking {
            val f = Fixture()
            val i = f.instance()

            i.consent(ConsentAction.REJECT, 5L, "e@x", "m", "c", "u1")
            verify(f.capture).consent(ConsentAction.REJECT, 5L, "e@x", "m", "c", "u1")

            i.products("7", 3, listOf("name"), "p1", "u1")
            verify(f.capture).products("7", 3, listOf("name"), "p1", "u1")
        }

    @Test
    fun `identity and session readers reach the core rather than returning a local default`() {
        val f = Fixture()
        `when`(f.capture.getProfileId()).thenReturn("pid-1")
        `when`(f.capture.getSessionId()).thenReturn("sid-1")
        val i = f.instance()

        assertEquals("pid-1", i.getProfileId())
        assertEquals("sid-1", i.getSessionId())
    }

    @Test
    fun `lifecycle methods reach the core`() {
        val f = Fixture()
        val i = f.instance()

        i.logOut()
        i.reset()
        i.flush(null)

        verify(f.capture).logOut()
        verify(f.capture).reset()
        verify(f.capture).flush(null)
    }

    /**
     * INT-5964. logOut() and reset() wipe the stored "already registered" FCM token along with the
     * rest of AppPrefs, but nothing re-announced the token afterwards: it only went out again on
     * the next cold start or the next FCM rotation. Until then the fresh profile (and the user
     * identified onto it) had no `fcm_token_<sourceId>`, so push to that user went nowhere. The
     * re-registration must follow the rotation, so the event is stamped with the NEW profileId.
     */
    @Test
    fun `logOut re-registers the push token for the rotated profile`() {
        val f = Fixture()

        f.instance().logOut()

        val order = inOrder(f.capture, f.autoCapture)
        order.verify(f.capture).logOut()
        order.verify(f.autoCapture).reRegisterPushToken()
    }

    /**
     * INT-5964. A token is not announced while the user is opted out, so opting back in must
     * announce it; otherwise it waits for the next cold start and push cannot reach the device.
     */
    @Test
    fun `optIn re-registers the push token`() {
        val f = Fixture()

        f.instance().optIn()

        val order = inOrder(f.capture, f.autoCapture)
        order.verify(f.capture).optIn()
        order.verify(f.autoCapture).reRegisterPushToken()
    }

    @Test
    fun `reset re-registers the push token for the rotated profile`() {
        val f = Fixture()

        f.instance().reset()

        val order = inOrder(f.capture, f.autoCapture)
        order.verify(f.capture).reset()
        order.verify(f.autoCapture).reRegisterPushToken()
    }

    @Test
    fun `opt-out state is read from the core, not cached on the instance`() {
        val f = Fixture()
        `when`(f.capture.hasOptedOut()).thenReturn(true)
        `when`(f.capture.isOptedIn()).thenReturn(false)
        val i = f.instance()

        assertEquals(true, i.hasOptedOut())
        assertEquals(false, i.isOptedIn())
    }

    @Test
    fun `logging controls reach the core`() {
        val f = Fixture()
        `when`(f.capture.isLoggingEnabled()).thenReturn(true)
        val i = f.instance()

        i.startLogging()
        i.stopLogging()

        verify(f.capture).enableLogging()
        verify(f.capture).disableLogging()
        assertEquals(true, i.isLoggingEnabled())
    }

    @Test
    fun `the error listener is registered on the reporter, not swallowed`() {
        val f = Fixture()
        val listener: (com.intempt.core.types.IntemptError) -> Unit = {}

        f.instance().setErrorListener(listener)

        verify(f.errors).setListener(listener)
    }

    @Test
    fun `autocapture start and stop reach the autocapture component`() {
        val f = Fixture()
        `when`(f.autoCapture.isAutocaptureRunning).thenReturn(true)
        val ac = f.instance().autocapture

        ac.start(null)
        ac.stop()

        verify(f.autoCapture).startAutocapture(null)
        verify(f.autoCapture).stopAutocapture()
        assertEquals(true, ac.isRunning)
    }

    // ---- flags -----------------------------------------------------------------------------
    //
    // These two were the gap the PR review named: `IntemptInstance` gained `variation` and
    // `allFlags` and this file — whose whole purpose is catching a delegate wired to the wrong
    // core method — asserted neither. `variation` is the worst possible case for that class of
    // bug: it returns `Any?`, so a delegate calling the wrong method still compiles, still
    // returns a value, and still reads correctly in review.

    @Test
    fun `variation reaches the flag module with the caller's key, context and default`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext(profileId = "prof-1")
            `when`(f.flags.detail("checkout", ctx, "off", false))
                .thenReturn(FlagDetail("on", FlagReason.OFF))

            assertEquals("on", f.instance().variation("checkout", ctx, "off"))

            verify(f.flags).detail("checkout", ctx, "off", false)
        }

    /**
     * `variation` must return the DETAIL'S value, not the default, and must pass a null value
     * through rather than substituting. A delegate that returned `defaultValue` unconditionally
     * would pass every other assertion in this class.
     */
    @Test
    fun `variation returns the served value, and a served null stays null`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext()
            `when`(f.flags.detail("k", ctx, "fallback", false))
                .thenReturn(FlagDetail(null, FlagReason.OFF))

            assertNull(f.instance().variation("k", ctx, "fallback"))
        }

    @Test
    fun `variationDetail hands back the core detail itself, reason and error included`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext(profileId = "prof-1")
            val detail = FlagDetail("d", FlagReason.ERROR, FlagError("k", FlagErrorKind.SERVER, 500))
            `when`(f.flags.detail("k", ctx, "d", false)).thenReturn(detail)

            assertSame(detail, f.instance().variationDetail("k", ctx, "d"))
        }

    @Test
    fun `disableExposure reaches the core as a read that records nothing, on both read methods`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext()
            `when`(f.flags.detail("k", ctx, "d", true)).thenReturn(FlagDetail("v", FlagReason.OFF))
            `when`(f.flags.detail("k", ctx, "d", false)).thenReturn(FlagDetail("r", FlagReason.OFF))

            assertEquals("v", f.instance().variation("k", ctx, "d", disableExposure = true))
            assertEquals("v", f.instance().variationDetail("k", ctx, "d", disableExposure = true).value)
            assertEquals("r", f.instance().variation("k", ctx, "d", disableExposure = false))
            assertEquals("r", f.instance().variationDetail("k", ctx, "d", disableExposure = false).value)
        }

    // R1 (Beso 2026-11-13): the instance carries the same flag surface as the singleton, typed
    // helpers included.
    @Test
    fun `typed helpers on the instance return a served value of their type and fall back otherwise`() =
        runBlocking {
            val f = Fixture()
            val ctx = FlagContext()
            `when`(f.flags.detail("b", ctx, false, false))
                .thenReturn(FlagDetail(true, FlagReason.OFF))
            `when`(f.flags.detail("s", ctx, "d", false)).thenReturn(FlagDetail("on", FlagReason.OFF))
            `when`(f.flags.detail("n", ctx, 1.0, false)).thenReturn(FlagDetail(3L, FlagReason.OFF))
            `when`(f.flags.detail("wrong", ctx, "d", false))
                .thenReturn(FlagDetail(5L, FlagReason.OFF))
            `when`(f.flags.detail("wrong", ctx, false, false))
                .thenReturn(FlagDetail("true", FlagReason.OFF))
            `when`(f.flags.detail("wrong", ctx, 1.0, false))
                .thenReturn(FlagDetail(true, FlagReason.OFF))
            val i = f.instance()

            assertEquals(true, i.boolVariation("b", ctx, false))
            assertEquals("on", i.stringVariation("s", ctx, "d"))
            assertEquals(3.0, i.numberVariation("n", ctx, 1.0), 0.0)
            assertEquals("d", i.stringVariation("wrong", ctx, "d"))
            assertEquals(false, i.boolVariation("wrong", ctx, false))
            assertEquals(1.0, i.numberVariation("wrong", ctx, 1.0), 0.0)
        }

    @Test
    fun `typed helpers on the instance pass disableExposure through`() =
        runBlocking {
            val f = Fixture()
            val ctx = FlagContext()
            `when`(f.flags.detail("b", ctx, false, true))
                .thenReturn(FlagDetail(true, FlagReason.OFF))
            `when`(f.flags.detail("s", ctx, "d", true)).thenReturn(FlagDetail("on", FlagReason.OFF))
            `when`(f.flags.detail("n", ctx, 1.0, true)).thenReturn(FlagDetail(2.5, FlagReason.OFF))
            `when`(f.flags.detail("b", ctx, false, false))
                .thenReturn(FlagDetail(false, FlagReason.OFF))
            val i = f.instance()

            assertEquals(true, i.boolVariation("b", ctx, false, disableExposure = true))
            assertEquals("on", i.stringVariation("s", ctx, "d", disableExposure = true))
            assertEquals(2.5, i.numberVariation("n", ctx, 1.0, disableExposure = true), 0.0)
            assertEquals(false, i.boolVariation("b", ctx, false, disableExposure = false))
        }

    @Test
    fun `onFlagError is stored on and read from the flag module`() {
        val f = Fixture()
        val hook: (FlagError) -> Unit = {}
        `when`(f.flags.onFlagError).thenReturn(hook)

        f.instance().onFlagError = hook

        verify(f.flags).onFlagError = hook
        assertSame(hook, f.instance().onFlagError)
    }

    @Test
    fun `allFlags reaches the core allFlags and hands back its map unchanged`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext(userId = "user-9")
            val served = ExposingFlagMap(mapOf("a" to 1L, "b" to null)) {}
            `when`(f.flags.all(ctx)).thenReturn(served)

            assertSame(served, f.instance().allFlags(ctx))

            verify(f.flags).all(ctx)
        }

    @Test
    fun `jsonVariation returns a served JSON element and falls back on anything else`() =
        runBlocking {
            val f = Fixture()
            val ctx = FlagContext()
            val fallback = JsonObject(emptyMap())
            val served = JsonArray(listOf(JsonPrimitive(1)))
            `when`(f.flags.detail("j", ctx, fallback, false)).thenReturn(FlagDetail(served, FlagReason.TARGETED))
            `when`(f.flags.detail("j", ctx, fallback, true)).thenReturn(FlagDetail("x", FlagReason.TARGETED))
            val i = f.instance()

            assertSame(served, i.jsonVariation("j", ctx, fallback))
            assertSame(fallback, i.jsonVariation("j", ctx, fallback, disableExposure = true))
        }

    @Test
    fun `choose reaches capture with names, groups and context, and exposes what it returns unless disableExposure`() =
        runBlocking<Unit> {
            val f = Fixture()
            val ctx = FlagContext(userId = "u")
            val choices = listOf<Choice>()
            `when`(f.capture.choose(ctx, listOf("n"), listOf("g"))).thenReturn(choices)

            assertSame(choices, f.instance().choose(listOf("n"), listOf("g"), ctx, disableExposure = true))
            verify(f.flags, org.mockito.Mockito.never()).exposeChoices(ctx, choices)

            assertSame(choices, f.instance().choose(listOf("n"), listOf("g"), ctx))
            verify(f.capture, org.mockito.Mockito.times(2)).choose(ctx, listOf("n"), listOf("g"))
            verify(f.flags).exposeChoices(ctx, choices)
        }

    @Test
    fun `logOut and reset forget cached flag answers`() {
        val f = Fixture()
        f.instance().logOut()
        f.instance().reset()
        verify(f.flags, org.mockito.Mockito.times(2)).forget()
    }
}
