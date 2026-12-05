# Mobster Global Discovery and Mixed Feed Architecture

**Status:** Approved architecture; implementation is phased.  
**Product decisions:** Global discovery, one mixed feed, playback diagnosis first.

## 1. Product contract

Mobster should discover publicly accessible video content across the global web and supported video platforms, then present relevant items in one continuously paginated Home feed. The feed may contain long-form videos, Shorts, live streams, and newly discovered content.

Global discovery does not mean crawling every URL indiscriminately, promising that every web page can be indexed, or bypassing provider restrictions. Each source must have a permitted discovery and playback path. Unsupported, private, DRM-protected, deleted, region-blocked, or expired media must be represented honestly and must not be offered as playable.

## 2. Logical architecture

1. **Source registry** — records source/provider identity, permitted discovery mechanism, supported content types, quotas, attribution requirements, and playback capabilities.
2. **Discovery adapters** — obtain candidates from permitted public APIs, feeds, sitemaps, provider search interfaces, creator submissions, and other approved integrations. Each adapter owns pagination, rate limits, retries, and freshness rules.
3. **Normalization and content intelligence** — normalize metadata, classify long-form/Shorts/live, resolve canonical identities, deduplicate mirrors, validate URLs, record timestamps, and assess availability.
4. **Unified content index** — stores canonical content records separately from provider-specific source records. One content item can have multiple source candidates without becoming multiple feed items.
5. **Candidate retrieval** — retrieves bounded candidate sets by topic, language, region, freshness, content type, and user interests. It must not load the entire index for a feed request.
6. **Recommendation and ranking** — combines relevance, freshness, quality, user feedback, watch behaviour, source availability, safety eligibility, and diversity constraints.
7. **Mixed feed API** — returns a stable cursor-paginated sequence of ranked items, with enough metadata for the client to render each type correctly.
8. **Playback resolution and delivery** — reuses the shared Mobster playback engine and provider-specific playback policy. Discovery success is not treated as proof that playback will succeed.
9. **Feedback and quality loop** — records impressions, starts, first-frame latency, watch duration, skips, hides, errors, and source health to improve ranking and operational reliability.

## 3. Canonical data model

### Content record

- `contentId`: stable internal identifier.
- `canonicalUrl`: normalized canonical page URL when available.
- `title`, `description`, `thumbnailUrl`.
- `creatorId`, `creatorName`, `providerId`.
- `contentType`: `long_form`, `short`, or `live`.
- `durationMs`: nullable for live content.
- `publishedAt`, `discoveredAt`, `lastVerifiedAt`.
- `language`, `regionAvailability`, `topics`, `tags`.
- `availabilityState`: `available`, `temporarily_unavailable`, `restricted`, `removed`, or `unknown`.
- `safetyState` and policy/eligibility metadata.
- `sourceIds`: references to source-specific delivery records.

### Source record

- `sourceId`, `contentId`, `providerId`, `sourcePageUrl`.
- `playbackCapability`: native URL, official embed, provider resolver, or unsupported.
- `deliveryType`: progressive, HLS, DASH, or provider-native.
- `lastResolutionAt`, `lastResolutionOutcome`, `lastAvailabilityCheckAt`.
- `expiresAt` for ephemeral delivery URLs; signed media URLs and cookies must not be stored as durable index data.
- Provider-specific headers or tokens are not to be exposed to feed clients or written to logs.

## 4. Discovery and indexing rules

- Use provider APIs and feeds where available; use public web crawling only where permitted by source terms, robots rules, applicable law, and technical access policy.
- Respect quotas, rate limits, backoff, crawl budgets, and source-specific freshness.
- Use canonical URLs and provider IDs for deduplication. Similar titles or thumbnails alone are not sufficient to merge two videos.
- Separate content identity from source identity so alternate lawful sources can be tracked without duplicate feed cards.
- Recheck availability with provider-appropriate intervals. Do not synchronously resolve every candidate during feed rendering.
- Treat live streams as time-sensitive records with explicit live/ended/upcoming state and short freshness windows.
- Keep a provenance trail: which adapter discovered an item, when it was seen, and which permitted source record supports it.
- Apply safety, legal, rights, privacy, and provider restrictions before an item becomes feed-eligible.

