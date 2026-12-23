# Changelog

All notable changes to the Intempt Android SDK are documented here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Only `v2.0.1` is tagged in this repository's history, so entries below it do not exist. Rather than
invent them, the `2.0.1` section records what the tag contains and nothing more. Everything since is
under Unreleased.

## [Unreleased]

### Added

- Install attribution, opt-in with `IntemptRuntimeOptions(installAttribution = true)`: the Google Play
  install referrer and, with `facebookAppId`, the Meta install referrer are sent raw on
  `App install/upgrade`, once per install. A referrer that could not be sent on the first launch
  arrives later with `data.reason = "referrer"`.
- `Intempt.handleDeepLink(intent)` and the opt-in `deepLinks` option send `Deep link opened` with the
  link's scheme, host and path plus `gclid`, `gbraid`, `wbraid`, `fbclid`, `utm_source`, `utm_medium`,
  `utm_campaign` and `utm_content`.

### Notes for app owners

- New dependency `com.android.installreferrer:installreferrer:2.2`.
- Three `<queries>` entries (Facebook, Instagram, Facebook Lite) are merged into your manifest.
- The new data may need to be declared in your Play Data safety form.
- With `deepLinks`, initialize in `Application.onCreate` and call `handleDeepLink` from `onNewIntent`.
- `IntemptRuntimeOptions` gained three properties, so its `copy` and `componentN` signatures changed.

## [9.0.1] - 2026-12-13

No functional change since 9.0.0, which was never published; 9.0.1 is the first published version of the 9.x line and contains everything listed under 9.0.0.

## [9.0.0] - unreleased

### Changed — BREAKING (semver-major)

- **The short source token is the only credential.** `Intempt.initialize(context, token)` takes the
  24-character lowercase Crockford base32 token of the source. `IntemptCredentials` and every
  `initialize` overload that took it are gone, and so are the API key, the long dotted token and the
  organization, project and source ids, in code and in `intempt-config.json` (`auth.INTEMPT_API_KEY`,
  `INTEMPT_SOURCE_ID`, `INTEMPT_ORGANIZATION_ID`, `INTEMPT_PROJECT_ID`). The token can still come from
  the asset file, as `auth.INTEMPT_SOURCE_TOKEN`. `initialize` returns false (never throws) for any
  other value. The named-instance overloads take `token: String?` where they took credentials; null
  reads the asset file as before. `IntemptError.MalformedApiKey` is removed.
- **Every request is `Authorization: Source <token>` plus `X-Intempt-App-Id`** (the application id,
  as before). The `Basic` header and the key-derived routes are gone.
- **All calls use the short gateway routes:** `POST /v1/track?ip=0|1` (body unchanged),
  `POST /v1/choose`, `POST /v1/expose`, `POST /v1/feeds/{feedId}/data` and `POST /v1/consents/data`.
  The push webhook keeps `/webhooks/events/push-notification`.
- **No request body carries a source id.** `identification.sourceId` is gone from choose and expose,
  the top-level `sourceId` from feed requests and the consent payload. The gateway supplies the
  source from the token.
- **Flags come from the `/v1/choose` answer.** `variation*` and `allFlags` ask `/v1/choose` on every
  read and take the flag from the `flags` object of the answer. The `/flags/evaluate`, `/flags/all`,
  `/flags/expose` and `/flags/stream` routes, the handshake, the stream and the local store are
  removed, and with them the stream-driven freshness of the flag cache: the last-known value is only
  a fallback for a timeout, network, server or parse failure (24 h, as before).
- **Exposure is sent when the app reads the value.** Choose is called with `"exposure": false`; a
  read of a served flag, an `allFlags` map value or a `choose()` result queues an exposure that
  leaves in batches of up to 100 through `/v1/expose`. `disableExposure = true` queues none.
  `choose()` previously recorded the exposure at call time.
- **The push-token attribute is `fcm_token`**, no longer `fcm_token_<sourceId>`: the SDK does not
  know the source id. The push destination of the platform must read the new name or have the
  gateway rewrite it.

### Added

- `Choice.selectorName`, when the service sends it.

### Removed

- `HandshakeRequest`, `HandshakeAttestation` and `AttestationResolver`. The `AttestationProvider`
  interface stays for the attestation work that follows; nothing calls it yet.
- A flag or `choose()` call no longer returns early for a context that names no source: the profile
  id is always present.

## [8.1.0] - unreleased

### Added

- **Per-source token** (INT-8033). `IntemptCredentials` takes a fifth `token` parameter and
  `IntemptCredentials.fromToken(token)` builds credentials from one per-source token; requests carry
  `Authorization: Source <token>` and `X-Intempt-App-Id`. The apiKey path is unchanged, and the
  four-argument constructor still links (`@JvmOverloads`).
- A four-argument `IntemptCredentials.copy(apiKey, organizationId, projectId, sourceId)` that keeps
  the token, so apps compiled against 8.0.0 still link.

### Known edge

- Callers of the 8.0.0 `copy` that relied on default arguments (`copy$default`) get
  `NoSuchMethodError` and must recompile against 8.1.0.

## [8.0.0] - unreleased

### Changed — BREAKING (semver-major)

