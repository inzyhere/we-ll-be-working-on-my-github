# Mobster Universal Media Platform

## Product definition

Mobster is a universal media discovery and playback platform. Extraction is one
delivery capability, not the product itself.

The user journey is:

1. Search once across independent media catalogs and public discovery sources.
2. Receive useful partial results quickly; slower sources continue only within
   bounded budgets.
3. Rank, deduplicate and diversify results using relevance, freshness, language,
   source quality, user signals and optional coarse regional trends.
4. Resolve the selected item through the provider's permitted playback path.
5. Start playback quickly, monitor stream health and recover from expired URLs,
   missing segments, network changes and unsupported codecs.
6. Fall back to an official embedded player or open the source when native playback
   is not permitted or available.

A search hit is not proof that media is publicly playable. A metadata API is not
automatically a playback API. These capabilities must be represented separately.

## Required architecture boundaries

### Search connectors

Each connector returns normalized metadata and a capability declaration:

- search: can discover matching items.
- metadata: can retrieve item metadata and refresh it.
- native_playback: can return a permitted direct, HLS or DASH stream.
- official_player: can be played only through the provider's player.
- external_open: can safely hand the user to the source.
- authentication: whether app-level or user-level authorization is required.
- rights: known license/attribution constraints and whether offline use is allowed.

The common search-hit model should include canonical URL, provider ID, provider item
ID, title, description, creator, thumbnail, duration, publication time, language,
engagement counts, license/rights metadata, source attribution, and capability flags.

### Playback delivery

Keep these paths separate:

1. Direct public media URL -> native Media3.
2. Provider's permitted public API -> provider-specific native adapter -> Media3.
3. Public page metadata / yt-dlp compatibility fallback -> validate and normalize ->
   Media3 only when the provider's terms and media rights allow it.
4. Provider requires its own player -> official embedded player.
5. Unsupported, private, login-only, DRM-protected, or unavailable -> explain the
   limitation and offer the source link; never attempt authentication or DRM bypass.

### Search pipeline

query -> normalize -> intent/language detection -> connector fan-out -> partial
results -> canonicalize -> deduplicate -> enrich -> rank/diversify -> cache -> paginate

- Query normalization: trim, Unicode normalization, typo tolerance, phrase handling,
  transliteration and safe query expansion.
- Intent: video, music, creator, topic, live, short-form, educational, etc.
- Connectors: independently timed and circuit-broken.
- Partial results: do not wait for the slowest source before showing usable results.
- Deduplication: canonical provider ID first, then canonical URL and perceptual
  metadata similarity; do not merge unrelated re-uploads blindly.
- Ranking: lexical relevance, semantic relevance, freshness, source trust, language,
  quality, user satisfaction and diversity. Do not equate raw views with quality.
- Pagination: provider cursors and continuation tokens, not fabricated offsets where
  an API does not support offsets.
- Cache: query-result cache with short freshness TTLs; obey each API's data retention
  and refresh requirements. Do not cache audiovisual bytes unless explicitly allowed.

## Provider/API feasibility register

Status is a product integration assessment, not a claim that credentials have been
created or a provider has approved Mobster.