## 5. Mixed feed contract

The Home feed is one ranked sequence, not separate long-form, Shorts, and Live silos. Every item carries an explicit content type and rendering/playback capability.

The ranking layer must:
- enforce diversity so one provider, creator, topic, or content type cannot dominate indefinitely;
- account for freshness without allowing low-quality novelty to overwhelm relevance;
- use explicit user feedback (hide, not interested, block creator/topic) as strong negative signals;
- distinguish impressions from actual starts and meaningful watch time;
- avoid recommending unavailable or repeatedly failing sources;
- preserve a small exploration budget for new creators and newly discovered content;
- support cold-start users without requiring a mature personal behaviour profile.

The feed API must use opaque continuation cursors. A cursor should preserve ranking/session context sufficiently to avoid duplicates and unstable reordering between pages. Fetch bounded batches, deduplicate by `contentId`, and load more as the user approaches the end of the current batch. Never build an endless feed by downloading the entire index.

## 6. Playback diagnosis and shared delivery

Implementation priority is playback diagnosis before discovery expansion.

The shared playback foundation applies to Home, long-form, Shorts, and Live, while each workload retains a distinct policy:

- **Long-form:** fast startup, stable adaptive quality, reliable seeking, resume, and segment caching where valid.
- **Shorts:** prepare the next likely item, reuse prepared MediaSources where possible, keep one active player, cancel stale work, and strictly budget speculative network and decoder use.
- **Live:** refresh mutable manifests, stay near the live edge, recover from dropped connections, and avoid caching mutable playlists or stale live windows.

Instrument and distinguish:
- feed/API latency;
- resolver queue wait, cache hit/miss, adapter duration, and resolution outcome;
- upstream connection/response-header open duration by host;
- manifest and media-segment load duration;
- source submission, player prepare, and first rendered frame;
- rebuffer count and duration, dropped frames, and playback errors;
- preload requested/completed/hit/cancelled outcomes;
- cache bytes read and source/provider failure rates.

Do not call upstream open duration pure server TTFB: it includes connection setup and waiting for response headers. Do not infer Netflix-grade delivery from client-side buffer tuning. Mobster cannot control third-party provider encoding, CDN placement, origin capacity, or network routing.

## 7. Delivery phases

### Phase 1 — Playback diagnosis (current)
Trace every playback surface from item selection through source resolution, MediaSource creation, network open, buffering, and first frame. Correct misleading metrics and identify uninstrumented paths. Do not increase preload depth until measurements justify it.

### Phase 2 — Playback reliability and performance
Fix the measured bottlenecks. Verify resolver cancellation and timeouts, request coalescing, signed URL expiry handling, source failover, cache isolation, manifest freshness, adaptive quality, and surface lifecycle/resource cleanup. Keep speculative preloading subordinate to the active player.

### Phase 3 — Global discovery foundation
Define provider contracts and source registry, then implement bounded discovery adapters, canonical content/source records, deduplication, freshness and availability workflows, provenance, and ingestion quotas.

### Phase 4 — Unified index and mixed feed
Implement bounded candidate retrieval, opaque cursor pagination, mixed content-type rendering, availability-aware playback handoff, and diversity constraints.

### Phase 5 — Recommendations and learning
Add ranking features, explicit feedback, per-user personalization, exploration, cold-start behaviour, and aggregate community intelligence only after reliable event collection and privacy controls exist.

### Phase 6 — Scale and verification
Add ingestion scheduling, backpressure, observability, index maintenance, load testing, automated regression tests, and end-to-end device tests. Manual device testing is intentionally deferred until the implementation phase is complete, but code-level validation and automated checks should still run during development.

## 8. Non-goals and guardrails

- No promise to index literally every web page or play every video found on the web.
- No indiscriminate scraping, authentication bypass, DRM circumvention, or reuse of private browser cookies.
- No synchronous global crawl or full-index scan on a feed request.
- No arbitrary five-item preload policy without measured network, memory, and decoder budgets.
- No durable storage of expiring signed playback URLs.
- No claiming production readiness, measured speed improvements, or device compatibility without corresponding tests and evidence.
