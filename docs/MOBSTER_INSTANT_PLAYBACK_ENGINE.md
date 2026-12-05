# Mobster Instant Playback Engine

## Scope

The Instant Playback Engine coordinates client-side stream resolution, Media3 preloading,
buffering, caching, adaptive formats, and playback telemetry. It is not a CDN and cannot
make an origin server deliver data faster than the source/network allows.

## Playback path

1. Resolve the current video and upcoming feed items before they become visible.
2. Route resolution through MobsterExtractionEngine. Direct MP4/M4V/WebM/MOV/MKV,
   HLS and DASH URLs use a native adapter; public Reddit-hosted video posts use
   Reddit's public JSON representation. Other provider pages still use the bundled
   yt-dlp fallback with source-page headers and QuickJS where available.
3. Coalesce concurrent resolutions for the same page URL and request headers.
4. Keep successful resolved descriptors in a small in-memory LRU. The default TTL is
   45 seconds and is shortened when a signed URL exposes an expiry timestamp. Common
   epoch expiry parameters and AWS X-Amz-Date/X-Amz-Expires are recognized.
5. Register upcoming MediaSources with Media3 DefaultPreloadManager and hand the
   preloaded source to the player instead of building a second player.
6. Use the shared 256 MiB LRU disk cache for media segments. Cache keys are hashes of
   the resource key plus request headers, so different authenticated requests do not
   accidentally share cached bytes and raw signed URLs/cookies are not stored as keys.
7. Prefer adaptive HLS/DASH manifests for long-form/live streams when the extractor
   exposes them. Short clips prefer progressive combined streams for fast startup.
   Media3 selects among variants when the source actually provides an adaptive master
   manifest; a fixed MP4 cannot become adaptive merely through client code. Extraction
   prefers AVC/H.264 formats before VP9 when equivalent compatible choices exist, but
   falls back to available codecs rather than claiming VP9 is universally unsupported.

## Adaptive policy

The policy is recalculated when Android reports network changes.

- One item ahead is the conservative default.
- Two items ahead requires at least 256 MiB app memory class, no low-memory signal,
  at least 300 MiB currently available system memory, a validated connection, and
  estimated downstream bandwidth of at least 5 Mbps on unmetered networks or 8 Mbps
  on metered networks.
- Background data restriction disables the two-item preload mode.
- The policy updates Home and Shorts preload ranking/window live. Buffer durations
  are selected when each player is constructed; changing network conditions does not
  rebuild an active player solely to replace its LoadControl.

## Telemetry

Filter Android logs by MobsterPlaybackMetrics.

Useful events include:

- resolver_ms — extraction/resolution latency.
- resolver_cache_hit and resolver_inflight_deduplicated — resolver reuse.
- media_cache_hit and media_cache_ignored — disk cache behavior.
- preload_completed — Media3 finished its configured preload target.
- source_handoff_preloaded — whether playback received a prepared source.
- first_frame_ms — time from player preparation to first rendered frame.
- rebuffer_ms — rebuffer duration and event count.
- network_policy_changed — adaptive preload policy changed after a network update.

## Verification matrix

Run the Python suite and Android debug build before installing:

    PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
    gradle :app:assembleDebug --no-daemon

Then test on a physical device:

1. Wi-Fi, swipe through at least 20 Shorts and record first-frame/transition timings.
2. Metered mobile data, repeat and confirm the preload window becomes conservative.
3. Switch Wi-Fi to mobile data during playback and confirm network_policy_changed.
4. Replay the same video and confirm resolver/cache hits where the source URL and headers
   remain valid.
5. Test direct MP4, HLS master playlist, DASH manifest, and provider page URLs separately.
6. Test a source whose signed URL expires or returns 401/403/410, plus a transient
   timeout/disconnect, and confirm only one forced re-resolution attempt is made.
7. Repeat with low available memory and Data Saver enabled.

Performance targets are provisional until measurements are collected across devices,
providers, codecs, and network conditions. A sub-500 ms first frame is not guaranteed
for arbitrary third-party URLs.


## Current implementation status (2026-11-24)

The active Android source contains the resolver/preload/cache path described above, including the extraction engine, Media3 preload manager, shared disk cache, adaptive preload policy, dynamic load-control component, and playback metrics. These are source-level capabilities, not measured performance guarantees.

**Validation boundary:** the current implementation checkpoint has not been compiled or tested on a physical device in this reconciliation session. The verification matrix below remains outstanding. Do not claim sub-500 ms startup, provider-wide success, stable live DVR behavior, or production performance until those measurements exist.