| Provider | Official discovery/API path | Playback reality | Current assessment |
|---|---|---|---|
| YouTube | YouTube Data API v3 search.list | API search returns metadata; official YouTube player is the compliant playback path for API clients. API policy prohibits caching/downloading audiovisual content through the API. | Integrate metadata only with quota budgeting and required attribution/player rules. Do not treat the Data API as a direct-stream API. |
| Vimeo | Vimeo API v3; app token and public metadata/search endpoints | Access to a video's playback files depends on permissions, privacy and token scopes; use official player when direct playback is unavailable. | Strong candidate. API is available across plans; Vimeo Free is documented at 25 authenticated requests/minute. |
| SoundCloud | SoundCloud API; track search and playback endpoints | Requires registered app credentials and API authorization; only return playable tracks according to API access fields and provider rules. | Useful music connector, but app registration currently requires an Artist Pro subscription. Not a free-to-register API. |
| TikTok | Display API for an authorized creator's profile and recent videos | Display API is for creator-authorized video display, not a universal public video search or arbitrary direct-stream API. | Integrate only as creator-authorized display. Research API is separately approval-gated and limited to qualifying research use; not a commercial discovery shortcut. |
| Reddit | Reddit Data API with OAuth and registered app | Login-only posts remain unavailable; do not forward browser cookies or bypass account restrictions. | Auth required. Register/maintain the app under Reddit's current developer program; public unauthenticated access is changing during 2027. |
| PeerTube | SepiaSearch federated index plus per-instance REST API, including /api/v1/search/videos | Instance exposes public video metadata and streaming URLs according to its configuration. | High-priority open/federated connector. SepiaSearch global video search connector is now in the branch; native playback remains resolved through the origin instance. |
| Internet Archive | Public Advanced Search API (advancedsearch.php) and item metadata API | Public item files can be inspected through item metadata; only select files that are actually video and respect item rights/availability. | Search adapter added to the current branch; playback/file-selection remains a separate follow-up. |
| Mastodon | Instance API /api/v2/search and public timelines | Search depends on instance configuration; unauthenticated full-text status search is not guaranteed. | Optional social discovery connector, not a universal video index. |
| Wikimedia Commons | MediaWiki Action/REST APIs and Commons search | Media files may be downloadable/streamable according to file type and license; attribution/license must travel with the item. | Strong open-media candidate; add as a rights-aware catalog connector. |

## Important API constraints discovered

**Internet Archive playback path:** Search results are metadata-only until the user opens one. Mobster then reads the public Item Metadata API, rejects private/dark items and unsafe or non-video filenames, selects a supported MP4/M4V/WebM/OGV file, and streams the source-hosted `archive.org/download/{identifier}/{filename}` URL through Media3. It does not mirror the file or imply that every item is licensed for redistribution; license and rights metadata remain attached to the resolved descriptor. If no supported public file is present, normal extractor resolution or an honest unsupported/unavailable fallback applies.


**PeerTube playback path:** Mobster uses the canonical instance URL from SepiaSearch, then requests that instance's public `GET /api/v1/videos/{id}` endpoint. It prefers the instance-provided HLS playlist and falls back to a supported progressive file at or below 1080p. Only explicitly public videos and HTTPS delivery URLs are used; internal, unlisted, private and password-protected items are rejected. If the API is unavailable or exposes no supported media, the existing public yt-dlp resolver remains the fallback; it does not add credentials or bypass restrictions.


### YouTube

The Data API search.list is useful for discovery metadata, but it is quota
constrained. Current official documentation describes a default quota allocation
and a separate search quota bucket; each search.list call consumes one search
quota unit under the current granular system. Quota extensions require compliance
review. The YouTube API Services Developer Policies prohibit downloading, importing,
backing up, caching or storing audiovisual content obtained through the API without
prior written approval, and require the provider's attribution and player rules.

Official references:
- https://developers.google.com/youtube/data/getting-started
- https://developers.google.com/youtube/data/reference/rest/v3/search/list
- https://developers.google.com/youtube/terms/api-services-terms-of-service
- https://developers.google.com/youtube/terms/developer-policies

### Vimeo

Vimeo states that API access is available to all plans and users, while some
capabilities require paid plans. Its rate-limit documentation lists 25 authenticated
requests per minute for Vimeo Free. Respect 429 responses and endpoint-specific
limits; field filtering reduces response size and improves effective quota.

Official references:
- https://help.vimeo.com/hc/en-us/articles/12427702473105-API-technical-and-developer-prerequisites
- https://developer.vimeo.com/guidelines/rate-limiting

### SoundCloud

