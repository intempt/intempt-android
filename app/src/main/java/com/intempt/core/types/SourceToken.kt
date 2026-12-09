package com.intempt.core.types

/**
 * The short source token (contracts.md C-7.2b): 24 lowercase Crockford base32 characters, opaque,
 * no dots. The alphabet leaves out `i`, `l`, `o` and `u`. An API key (`<id>.<secret>`), a long
 * signed token and a pasted token with stray case all fail here, at initialize, instead of as a
 * 401 on every later call.
 */
private val SHORT_SOURCE_TOKEN = Regex("[0-9a-hjkmnp-tv-z]{24}")

internal fun isShortSourceToken(token: String): Boolean = SHORT_SOURCE_TOKEN.matches(token)

/** The `Authorization` header value for a source token; the one place the scheme is spelled. */
internal fun sourceAuthorization(token: String?): String = "Source ${token.orEmpty()}"
