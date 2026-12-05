# Mobster Pulse — product and implementation specification

**Status:** Approved product direction; first implementation slice committed, pending validation  
**Scope:** Mobster's live-stream viewing experience, including eligible currently-live broadcasts from supported external providers. This does not require the stream to be hosted by Mobster.  
**Branch:** `feature/mobster-discovery-feed`

## 1. Product promise

Pulse makes a livestream feel like a shared live event. A viewer should feel that they are *inside the moment with other people*, not alone in front of a video. The audience is part of the experience, in the way a concert crowd is part of a performance.

Pulse is the one native live-stream audience-expression system. It is not a like/dislike feature, generic reaction rail, applause counter, chat substitute, or creator analytics dashboard.

## 2. Core loop

1. **Express:** A viewer voluntarily expresses a genuine feeling about what is happening now.
2. **Notice:** That expression contributes to a visible, shared Pulse moment across the livestream viewing surface.
3. **Join:** Other viewers can discover the moment and join it.
4. **Add a twist:** A joining viewer can add a different expressive nuance rather than being forced to copy the initiating expression.
5. **Evolve and fade:** The collective moment changes as real viewers participate, then fades naturally. It must not permanently clutter the video or require constant interaction.

A Pulse moment is a short-lived social event, not a permanent post or score.

## 3. Experience principles

- **On-stream, not panel-bound:** Pulse is experienced in the livestream canvas/viewing environment. It must not be hidden behind a separate reaction drawer as its primary expression.
- **Video-first:** Pulse never blocks essential video content, controls, captions, or accessibility affordances. Intensity and placement adapt to screen size and player state.
- **Real activity only:** Every displayed signal is grounded in valid, voluntary, rate-limited viewer input. Never synthesize viewers or participation.
- **Join without conformity:** A viewer can join the shared moment while contributing a distinct expression. Multiple sentiments can coexist.
- **Low-friction, not coercive:** No streaks, nagging, FOMO prompts, reaction quotas, forced onboarding, or constant notification loops.
- **Ephemeral:** Signals decay and disappear. No permanent public reaction history or user-level reaction leaderboard.
- **Accessible and calm:** Respect reduced-motion settings, provide non-motion alternatives, preserve captions, avoid flashing/strobing, and support screen readers and touch targets.
- **Works at small scale:** A stream with two viewers should still feel honest and meaningful; never fake a crowd to make a small stream look busy.

## 4. Expressive model — deliberately not locked to like/dislike

The product must support human expression rather than binary approval/disapproval. The initial vocabulary should be compact, legible, and context-flexible, and must be validated before it is frozen. Candidate expressive directions for research/prototyping include excitement, amusement, surprise/disbelief, curiosity, confusion, appreciation, disagreement, and frustration. These are candidates, not a final approved set.

Avoid presenting a wall of emoji buttons. A viewer should be able to express a feeling quickly, and the visual system should communicate it without requiring viewers to read a dense legend. Avoid literal violent gestures; playful metaphors such as a facepalm may be considered only if they are unambiguous and safe across contexts.

## 5. Shared moments and expressive twists

A moment can be initiated by one viewer, but the UI should not imply that the initiator owns the crowd or that later participants endorse the exact same sentiment.

Joining should allow:
- adding support to the same expressive direction; or
- contributing a different expressive nuance to the same live moment.

The interface should make the distinction between *joining the moment* and *matching the original feeling* understandable. A divergent expression must not be treated as hostile, ranked below the dominant feeling, or hidden merely because it is less popular.

Do not expose individual participants' identities by default. Aggregate counts or presence indicators must use privacy-aware thresholds and avoid making small groups identifiable.

## 6. Visual and motion direction

Pulse should feel like audience energy woven into the livestream, not a decorative animation layered over every frame. Explore restrained, peripheral, spatially-aware visual treatments that can gather, ripple, swell, or shift in response to genuine aggregate activity. These are visual exploration directions, not a mandate for a specific effect.

- Keep the main action and faces visible.
- Prefer edge/peripheral placement and brief transitions over full-screen overlays.
- Scale visual intensity to actual participation with conservative caps.
- Decay smoothly; do not flash or pulse at unsafe frequencies.
- Provide static/reduced-motion representations.
- Never let raw event volume directly dictate unbounded visual intensity.