Current developer documentation says an Artist Pro subscription is required to
register API applications. The API uses OAuth 2.1 with PKCE, and client credentials
are confidential; secrets must stay server-side. Public track search exists, but
API requests require authorization. Reuse tokens rather than requesting one per
search.

Official references:
- https://developers.soundcloud.com/docs/api/register-app
- https://developers.soundcloud.com/docs/api/

### TikTok

The Display API can expose a consenting creator's profile and recent videos.
Research API access requires eligibility, an application and approval for a
research project; it is not a general commercial content-search API.

Official references:
- https://developers.tiktok.com/docs/en/display-api-overview
- https://developers.tiktok.com/docs/en/research-api-faq

### Reddit

Reddit's developer registration notice says existing Data API apps must be
registered; it describes access changes beginning January 12, 2027 and remaining
public API access ending in March 2027. Mobster must not depend on anonymous Reddit
scraping as its only path.

Official reference:
- https://developers.reddit.com/app-registration

### PeerTube, Mastodon and Wikimedia

PeerTube exposes a documented per-instance video search endpoint and supports global search through an external index when enabled. Framasoft identifies SepiaSearch as its promoted global PeerTube search index. Mobster searches Commons file pages, then batches the resulting titles through the TimedMediaHandler `videoinfo` API to retrieve video derivatives and machine-readable license/creator metadata. It chooses a validated HTTPS derivative, preferring non-VP9 mobile-friendly transcodes when available, while retaining the Commons file page as the attribution source. Mastodon's v2
search behavior depends on the queried instance's search backend and authentication
state.

Official references:
- https://docs.joinpeertube.org/api-rest-reference/api/operations/getvideos.html
- https://docs.joinpeertube.org/use/search
- https://sepiasearch.org/api/v1/search/videos
- https://docs.joinmastodon.org/methods/search/
- https://www.mediawiki.org/wiki/Wikimedia_APIs
- https://www.mediawiki.org/wiki/API:Search
- https://www.mediawiki.org/wiki/Extension:TimedMediaHandler/API

## Locked universal playback strategy

Mobster uses one player experience with a capability-driven source router. Provider
adapters are internal resolution components, not user-selectable extractors.

The router evaluates the best permitted path in this order:

1. Direct public media or a supported native provider adapter -> Media3.
2. Adaptive HLS/DASH manifest -> Media3 adaptive playback.
3. Provider-mandated official player -> provider's official embed/player.
4. Public web page with a usable website player -> Mobster Browser/WebView fallback.
5. Unsupported, private, login-only, DRM-protected or unavailable media -> clear
   explanation and original-source handoff.

This is not a promise that every site can be converted into a direct URL. The
provider's own player remains the correct route when its terms, authentication,
DRM or delivery design require it. No cookie forwarding, DRM circumvention,
paywall bypass or anti-bot bypass is permitted.

### Live-streaming capability (required product scope)

Live internet streams are a first-class Mobster media type, not a later downloader
feature. The universal search model and resolver must distinguish live broadcasts
from ordinary VOD so ranking, playback controls, buffering and recovery can use the
right behavior.

Permitted playback routes:

- Public HLS live manifests -> Media3 HLS with live-window and live-edge support.
- Public MPEG-DASH dynamic manifests -> Media3 DASH with live-window support.
- Public direct live media -> native playback only when the transport is genuinely
  continuous and supported; do not treat an ordinary MP4 URL as a live stream.
- Provider-hosted broadcasts -> official provider player when required by its API,
  terms, authentication model or delivery design.
- Private, login-only, DRM-protected or unsupported broadcasts -> explain the
  limitation and offer the source handoff; never bypass access controls.

The shared player must eventually expose a clear LIVE state, live-edge/seek-to-live
behavior where the manifest supports it, a sensible live DVR window when available,
latency-aware buffer policy, reconnect with bounded backoff, network-change recovery,
and correct handling when a broadcast ends. Live playlists must not be served from a
stale VOD cache entry; separate manifest freshness from bounded segment caching so
playlist refreshes continue while watched segments can still benefit from safe caching.
Do not promise low-latency or ultra-low-latency playback unless the provider's manifest
and delivery path actually support it.

