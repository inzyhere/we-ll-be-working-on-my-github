# Mobster fast playback and native extraction roadmap

Last reviewed: 2026-11-22

## Current code path (verified in this branch)

Playback is deliberately split into resolution and media delivery:

1. Direct progressive files and HLS/DASH manifests are recognized without yt-dlp.
2. Public Reddit-hosted video posts have a native public-JSON adapter.
3. PeerTube instances use their documented public video API.
4. Unknown public pages are checked for direct media URLs in Open Graph, Twitter stream, HTML video/source and JSON-LD metadata.
5. Remaining supported provider pages fall through to the bundled yt-dlp bridge.
6. Media3 handles playback after resolution; the resolver does not decode or render media.

The adapter registry is real and is used by `PlaybackStreamResolver`. Matching native adapters run concurrently and the first structurally playable result wins; yt-dlp is only attempted after native adapters fail. The native provider set remains limited: direct URLs, Reddit, PeerTube and generic standard page metadata. **Most third-party website pages still use yt-dlp.** The existence of the adapter interface is not evidence that YouTube, Instagram, TikTok, Vimeo, Facebook or every other provider has a native implementation.

## Existing latency controls

- Direct media URL fast path.
- One in-flight resolution per page URL + request-header key.
- Matching native adapters race concurrently; yt-dlp remains a final-stage fallback.
- Per-adapter latency/outcome logs omit source URLs and sensitive headers.
- Playback extraction strips browser cookies and non-allowlisted credentials; cookies are not used to resolve public streams.
- Short-lived in-memory resolved-URL cache (45-second default, capped at 24 entries).
- Signed URL expiry parsing and safety margin.
- Bounded concurrent adapter attempts (three permits).
- Per-adapter timeout (12 seconds).
- Per-adapter, per-host failure cooldown with stale-state expiry and a bounded table.
- Feed-side concurrent provider discovery, per-provider deadlines and provider isolation.
- Existing playback/preload/cache infrastructure is separate from extraction.

These are implementation controls, not measured performance guarantees. No claim of instant playback or provider-wide success should be made without device/provider measurements.

## Native adapter promotion rules

A provider adapter may replace yt-dlp for a provider only when all of the following are true:

1. It uses an official API, a documented public metadata endpoint, or public page metadata that the provider permits.
2. It works without importing browser cookies, account tokens, private app state, or bypassing bot/access controls.
3. It returns a validated HTTP(S) media descriptor, correct headers, MIME/delivery type, expiry information and useful metadata.
4. It handles rate limits, access denials, malformed responses and transient failures distinctly.
5. It has deterministic fixture tests plus public, policy-safe smoke tests where possible.
6. It is compared against the fallback for success rate, p50/p95 resolve time, first-frame latency, rebuffering, bandwidth and failure recovery.
7. A failed native adapter can fall back only when the failure is genuinely retryable. Explicit provider denials and privacy/access restrictions must not be retried through another path to bypass them.

Do not scrape private endpoints, reuse another app's session, defeat anti-bot systems, or decrypt DRM. Some providers do not expose a lawful public playback API to third-party apps; those providers must use their official player, approved SDK/API, or external handoff instead of a fabricated native extractor.

## Priority order

1. **Instrumentation first:** adapter attempts now log adapter ID, elapsed time and outcome without source URLs or sensitive headers. Continue measuring cache hit/miss, resolver duration, first-frame latency, error class, manifest/progressive mode and expiry on real devices.
2. **Native adapter test harness:** fixture-based tests for adapter selection, URL validation, timeout, retry classification, expiry and header propagation.
3. **Provider adapters:** implement one provider at a time only after its permitted public interface is documented. Keep yt-dlp as fallback for compatible public URLs.
4. **Playback quality:** measure time-to-first-frame and rebuffer ratio independently from extraction time. Tune preloading based on network class, data saver, memory pressure and user intent.
5. **Rollout:** compare native and fallback paths on real devices, keep a kill switch per provider and roll back adapters that regress reliability.

## Performance definitions

- Resolve latency: request start to validated playable descriptor.
- First-frame latency: user playback intent to first rendered video frame.
- Rebuffer ratio: stalled playback time / total playback time.
- Cache hit rate: valid resolver cache hits / eligible resolution requests.
- Extraction success rate: playable descriptors / eligible public requests.
- Preload usefulness: prefetched items actually played before expiry / prefetched items.

Always report p50 and p95, sample count, provider, network class, device class and test date. Averages alone hide slow-tail failures.

## Reliability fixes in the current branch

- Discovery source registries and provider-health state are now explicitly initialized;
  this fixes undefined references in the Python search path.
- Provider circuit breakers allow one leased half-open probe after cooldown.
- SoundCloud music search receives a modestly longer aggregation window, while
  first results from other providers can still return early.
- Discovery, index fetches, YouTube search, thumbnails, Piped and Shorts refill now
  use process-wide bounded worker pools. A two-request admission limit applies
  backpressure instead of creating unbounded nested thread pools.
- Reddit/Vimeo login-required failures and other access restrictions are terminal,
  typed outcomes rather than generic retryable errors.
- Adaptive playback prefers H.264/AVC when available. Media3 decoder fallback is
  enabled; player diagnostics capture error codes and cause classes, and network or
  network failures get at most two controlled re-resolution attempts; decoder failures get one strict AVC re-resolution attempt.

No APK build or real-device verification has been performed for these latest changes.

## Performance acceptance targets (not yet measured)

These are engineering targets for a controlled 10 Mbps connection, under 50 ms
network RTT, a warm app process and a mid-range Android device. They are not
claims about current performance and must be measured on real devices.

| Area | Target |
|---|---:|
| Resolver in-memory cache hit | p95 <= 25 ms |
| First useful discovery card | p50 <= 1.0 s; p95 <= 3.0 s |
| Native public-page extraction | p50 <= 500 ms; p95 <= 1.5 s |
| yt-dlp fallback extraction | p50 <= 2.5 s; p95 <= 8 s |
| Progressive source first frame | p50 <= 1.5 s; p95 <= 3 s |
| HLS/DASH first frame | p50 <= 2 s; p95 <= 4 s |
| Slow-provider impact after first result | <= 350 ms aggregation window |
| Active extraction attempts | <= 3 |
| Concurrent discovery requests | <= 2 |
| Media segment cache | <= 256 MiB, disk-backed LRU |

Every benchmark must report p50/p95/p99, cold vs warm cache, provider, network
class, codec, device model, rebuffer ratio, failure rate, CPU and memory. Never
combine cache hits with fresh network extractions into one latency number.

## Current honest status

The direct, Reddit, PeerTube and standard public-page metadata paths are implemented. yt-dlp remains the broad compatibility fallback and is still the default page-extraction route for most providers. The fast-path/cache/concurrency mechanisms exist, but need test and real-device validation. This roadmap is not a declaration that native extraction coverage or playback performance is complete.
