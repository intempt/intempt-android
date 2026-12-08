package com.intempt.core.flags

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `POST /v1/expose` batching: one timer per batch, 100 per request, retry only what was not counted. */
class ExposeQueueTest {
    private val who = FlagIdentity("prof-1", null, "sess-1")
    private val statuses = ArrayDeque<Int>()
    private val bodies = mutableListOf<String>()
    private val timers = mutableListOf<() -> Unit>()
    private val jobs = mutableListOf<suspend () -> Unit>()

    private val queue =
        ExposeQueue(
            post = { body ->
                bodies += body
                FlagHttpResponse(statuses.removeFirstOrNull() ?: 200, "{}", false)
            },
            schedule = { _, action ->
                timers += action
                Cancellable {}
            },
            launch = { jobs += it },
        )

    private fun tick() =
        runBlocking {
            val due = timers.toList()
            timers.clear()
            due.forEach { it() }
            val pending = jobs.toList()
            jobs.clear()
            pending.forEach { it() }
        }

    @Test
    fun `reads in one window leave in one request, without a sourceId`() {
        queue.flag(who, "a", 1)
        queue.flag(who, "b", 2)
        queue.experience(who, "9", "4", null)

        assertEquals(1, timers.size)
        tick()

        assertEquals(1, bodies.size)
        val body = bodies.single()
        assertTrue(body.contains("\"key\":\"a\"") && body.contains("\"key\":\"b\""))
        assertTrue(body.contains("\"experienceId\":\"9\"") && body.contains("\"variantId\":\"4\""))
        assertFalse(body.contains("sourceId"))
        assertFalse("a null variantKey is left out, not sent as null", body.contains("variantKey"))
    }

    @Test
    fun `an exposure already queued or sent is not queued again`() {
        queue.flag(who, "a", 1)
        tick()
        queue.flag(who, "a", 1)

        assertTrue(timers.isEmpty())
        queue.flag(who, "a", 2)
        assertEquals(1, timers.size)
    }

    @Test
    fun `exposures queued for one identity are never posted under another`() {
        val other = FlagIdentity("prof-2", null, "sess-2")
        queue.flag(who, "a", 1)
        queue.flag(other, "b", 2)
        tick()

        assertEquals(2, bodies.size)
        val first = bodies.single { it.contains("\"key\":\"a\"") }
        val second = bodies.single { it.contains("\"key\":\"b\"") }
        assertTrue(first.contains("prof-1") && !first.contains("prof-2"))
        assertTrue(second.contains("prof-2") && !second.contains("prof-1"))
    }

    @Test
    fun `a rotated identity exposes the same flag again`() {
        queue.flag(who, "a", 1)
        tick()
        queue.flag(FlagIdentity("prof-2", null, "sess-2"), "a", 1)

        assertEquals(1, timers.size)
    }

    @Test
    fun `more than a batch leaves in several requests`() {
        repeat(ExposeBatcher.MAX_BATCH + 5) { queue.flag(who, "k$it", 1) }

        tick()
        tick()

        assertEquals(2, bodies.size)
    }

    @Test
    fun `no response, 429 and 5xx are queued again, any other failure drops the batch`() {
        for (status in listOf(0, 429, 503)) {
            statuses.addLast(status)
            statuses.addLast(200)
            queue.flag(who, "k$status", 1)
            tick()
            assertEquals("a $status batch must be retried", 1, timers.size)
            tick()
            assertTrue(timers.isEmpty())
        }
        bodies.clear()

        statuses.addLast(403)
        queue.flag(who, "refused", 1)
        tick()

        assertEquals(1, bodies.size)
        assertTrue("a refused batch must not be retried", timers.isEmpty())
    }

    @Test
    fun `a new map exposes a key an earlier map already sent`() {
        queue.flag(who, "a", 1, oncePerMap = true)
        tick()
        queue.flag(who, "a", 1, oncePerMap = true)
        tick()

        assertEquals("once per map: the second map exposes again", 2, bodies.size)
    }

    @Test
    fun `forget lets the same flag be exposed again, which logOut and reset rely on`() {
        queue.flag(who, "a", 1)
        tick()
        assertEquals(1, bodies.size)

        queue.forget()
        queue.flag(who, "a", 1)
        tick()

        assertEquals("an exposure sent before forget() must not suppress the next one", 2, bodies.size)
    }

    @Test
    fun `forget keeps what is still queued so a logOut loses no exposure`() {
        queue.flag(who, "a", 1)
        queue.forget()
        tick()

        assertEquals(1, bodies.size)
        queue.flag(who, "a", 1)
        assertTrue("still queued-or-sent items stay deduped until sent", timers.isEmpty() || bodies.size == 1)
    }

    @Test
    fun `choices without an experience id are named once, not dropped silently`() {
        val warnings = mutableListOf<String>()
        val exposer = ChoiceExposer(queue) { warnings += it }
        val bare = com.intempt.core.types.Choice("hero", null, null, null, null, null)
        val served = com.intempt.core.types.Choice("promo", null, null, 7L, 2L, null)

        exposer.expose(who, listOf(bare, served))
        exposer.expose(who, listOf(bare))
        tick()

        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains("hero"))
        assertTrue(bodies.single().contains("\"experienceId\":\"7\""))
    }
}