Current status: Media3 already understands HLS/DASH live manifests at the playback
engine level. The native player now observes Media3's live-window state and shows a
LIVE action that seeks to the default live position. yt-dlp and PeerTube public-API live state are now carried
through discovery and playback metadata into Home feed cards, which label confirmed
LIVE, UPCOMING and ENDED results. Explicit live-stream searches prioritize confirmed
live results and then upcoming streams without disturbing adaptive rank order within
each group. Generic discovery also rotates through live-stream, live-sports,
live-music and live-news topics. Twitch public channel pages, Kick public channel/VOD
routes and YouTube /live URLs are now admitted by discovery validation and routed to
their provider-aware resolver families; this is not a guarantee that every channel
is currently broadcasting or that every stream is directly extractable. Recognizable
.m3u8/.mpd paths, common manifest/playlist paths and manifest-like query parameters
bypass disk caching while media segments remain cacheable. The adaptive buffer
controller applies a smaller latency-oriented reserve to Media3-confirmed live
playback while respecting the manifest's target live offset. Recoverable live
network failures now use bounded 1s/2s exponential re-resolution backoff. Still
outstanding:
complete provider-wide live discovery coverage, full DVR-window controls, low-latency
tuning, unknown extensionless-manifest detection and dedicated live reconnect/network-
change tests. A .m3u8 suffix alone does not prove a URL is live. Direct HLS/DASH manifest URLs
can also be identified from explicit format/type/mime query parameters when the path
has no media extension.

### Five-signal adaptive quality policy

The live controller is attached to both the Home MediaSession player and the Shorts
Media3 player. It consumes Media3 segment-throughput estimates, current buffered
duration, supported track formats, available system memory, recoverable media-load
errors, slow segment-load duration and dropped-video-frame counts. It applies a
conservative maximum bitrate/video-size envelope while leaving Media3 to select
among actual manifest representations. A shared mutable LoadControl also adjusts
minimum/maximum buffer targets and byte budgets during playback, and applies the
same allocator budget to speculative preloads so they cannot starve the visible
player. Downgrades react quickly while quality upgrades require sustained headroom.
It deliberately does
not synthesize lower-quality variants for single-file progressive sources. This
implementation still requires compilation, instrumented playback checks and
device measurements before it can be considered verified or tuned for production.

The quality controller is designed around five live signals:

- Network: measured segment throughput from Media3 load samples.
- Device: supported video tracks/formats plus dropped-frame counts in a rolling window.
- Memory: current available RAM and Android low-memory state.
- Buffer: live buffered duration ahead of the playback position.
- Delivery: upstream resource-open duration, Media3 segment throughput, recoverable
  media-load errors and slow-load counts. Resource-open duration includes connection
  setup and response headers; it is not pure TTFB or server processing time.

The shared upstream DataSource now measures resource-open duration for network
requests and emits bounded rolling p50/p95 samples. This measures connection setup
plus response-header/open time, not pure server TTFB; body transfer is measured
separately by Media3. It is a useful delivery-latency signal, not a claim about CDN
server processing time. Proactive progressive rendition re-resolution remains
follow-up work.

For HLS/DASH, Media3's adaptive track selection uses available representations
and these observations to select and switch quality. Upgrade decisions should be
conservative and require sustained headroom; downgrade decisions should be fast
when buffer health or delivery throughput deteriorates. The controller must also
respect device decoder support and memory limits.

For a single progressive file, there is no true in-stream bitrate adaptation.
Mobster now has a bounded recovery path: after a recoverable network failure, a
known progressive rendition may be re-resolved with the next lower height ceiling
(1080 -> 720 -> 480 -> 360 -> 240), but only if the source exposes another format.
This is failure recovery, not seamless in-stream adaptation. Proactive switching
based on sustained low throughput remains follow-up work. Never claim that a lone
1080p MP4 can become a real 480p stream without an alternate rendition or
server-side transcoding.

