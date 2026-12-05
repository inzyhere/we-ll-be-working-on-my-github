# Mobster global discovery: first provider implementation

## Delivered

The authenticated `GET /v1/discover/videos` endpoint now uses a provider registry and the official YouTube Data API adapter.

Query parameters:

- `q` — required search text (2–200 characters)
- `limit` — optional page size (1–20, default 20)
- `cursor` — optional YouTube continuation token
- `region` — optional ISO 3166-1 alpha-2 region code
- `lang` — optional language code

The adapter normalizes results into provider-neutral records containing a stable provider/content identity, canonical URL, title, bounded description, creator metadata, safe YouTube thumbnail URL, publication timestamp, live state and availability state. Provider items with malformed video IDs are dropped. Thumbnails are accepted only from HTTPS `i.ytimg.com` URLs.

Live and upcoming broadcasts are identified from the official `snippet.liveBroadcastContent` field. Ordinary search results are labeled `video`, not `long_form`: YouTube search results do not provide enough metadata to reliably distinguish Shorts from long-form videos. A later metadata-enrichment step must make that classification before the mixed feed assigns workload-specific playback behavior.

## Quota and abuse controls

YouTube's current quota documentation assigns `search.list` its own bucket with a default limit of 100 calls per day; each search call costs one unit in that bucket. The backend therefore reserves a maximum of 70 discovery searches per YouTube quota day (midnight Pacific Time) by default, leaving 30 calls of headroom in that separate search bucket. Firestore transactions enforce:

- Shared daily search budget across all accounts
- Per-account daily limit of 20 searches
- Per-account limit of 5 searches per minute

The 100-call default is subject to change and may differ for this Google Cloud project. Reconcile the configured budget with the project's actual Search Queries quota before launch. Quota and rate-limit documents are backend-only under Firestore rules.

## Important boundaries

- Discovery currently queries YouTube only. The registry is the extension point for additional permitted providers.
- This endpoint returns transient search results; it does not yet persist a canonical global content index.
- It does not scrape arbitrary websites, bypass provider restrictions, resolve signed playback URLs, or claim universal coverage.
- Provider errors fail closed with bounded user-facing messages. API keys remain in Secret Manager-backed function configuration and are never returned to clients.
- YouTube's continuation token is passed back to the adapter; callers should treat it as an opaque cursor.

## Next implementation stages

1. Add source-health and provider capability metadata to the registry.
2. Add more permitted provider adapters and a normalized canonical index with source records.
3. Add bounded candidate retrieval and a single mixed feed endpoint.
4. Add explicit Shorts classification using reliable metadata rather than guessing from titles or duration alone.
5. Android discovery search now queries this endpoint in parallel with the existing local multi-provider search for All, Videos and Live tabs. Signed-out users and an undeployed/unavailable endpoint fall back to local discovery without blocking it.
6. Add more adapter coverage and metadata enrichment, then automated integration tests, deployment checks and manual device testing.
