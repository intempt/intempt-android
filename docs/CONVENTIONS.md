# Conventions

**The cross-SDK surface is not decided here.** Every Intempt SDK conforms to
`intempt-swift/docs/SDK-API-CONTRACT.md`, which is the single authority on method names, argument
order, defaults and what is deliberately withheld. This file covers what is specific to Kotlin and Android and
to this repo. Where the two disagree, the contract wins and this file is the bug.

## Status of the flag surface — the contract does NOT yet specify it

Read this before citing the contract for anything below.

| | |
|---|---|
| `SDK-API-CONTRACT.md` at `intempt-swift` `origin/main` | Contains **0** occurrences of `variation`, `allFlags`, `defaultValue` or `waitForInitialization` |
| Its `experiments()` section | Still says **"deliberately NOT in any SDK — decided 2026-08-15"**, and its action table names `intempt-android` with *"removal required"* |
| `intempt-swift` **#7** — *"...superseding the 2026-08-15 removal"* | **CLOSED**, `mergedAt: null`. It never merged |
| `intempt-swift` **#8** — same title as this work | **OPEN** |

An earlier version of this file and of the PR body said this surface was built *"against the wire
frozen in `intempt-swift` #7"*. **It was not frozen and #7 is not authority** — a closed, unmerged
PR settles nothing, and an open one is not precedent either. The 2026-08-15 removal therefore
stands.

**Ordering, superseded.** This file used to require that `intempt-swift` #8 land, or that a dated
supersession of the 2026-08-15 decision be recorded in `SDK-API-CONTRACT.md`, before this surface
merged. SDK-ALIGN (Beso 2026-11-27, D13/D20) is that supersession: it ruled the flag surface in for
every SDK and replaced the 2026-08-15 removal. The dated line in `SDK-API-CONTRACT.md` is added by
`intempt-swift` PR #44, and the contract wins over this file, so merge #44 first. The table above
describes `intempt-swift` `origin/main` before #44 and stops being true when it merges. The
supersession is not waiting on #8.

**Superseded in part by ruling R1 (Beso 2026-11-13):** `variationDetail`, `FlagDetail`,
`FlagReason`, `disableExposure` and `onFlagError` are public in every SDK, and the instance flag
surface matches the singleton's.

**Superseded 2026-12-06 (Beso, plan.md Decisions 6 Dec items 17, 22, 30):** flags are read from the
`flags` object of `POST /v1/choose` and exposure is sent to `POST /v1/expose`. The `/flags/*` routes
named in the SDK-ALIGN text of 2026-11-27 (D13/D20) are history; the reference is no longer
intempt-node `feature/feature-flags-node`.

## The rules that come from the contract

- **Flags are read from the `flags` object of `POST /v1/choose` (6 Dec decisions 17, 22, 30).**
  `variation*`, `variationDetail` and `allFlags` send one `/v1/choose` with `exposure: false` and
  read the `flags` map of the answer; `names` limits it to the keys asked for. There is no
  `/flags/evaluate`, `/flags/all` or stream route here. `choose(names, groups)` serves experiments
  and personalizations from the same route and returns the `Choice`s. Exposure is client side: a
  read queues it and the queue sends batches to `/v1/expose`. A choice the answer serves without an
  `experienceId` cannot be reported that way; the SDK logs one warning for it instead of dropping it
  silently.
- **A wrong-typed value falls back; it is never coerced.** A flag configured as a string and read as
  a boolean returns the caller's default, not `true`. Coercion makes a misconfiguration look like a
  deliberate value.
- **`variationDetail` is public, in every SDK** (ruling R1, Beso 2026-11-13), together with
  `FlagDetail`, `FlagReason`, the `disableExposure` overloads and `onFlagError`. The reason is the
  server's (`targeted`, `not_targeted`, `not_in_rollout`, `off`, `killed`, `not_client_side`), or
  `ERROR` with a `FlagErrorCode` (and a `FlagError` when the call failed), or `CACHED` when the last
  known value was served because the call failed.
- **Evaluation is REMOTE only.** No local rule engine, no flag store to poll, and no hashing utility:
  the server buckets, so no second implementation can disagree with it. `check-no-local-bucketing.mjs`
  enforces this in CI and a new bucketing helper fails the build.
- **No flag read throws (S11).** A blank key or one outside `^[a-zA-Z0-9_-]+$` returns the default
  with `FLAG_NOT_FOUND` and one warning per key; it used to throw `IllegalArgumentException`. A
  context the server cannot identify is `TARGETING_KEY_MISSING`, a wrong-typed value is
  `TYPE_MISMATCH`. A malformed *response* does not throw either: every field is read through `as?`.
  `choose()` is the exception, as in Node: a malformed `names`/`groups` entry throws, every runtime
  failure returns an empty list.

## Flag cache and stream (F15) — history, superseded 2026-12-06

Flags are read per call from `/v1/choose` and there is no stream; this section describes the
earlier `/flags/*` design and is kept only so the cache rules are not lost.

- One `/flags/stream` SSE connection per instance, opened by the first single read, reconnecting
  with a backoff of 1 s doubling to 60 s. It closes when the app goes to the background
  (`ProcessLifecycleOwner` ON_STOP) and reopens on the next read.