### Download quality presentation

The extractor may expose many format IDs for the same resolution because of
different codecs, containers and separate audio/video tracks. The download sheet
shows one best valid option per video height (for example 1080p, 720p, 480p and
360p), retaining the selected underlying format ID and merging separate tracks
when needed. Ranking uses bitrate, known size, stream completeness and compatible
container preference. Audio-only choices are grouped separately. Distinct
unknown-resolution file types remain distinct rather than being silently lost.
WebP is an image container, not a video resolution; it should appear only in an
image-download context when the source actually provides it.

## Performance and load objectives

These are engineering targets to measure, not guarantees:

- Warm cached search lookup: p50 under 30 ms.
- Cold search first useful results: p50 under 700 ms, p95 under 2 s on a good
  connection; show partial results rather than waiting for every provider.
- Cached playback descriptor lookup: p50 under 20 ms.
- First frame: p50 under 1.2 s on a good connection for compatible, warm sources.
- Provider fan-out: bounded global worker pools, per-provider deadlines, request
  admission/backpressure and cancellation.
- Playback: adaptive HLS/DASH when available; progressive range requests otherwise.
- Prefetch: next likely item only, with strict byte/time/memory budgets and cancellation
  on scroll or navigation.
- Downloads: independent queue, per-host concurrency, resume/range support only when
  server supports it, Wi-Fi scheduling and storage checks.
- Track p50/p95/p99, time-to-first-result, time-to-first-frame, rebuffer ratio,
  provider success rate, decoder failure rate, bytes prefetched but never watched,
  battery/CPU and cancellation rate.

No architecture can guarantee millisecond cold extraction from arbitrary public
websites. The practical target is near-instant cached navigation and first results,
plus aggressive but bounded concurrency and fast first-frame delivery.

## Continuous engineering self-audit

Every implementation batch must include a proactive review of the affected code,
not just the requested feature. Inspect call sites and lifecycle ownership,
concurrency/cancellation, stale state, resource cleanup, network and provider
failure paths, privacy/credential handling, accessibility and performance.

When an issue is found, fix it in the same batch when the change is bounded and
safe; otherwise record a concrete follow-up with its impact and dependency. Add
focused regression tests for corrected behavior and run available checks before
claiming success. A test being added is not the same as a test passing; a code review
is not a substitute for compilation; compilation is not a substitute for device
playback and network-condition verification.

Do not ask the user to manually inspect every small change. Keep a running
engineering checklist and report only meaningful blockers or verification gaps.

CI policy: pushes and pull requests run backend/Python/extension validation only.
Android APK packaging, signing and artifact upload are gated behind an explicit
manual workflow dispatch with build_apk=true. Do not trigger that option until the
implementation scope is declared complete and the user is ready for an APK.

## Security, rights and privacy

- Never ship provider client secrets in the Android APK. Use a shared backend token
  broker for confidential app credentials; user OAuth tokens remain scoped, encrypted
  and revocable.
- Never forward cookies, authorization headers or browser sessions to public search
  connectors. User-authorized OAuth is a separate, explicit flow.
- Never bypass DRM, paywalls, login gates, CAPTCHA or anti-bot systems.
- Respect robots, API terms, attribution, content licenses, retention and deletion
  requirements. A public URL is not proof of a redistribution license.
- Keep coarse location opt-in and use aggregate signals only; do not store precise
  coordinates for ranking.
- Treat all remote metadata and URLs as untrusted input. Validate schemes/hosts,
  redirect destinations, content types, response sizes and timeouts.

## Delivery sequence

1. Expand the first capability router into a complete source-capability contract
   covering native streams, adaptive manifests, provider official players, generic
   website-player fallback and clear unsupported-source handoff.
