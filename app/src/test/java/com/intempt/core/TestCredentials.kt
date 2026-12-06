package com.intempt.core

// A valid short source token (24 lowercase Crockford base32 characters) with no entropy: it names no
// real source, so secret scanners pass it and no request made with it can authenticate.
internal const val FAKE_SOURCE_TOKEN = "0123456789abcdefghjkmnpq"
