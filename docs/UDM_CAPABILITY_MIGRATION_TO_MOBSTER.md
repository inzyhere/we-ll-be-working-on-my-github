# UDM capability migration into Mobster

**Decision:** Mobster is the only active product. UniversalDownloadManager is not a second product or backend target. Reuse capabilities, not UDM's separate identity or infrastructure stack.

## Non-negotiable architecture

- Repository: `inzyhere/UniversalVideoExtractor`.
- Active Mobster branch: `feature/mobster-discovery-feed`.
- Identity: existing Mobster Firebase Authentication UID. Never create a parallel UDM account, password store, or passkey identity.
- Backend: existing Mobster versioned Firebase Functions API, Firestore, and Firebase Storage adapters.
- Authorization: existing Mobster account-deletion gate, public/private profile policy, staff memberships and permission checks.
- Media playback/extraction remains independent of backend availability. Never move third-party provider cookies, DRM secrets, signed URLs or playback credentials into Firestore.
- Keep the existing Mobster social post contract (text, in-app voice and uploaded audio). Creator video uploads are a separate media domain.
- No Firebase billing-plan changes, paid workers, paid scanning services or new paid infrastructure without explicit owner approval.

## Capability mapping

| UDM capability | Mobster destination | Migration decision |
|---|---|---|
| Separate username/password/passkey identity | Firebase Auth + existing Mobster identity API | Do not port a second identity system. Add supported Firebase sign-in methods to the existing account. |
| Creator profile and published uploads | `publicProfiles`, existing profile APIs, `creatorMedia` | Reuse Mobster username, visibility, discoverability, follow and block rules. |
| Resumable creator video upload | Firebase Storage + `creatorMedia` API | Port owner-scoped upload orchestration and server-side metadata verification. |
| Rights declaration | Creator-media domain | Require explicit creator declaration; never treat it as independently verified rights clearance. |
| Malware/safety scan | Processing job adapter | Fail closed until a real scanner is configured and hash-bound scan evidence is verified. |
| Video metadata extraction/transcoding | Processing job adapter | Do not mark processing ready without a real, verified processor. |
| Automatic publication | Creator-media domain | Publish only after verified upload, processing ready, rights cleared, safety clean and moderation approved. |
| Creator media in profile/feed | Creator profile + mixed feed API | Add only published, discoverable, policy-eligible media; respect private profiles, blocks and moderation. |
| Global discovery/index/ranking | Existing Mobster global discovery + unified index | Extend source registry, normalization, deduplication, cursor pagination and ranking; do not copy UDM Postgres repository as a second database. |
| Download queue, retries, scheduling, notifications | Mobster Android media engine | Keep download bytes and queue state local by default; sync only explicit user-owned metadata/settings when needed. |
| Built-in browser, history, tabs, bookmarks, cookies | Mobster Android browser module | Port client capabilities into Mobster; browser session secrets remain device-local. |
| Media source resolution/playback | Existing Mobster playback/extractor engine | Keep provider adapters and player independent from Firebase/API latency. |
| Owner upload status | Creator-media API and profile | Use one Mobster account and one upload status contract. |
| Admin/employee moderation | Existing Mobster staff permission system | Extend scoped permissions; never trust client role fields. |

## Implemented in this migration branch

- Public creator-video discovery is connected to the existing Home mixed feed; signed URLs are not written to persistent feed caches.
- Public profile creator-video listing is connected end-to-end: authenticated API, strict single-segment username routing, private/public visibility checks, accepted-follow checks, mutual-block checks, pagination, short-lived playback URLs and the existing Android Mobster player. API tests cover authentication, malformed multi-segment paths and the verified viewer identity.
- Firestore composite index added for owner + publication state + creation time.
- Profile video list state is cleared when the viewer switches accounts or profile targets.

- `functions/creator-media.js`: validated video metadata, explicit rights declaration, owner-scoped upload record, upload metadata verification, creator upload listing and fail-closed publication gate predicate.
- Storage finalization now creates an idempotent, server-only `creatorMediaProcessingJobs` record tied to the immutable object generation, with queued status, retry budget and lease fields. This is a durable queue record, not a running processor; jobs remain queued until a trusted worker is deployed.
- `functions/api.js`: authenticated `POST/GET /v1/me/creator-media` and upload-completion endpoint.
- `functions/index.js`: API wiring.
- `storage.rules`: owner-only video upload path, server-record binding, 2 GB limit, video MIME restriction and no direct reads.
- `firestore.rules`: creator-media documents are server-only.
- `firestore.indexes.json`: owner/time listing index.
- Android `MobsterApi`: creator-video upload, owner status, public discovery and profile playback clients.
- `functions/creator-media.js`: staff moderation queue/actions, rights and safety review gates, audit records and automatic publication trigger wiring.
- Creator safety clearance now requires a server-only `creatorMediaScanEvidence` record bound to the media ID, immutable Storage object path and generation, a clean verdict, scanner engine/version, SHA-256 and completion timestamp. A caller-supplied evidence string alone can no longer mark a video clean.
- API tests and OpenAPI documentation.

## Verified client gaps

- The current Mobster browser now has persistent history/bookmarks and a WebView file-upload chooser in addition to back/forward/reload, JavaScript, cookies and media interception. It remains a single-WebView surface without a tab manager or isolated private browsing. Do not describe it as a complete everyday browser yet.
- Creator-media staff review APIs exist, but a complete in-app staff moderation console and a real processing/scanning worker are not present.
- Android CI compiles the current Kotlin source, but real upload interruption, playback, browser compatibility and UI behavior still need physical-device validation.

## Remaining work — required before production

1. Finish validating the creator-video picker and upload/status UI on-device, including large-file and interrupted-upload behavior.
2. Add a durable processing-job state machine and idempotent job claiming/retries.
3. Integrate a real malware scanner and trusted hash-bound evidence. Scanner failure, timeout, mismatch or missing evidence must never become clean.
4. Integrate a real media metadata extractor/transcoder and verify output objects before setting processing ready.
5. Verify the existing Mobster browser and download engine against the migrated capability list; implement only concrete gaps, keeping cookies and queue state device-local.
6. Extend global discovery with permitted providers and bounded ingestion; preserve provenance, canonical IDs, source-specific playback policy and cursor pagination.
7. Run Firestore/Storage emulator, API contract and on-device tests for upload, privacy, block, report, safety and unavailable-object cases.
8. Deploy Functions, rules and indexes only after explicit billing approval and after real scanner/processor configuration is available.

## Honest runtime status

A Git commit does not deploy Firebase Functions, Firestore rules, Storage rules or indexes. The code in this branch is not proof of a live production service. A creator upload can be recorded and verified, but it cannot be advertised as automatically scanned, transcoded, moderated or published until the missing trusted processing services are deployed and tested.
