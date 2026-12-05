# Mobster playback diagnosis — initial repository audit

Audit date: 2026-11-26
Branch: `feature/mobster-account-auth-cloud-data`

## Scope and decisions

Mobster's product decisions are:
- Global discovery across accessible public sources and supported video platforms.
- One mixed feed containing long-form videos, Shorts and live streams.
- Playback diagnosis is the first implementation priority.

This audit deliberately focuses on the existing playback path before adding more discovery load.

## Verified current implementation

### 1. Shared playback and extraction

- `PlaybackStreamResolver` is shared by the resolved-player path and the service's playback restoration path.
- The resolver recognizes direct progressive media and HLS/DASH URLs before invoking extraction.
- It uses `MobsterExtractionEngine`, whose registry runs eligible native adapters before the yt-dlp fallback.
- Resolution requests are coalesced by URL and sanitized request-header key.
- Successful resolved descriptors are held in a bounded in-memory cache (24 entries, 45-second default TTL, reduced for expiring signed URLs).
- The extraction engine is bounded; the roadmap records a maximum of three concurrent adapter attempts and 12-second per-adapter timeouts.
- The existing roadmap correctly notes that most third-party provider pages still depend on yt-dlp, and that these controls are not measured performance guarantees.

### 2. Media delivery

- Home playback is owned by `MobsterPlaybackService`; Shorts uses `ShortsPlaybackCoordinator`.
- Both use Media3 ExoPlayer and a shared `MobsterDynamicLoadControl` policy.
- `MediaPlaybackCache` configures a 256 MiB disk-backed LRU cache.
- HLS/DASH manifest-like paths bypass the segment cache; other media requests can use it.
- The datasource attempts to use an installed Cronet provider and falls back to Media3's `DefaultHttpDataSource`.
- Connection timeout is 5 seconds and read timeout is 12 seconds.
- The datasource records upstream-open duration and cache-read events.

### 3. Preloading — important discrepancy

The actual shared tuning in `MobsterInstantPlaybackEngine` permits:
- One upcoming item on conservative network/device conditions.
- Two upcoming items only when Android reports a sufficiently fast validated connection, no background data restriction, and enough memory.

The Home and Shorts preload policies only schedule distances 1 and 2. There is no five-item ahead preload window in these classes. This is intentional resource protection, but it means a claimed “five advance” setting is not represented by this current implementation.

Increasing the number without evidence would be unsafe: multiple video segments can compete with the active stream for bandwidth, cache space, decoder resources and memory.

### 4. Existing observability and its gaps

Already present:
- Resolver cache hit and in-flight deduplication logs.
- Resolver total duration and success/failure.
- Adapter-level metrics documented in the extraction roadmap.
- Upstream resource-open duration and rolling latency percentiles.
- Media cache-hit and cache-ignored logs.
- Preload completed/error logs.
- Media3 first-frame, buffering, and player-error callbacks.

Gaps or misleading details:
- The service's first-frame timer begins at `player.prepare()`, after URL resolution. It is therefore prepare-to-frame latency, not user-intent-to-first-frame latency.
- The service currently labels its buffering and first-frame metrics as `surface=full`, even though it owns the Home feed player. This makes surface-level analysis unreliable.
- Upstream-open percentiles are aggregated globally rather than partitioned by provider, delivery type, network class and surface. They exclude body transfer and are not pure server TTFB.
- Preload completion is logged, but preload usefulness (whether the user actually plays the prefetched item before expiry) is not measured.
- The cache emits hit events, but no consolidated hit/miss ratio is available.
- Shorts has preload completion/error logs, but the inspected coordinator does not expose an end-to-end Shorts tap-to-first-frame measurement.
- There is no single correlated playback attempt ID joining discovery, resolver, datasource, player and preload events.

## Initial diagnosis

The code has a substantial amount of performance machinery. That does not establish that the user-visible delay is caused by insufficient buffering or insufficient preload depth.

Likely failure domains must be separated:
1. Discovery/feed latency: the video item itself arrives late.
2. Resolver latency: a provider page requires slow extraction or retries.
3. Delivery startup: connection/open or initial segment transfer is slow.
4. Player startup: manifest parsing, track selection, decoder startup or first-frame rendering is slow.
5. Rebuffering: playback starts, but later segment delivery is unstable.
6. Preload mismatch: the next item was not resolved/registered/preloaded in time, or was evicted/expired before use.

Do not tune one stage to compensate for another. In particular, larger buffers cannot fix a slow provider resolver, and more preloading cannot fix an unavailable or expired media URL.

## Diagnostic implementation plan

### P0 — make measurements attributable
- Introduce a per-playback attempt identifier and safe structured stage logs.
- Measure feed-item visibility/user playback intent, resolver start/end, descriptor ready, MediaSource creation, prepare, first frame and first playing state.
- Report resolver duration separately from prepare-to-first-frame and total intent-to-first-frame.
- Correct Home/Shorts/full-player surface labels.
- Never log signed media URLs, query strings, cookies, authorization headers or raw source-page URLs.

### P0 — measure delivery quality
- Keep upstream-open duration, but report rolling p50/p95 by provider host, surface and delivery class where safely available.
- Add bytes and transfer duration at the datasource layer so a slow response-header phase can be distinguished from slow body transfer.
- Consolidate cache hit, miss, ignored and write outcomes into a meaningful ratio.
- Measure rebuffer count and duration per playback attempt, not only process lifetime.

### P1 — measure preload usefulness
- Record when an item becomes eligible, when its source is registered, when preload starts/completes/fails, and whether it is played.
- Record eviction/expiry and why a preload was skipped.
- Only after collecting data, compare one-ahead vs two-ahead policies. Do not default to five-ahead.

### P1 — run a controlled matrix
Test Home long-form, Shorts and Live separately across:
- Warm and cold app process.
- Warm and cold resolver/media cache.
- Wi-Fi and mobile data.
- Fast, moderate and constrained throughput.
- Direct MP4, HLS, DASH and provider-page extraction.
- At least one mid-range Android device and one lower-memory device.

Report sample count and p50/p95/p99; do not combine cache hits with fresh extraction or combine different providers into a single average.

## Acceptance gates before tuning

No claim of “Netflix-level” performance or “instant” playback until real-device measurements show:
- A lower p50 and p95 intent-to-first-frame time.
- No regression in rebuffer ratio or playback failure rate.
- A measurable preload-usefulness improvement.
- No unacceptable increase in data usage, memory pressure, CPU load or battery consumption.

## Not done by this audit

This document records verified code paths and observability gaps. It does not claim that the application has been built, run on a device, or benchmarked. It does not implement global discovery or change the current preload depth.