- While it is connected, an answer younger than 60 s is served from memory; a `flags_changed` event
  drops the named keys at once. Without it every read asks the server.
- A failed read (timeout, network, 5xx, parse) serves the last known value for up to 24 h with
  reason `CACHED`. A 401/403/400/404 never does, and a 404 or a served null forgets the entry.
- `allFlags` records nothing; reading a served key's value from the returned map queues one
  `/v1/expose` exposure for that map. `keys`, `containsKey` and `size` record nothing.
  `FlagMap.peek`/`snapshot` read without recording; `FlagMap.expose(key)` records once per map,
  for a bridge that copies the values first (PLAN §7 item 5).

## Credentials — decided 2026-12-06 (Beso); EXP-SERVE-004 conformance is still Sid's

The SDK scheme is ruled: `Authorization: Source <token>` plus `X-Intempt-App-Id` (see the 2026-12-06
paragraph below). What follows is the D4 history and the part that is still open.

`brain/product/specs/experiences/experiences-spec.md` records **D4 — "Does the server evaluation
endpoint require a credential?"** as unruled, with *"No recommendation. This is Sid's or the
reviewer's, and it blocks the audience-service work."* An earlier version of this file stated the
answer as settled. It is not, and an SDK repo is not where a priority-C security requirement gets
decided.

The two positions:

- `EXP-SERVE-004` (priority **C**) requires a **server** credential on the SDK-surface evaluation
  endpoint: the browser-facing path stays on the public key because it serves anonymous visitors,
  the server path must not, because the key held by a customer's backend is the credential and the
  response describes how the experience targets.
- Review asked for that to be removed and the call made with an API key instead. The spec states
  plainly that the two are not compatible.

**Decided 2026-12-06 (Beso; plan.md Decisions 6 Dec items 7, 17):** the SDK sends only the per-source
short token, `Authorization: Source <token>`, plus the app's package name as `X-Intempt-App-Id`
(`ConfigManagerService`). This is the agreed client scheme; it is not a D4 ruling: whether a short source token
satisfies `EXP-SERVE-004` is still Sid's. The block below is the pre-change header, kept as history.

**What this SDK sent before that change**, `core/services/HttpManagerService.kt`:

```kotlin
val authHeader = "Basic ${config.token()}"
```

That is the project's **ingestion** credential — the same one `/track` uses — shipped inside an APK
on an end-user device. It is not a server credential by any reading of `EXP-SERVE-004`. It is left
as-is deliberately: changing it is a D4 decision, and this repo may not make it.

**Consequence if D4 resolves toward `EXP-SERVE-004`:** the SDK's own credential is refused and
**every `variation()` call returns the caller's default** with `FlagErrorKind.AUTH`, logged at error
once per instance and reported to `onFlagError`. The public key is allowed on all four `/flags`
routes today (audience-service `PublicApiKeyDenyWebFilter`, verified 2026-11-27).

**Owner: Sid.** Routed, not resolved here. Never log the credential, never put it in a URL.

## Resolved upstream gap — an unanswered call and an empty result used to be the same value

Over choose-api, "paused", "not targeted", "unknown key" and "service unreachable" were one value
at the call site (known limitations 37 and 39). The `/flags` routes answer every key with a reason,
a 404 for an unknown key, and a null value for an unserved one, so `variationDetail` now tells them
apart.

## Assignment identity — `FlagContext.userId` breaks stability, it does not preserve it

`audience-service`'s `experience/payload/Identification.anonymousId()` returns `userId` whenever one
is present and only falls back to `sourceId_profileId` otherwise; `VariantChooserService.choose()`
keys the anonymous assignment on that value. So supplying `userId` on one call and omitting it on
the next re-buckets the person mid-session — what `EXP-ASSIGN-005` (H) and Sid's 2026-08-24 ruling
forbid.

An earlier version of `Flags.kt` promised the opposite in a doc comment. That comment is corrected,
the sample no longer demonstrates the footgun, and the property carries the warning. **Whether the
SDK should send `userId` for evaluation at all is a product question on `EXP-ASSIGN-005`** and is
routed with D4 rather than answered here.

Caveat kept rather than buried: the *primary* assignment key is `entityId` from
`segmentation.getId()`; only the `anonymousKey` path is verified from the source above.

## Surface parity — the instance carries the same flag surface as the singleton

Ruling R1 (Beso 2026-11-13): `IntemptInstance` carries every flag member `Intempt` does —
`variation`, `variationDetail`, `boolVariation`, `stringVariation`, `numberVariation`,
`jsonVariation` (each with a `disableExposure` overload), `allFlags`, `onFlagError` and `choose`. A flag method added to one goes on the
other in the same change; `IntemptInstanceDelegationTest` pins the instance wiring.

## Android specifics

- **The Mixpanel Android SDK is vendored as a substrate and recorded in `NOTICE`.** Keep that
  attribution accurate to what is actually in the tree: a NOTICE describing code that was never
  vendored is worse than none, because a requirement can be signed off against it.