## 7. Safety, integrity, and privacy

- One active expression per viewer per moment at a time; allow changing or withdrawing it.
- Apply server-side rate limits, duplicate suppression, replay protection, and abuse monitoring.
- Prevent brigading from overwhelming the stream; use bounded influence, anomaly detection, and moderation controls without silently treating disagreement as abuse.
- Do not allow Pulse to target, name, shame, or harass a person.
- No user-level reaction leaderboards, public shaming, popularity rankings, or reaction-based creator rankings.
- No use of Pulse as an input to recommendations, feed ranking, advertising, monetization, creator payouts, or moderation enforcement.
- Do not expose participant-level emotional histories to streamers or other viewers.
- Creator controls should include pause/disable and a clear indication when Pulse is unavailable.
- Moderation reports and chat content are separate systems and must never be repurposed as Pulse sentiment.

## 8. Technical requirements

- Use the shared backend/API and authenticated identity; do not make Android-only business logic the source of truth.
- Model Pulse as short-lived stream-scoped events and aggregate state, not an unbounded per-user event log.
- Use server-authoritative timestamps, validation, rate limiting, and expiry.
- Support reconnect/resubscribe and stale-state recovery; late joiners receive only the current live aggregate, not an unnecessary full event history.
- Design for horizontal scaling and high fan-out. Prefer bounded aggregate updates over broadcasting every raw viewer event to every viewer.
- Keep Pulse transport separate from media playback so a Pulse failure never interrupts video/audio playback.
- Define graceful degradation for weak networks, backgrounded apps, stream end, and disabled Pulse.
- Avoid storing sensitive inferences about a person's emotional state. Retain only the minimum short-lived operational data needed to deliver and protect the feature.

## 9. Implementation progress

The first implementation slice is present on `feature/mobster-discovery-feed`:

- Server-authoritative moment creation, joining with an expressive twist, expression updates, withdrawal, and active-moment listing.
- Authenticated API routes under `/v1/live/{streamId}/pulse`.
- Aggregate-only parent documents are readable by authenticated viewers for Firestore realtime subscriptions; participant documents, raw aggregate state, and rate-limit records remain server-only.
- Public expression counts and audience size remain hidden until at least five distinct viewers participate in the same moment; they are hidden again if the active audience falls below that threshold.
- Short-lived moments, bounded maximum lifetime, and per-viewer creation/change/withdrawal throttles shared across moments on the same stream, with Firestore TTL policies for transient records.
- When a moment is below the five-viewer privacy floor, the Android client still presents a neutral “Add to this moment” entry point. It does not expose hidden counts or expression categories, and allows participation to build the audience to the threshold.
- Android overlay filters moment expiry against a ticking local clock; Firestore query listeners do not automatically re-evaluate time-based predicates as wall-clock time passes. Realtime listener failures clear stale audience visuals rather than leaving an old crowd state on screen.
- Private raw aggregate state separated from the realtime-readable moment document, with a five-viewer privacy floor for public audience counts and expression breakdowns.
- Android Pulse overlay with live aggregate updates, peripheral audience-energy visuals, expression selection, joining, and withdrawal.
- The expression picker shows four candidate feelings by default and reveals the remaining candidates only after an explicit “More feelings” action. This keeps the live surface compact without freezing the provisional vocabulary or removing expressive nuance.
- The authenticated active-moments API response includes a boolean for the caller's own participation in each returned moment. The Android overlay restores this state after player recreation so a viewer can still withdraw; it never returns another participant's identity or expression.
- Android participation restoration is keyed to the authenticated Firebase UID, not a generic signed-in flag. Switching accounts clears the previous viewer's local Leave state before restoring the new viewer's own participation.
- Live discovery results pass a provider-qualified stream key into the full player; ordinary VOD playback does not mount Pulse.
- Home inline playback now mounts the same Pulse overlay for currently-live feed items, so the shared audience experience is not limited to the search-result player.
- Double-tap like gestures are disabled on live Home feed items; Pulse remains the sole live audience-expression interaction.