2. Use upstream resource-open latency together with segment throughput to tune
   delivery health decisions; add proactive progressive-rendition switching based
   on sustained low throughput.
3. Expand provider-wide live discovery, distinguish upcoming/live/ended states in
   search UI, complete DVR controls and reconnect policy, and add HLS/DASH live
   regression coverage.
4. Validate download-quality deduplication, audio grouping and selected format IDs.
5. Stabilize and execute regression tests for provider fan-out, circuit breakers,
   bounded pools, Internet Archive playback, PeerTube native playback, Shorts
   official-player lifecycle and adaptive quality selection.
6. Validate Wikimedia Commons derivative delivery and license attribution, then
   expand the public catalog with additional compatible sources.
7. Add PeerTube instance discovery and a health-aware instance directory.
8. Build a server-side connector registry and secret/token broker; add official
   YouTube/Vimeo/SoundCloud connectors where credentials and terms permit.
9. Replace search-engine HTML scraping as the primary source with official APIs,
   open catalogs, feeds and provider-owned public endpoints. Keep generic web search
   as a best-effort fallback only.
10. Build query understanding, ranking, deduplication, freshness and source diversity.
11. Add synthetic provider tests, load tests, device benchmarks and regression gates.

## Honest implementation status

The current Android/Python branch includes:

- Mixed discovery fan-out across YouTube, Internet Archive, federated PeerTube and
  Wikimedia Commons.
- Native public playback adapters for Reddit, PeerTube and Internet Archive.
- Wikimedia Commons discovery with validated direct derivatives and creator/license
  attribution.
- Official YouTube embedded playback on Home, the dedicated player and the Shorts
  inline surface.
- A first capability router that classifies YouTube official playback, direct
  progressive/HLS/DASH media and several known provider families. It is not yet a
  complete capability registry for every website.
- Generic public-page metadata extraction, bounded yt-dlp fallback, and short-lived
  metadata/playback caches.
- A live five-signal quality controller attached to the Home MediaSession player
  and Shorts player. It constrains Media3's adaptive selection using measured
  throughput, supported track dimensions, dropped frames, available RAM, buffer
  health, slow media-load durations and recoverable media-load errors. It also
  updates buffer time/byte targets without rebuilding the player. It has not yet
  been compiled or measured on devices.
- A shared resolver fast path for direct public MP4/WebM/HLS/DASH URLs. It bypasses
  extraction and sanitizes request headers centrally, so Home, Shorts and the full
  player can reuse the same behavior.
- Bounded progressive recovery: after a recoverable network failure, the player can
  request the next lower real rendition through yt-dlp, retaining format-height
  metadata and refusing to reuse an unknown-height format or invent/transcode a
  missing quality.
- Download-format deduplication: one selected best rendition per video height,
  selected format IDs retained, and audio-only options grouped separately.

Internet Archive resolves public item file metadata to a source-hosted video URL.
PeerTube resolves its instance API to HLS or a supported progressive rendition and
rejects every non-public privacy level.

Still outstanding: official API credentials, a server-side connector broker,
broader provider coverage, a complete capability registry and website-player
fallback contract, proactive progressive quality switching before terminal failure,
broader provider-wide live discovery, full DVR controls, low-latency tuning,
unknown extensionless-manifest cache bypass, proactive network-change detection and
recovery, full DVR controls and verified device performance. Live metadata
propagation, live search ranking and labels, recognizable manifest cache bypass,
latency-oriented live buffer policy, bounded retry backoff and the initial Media3
LIVE/seek-to-live controls are implemented but remain uncompiled and unverified. Upstream resource-open timing is now instrumented, but it has
not yet been compiled or measured on real networks.

Regression tests have been added for the Python bridge and download-format selector,
but the latest branch changes have not yet been executed or compiled. Do not treat
the current adaptive controller, Shorts WebView lifecycle or download deduplication
as verified until those checks run.
