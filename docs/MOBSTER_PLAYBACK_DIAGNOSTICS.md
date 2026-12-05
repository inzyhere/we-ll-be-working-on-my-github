# Mobster playback diagnostics and bounded extraction

## What is measured

The Android player emits structured log lines under `MobsterPlaybackMetrics` and `MobsterExtractionMetrics`. These are diagnostic measurements, not yet a production telemetry pipeline.

- Resolver: cache hit/miss, in-flight deduplication and lock wait. Keyed mutex entries use caller leases so an idle-looking lock cannot be evicted while a caller is waiting to acquire it.
- Source construction: separate `media_source_build_ms` measurements for Home preload, full-screen playback and Shorts, distinct from resolver time and player preparation.
- Long-form: resolution completion, media-source submission and first-frame timestamps.
- Shorts: resolution completion, source registration and activation-to-first-frame.
- Delivery: upstream open latency by host, rolling p50/p95, request count and failures.
- Extraction: semaphore queue wait, adapter execution time, total attempt time and outcome.

Logs intentionally omit full source URLs, signed media URLs, cookies and request headers. The delivery metric covers opening the upstream resource through response headers; it is not pure server TTFB and does not measure complete body transfer.

## Extraction deadlines

The provider extraction engine permits at most three concurrent adapter attempts by default. Each attempt now has two independent deadlines:

- Queue admission: 3 seconds by default. If all permits are occupied beyond this period, the attempt returns `provider_queue_timeout`.
- Provider execution: 12 seconds by default after a permit is acquired. Expiry returns `provider_timeout`.

Queue timeouts do not increment provider-host failure cooldowns. They indicate local contention, not evidence that the provider is unhealthy. Genuine retryable provider failures continue to feed the existing host-scoped cooldown policy.

The engine still falls back through supported adapters and the existing yt-dlp fallback according to its current resolver policy. These deadlines bound an individual adapter attempt; they do not guarantee a complete end-to-end playback start time because resolution may involve multiple adapters and retries.

## Shorts preload correction

Before the first visible page activates, source registrations can finish out of order. Trimming around the last asynchronously registered index could evict the actual first-visible source. The coordinator now defers window trimming until the first activation establishes the center index, then applies the existing bounded preload window.


## Playback log privacy

Playback failure logs should record provider/host, Media3 error code and exception class—not exception messages, stack traces, page URLs, raw media identifiers or resolved media URLs. Exception text and stack traces can contain request URLs with expiring signatures. The full player and Shorts retry paths were updated to avoid emitting those values. Do not reintroduce raw throwable logging in playback paths; add structured, explicitly allowlisted fields when new diagnostics are needed.

## How to validate on a device later

After implementation is complete, collect logs for the same set of test videos across long-form, Shorts and live:

1. Compare resolver duration, `media_source_build_ms`, source submission/registration, player preparation and first-frame timing as separate stages.
2. Compare `queue_wait_ms` with `execution_ms`; queue time points to local concurrency pressure, execution time points to adapter/provider latency.
3. Compare `upstream_open_ms` and host p50/p95 to distinguish resolution delay from media-delivery delay.
4. Repeat on Wi-Fi and cellular, with Data Saver on and off, and with warm and cold cache.
5. Verify that a queue timeout does not cause a provider cooldown and that cancellation releases permits.

Automated CI currently reports failed jobs without downloadable logs, so these changes have not yet been verified by a successful Android compile or device run. Manual phone testing remains deferred until the implementation phase is complete.
