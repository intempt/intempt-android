package com.intempt.core.types

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No printing path may emit the source token.
 *
 * Three of the five Intempt SDKs shipped this bug independently — PHP through a `public readonly`
 * property that `print_r` walks, Python through `repr` on its resolved config, Android through the
 * `toString` Kotlin generates for a data class. That made it a contract rule rather than three bug
 * reports, and this is the Android half of enforcing it.
 *
 * The secret is planted rather than referenced: [SECRET] is a literal that appears nowhere else in
 * the SDK, so a test that passes because the redaction works and a test that passes because it
 * asserted the wrong string are distinguishable. Swift's equivalent only found its second leaking
 * path because someone checked the test could fail.
 */
class CredentialRedactionTest {
    private companion object {
        const val SECRET = "0123456789abcdefghjkmnpq"
    }

    @Test
    fun `IntemptConfigs never prints the source token`() {
        val printed = IntemptConfigs(sourceToken = SECRET).toString()

        assertFalse("the token reached toString: $printed", printed.contains(SECRET))
        assertTrue("redaction marker missing: $printed", printed.contains("sourceToken=***"))
    }

    /**
     * Interpolating the object is the exact line that would leak it, and it is the one a reviewer
     * waves through. Asserted separately from `toString()` because Kotlin's `"$obj"` and
     * `obj.toString()` are the same call today and there is nothing guaranteeing a future
     * `IntemptConfigs` keeps them that way.
     */
    @Test
    fun `string interpolation does not leak the token`() {
        val configs = IntemptConfigs(SECRET)

        assertFalse("$configs".contains(SECRET))
    }

    /**
     * No credential accessor may appear in the declared public API.
     *
     * `QueueConfig.getAuthorization()` was public and returned the base64 ingestion credential —
     * the same defect as `ConfigManagerService.token()`, which was public API returning the same
     * secret, and it was sitting in `app.api` where a reviewer would have to recognise the name to
     * catch it. Every caller was inside `com.intempt.core.queue`, so nothing needed it public.
     *
     * **This test alone does not catch a source-level regression, and it is worth knowing why.**
     * It reads the checked-in `app/api/app.api`, so making `getAuthorization` public again leaves
     * it green — verified, the falsification harness reports HOLLOW for exactly that mutation.
     * The protection is a two-step chain, and both steps were checked empirically:
     *
     * 1. `apiCheck` fails on the drift (verified: `+ public fun getAuthorization ()...`, exit 1),
     *    and it runs in CI. The only way past it is regenerating the dump.
     * 2. This test fails on the regenerated dump (verified: a planted accessor line turns it red).
     *
     * So a new credential accessor cannot reach `main` green, but it takes both. Deleting either
     * one silently reopens the hole — which is why this comment names them rather than leaving the
     * next reader to infer that a passing test here means more than it does.
     */
    @Test
    fun `the declared api surface exposes no credential accessor`() {
        val dump = java.io.File("api/app.api")

        // Asserted, not assumed. If the dump moves, this test must fail rather than pass by
        // finding nothing to object to — a guard that silently stops reading its input is worse
        // than no guard, because it still reports green.
        assertTrue("app.api not found at ${dump.absolutePath}; this guard reads nothing", dump.isFile)

        var enclosing = ""
        val offenders = mutableListOf<String>()

        dump.readLines().forEach { line ->
            if (!line.startsWith("\t") && line.contains("class ")) {
                enclosing = line
                return@forEach
            }
            if (!line.contains("public")) return@forEach

            // Match the MEMBER NAME, not the whole line, and require it to hand back a String, so a
            // type whose class name merely contains "Token" is not an offender.
            val member = line.trim().substringAfter("fun ", "").substringBefore(" ")
            val field = line.trim().substringAfter("field ", "").substringBefore(" ")
            val name = member.ifEmpty { field }
            if (name.isEmpty()) return@forEach
            if (listOf("ApiKey", "Token", "Authorization", "Secret", "Credential").none { name.contains(it) }) {
                return@forEach
            }
            if (!line.contains("Ljava/lang/String;")) return@forEach

            offenders += "${enclosing.substringAfter("class ").substringBefore(" ")} ${line.trim()}"
        }

        assertTrue(
            "credential accessors in the declared API:\n${offenders.joinToString("\n")}",
            offenders.isEmpty(),
        )
    }
}