**Not yet verified:** automated Functions tests, Firestore rules/index deployment, Android compilation, device behavior, and production fan-out under load. The expression vocabulary remains provisional. No production deployment has been performed.

**Known production blocker:** the current implementation updates one aggregate parent document and one private aggregate-state document for every participation change. The privacy split prevents small-group sentiment disclosure, but does not solve the single-moment write hotspot; a complete sharded or otherwise bounded high-fan-out design is required before large audiences. Server-side live verification is registered for YouTube and PeerTube. YouTube still requires the `YOUTUBE_DATA_API_KEY` secret; PeerTube remains fail-closed until the exact instance host allowlist `PEERTUBE_LIVE_INSTANCE_ALLOWLIST` is configured in the Functions runtime. No production configuration or deployment was changed.

## 10. Scale and live-source implementation gates

The current single-document aggregate model is an initial functional slice, not a scale-ready architecture. Do not label it production-scalable or attempt a superficial shard patch.

### Aggregate scaling migration

A high-fan-out implementation must satisfy all of the following before replacing the current model:

- Participation writes must stop updating the same public moment document and the same private aggregate-state document for every viewer action. Adding shard writes while retaining either per-event shared-document update does not remove the hotspot.
- Assign each participant to a stable shard for the lifetime of their participation. Store that assignment with the private participant record so expression changes and withdrawals decrement the exact shard that received the original contribution.
- Keep shard documents private. Publishing shard-level counts directly would bypass the global five-viewer privacy floor and could reveal small groups through differencing.
- Publish a bounded, privacy-filtered snapshot through a coalesced materialization path. Materialization must be idempotent under trigger retries, tolerate out-of-order events, and avoid a trigger-feedback loop. A trigger that recomputes and rewrites the public parent on every shard event is still a public-document write hotspot.
- Define and document the maximum snapshot staleness, expected write/read amplification, shard count strategy, recovery behavior, and cost envelope. Do not describe eventually consistent snapshots as instantaneous real-time data.
- Preserve late-joiner recovery, expiry, audience-threshold transitions in both directions, and exact-once participant contribution semantics during migration.
- Migrate the client subscription contract and security rules together. Do not expose raw shard documents to clients as a shortcut.

The migration should be introduced behind a versioned aggregate contract or an explicit compatibility period. Existing moments must either remain readable through the old contract until expiry or be migrated with a verified, bounded procedure; never mix old and new counters in one aggregate.

### Canonical cross-client stream identity

Pulse stream keys must be deterministic across Android, web, iOS, and backend clients. Do not build them by replacing punctuation or truncating provider IDs: distinct native IDs can collapse to the same sanitized string.

The current Android client now derives the key as follows:

1. Trim the provider identifier and lowercase it using locale-independent rules.
2. Trim the provider-native broadcast ID without changing its case.
3. Reject an empty ID, an ID longer than 2,048 characters, or a provider identifier outside `[a-z0-9._-]{1,80}`.
4. Compute SHA-256 over the UTF-8 bytes of `{canonicalProvider}\n{canonicalStreamId}`.
5. Encode the digest as 64 lowercase hexadecimal characters and prefix it with `live_`.

The resulting key is 69 characters and fits the current API identifier limit. Every client must implement this exact normalization and encoding; do not hash a playback URL, signed media URL, title, or uploader name. This key is a collision-resistant namespace, not proof of provider ownership or current-live status. Older sanitized keys may remain as separate moments only until their existing short expiry elapses. For PeerTube, the native ID is instance-qualified as `<lowercase-host>/<uuid-or-shortUUID>` before hashing: the Android client derives it only from an HTTPS `/videos/watch/{id}` page URL whose ID matches the discovery result. This prevents identical UUID strings on different federated instances from colliding. The page URL itself is never sent as the native ID.

### Provider live-state verification

A syntactically valid or provider-qualified stream key is not evidence that a broadcast is currently live. Before accepting create/join requests, the backend needs a trusted live-state decision tied to the canonical provider and stream identifier.

