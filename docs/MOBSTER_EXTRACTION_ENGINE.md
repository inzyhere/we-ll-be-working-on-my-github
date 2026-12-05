# Mobster Extraction Engine

## Architecture contract

The extraction layer is provider-neutral. Providers plug into a small adapter
contract rather than adding provider-specific branches throughout feed, player,
and download code.

The Android core defines:

- Request: source page, request headers, and force-refresh intent.
- Descriptor: normalized media URL(s), MIME type, delivery mode, headers, title,
  provider ID, and optional expiry.
- ProviderAdapter: provider matching and asynchronous extraction.
- ProviderRegistry: deterministic adapter ordering and duplicate-ID protection.
- Engine: bounded concurrent adapter attempts, first-valid-native-result racing,
  per-adapter timeout, cancellation propagation, invalid-result rejection, and
  per-host circuit-breaker cooldown.
- DirectMediaAdapter: native zero-extraction path for direct MP4-family, WebM, MOV,
  MKV, HLS, and DASH URLs.
- RedditPublicMediaAdapter: reads public Reddit post JSON and resolves Reddit-hosted
  progressive/HLS/DASH media without browser cookies or login bypass.
- PeerTubePublicMediaAdapter: reads the instance's documented public video API.
- PublicPageMetadataAdapter: resolves direct media URLs exposed by standard Open Graph,
  Twitter stream, HTML video/source or JSON-LD metadata; it does not execute scripts.
- YtDlpFallbackAdapter: generic compatibility fallback for providers that do not yet
  have a dedicated native adapter.
- Typed extraction failures: authentication-required, access-denied, rate-limited,
  verification-required, DRM-protected, transient-network and unsupported outcomes.
- Explicit video/music discovery registries and a bounded provider circuit breaker
  with a single half-open recovery probe after cooldown.
- Internet Archive Advanced Search connector for public movie metadata; it returns
  item pages and metadata only. Actual file selection, rights checks and native
  playback resolution remain a separate step.
- SepiaSearch federated PeerTube search connector, with safe HTTPS origin validation,
  pagination, NSFW filtering, language and licence metadata.

## Resolution order

1. Validate an HTTP(S) source URL; reject malformed URLs and embedded user-info.
2. Match registered adapters by priority.
3. Resolve direct media without invoking a page extractor.
4. Race matching native adapters concurrently; return the first structurally
   playable descriptor and cancel slower sibling attempts.
5. If no native adapter succeeds, invoke yt-dlp as the final broad fallback.
6. Bound active adapter work globally (default: 3 concurrent adapter attempts).
7. Time out each adapter (default: 12 seconds), preserve coroutine cancellation,
   and reject descriptors without valid playable HTTP(S) URLs.
8. Cool down failing adapter+host pairs, expire stale failure state, and bound
   the circuit-breaker table so one website cannot disable extraction elsewhere.

## Provider policy

Initial scope is publicly accessible, non-DRM media. This engine does not implement
DRM circumvention, credential theft, authentication bypass, or anti-bot evasion.
A provider adapter must use an access path permitted for the source. Search-result
visibility does not guarantee playback availability.

## Integration status

The engine is wired into PlaybackStreamResolver with single-flight request
coalescing, a short-lived signed-URL cache, expiry-aware TTLs and force-refresh
behavior. Direct media, public Reddit, PeerTube public API and standard public-page
metadata have native paths. Internet Archive has a dedicated public metadata-search
connector, but its item metadata/file selection path is not yet implemented. Matching native adapters race concurrently; yt-dlp
remains the broad final fallback for most third-party providers. This is a staged
migration, not a claim that every website is playable.

## Recent reliability work

- Restored explicit `VIDEO_PLATFORM_SEARCHES`, `PLATFORM_SEARCHES` and
  `MUSIC_PLATFORM_SEARCHES` registries; the prior branch referenced these names
  without defining them.
- Initialized the provider-health state that the circuit breaker referenced but
  did not declare, and added a leased half-open probe so concurrent requests do
  not all hit a recovering provider.
- Extended the music-search aggregation window modestly for SoundCloud while
  retaining early partial-result delivery.
- Propagated typed yt-dlp failure codes and retryability through the Kotlin bridge.
- Preferred H.264/AVC when adaptive manifests offer multiple video codecs; after a
  decoder failure, Mobster performs one strict AVC-only re-extraction (and refuses
  VP9 if the extractor ignores the requested selector). Enabled decoder fallback
  remains active, and player logs now record renderer error codes
  and cause classes without logging signed source URLs.
- Network failures receive at most two bounded re-resolution attempts; decoder
  failures receive one strict AVC re-resolution attempt per playback session.

These changes are source-level changes and have not yet been built or device-tested.

## Next implementation steps

1. Add native adapters for providers with documented, permitted public access
   methods; do not replace one generic extractor with another undocumented scraper.
2. Add adapter contract tests, Reddit public-response fixtures, concurrency tests,
   timeout/cancellation tests, and provider fallback tests.
3. Benchmark native-vs-fallback extraction latency, first-frame latency, timeout
   rate, fallback rate, and provider error rate on real devices and networks.

## Third-party extractor dependency policy

NewPipe Extractor is not bundled automatically. Its upstream project is licensed
under GPL-3.0 and currently lists YouTube, SoundCloud, media.ccc.de, PeerTube and
Bandcamp as supported sites. It is not a universal-web extractor. Do not add it
to the distributable app until the product's licensing/distribution model has
been explicitly reviewed. The existing yt-dlp bridge remains the broad public
compatibility fallback in the meantime.

Public playback extraction strips browser cookies and non-allowlisted credentials.
Cookies may be retained only for an explicitly user-started browser download,
encrypted at rest; they are not supplied to the playback extraction engine.