- **Flags read the `/flags` routes only; experiments and personalizations move to `choose()`
  (SDK-ALIGN, D13/D20).** `variation`, `variationDetail`, the typed variations and `allFlags` no
  longer call `/optimization/choose-api`. Before, `variation(key)` resolved any key there ("a key,
  never a mode"), so it also returned experiment and personalization values; it now reads flags
  only, and those callers must move to `choose()`. There is no choose-api fallback: once
  audience-service stops serving flags from choose-api, released versions return only the default.
  - A single read posts one key to `/flags/evaluate`, which records the exposure.
    `disableExposure = true` reads `/flags/all` with that one key, which records nothing.
    An exposed read answered from an entry a `disableExposure` read cached sends its `/flags/expose`
    once, without waiting for it, so prefetch-then-render still records the exposure.
  - `allFlags` posts `/flags/all`, which records nothing; reading a served key's value from the
    returned map sends `/flags/expose` once for that map. Iterating `values`/`entries` reads every
    value; `keys`, `containsKey` and `size` do not.
  - `allFlags` returns `FlagMap`, a `Map<String, Any?>` with three reads for a bridge that must
    copy the values before it knows which keys are used (React Native, PLAN §7 item 5):
    `peek(key)` and `snapshot()` read without recording any exposure, and `expose(key)` sends
    `/flags/expose` once per map, sharing the dedup with `get`; an unserved key sends nothing. A
    caller using the snapshot must call `expose` for each key it uses. `getOrDefault` now records
    like `get` (it bypassed the exposure before); `equals`, `hashCode` and `toString` record
    nothing. The map is a `FlagMap` even when nothing was served or the SDK is not initialized.
  - One `/flags/stream` (SSE) connection per instance, opened by the first single read, reconnecting
    with backoff 1 s to 60 s and closed when the app goes to the background. While it is connected a
    read younger than 60 s is answered from memory and a `flags_changed` event drops the named keys
    at once. A failed read serves the last known value for up to 24 h with reason `CACHED`.
  - **No flag read throws.** A blank or invalid key threw `IllegalArgumentException`; it now
    returns the default with `FlagReason.ERROR` and `FlagErrorCode.FLAG_NOT_FOUND`, warning once per
    key. A served value of the wrong type is `TYPE_MISMATCH`; an unknown flag (404) is
    `FLAG_NOT_FOUND`; a context the server cannot identify is `TARGETING_KEY_MISSING`.
  - Every flag request carries `device: "mobile"`, `identification` and, on evaluate and expose, the
    SDK's `sessionId`.

- **`jsonVariation` checks the type its default names (Beso ruling 2026-11-27).** Before, any
  `JsonElement` default accepted every served value. Now the default's JSON kind sets the expected
  type, as in Node, Swift, Python and PHP: `JsonPrimitive` boolean, string or number accepts only
  that kind, `JsonObject`/`JsonArray` accepts any JSON value, and `JsonNull` checks nothing. A
  value of another kind returns the default with `FlagErrorCode.TYPE_MISMATCH`; a served null
  returns the default. `variation`/`variationDetail` with a `JsonElement` default follow the same
  rule and still return the raw element.

### Added

- `choose(names, groups, context, disableExposure)` on `Intempt` and `IntemptInstance`: the served
  `Choice`s (`name`, `group`, `body`, and `experienceId`, `variantId`, `reason` when the server sends
  them) from `/optimization/choose-api`, bounded by the 2 s flag timeout. Any runtime failure returns
  an empty list; a malformed name or group throws. Leaving out both `names` and `groups` evaluates
  and exposes every API-channel experience the person is eligible for.
- `jsonVariation(key, context, defaultValue: JsonElement)`, with a `disableExposure` overload: the
  served value as parsed JSON, typed by the default's JSON kind (see Changed).
- `FlagDetail.errorCode`, `variationId`, `valueType`, `rule` and `variant`; `FlagErrorCode`;
  `FlagReason.NOT_IN_ROLLOUT`, `KILLED`, `NOT_CLIENT_SIDE` and `CACHED`.

## [7.1.1] - 2026-11-25

### Fixed

- **Journey pushes report delivered, opened and bounced again, addressed to their run (INT-5960).**
  destinations-processor stamps `runId` and `subrunId` into the push metadata of every journey send.
  `PushNotificationMetadata` had no `@JsonIgnoreProperties(ignoreUnknown = true)`, so those two keys
  failed the parse, the metadata was dropped and no webhook was sent at all for any journey push.
  Unknown metadata fields are now ignored, and the run ids are read and sent back on all three
  webhooks so a journey waiting on the push's outcome can see it.

## [7.1.0] - 2026-11-17

### Added

- `IntemptValue.of` accepts `java.util.Date` and `java.util.Calendar`, at any depth inside a list or map, and sends them as an ISO-8601 UTC string with milliseconds (`2026-11-16T09:05:03.007Z`), the form the Swift SDK sends. Before, both threw `IllegalArgumentException`. `java.time` types are still rejected: they need API 26 and minSdk is 23 without core library desugaring.

## [7.0.0] - 2026-11-13

### Added

- **Flag errors (INT-7454).** `variationDetail(key, context, defaultValue)` on `Intempt` and `IntemptInstance` returns `FlagDetail(value, reason, error)`. `FlagReason` is public and gains `ERROR`: the default came back because the call failed, and `error` says why as a `FlagError(key, kind, status)` with `kind` one of `auth`, `bad_request`, `server`, `timeout`, `network`, `parse` (401/403 → auth, 408 → timeout, 429 and 5xx → server, other statuses → bad_request). An answered read with no choice for the key stays `OFF`. `onFlagError` (property on both) is called once per failed read, `allFlags` included with `key = null`; a hook that throws is caught and logged. A rejected API key is logged at error level once per instance, naming the source and never the key; later ones at debug.
- **Evaluation is separate from exposure (INT-7456).** `variation`, `variationDetail`, `boolVariation`, `stringVariation` and `numberVariation` have a new overload with `disableExposure: Boolean`; `true` sends `exposure: false` to choose-api, which evaluates without recording an exposure (for pre-render or prefetch reads). A default read leaves the field out, so the service records exactly as before.
- `IntemptInstance` has the same flag surface as `Intempt` (R1): `boolVariation`, `stringVariation` and `numberVariation`, each with a `disableExposure` overload, join `variation`, `variationDetail`, `allFlags` and `onFlagError`.

### Changed

- **`allFlags` no longer records an exposure for every key it returns (INT-7456).** It sends `exposure: false`; a single-key read records. Takes effect once audience-service honours the field; until then the service ignores it and records as before.
- A choose-api 2xx whose body is not an object with a `choices` array is now reported as a `parse` error (it read as "no flags" before). The returned values are unchanged: the default, or an empty `allFlags` map (INT-7454).

- **Breaking for analytics filters:** `group(accountId)` without an `eventTitle` now sends the event named `"Identify"` (type `"group"`), like every other Intempt SDK. Since 3.0.0 Android sent `"Group"`; reports, segments or metrics that filter on the name `"Group"` stop matching new Android data. Filter on type `group` to cover both (INT-7448).
- The session id is minted on the caller's thread before `initialize()` returns, and rotated on the first event after 30 minutes idle, under one lock. The first event after init no longer carries `sessionId: ""` or the previous session's id, and one rotation sends one "Session start", enqueued ahead of the event that opened it. With `AutomaticEventsOptions(sessions = false)` the id is still minted and rotated; only the Session start event is suppressed (INT-7446). The 30-minute window now counts from the last event, not from the session's start.
- **BREAKING: delivery sends each batch once** (INT-7436). A `503` or `429` is resent once after its `Retry-After` (clamped to 1–60 s, 1 s when absent); every other answered status (`400`, `403`, `404`, `408`, `413`, `500`, `502`, `504`, …), the second failure of a resend, and a failure after the body was written (eg a read timeout) drop the batch. Only a batch that never reached the server (DNS, refused connect, offline) is kept, and it goes out at the next flush with no exponential backoff. The in-call 3× primary+backup loop is gone; the backup host is tried only when the primary never received the request.
- **BREAKING: consent is sent once too** (R3, Beso 2026-11-13). A consent answered `503` or `429` is resent once after its `Retry-After` (1–60 s); any other answered status drops it on the first answer, and so does a failure after the body was written. Only a consent that never reached the server stays pending, for the next drain (init, `flush()`, app background or the next consent), with no backoff. The consent-only taxonomy is gone: `403`/`404`/`408`/`5xx` are no longer kept and retried, a `400` is no longer sent three times, and the 60–600 s backoff is removed. Each failure is reported once through `setErrorListener` as an `IntemptError.DeliveryFailure` (`kind` transport/terminal/dropped, `eventCount` 1, the consent's `eventId`) and logged at error level; `consent()` still returns whether the decision was accepted, and never throws for a delivery failure.
- With `flushInterval` 0 (timer off), a batch that never reached the server waits for the next explicit `flush()` (or the app going to the background); an enqueue does not send it. Once that batch is dropped, the queue-size trigger works again; before, it stayed off until a later send succeeded (R4).
- **BREAKING: `DeliveryMessages.DeliveryFailureListener` now fires once per batch, on its final outcome**, with a `DeliveryFailure` (`kind` transport/terminal/dropped, `status`, `eventCount`, `eventIds`, `retryAfterSeconds`, `isTerminal`) instead of `(status, description, retryAfterMillis, terminal)` per attempt (INT-7444). A transport failure is reported once per kept batch, not on every flush. `Intempt.setErrorListener` receives the new `IntemptError.DeliveryFailure`; delivery no longer emits `IntemptError.Retryable`, `Terminal` or `Transport`. Breaking for code implementing `DeliveryFailureListener`.

## [6.0.0] - 2026-11-12

Ships as 6.0.0 (MAJOR: the binary break under Changed).

### Added

- `consent(...)` takes an optional trailing `userId`, sent in the consent body beside `profileId` and kept in the pending-consent record, so a retried consent still names the user (INT-7442).
- `products(...)` takes an optional trailing `userId`; when given, the feed is asked for `{id: userId, type: "user"}` instead of the anonymous profile (INT-7443). The SDK does not remember the id passed to `identify`; pass it to both calls. Source-compatible for Kotlin and Java (`@JvmOverloads`); the Kotlin `$default` bridges changed, so code compiled against 5.1.0 must be recompiled.
- `IntemptRuntimeOptions(apiUrl = ...)`: the API base URL can be set at runtime as well as in `intempt-config.json` (`options.apiUrl`); the runtime value wins (INT-5178). The constructor is `@JvmOverloads`, so `new IntemptRuntimeOptions()` and `new IntemptRuntimeOptions(Boolean)` still compile from Java; the data-class `copy(...)` gained a parameter. See README "Endpoint".
- `certificatePins` (opt-in, off by default) now also applies to the HTTP client used for consent, optimization, feeds and the push webhook, not only to event delivery (INT-3945). See README "Certificate pinning".

### Changed

- **`variation` / `allFlags` give up on choose-api after 2000 ms and return the default (INT-7445, INT-7457).** A flag lookup blocks the caller's screen, and the shared HTTP client's 30 s limits applied to it. Request, connect and socket timeouts are all set to 2000 ms for choose-api only; consent and feeds keep 30 s, and event delivery does not use this client.
- `apiUrl` is validated at `initialize`: `https://`, or `http://` only to `localhost`, `127.0.0.1`, `[::1]` or `10.0.2.2`. Any other value disables the SDK (`initialize` returns null and logs why) instead of being used as-is. It never falls back to production (INT-5178).
- **Behaviour change:** `variation` (and `boolVariation` / `stringVariation` / `numberVariation`) now throws `IllegalArgumentException` for a key outside `^[a-zA-Z0-9_-]+$`, before any request. It used to send the key, get a 400 from the service and return `defaultValue`, which looked the same as a paused flag. A blank key already threw (INT-7455).
- **Events rejected with 401 or 402 are dropped on the first answer, not retried (INT-7438, ruling R-retry).** This reverses INT-5897 for those two statuses: events sent while the key is rejected or the project is over its analytics cap are lost, not delivered after recovery. 401 and 402 reach the host error callback as `IntemptError.Terminal` again. 403, 404, 408, 429 and 5xx are still retried.
- **Binary break for callers compiled against 5.1.0 that use default arguments.** `consent(...)` and `products(...)` (on `Intempt` and `IntemptInstance`) gained a parameter, so their synthetic `consent$default` / `products$default` JVM signatures changed. Source that calls them recompiles unchanged; a library or app binary built against 5.1.0 that omits arguments fails with `NoSuchMethodError` until it is rebuilt.
- **`optOut()` and `reset()` now discard in call order.** The discard used to reach the delivery worker before a `flush()` called just before it and before events recorded just before it, so the flush ran on an emptied queue and those events were uploaded after the opt-out. Now the discard runs after them, an event recorded after a `reset()` is kept, and the push-token release `reset()` sends is not discarded with the profile it releases.

### Security

- `HttpManagerService.post` no longer writes the request body (PII) to the debug log; it logs the size only (INT-3914).
- Ships `intempt_backup_rules` and `intempt_data_extraction_rules` excluding the identity SharedPreferences and the `intempt_events` / `intempt_consent_audit` databases from backup and device transfer; see README "Backup" (INT-3927, INT-3889).

### Fixed

- Pending consents (INT-3904) are persisted, sent oldest first and retried with backoff. They are also retried when the app goes to the background, not only at init, on `flush()` or on a new decision. Statuses that can succeed later (transport errors, 403, 404, 408, 429, 5xx) are retried; any other non-2xx (401, 402, other 4xx, 3xx) is dropped after three consecutive rejections instead of blocking later consents, and a consent still undelivered after 30 days is dropped. `Retry-After` (seconds or an HTTP-date) is capped at 10 minutes, and the retry list is the event queue's `HttpStatusPolicy`, not a second copy. A consent recorded during a backoff window is sent when the window closes. Delivery is at-least-once: the backend has no idempotency key, so a send whose answer was lost can arrive twice. Push tap targets for http(s) and custom schemes are opened with `CATEGORY_BROWSABLE`, and a custom-scheme deep link is restricted to the host app's package; `market:`, `tel:`, `mailto:`, `sms:`, `smsto:` and `geo:` links open as before.
- `flush()` called right after `record()` (or any other capture call) now includes that event (INT-7447). The event reached the delivery queue through a background collector, and `flush()` overtook it, so the flush sent nothing and its completion reported 0. `flush()` now waits for events still being handed to the queue, for at most 2 seconds, without blocking the calling thread.

### Removed

- **`ANDROID_ID` collection (INT-3890).** The SDK no longer reads `Settings.Secure.ANDROID_ID` at session
  start. **Payload change:** the `androidId` field is no longer sent in the session-start event `data`.
  The ingestion schema field is nullable, so no server change is needed; any downstream consumer that
  read `androidId` from session events will now see it absent. There is no opt-in flag.

## [5.1.0] - 2026-10-30

> **Behaviour change: check your error callback.** 401, 402, 403 and 404 now arrive as
> `IntemptError.Retryable` instead of `IntemptError.Terminal` (INT-5897), and the batch is kept and
> retried instead of deleted. A host that branched on `Terminal` to detect a bad key, an exhausted
> plan or a missing route no longer sees it; branch on the status code carried by `Retryable`
> instead. Details under Changed.

> **Release note: journeys triggered on "App install/upgrade" must exclude events where `reason`
> is set.** From this version a `logOut()` or `reset()` on a device with a registered push token
> sends **two** "App install/upgrade" events, neither of which is an install or upgrade: the release
> of the token from the profile being left (`data.reason` = `"logout"` or `"reset"`, empty token),
> then the re-registration of the token on the new anonymous profile (`data.reason` = `"token"`).
> `optIn()` can send the re-registration too. A real install or upgrade carries no `reason`. Without
> the filter, install journeys fire on every logout.

### Changed

- **401, 402, 403 and 404 now reach the host error callback as `IntemptError.Retryable` instead of
  `IntemptError.Terminal` (INT-5897).** The callback reads the same policy that decides whether a
  batch survives, so with those statuses moved to the retry path an app that branched on `Terminal`
  to detect a bad key or missing route now sees `Retryable` (with the status code) on every attempt.

- **`logOut()` and `reset()` now release the push token (INT-5964).** The FCM token is cleared from
  the profile being left and re-registered on the new one, so push for the logged-out user no longer
  reaches the device. Each logout or reset with a registered token therefore sends two "App
  install/upgrade" events, both marked with `data.reason` (see the release note above). Details
  under Fixed.

### Fixed

- **Events rejected with 401, 402, 403 or 404 are kept and retried instead of deleted (INT-5897).**
  `HttpStatusPolicy` dropped the batch after a single attempt, so every event sent while the
  gateway rejected the key, the project was over its analytics cap, or a route was missing was gone
  by the time the server recovered, and later flushes had nothing to send. These statuses now join
  408, 429, 5xx and network failures on the retry path (exponential backoff, 1 to 10 minutes),
  bounded by the existing age expiration and database size limit. 400, 413, 422, redirects and
  unlisted 4xx are still dropped. A 429's `Retry-After` is now honoured as the backoff floor; only a
  5xx's was before.

- **The FCM token is registered again after `logOut()` and `reset()` (INT-5964).** Both calls wipe
  the stored "already registered" token along with the rest of the identity, but the token was only
  announced again on the next cold start or FCM rotation. Until then the freshly minted profile,
  and any user identified onto it, had no `fcm_token_<sourceId>` and could not receive push on that
  device. The token is now re-registered right after the rotation, carrying the new `profileId` and
  `data.reason` = `"token"`, as is the announcement `optIn()` makes, so a journey filter that
  excludes events with a `reason` skips it: no install or upgrade happened.

- **`logOut()` and `reset()` take the FCM token off the profile they leave (INT-5964).** The token
  is the profile attribute `fcm_token_<sourceId>`, and the rotation only changed which profile later
  events belong to, so the previous profile kept it: on a shared device, push addressed to the user
  who logged out still reached whoever used the phone next. Before rotating, the SDK now sends the
  install/upgrade event for the old profile with an empty token, which the platform stores as a
  clear. Nothing is sent when no token was registered or when the user is opted out, so **an
  opted-out user's push token stays on the profile it was last registered to**: `optOut()` followed
  by `logOut()` or `reset()` sends nothing and leaves `fcm_token_<sourceId>` on the old profile. If
  the release cannot be built (a storage read or the install/upgrade snapshot throws), the identity
  still rotates; only the clear is skipped. That event carries `data.reason` (`"logout"` from `logOut()`, `"reset"` from `reset()`); a real
  install/upgrade has no `reason`. **Journeys triggered on "App install/upgrade" fire on this
  release, and on the `"token"` re-registration that follows it, unless they exclude them:** add a
  filter that `reason` is not set. The first such event adds `reason` to the source's
  install/upgrade collection through the usual schema update. The release is written straight into
  the durable queue, so a full in-memory event buffer cannot drop it, and its PackageManager and
  `BuildConfig` lookups run on a background thread, not the caller's; the profileId and other state
  it reports are still captured before the rotation.

- **A logout no longer causes a false "App Install" on the next launch (INT-5964).** The logout wipe
  cleared the stored app version code along with the user's data, so with `versionChanges` on the
  launch after any `logOut()` or `reset()` reported an install that never happened. The version code
  describes the install, not the user, and now survives the wipe.

- **A token obtained while opted out is announced after `optIn()` (INT-5964).** The token was recorded
  as registered before the event was dispatched, and the dispatch drops everything while opted out,
  so after opting back in the same token was skipped as a duplicate until FCM rotated it, and push
  could not reach the device. The token is now recorded only when the event is accepted, and
  `optIn()` announces it straight away.

## [5.0.0] - 2026-09-24

### Changed

- **BREAKING: autocapture no longer starts at `initialize()` unless the app asks.**
  `isAutoCaptureEnabled` now defaults to `false`. Before this, leaving the key out of
  `intempt-config.json`, or passing credentials at runtime with no config file, both read as
  `true`, so every app was instrumented whether it asked or not. That matched neither
  `intempt-swift`, which installs nothing until `start()`, nor this SDK's own KDoc, which already
  said nothing is installed until `start()`. **To keep the old behaviour, set
  `"isAutoCaptureEnabled": true` in `intempt-config.json`, or call `Intempt.autocapture.start()`
  after `initialize()`.** Apps that already set the key to `true` see no change. Starting
  autocapture from code still captures screen views and control interactions with the same
  defaults as before; only the automatic start moved. Ruled in brain (`SDK-PRIV-014`, Sid
  2026-09-23). Ship as a major version.
- **BREAKING: what a user types into an `EditText` is never captured.** Change and touch events
  on an `EditText`, or any subclass, now carry `*****` in `targetText` and `targetValue`, whatever
  `captureText` or `isTextCaptureEnabled` is set to. Before this only password input types and
  views tagged with `doNotCaptureText()` were masked, so a plain email or name field reached the
  queue verbatim. The event still fires, so "the field changed" is still recorded. Labels, checkbox
  and switch state, spinner selection, seek bar and rating values are not typed and are unchanged.
  This matches Mixpanel, which captures no user-entered content on any platform, and
  `intempt-swift`, which never read `UITextField` contents. To send a typed value on purpose, pass
  it in a `track()` or `record()` call. Ruled in brain (`SDK-PRIV-015`, Sid 2026-09-23).

## [4.1.0] - 2026-09-20

### Added

- **Autocapture resolves the Compose `testTag` under a touch and reports it as `targetId`.**
  Jetpack Compose renders a whole screen into one View, `AndroidComposeView`, which has
  `View.NO_ID` and no View children. Before this release a tap inside a Compose screen produced
  **no touch event at all** — `TouchTrackerService.findTouchedView` walked the root's zero
  children and returned null — and a tap on a View embedded in Compose reported
  `targetId: "unknown"`. Now, when the touched View is a Compose root, the SDK walks its
  unmerged semantics tree (`ViewRootForTest.semanticsOwner`) and writes the deepest
  `Modifier.testTag(...)` whose bounds contain the touch point to the existing event's `targetId`;
  overlapping siblings resolve to the one drawn on top, a tag on a wrapping `Button` covers an
  untagged `Text` inside it, and a blank tag counts as none. No new event type, and no other field
  of the UI element event changes — `fullTargetId`, `targetClass`, `hierarchy` are still derived
  from the View. compose-ui is a **`compileOnly`** dependency: a View-based host receives no
  Compose transitively, the first `NoClassDefFoundError` disables the resolver for the life of the
  process, and `consumer-rules.pro` carries the `-dontwarn androidx.compose.ui.**` a minifying
  host needs. A tap on an untagged Compose node still produces the event, with
  `targetId: "unknown"` as before. Ruled in brain (`plans/android-demo-musicly`, A1 (c), Beso
  2026-09-20). Verified on an API 34 emulator: `:sample`'s new `ComposeDemoActivity` tapped
  through `Window.Callback.dispatchTouchEvent`, queued `Touch event` row carries
  `targetId: "compose_cta"`.
- **`sessionId` in the Experiences choose request.** `variation()`/`allFlags()` now send the
  SDK's current session id as a top-level `sessionId` beside `identification` and `device`
  (`ExperienceApiChooseRequest.sessionId`, optional). Without it `audience-service`'s
  `ChooserHelper.allowOncePerSession` had no session to key on, so a **"Once per session"**
  experience was served once *ever* per profile, and every `ExperienceChoose` record was
  unattributable to a session. Swift has sent it since 0.4.0. A blank id (before the first session
  starts) is omitted rather than sent, because an empty string would be stored as a real session
  key. Ruled in brain (A1 (c)-ii, Beso 2026-09-20).

### Changed

- `:sample` gains one Compose screen (`ComposeDemoActivity`, not a launcher entry) and enables the
  Compose compiler for it. The SDK artifact itself is unchanged in what it ships: `:app` sees
  Compose as `compileOnly` only.

## [4.0.2] - 2026-09-18

### Fixed

- **Every push the SDK received was dropped before it could be rendered.** `intempt-push` 4.0.1
  parsed the FCM `content` payload with jackson-module-kotlin's reified `readValue<T>()`. That
  expands to an anonymous `TypeReference<T>` subclass whose constructor recovers `T` at runtime
  from the class file's `Signature` attribute — and R8 discards `Signature` unless a keep rule
  says otherwise, which neither `push/consumer-rules.pro` nor the AGP default provided. In the
  minified release AAR the constructor therefore threw
  `IllegalArgumentException: Internal error: TypeReference constructed without actual type
  information`, `onMessageReceived` caught it and returned, and no notification was ever posted.
  The failure was silent: the host app did not crash and the user saw nothing. Both payload
  parsers now use the `Class<T>` overload, which needs no `Signature` attribute and cannot break
  this way; both target types are non-generic, so `TypeReference` was buying nothing.
- **The error message blamed the payload for the SDK's own fault.** Both call sites caught
  `Exception` and logged "could not parse content=…" while printing JSON that was perfectly
  valid, sending anyone debugging this to audit their sender. A deserializer that fails to *run*
  is now reported as an SDK fault, separately from a payload that genuinely will not parse.
- The metadata parser at the second call site carried the identical defect. It was unreachable
  only because the content parser returned first, and would have silently disabled delivery,
  open and bounce tracking.

### Added

- `:push:verifyNoReifiedJacksonInReleaseAar`, wired into `check` and into CI beside the existing
  release-variant R8 job. It fails the build if the published AAR references Jackson's
  `TypeReference` at all, or if `push/consumer-rules.pro` stops keeping the `Signature`
  attribute. Nothing in the repository could have caught the defect above: it does not exist
  before R8, so no JVM test sees it, and no minified build exercised the push parse path. The
  check asserts against the built artifact, and fails rather than passes when it finds no
  classes to inspect.
- `-keepattributes Signature,InnerClasses,EnclosingMethod` in `push/consumer-rules.pro`. The
  `Class<T>` overload above means nothing currently depends on it; it ships to every consuming
  app's R8 run as a guard for any future reified Jackson call.

## [4.0.1] - 2026-09-18

### Fixed

- **The FCM device token is now registered whatever `AutomaticEventsOptions.versionChanges` says.**
  The token reaches the platform through exactly one carrier — the install/upgrade event's
  `userAttributes.fcm_token_<sourceId>` — and that event was gated on `versionChanges`, which
  defaults to `false`. A host app that followed the README obtained a real token from Firebase and
  never registered it: no error, no warning, no log line, and every push silently went nowhere. The
  failure surfaced much later and in a different system, as a profile with no device token. The
  version-change *event* stays gated exactly as before, and with the flag off the stored version
  code is still left untouched, so turning it on later still reports the install.
- **A rotated token is registered in the shape the platform actually reads.**
  `FirebaseService.onNewToken` emitted `track("App install/upgrade", {deviceToken})`. Events route
  by type rather than by name, so that produced a `track` event carrying `data.deviceToken`, while
  a push destination resolves its token from the profile attribute `fcm_token_<sourceId>` — which
  only the install/upgrade event writes. The rotation fix did not fix rotation; FCM rotating a
  token of its own accord left the device unreachable until the app's version changed. It now goes
  through `Intempt.registerPushToken()` and the one carrier.
- Registration is deduplicated against the last announced token, so it costs one event per token
  rather than one per launch, and an install that also changes version emits one event, not two.

### Added

- `Intempt.registerPushToken()` — cross-module SPI for `:push`, marked `@InternalIntemptApi` and
  therefore absent from `app/api/app.api`. A host app never calls it.

## [4.0.0] - 2026-09-03

### Removed

- **BREAKING:** `Intempt.alias(userId, anotherUserId)` and `IntemptInstance.alias`. Linking two
  user identities is the CDP's job, not the caller's: identity resolution already converges two
  user ids the moment they share any identifier, so `alias` only reached the case where two ids
  never co-occur at all — an id-scheme migration, which belongs in a server-side backfill. A wrong
  call permanently fused two real people and there is no unmerge. `identify` is unchanged and
  remains the stitch trigger. `app/api/app.api` loses 2 entries.

### Added

- `IntemptRuntimeOptions` and a four-argument `Intempt.initialize` overload, so a caller can set
  options at runtime instead of only through `assets/intempt-config.json`. Its first option is
  `useIpAddressForGeolocation`, which decides whether Intempt derives country, region and city
  from the address the request arrives on. Absent means on, matching what ingestion assumes for a
  missing flag. React Native and other bridges cannot ship an asset file on a user's behalf, which
  is why a file could not stay the only way in. Purely additive to the published binary surface.

### Fixed

- `Intempt.initialize` no longer discards runtime options in silence when the instance already
  exists. The existing instance still wins, but a second call passing options now logs a warning
  naming what was not applied. Initialising in `Application.onCreate` and again after a consent
  banner is the ordinary shape, and an RN JS reload does the same thing — previously either left
  geolocation on with nothing said.

## [3.1.0] - 2026-08-31

A minor release: it adds public API and removes none, so `app/api/app.api` grows by 39 entries with
zero removals or signature changes. Existing integrations need no source or build change.

### Added

- **Feature flags, experiments and personalizations, read by key.** `variation(key, context,
  defaultValue)` plus the typed helpers `boolVariation` / `stringVariation` / `numberVariation`, and
  `allFlags(context)` for every key assigned to a person in one call. `waitForInitialization` is
  present for cross-SDK parity and returns immediately — evaluation is remote, so there is no local
  flag store to wait for.
  - Ask for a **key**, never a mode: the platform's serving query filters on channel and status, so
    a caller does not have to know whether a key names a flag, an experiment or a personalization.
  - `defaultValue` is **required**, and it is what comes back on a network failure, a 5xx, a timeout,
    an unknown key or an uninitialized SDK. A returned `null` means the configured value is JSON
    `null`, which is deliberately distinguishable from a failure.
  - A **blank key throws** `IllegalArgumentException`. A service problem is absorbed; a programming
    error the caller can fix at the call site is not.
  - Assignment detail is **not** exposed. It would carry a reason the serving response does not send.
- `FlagContext(userId, profileId)` for evaluating as a specific person. **Supply `userId`
  consistently or not at all** — the serving side prefers it over `sourceId_profileId` when deriving
  assignment, so toggling it at sign-in re-buckets the person mid-session.

### Changed

- `kotlinx-coroutines-core` moved from `implementation` to `api`. The whole flag surface is
  `suspend`, so a consumer could not call a public method without adding the dependency by hand —
  a packaging bug wearing a documentation note. Purely additive for existing consumers.

### Fixed

- The `no-local-bucketing` guard could pass while scanning nothing. Its scan root defaulted to
  `src`, which no Android project has, so running it without `GUARD_SRC` set read zero files and
  then blamed the allowlist. A missing scan root now fails the run, and the output states how many
  files were read.
- Two compiler warnings on every build: a `@JvmOverloads` with no effect on `FlagDetail`, and
  `waitForInitialization`'s unused parameter suppressed under detekt's rule id but not the Kotlin
  compiler's.

### Testing

- The mutation gate's `targetClasses` allowlist matched **none** of the six classes the flag change
  touched, so its 85/85 measured untouched code. The pure decisions now live in `types/Flags.kt`,
  inside the gate: 36 mutants, **36 killed**. Suite: 203/228 (89%) with 380 unit tests passing.
- Verified on-device against a live backend (API 34 emulator): no crash on any path, every failure
  and unmatched-key path returns the caller's default, and the request on the wire matches what the
  unit tests assert — including `allFlags` omitting `names` entirely rather than sending `[]`.
- **Regression coverage for INT-5166** (`logOut()`/`reset()` not rotating the anonymous profile id).
  The defect itself was fixed in 3.0.3 and does not reproduce — three successive reads on an API 34
  emulator returned three distinct ids. It was a **race, not a missing rotation**: v3.0.2 minted a
  fresh id through a coroutine-launching helper inside a fire-and-forget block, so it landed after
  `logOut()` had already returned. Reproduced on v3.0.2 (one id across three reads, a new one five
  seconds later) and confirmed fixed on 3.0.4. What was missing was coverage of the *wiring*: `logOut()`
  rotates only because it shares `logoutHandler()` with `reset()`, and the existing tests assert
  `clearAllStorage()` directly, so giving either call its own path would have reintroduced a
  High-priority privacy bug with every test still green. Three tests now pin it — each entry point
  reaches the rotation, `logOut` keeps the queue while `reset` discards it, and successive rotations
  each yield a new id. All three were proven able to fail against planted mutants, including one
  (rotate once, then reuse) that only the new successive-rotation test catches.

## [3.0.4] - 2026-08-21

### Fixed

- Identity reads no longer race their writers. `getProfileId()`/`getSessionId()` read only an
  in-memory cache that background jobs populated, so a read immediately after `initialize()` —
  or any read after a process restart, before the population job ran — returned `""` even though
  the value sat in SharedPreferences. Three changes close the class of bug: storage writes update
  the cache on the caller's thread (persistence stays async, like `apply()`), reads fall through
  to SharedPreferences on a cache miss, and the profile id is minted synchronously before
  `initialize()` returns (`ensureProfileId`, replacing the fire-and-forget `validateProfileId`).
  Observed intermittently through the React Native bridge's e2e probe on cold devices.

## [3.0.3] - 2026-08-20

### Fixed

- `reset()` raced its own identity rotation. The rotation added in 3.0.2 ran on a fire-and-forget
  coroutine inside `clearAllStorage()`, so a caller reading `getProfileId()` immediately after
  `reset()` could still see the previous user's profile id. The wipe and the fresh mint now run
  synchronously before `reset()` returns — observed and verified end-to-end through the React
  Native bridge's e2e probe.

## [3.0.2] - 2026-08-18

A performance release. No API changes, no behaviour changes a consumer has to adapt to — the one
behaviour fix is a log line that was lying.

Every figure below was measured with `android.os.Trace` sections read by `TraceSectionMetric` on an
API 34 emulator, 5 iterations. An earlier internal estimate of "+340 ms of startup cost" was wrong:
it came from whole-app `timeToInitialDisplayMs`, which has returned anywhere from 417 to 649 ms on
identical code and cannot resolve a component this small.

### Changed

- **SDK initialization is ~3× faster: 26.18 ms → 7.93 ms.** The ktor `HttpClient` is now built on
  first use rather than in `Application.onCreate`. Constructing it was 13.79 ms — 53% of the SDK's
  entire init — because `HttpClient {}` with no explicit engine runs `ServiceLoader` engine
  discovery, which is classloading and reflection rather than network. Nothing on the common path
  needs it: event delivery uses the queue's own `HttpURLConnection`, and the two callers that do
  need ktor already run off the main thread. An app that never calls `recommendation()` and records
  no consent event never builds it at all.
- **A Baseline Profile ships inside the AAR**, cutting the SDK's own init a further 23%
  (27.81 ms → 21.33 ms under `Partial(Require)`).
- **`ktor-client-cio` removed.** `:app` declared two HTTP engines while pinning neither, so ktor
  selected one by classpath discovery and the other shipped unused. Removing it cut **1,225 methods**
  from a consuming app's dex (33,797 → 32,572), measured as an isolated before/after with only that
  line changed.

### Fixed

- **A rejected consent event no longer logs itself as delivered.** `HttpManagerService.post` reports
  failures — including every non-2xx — by returning `null` rather than throwing, so a 401 printed
  `Failed with status code: 401` and `Successfully sent events to server` one line apart, and the
  internal last-dispatch timestamp advanced for a send that never happened. Consent bypasses the
  durable queue, so that log line was the only signal a compliance decision failed to reach the
  platform.
- **`:push` was missing the `NewApi`/`checkTestSources` lint configuration** that `:app` and
  `:sample` both carry, so lint was not enforcing the `minSdk` floor on that module.

## [3.0.1] - 2026-08-16

`v3.0.0` was tagged and staged once already, then dropped before release: the tagged commit
predated the fix for `:app`/`:push` publishing to Maven Central in the same Gradle invocation (see
`RELEASING.md`), so it was never released. This version carries that fix and is otherwise
identical to what `3.0.0` would have shipped. The major bump is deliberate: `minSdk` moved and
several defaults changed behaviour, so a consumer upgrading needs to read this.

### Added

- **Durable event queue.** Events are persisted to SQLite before delivery and deleted only after the
  gateway confirms them. The previous queue was an in-memory list cleared *before* the network POST,
  so any failure or process death silently lost every unflushed event.
- **Delete-versus-retry policy** (`HttpStatusPolicy`). 408, 429, 5xx and network failures are
  retried; everything else at 300 or above is dropped. Previously an unrecognised 4xx was retried
  forever and, never being deleted, parked at the head of the queue and blocked every event behind
  it — one bad batch stopped all delivery permanently.
- **`Retry-After` is honoured** on 429 and 5xx responses.
- **A host application** (`:sample`) that consumes the library the way a customer does, with
  instrumented tests on an API 23 + 34 emulator matrix.
- **CI.** Compile, unit tests, instrumented tests, lint, ktlint, a coverage floor, mutation testing
  and AnimalSniffer now run on every pull request. Previously nothing ran on a PR at all —
  `publish.yml` triggered only on a `v*` tag, so a change that did not compile could be merged.
- **AnimalSniffer** API-compatibility gate against the `android-api-level-23` signature, so a
  dependency reaching for a class absent at `minSdk` fails the build rather than the app.
- **`@JvmStatic` and `@JvmOverloads`** across the public API. Java callers can now write
  `Intempt.track(...)` instead of `Intempt.INSTANCE.track(...)`, and defaulted methods expose the
  overload set Java expects.
- **`initialize()` returns `Boolean`** and reports failure. It previously returned `Unit` and
  swallowed every error, so a host app could not tell a working SDK from a dead one.
- **Explicit `targetSdk`** on the library module.

### Changed

- **`minSdk` 31 → 23.** A real customer was blocked by the 31 floor.
- **Apache 2.0.** The delivery substrate is vendored from
  [mixpanel-android](https://github.com/mixpanel/mixpanel-android); `NOTICE` names all derived files
  against their upstream paths, and both files ship inside the AAR.
- **`kotlinx-serialization-json` is now an `api` dependency**, not `implementation`. `JsonElement`
  and `JsonObject` appear in the public API, so as `implementation` the types were absent from a
  consumer's compile classpath and calling `recommendation()` failed to compile in the host app.
- **Jackson pinned to 2.13.5.** 2.16+ references `java.lang.BootstrapMethodError` (API 26), which
  killed every host app on Android 7.0/7.1 during initialization.
- **`logOut()` rotates `profileId`.** It previously restored the same one, leaking events between
  users on a shared device.

### Fixed

- **Every event was silently discarded.** Delivery posted with `headers = null`, so no
  `Authorization` header was sent, the gateway answered 401, and the batch was deleted as a
  permanent client error. The durable queue worked exactly as designed while losing 100% of events.
- **Passwords were sent in clear text** by autocapture. There are three text-read sites, not two;
  the third wrote `targetValue`.
- **A truncated 2xx was treated as a delivered batch.** A response shorter than its declared
  `Content-Length` returned success with a partial body and the batch was deleted, so events were
  lost with the platform never having finished accepting them.
- **`Retry-After` was discarded on every 5xx.** `ServiceUnavailableException` does not extend
  `IOException`, so it fell through to a generic handler and was wrapped, leaving the code that
  honours the header unreachable.
- **`isRetryable` disagreed with the transport above status 599.** The policy called such a status
  transient while `HttpService` called it permanent.
- **`CancellationException` was swallowed**, breaking structured concurrency with no exception
  anywhere: a cancelled scope kept working and the symptom was a leak.
- **API-level crashes:** `java.util.Base64` (API 26) in the auth path,
  `DatePicker.setOnDateChangedListener` (API 26), `PackageInfo.longVersionCode` (API 28).
- **R8 failed for every consumer** with `minifyEnabled true`, because ktor pulls in `slf4j-api`
  whose `LoggerFactory` references `org.slf4j.impl` classes absent on Android. The library now ships
  `-dontwarn` for it in `consumer-rules.pro`.
- **A malformed `apiKey` threw `IndexOutOfBoundsException`** from inside the auth path. A key without
  a `.` separator is now reported rather than fatal.
- **`initialize()` returned `true` with no config asset present.** Credentials are read lazily, so a
  misconfigured app was told it was healthy and dropped every event.
- **`SCHEDULE_EXACT_ALARM`** permission removed; it was never used.

### Removed

- **Client-side IP capture and the `ipapi.co` call.** The SDK used to fetch the device's public IP
  and city/region/country from `ipapi.co` on every session start and attach all four to the payload.
  It ran outside consent gating — `SessionTracker` was the only capture path that never checked
  `isUserOptIn` — with no consumer switch and no sub-processor disclosure anywhere in the repo.

  Replaced with the mechanism mixpanel-android uses: `?ip=1` on the ingestion endpoint tells the
  platform it may geolocate from the source IP of the request it already receives, and `?ip=0` tells
  it not to. The device never handles its own IP and no third party is involved. Configurable via
  `"useIpAddressForGeolocation"` in `intempt-config.json`, defaulting to `true` as Mixpanel's does.

  **Breaking, two ways.** `userAttributes` no longer carries `ipAddress`, `city`, `region` or
  `country`, and `SessionUserAttributes`' constructor lost those four parameters. Anyone reading geo
  off a session event gets nothing until the platform derives it.

- **Experiments and personalizations.** Those are `intempt.js` features and were never supported by
  this SDK's backend contract.

- **BREAKING: push notifications are no longer bundled in `com.intempt.sdk:intempt-android`.**
  Firebase Cloud Messaging, the notification-dispatch activity, and the push-notification webhook
  path moved out to a new, separate artifact: `com.intempt.sdk:intempt-push`. A host app that wants
  push notifications must now add that dependency explicitly:

  ```kotlin
  implementation("com.intempt.sdk:intempt-android:3.0.1")
  implementation("com.intempt.sdk:intempt-push:3.0.1") // add this to keep push working
  ```

  No code changes are required in either case: `Intempt.initialize()` detects `:intempt-push` at
  runtime and enables push automatically when it's present, and silently skips it (as it already
  did for a host app with no Firebase config) when it's absent. This was done to stop shipping
  Firebase, Jackson, and Glide — none of which any non-push consumer needs — in every install of
  the core SDK; see `docs/MIGRATION.md` for details.

## [2.0.1]

The last tagged release. Published to Maven Central as `com.intempt.sdk:intempt-android:2.0.1`.

No changelog was kept at the time, and this file does not invent one. `git log v2.0.1` is the
authoritative record of what that tag contains.

[Unreleased]: https://github.com/intempt/intempt-android/compare/v3.0.1...HEAD
[3.0.1]: https://github.com/intempt/intempt-android/compare/v2.0.1...v3.0.1
[2.0.1]: https://github.com/intempt/intempt-android/releases/tag/v2.0.1