- Reuse the shared discovery/source-resolution provider identity and lifecycle metadata where available; do not make the Android player the authority.
- Prefer official, unauthenticated public provider status interfaces or Mobster-owned lifecycle records. Do not bypass DRM, sign-in, access controls, anti-bot measures, or private APIs.
- Distinguish live, upcoming, ended, unavailable, and unverifiable states. Fail closed for new Pulse participation when current-live status cannot be established; return a stable, actionable API error rather than silently treating VOD as live.
- Cache only for a short, explicitly bounded interval appropriate to each provider's status freshness. Recheck during moment creation and define what happens when a stream ends while a moment is active.
- Keep provider verification separate from the Pulse expression and aggregation logic so unsupported providers can degrade gracefully without affecting playback.

Creator pause/disable controls also require a trustworthy ownership or channel-management capability. Do not offer external-stream controls merely because a viewer knows the stream ID.

#### Required verification request contract

The current `live_<sha256>` key is intentionally one-way. It cannot be used by the backend to look up a provider broadcast, so it must not be treated as the verifier's input.

The implemented server request contract carries both:
- `provider`: the normalized provider namespace from the shared source-resolution result; and
- `providerStreamId`: the provider-native broadcast identifier, preserved exactly after the same outer whitespace trimming used by the canonical-key algorithm.

The backend must independently normalize these fields, recompute the canonical Pulse key, and require it to equal the route's `streamId`. A mismatch is an invalid request. The client must never send an `isLive`, `liveStatus`, `verified`, or provider-response assertion that the backend trusts. The native identifier is lookup input, not proof of eligibility; do not log it unnecessarily or expose it in public Pulse documents.

The verifier should be an injected server-side dependency with a provider adapter registry, not provider-specific branching inside the Pulse aggregation service. Each adapter returns a typed result with one of `live`, `upcoming`, `ended`, `unavailable`, or `unverifiable`, plus a checked-at timestamp and bounded cache lifetime. Unknown providers, malformed responses, timeouts, missing credentials, quota exhaustion, and unsupported lookup methods resolve to `unverifiable`, never `live`. Do not silently fall back to the client discovery result.

Use stable API errors: `stream_not_live` for confirmed upcoming/ended states, `stream_unavailable` for confirmed unavailable broadcasts, and `stream_unverifiable` when the provider cannot be checked. Only `live` permits create/join. Listing and withdrawal should remain available for cleanup/recovery when a stream transitions out of live; new participation and expression changes should be rejected. Existing moments should be marked inactive or allowed to expire through a server-owned lifecycle path, not extended by client activity.

The YouTube and PeerTube adapters are registered and the fail-closed create/join gate is enabled. The target Firebase project still needs `YOUTUBE_DATA_API_KEY` configured with YouTube Data API v3 enabled and quota monitoring in place. PeerTube requires `PEERTUBE_LIVE_INSTANCE_ALLOWLIST`, a comma-separated list of exact HTTPS instance hostnames with no wildcard entries. If the variable is absent or a host is not listed, PeerTube status is `unverifiable` and Pulse create/join is rejected. Unsupported providers remain blocked until their own official adapters are implemented.




#### YouTube adapter and create/join enforcement

The Functions runtime registers the official YouTube Data API adapter for provider key `youtube`. Configure the Firebase Functions secret `YOUTUBE_DATA_API_KEY` with a project key enabled for YouTube Data API v3 and quota monitoring (for example, `firebase functions:secrets:set YOUTUBE_DATA_API_KEY`). The adapter calls `videos.list` with `snippet,liveStreamingDetails`, maps `liveBroadcastContent=live` to `live`, `upcoming` to `upcoming`, and `actualEndTime` to `ended`. Missing IDs map to `unavailable`; missing credentials, non-success responses, malformed responses, and network errors map to `unverifiable`.

Pulse create and join now require `provider` and `providerStreamId` in the request body. The server normalizes both, recomputes `live_ + SHA-256(provider + newline + providerStreamId)`, and rejects a mismatch with the route stream ID before checking provider status. Only a server-verified `live` result permits creation or joining. Leave and active-list recovery remain independent so viewers can withdraw and clean up after a stream ends. Android Home and Search preserve native provider IDs; PeerTube IDs are qualified with the exact instance hostname before hashing. Other unsupported providers remain unverifiable.

Do not put the API key in Android, web, or iOS clients. Monitor YouTube API quota and configure billing/quota alerts operationally. A key missing at runtime intentionally disables new Pulse participation rather than trusting client live metadata.


#### PeerTube adapter and instance allowlist

The Functions runtime registers `functions/peertube-live-status.js` for provider key `peertube`. It uses PeerTube's documented public `GET /api/v1/videos/{id}` endpoint and its `uuid`/`shortUUID`, `isLive`, `state`, and `privacy` fields. The adapter maps state `4` (waiting for live stream) to `upcoming`, state `5` (live ended) to `ended`, and state `1` plus `isLive=true` and public privacy `1` to `live`. A published non-live video is `unavailable`; non-public videos are not eligible.

SepiaSearch results can contain arbitrary federated hosts. The verifier therefore fetches only exact hostnames listed in `PEERTUBE_LIVE_INSTANCE_ALLOWLIST` (comma-separated, lowercase DNS names; no wildcards, IP literals, ports or localhost). The adapter constructs the HTTPS API URL itself, sends no user token, disables redirects, and fails closed for unlisted hosts, private/password-protected responses, malformed data, HTTP errors, timeouts and network failures. An absent allowlist intentionally disables PeerTube Pulse without affecting PeerTube playback or discovery.

Android's `mobsterPulseProviderStreamId` derives `<host>/<uuid-or-shortUUID>` from the HTTPS PeerTube watch URL and requires the page ID to match the discovery result ID. Home and Search hash that exact composite identity and pass it to the same overlay/full player. The backend independently validates the hostname against the allowlist and verifies the video record; the client never supplies a trusted live flag.

Official API reference: [PeerTube Video REST API](https://docs.joinpeertube.org/api-rest-reference/api/video.html) — `GET /api/v1/videos/{id}`, `isLive`, `privacy`, and video-state fields. The adapter and regression cases are in `functions/peertube-live-status.js` and `functions/peertube-live-status.test.js`.

#### Provider-verification abuse controls

Before calling an external provider, create/join validates the authenticated UID and consumes an account-wide verification budget: at most 12 provider checks per 60-second fixed window across distinct streams. This is separate from per-stream participation throttles, so an authenticated account cannot evade provider quota controls simply by rotating stream IDs. Budget records contain only a one-way UID hash, a bounded counter/window, and a TTL; Firestore client access is denied. Exceeding the budget returns the existing `rate_limited` API error (HTTP 429). The regression test covers the limit and window reset. This is a per-account control, not a substitute for project-wide provider quota monitoring or infrastructure-level abuse protection.

#### Implemented server verifier boundary

The backend contains `functions/live-stream-verification.js`, an injected-adapter verifier boundary with strict provider/native-ID normalization, a closed status vocabulary, bounded positive-status caching (including a 1,000-entry default cache cap), coalescing of concurrent checks for the same broadcast, timeout handling, and fail-closed behavior for missing adapters, malformed results, exceptions, and timeouts. Cache cardinality is bounded so authenticated callers cannot grow warm function-instance memory indefinitely by submitting unique native IDs. Concurrent viewers checking one broadcast share a single in-flight provider request, reducing duplicate quota use during audience bursts. Coverage is in `functions/live-stream-verification.test.js`, and both files are included in the static lint script.

The YouTube and PeerTube adapters are registered in the Functions runtime and the API supplies the provider/native-ID pair to the verifier for create/join. Only an official provider status response of `live` permits participation. Other providers remain fail-closed until supported by an official adapter. The target Firebase project's YouTube secret and PeerTube exact-host allowlist are operational prerequisites; no provider may be enabled based on undocumented endpoints or client-supplied live flags.

## 11. Validation before broad rollout

Test with small and large audiences, different stream genres, mobile screen sizes, accessibility settings, poor networks, and adversarial participation. Measure whether viewers report feeling more present and connected, whether they understand how to join and add a twist, and whether Pulse distracts from the stream. Do not optimize for raw reaction volume or time spent.

## 12. Explicit exclusions

No live-stream like/dislike buttons, generic emoji reaction bar, applause counter, chat replacement, creator analytics dashboard, audience ranking, artificial crowd activity, streaks, or engagement-pressure mechanics.
