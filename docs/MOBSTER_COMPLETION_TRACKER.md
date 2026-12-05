# Mobster completion tracker

Updated: 2026-11-30  
Primary implementation branch: `feature/mobster-discovery-feed`  
Source/documentation head immediately before this tracker update: `3665ef348d41015b2dee69b6a38123d4fed7cd63`

This tracker separates source implementation from verified behavior. A commit, a passing static inspection, or a successful API write is not proof of a successful Android build, backend deployment, emulator test or device test.

## Current checkpoint — 2026-11-30

- The active Mobster implementation remains on `feature/mobster-discovery-feed`. The original branch and all historical branches were read-only during this reconciliation; no branch was reset, deleted, force-updated or merged wholesale.
- Ten live repository branches were audited: the original six-branch baseline plus `feature/mobster-account-auth-cloud-data`, `feature/playlist-single-video-download`, `integration/mobster-nov27` and `recovery/mobster-ui-mockup`. The audit was refreshed against active head `d12806ef63c022c1c0a4f7fe14362b3acc264fce`; exact heads, merge bases, branch-only/active-only commit counts and changed paths are recorded in `docs/REPOSITORY_RECONCILIATION_AUDIT.md`.
- The account/cloud branch was reviewed at head `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305`. Runtime, tests, Firestore rules, global-discovery and playback changes were selectively ported; the two branch-specific CI workflows were not copied. Its Android search-screen implementation was not copied wholesale because it referenced Activity state from a top-level composable; the global provider behavior was merged into the active Search screen while preserving its approved navigation and empty state.
- The 29-commit playlist/recovery branch is a prefix of the 78-commit playback/Shorts branch, not a separate implementation line. The older device-local creator-follow store and duplicate single-item Shorts activity remain unported because active Mobster uses the server-authoritative social graph and the session-based Shorts player. The new playlist branch is 10 commits beyond that recovery prefix and contains the user's approved complete-playlist-to-one-MP4 flow; it is not yet integrated into the active worker.
- The browser/search branch is superseded by the more developed active BrowserActivity and discovery-first Home/Search routing. The VidMate research branch remains isolated to research documentation/workflow; no proprietary assets or source were copied. The main branch's guarded Firebase deployment workflow has a safer active-branch counterpart; no workflow was dispatched.
- Current Home/Search/Profile/Notifications/Settings and playback source remains implementation-only until the staged validation gate is completed. The UI-recovery branch's privacy-preserving topic-lane retrieval is now present in active `feed_bridge.py`; see the source reconciliation follow-up below.

## Live reconciliation — 2026-11-27

- Audit source head: `7e27f779d57c5ecd961f8518a26238de5c4b4ae3`; the audit-document commit is recorded in `docs/REPOSITORY_RECONCILIATION_AUDIT.md`.
- The active branch contains 178 tracked blobs at that checkpoint. All nine live branch heads and their commit/path differences were inspected. Commit-ahead counts are ancestry facts, not instructions to merge.
- Account/cloud source is already represented in active code for the sampled API, rules and account surfaces; newer active discovery/playback files remain authoritative.
- The recovery UI branch's privacy fix is now present in active `feed_bridge.py`: provider query lanes use only whitelisted coarse `topic_affinity` categories. Watch titles, searches and creator identities remain local and are not sent to provider search endpoints. The corresponding offline tests are present but not executed.
- The approved playlist branch contributes a separate-file / one-ordered-MP4 choice. The Python core was ported in `22c0f69baff8c0b4958567eb768a2032a9e5f154`; the current source now also contains the Android worker, queue metadata, Search quality UI and browser/share entry-point wiring. End-to-end verification remains pending. The old build script and workflow changes are not imported.
- The Downloads-tab mismatch is corrected in current source: All / Downloading / Completed filters are present. A few legacy Vidzap strings remain in extraction diagnostics/path helpers; these are source cleanup items, not evidence that the previously user-reviewed APK showed old branding.
- Latest checked active/playlist commits have no GitHub status checks or workflow runs. No tests, Android build, APK, emulator/device test or deployment is claimed.

## Locked visual direction — uploaded Mobster dark/light showcase

The user's later mockup request supersedes older floating-glass navigation and full-width Home-card proposals wherever they conflict. `docs/MOBSTER_VISUAL_SYSTEM.md` is the authoritative current visual contract.

- Dark mode uses charcoal surfaces (`#121212`, `#1C1C1E`, `#242428)); light mode uses a soft neutral canvas and white content surfaces.
- Use sans-serif typography, restrained Mobster red, inset rounded Home cards and solid content surfaces. Avoid blanket glass, excessive blur, large shadows and decorative motion.
- Primary navigation is exactly **Home · Shorts · Search · Notifications · Me**. It is a compact, flat, full-width bar with a subtle top divider—not a floating translucent pill.
- Downloads and Settings remain accessible from Me. They are not removed to make room for the five primary destinations.
- Search opens to the mockup's blank state with Popular Topics, recent searches and “Search anything you love”; it must not automatically run `popular videos`.
- Home discovery loads independently of Search. Search results keep All, Videos, Music, Shorts and Live tabs.
- The mockup's screen set also includes Player, Live/Pulse, Download Quality, Downloads, Clipboard prompt, Profile, Create Post (Audio), Community Feed, Notifications and Settings.
- User-visible branding remains Mobster. Legacy internal class names/preferences may remain during a safe migration, but must not appear in user-facing copy or destinations.

## Acceptance checklist

Status key: `USER-CONFIRMED` = the user previously reported the behavior working; `IMPLEMENTED / UNVERIFIED` = source exists but the required acceptance test is pending; `PENDING` = not yet proven complete.

1. **Installation, launch and navigation**
   - [USER-CONFIRMED] The app installs and opens without crashing.
   - [USER-CONFIRMED] No old Vidzap branding/screens were observed in the previously reviewed build.
   - [IMPLEMENTED / UNVERIFIED] Bottom navigation routes Home, Shorts, Search, Notifications and Me. Downloads, Settings and Watch History remain reachable through Me.
   - [IMPLEMENTED / UNVERIFIED] Back unwinds nested Me destinations, returns from non-Home destinations to Home, and backgrounds the task from Home.

2. **Home feed and playback**
   - [IMPLEMENTED / UNVERIFIED] Home loads useful discovery independently of the Search query, restores cached content first, supports refresh/pagination and keeps source diagnostics out of consumer-facing UI.
   - [IMPLEMENTED / UNVERIFIED] Home cards preserve validated source aspect ratios, with 16:9 fallback, and use the approved inset/rounded mockup layout.
   - [IMPLEMENTED / UNVERIFIED] Shared playback resolution, in-feed Home playback, dedicated player handoff, first-frame/overlay behavior and graceful unavailable-source handling exist in source.
   - [IMPLEMENTED / UNVERIFIED] The long-form player shows a bounded Up Next list from already-loaded Home/Search results (maximum 20 validated items); Live and Shorts are excluded. Autoplay is a persistent, explicit choice and defaults off, with end callbacks on Media3 and the YouTube iframe path.
   - [PENDING] Generic video comments remain unavailable until an approved provider-authorized data source and privacy contract exist. Do not fabricate or scrape comments.
   - [PENDING] Verify sound, pause/resume, seek, fullscreen, captions/tracks, orientation, previous-player shutdown, background/foreground and long-form playback on device.
   - [USER-REPORTED CORRECTED] Home player overlay title and reveal/hide behavior were previously corrected; full regression remains required.

3. **Search and discovery**
   - [IMPLEMENTED / UNVERIFIED] Empty Search shows Popular Topics, recent searches and the mockup prompt; no automatic `popular videos` request.
   - [IMPLEMENTED / UNVERIFIED] Results retain All, Videos, Music, Shorts and Live tabs, suggestions, history controls, pagination and browser/analyzer URL routing.
   - [IMPLEMENTED / UNVERIFIED] Signed-in accounts can receive supplemental results from the quota-bounded YouTube Data API adapter; local cross-provider discovery remains independent and is the fallback when the backend adapter is unavailable.
   - [IMPLEMENTED / UNVERIFIED] The Live tab filters global-provider results to `live`; upcoming/ended items are not promoted as current live. Local-provider classification and provider freshness still require end-to-end verification.
   - [PENDING] The global discovery architecture is phased: YouTube is the first backend adapter, not a completed global index or full mixed-feed API.

4. **Authentication and account**
   - [IMPLEMENTED / UNVERIFIED] Phone OTP, username/password linked to the canonical Firebase UID, verified contact-email setup, phone-based recovery, SMS MFA gating, optional Google sign-in/linking and separate optional YouTube authorization exist in source.
   - [IMPLEMENTED / UNVERIFIED] Sign-out/account-switch isolation, profile identity, display-name edit, profile picture, privacy/discoverability, own-profile posts and account deletion require end-to-end verification.
   - [PENDING] Firebase Console configuration, verified contact-email delivery, real SMS/MFA delivery and provider-collision recovery have not been verified.

5. **Profiles, social and notifications**
   - [IMPLEMENTED / UNVERIFIED] UID-scoped saves, likes/dislikes, creator follows, follow requests, block/report, text/audio posts, comments, profile counts, notification inbox, read/unread/delete and push preferences exist in source.
   - [PENDING] Verify cross-account isolation, private-profile requests, block behavior, audio upload/playback, moderation and notification deep links on device/emulator.

6. **Live and Pulse**
   - [IMPLEMENTED / UNVERIFIED] Server-side provider verification and Pulse eligibility exist; unsupported/unverifiable streams fail closed.
   - [IMPLEMENTED / UNVERIFIED] Pulse is the sole native live-audience expression system. Do not add live like/dislike, generic emoji reactions, applause counters, audience ranking, artificial crowd activity or a chat-replacement mechanic.
   - [PENDING] Verify only currently-live streams can join Pulse; VOD, upcoming, ended and unverifiable streams must be excluded. Test cancellation, rate limits, accessibility and small/large audiences.

7. **Downloads and playback stability**
   - [IMPLEMENTED / UNVERIFIED] Existing URL extraction, yt-dlp fallback, native adapters, Media3 playback, queue persistence, WorkManager recovery, resumable range downloads, torrent controls, format selection and quality/schedule sheet remain in source.
   - [IMPLEMENTED / UNVERIFIED] Download quality, progress, pause/resume/retry/cancel, background/reopen recovery, MediaStore/SAF open/delete and completion notification require device verification.
   - [IMPLEMENTED / UNVERIFIED] Automatic subtitle sidecar downloads remain removed; completion notification routes to Mobster's local player; saved-file thumbnail-grid actions exist.
   - [IMPLEMENTED / UNVERIFIED] `DownloadsScreen` exposes All / Downloading / Completed filters and applies the matching job lists; device verification remains pending.
   - [IMPLEMENTED / UNVERIFIED] The complete-playlist-as-one-MP4 mode is wired through Android sharesheet and in-app browser entry points, quality selection, ordered concatenation, pause/resume and a hard 1,000-entry cap. Python tests are present but not executed; Android compile and device verification remain pending.
   - [PENDING] No unexpected crashes, audio overlap, resource leaks or major battery/thermal regressions.

8. **Privacy, backend and platform portability**
   - [IMPLEMENTED / UNVERIFIED] Private account data is UID-scoped; public profiles use an explicit public projection; contact email, phone, tokens, follow edges, reports, staff roles and provider quotas are server-owned or denied to direct client access.
   - [IMPLEMENTED / UNVERIFIED] The backend is API-first and modular, with Firebase as an initial infrastructure adapter; Android is not the business-rule authority.
   - [PENDING] Run Node tests, Firestore emulator/rules tests, security regression checks and account-deletion recovery tests. No backend deployment is claimed.

## Latest implementation slice — 2026-11-26

### Reviewed playback and privacy hardening

- `7eb9a003a3b52b58877796e083b9b2732edfe298` — include sanitized request headers in the playback cache key so different request contexts cannot reuse an incompatible cached resolution.
- `40385088bcf612d4d947662e74d54cd4fc5dd4c1` — remove sensitive provider details from extraction diagnostics.
- `51e2e9a61a13c52c5caee29f9cf44d87f1c6c6e3` — correct Android background-restriction handling and retain adaptive preload depth based on network/memory policy.
- `0a23dcd615308fd62724bf27c49047b13b510b64` — guard stale playback-source registration and redact signed source URLs from service diagnostics.
- `211ee1d4910265e9858fc5452af1f780aecfa2cf` — prevent Shorts preload-window races and redact source identifiers in coordinator logs.
- `b9db516d9a1b918b9fd982b380552da9ce6c3c4e` — align Shorts pager/preparation window with the bounded adaptive preload depth.
- `88445374343b199ad1160b10edaaf36d27eb4562` — redact source URLs and exception details in full-player diagnostics.
- `df0328047bbf7b89f1ac6bf0987b70a131208492` — protect keyed resolver mutexes with caller leases so an idle-looking lock cannot be evicted while a caller is waiting; this preserves in-flight extraction deduplication.
- `36748d3657bb10dc34ba9e2cd83d13e93ef3dce6` — measure Home preload media-source construction separately from resolver and first-frame timing.

### Authenticated global YouTube discovery

- `7138881e665d65eef1026f4817001ce6568ec848` — add provider-neutral global-video response models and authenticated Mobster API client.
- `71cedb17c2f149c0e4a32dd26818739cb89d3a32` — deny client access to global provider quota/rate-limit documents.
- `5e8e416cb90edb29b2e0dd82d09163131ce6c86e` and `6bb73aafa24ef9f082e0ab20118bba9f24589bfc` — add the authenticated API route and route tests.
- `c2d5498501db9bf049155ddd93dcb5e5d4dcad8d` — register the provider service and Secret Manager-backed YouTube key.
- `68d0daf6f00fecacd61b1000d373c7594f16ac3c` — include the new service and tests in Functions syntax validation.
- `ac1104048e66d0a6669d387dc631088e195948ec` and `0bfab4bad5d0b2c61b637a750267452221ba8888` — add the quota-bounded YouTube adapter and ensure missing credentials fail before consuming the shared search budget.
- `898e56d2e27629ecd8db7772701f8fc35186207f` and `fdd51e64d4e2e6e9305cbd84575bf422bf8c3a77` — integrate the authenticated provider in parallel with local search, preserve the mockup empty state/navigation, exclude upcoming results from Live, and reset provider pagination with query changes.
- The adapter is YouTube-only and transient. It is not a canonical global content index or a complete multi-provider mixed-feed service. No Firebase deployment or API-key configuration was performed.

### Mockup and documentation alignment

- `dc9751df1a64a56c9223c46e82ac62dd72c74ebf` — replace the floating glass navigation card with the compact flat five-destination Mobster bar.
- `32e5a98432c1d533f4cd3e95969c8fd8a68793bf` — make the uploaded dark/light showcase authoritative in the visual system.
- `be9e96e974739ec007074a4181d7eb775cda9fef` — correct README search, account/privacy and OpenCode-only APK build guidance; remove the obsolete hard-coded administrator email/deploy instructions.
- `248a4614e0eec4e2911d9ae0a0cc5d2008828067` — mark the older full-width Home UX proposal as superseded where it conflicts with the later mockup.
- `b88828c7aff5760d6f77a1463bda53620d6ebad5` and `3c56084d78f8d7376fcf53500eb91e188e86bf01` — add global-discovery implementation and playback-diagnostics evidence.

## Privacy-preserving discovery query lanes — 2026-11-27

- `9ebf3db5e30fb3371e747b5555fc82c33321ac69` — port the reviewed recovery-branch topic-lane retrieval into active `feed_bridge.py`. Only a whitelist of coarse categories from local `topic_affinity` may guide provider queries; personal titles, search history, creator identities and followed-creator names are not included in external search terms.
- `abea47ad87ff2f9782b30a9573ee082034670635` — add offline unit coverage for topic whitelist, local-history privacy, surface suffixes and cold-start fallback lanes.
- Status: **implemented in source; tests added but not executed**. No feed latency or on-device personalization claim is made.

## Single-file playlist Python layer — 2026-11-27

- `22c0f69baff8c0b4958567eb768a2032a9e5f154` — add a complete-playlist downloader with a 1,000-entry cap, ordered item analysis, explicit quality selection, direct-video URL support and a private manifest keyed by URL/playlist fingerprints. The manifest stores hashes rather than signed source URLs or request headers.
- Resume reuses validated completed items and continues partially downloaded items through the existing downloader's range-resume path. Missing playlist entries fail closed; no incomplete combined output is accepted.
- `46ca9184d4bfbc647a08f890185f787406298b69` — add offline regression tests for pause/resume without duplicate downloads, direct media without height metadata, incomplete-playlist rejection and source-token exclusion from the manifest.
- Status: **Python and Android source integration present; automated tests, Android compilation and device verification pending.** The Android worker normalizes and concatenates the ordered playlist parts, publishes the combined MP4 through the existing media publication path, and exposes Search, in-app browser and shared-link entry points.

## Build and validation policy

- The final fresh APK is built only through the OpenCode Android GUI from this single reconciled branch. Termux may host the OpenCode server; it is not the APK build environment. Do not use GitHub Actions to build the final APK.
- Before building, finish branch/path reconciliation, run the Python and Functions tests, compile Android, resolve the Chaquopy/Python 3.11 blocker, validate manifest/package/signature and perform available emulator/device checks.
- OpenCode must produce one APK containing all reviewed upgrades in the same source tree. Then install, device-verify and copy the verified APK to Android Downloads.
- No production deployment, Firebase billing activation, destructive branch operation or workflow dispatch is authorized without explicit owner approval.
- **Current validation status:** no Node tests, Python tests, Firestore emulator checks, Android/Gradle build, APK creation or physical-device checks have been run in this work slice. The acceptance gate remains closed.

## Pulse provider-verification cancellation (2026-11-24)

- The shared live-stream verifier now gives provider adapters an `AbortSignal` and aborts it when the server-side verification deadline expires.
- The YouTube Data API adapter propagates that cancellation to its fetch request and removes the abort listener on completion. This avoids leaving timed-out provider HTTP requests running after the API has already failed closed.
- Added a regression test asserting the provider signal is aborted at the verifier deadline.
- Status: **implemented in source; Node test suite not executed, deployed Functions behavior not verified**. Commits: `d3f7ce4`, `894dd26`, `e4872d5`.

## BitTorrent resume-checkpoint race hardening (2026-11-24)

- Resume-data alerts now derive the full v1/v2 identity from the alert's `AddTorrentParams.getInfoHashes()` payload instead of calling the legacy SHA-1-only handle accessor.
- Resume checkpoint writes and task checkpoint deletion now share a lock and re-check task ownership inside it. This closes a race where a late libtorrent save alert could recreate a `.resume` file after the user removed the torrent.
- Status: **implemented in source; Kotlin compilation, alert/removal concurrency tests and device recovery tests pending**. Commit: `8e1f2ffbcdd2bb32c1fd7e8782034183384296e6`.

## Private download cleanup hardening (2026-11-23)

- Multi-format queue submission now handles each selected format independently. A failed request rolls back its own private job directory and persisted metadata while already-enqueued formats remain intact; the UI reports partial success instead of presenting the whole batch as failed. **Android compilation and WorkManager failure-path testing pending.** Commit: `60dfa2b6d81a8534adc705c013bb752cc49aeedd`.


- Audit finding: paused-task cleanup trusted the persisted job-directory path and ignored recursive-delete failure. A malformed metadata path could therefore target a location outside Mobster's private download workspace, while the UI hid the task even if cleanup failed.
- Change: recursive deletion now requires the canonical task directory to be a direct child of this app's `mobster_jobs` directory under app-owned external or internal storage. Persisted header files must resolve inside that same task directory. The task remains visible if validation or deletion fails.
- Download scheduling now falls back to app-internal files storage if Android cannot provide the external app-specific Downloads directory; it no longer risks constructing a relative path from a null storage root.
- Status: **implemented in source; Android compilation and cleanup/fallback device tests pending**.
- Commits: `659493cf4325c344428f94f2cbe7742d09c89566`, `247185b315a5fd7b646e5c1150d63b9ea386733b`.

This tracker separates code implementation from verified behaviour. A pushed change is not a successful build or device test.

## Implemented in the feature branch; build/device verification pending

- Home discovery restores cached content, then on a genuinely fresh install starts with regional trending and entertainment queries. Approximate location is optional; locale-country discovery is the fallback when permission is declined or no recent location is available.
- Shorts discovery requires an explicit Shorts/Reels route or a known duration from 1–180 seconds; unknown-duration generic indexed candidates and known clips longer than three minutes are rejected. A populated feed continues past duplicate/empty provider pages with exponential backoff instead of stopping after three pages; an empty first-load still has a bounded retry limit.
- Home and Shorts carry creator channel IDs, profile URLs, avatars and available audience counts through their feed caches and search handoffs.
- Non-YouTube creator follows are UID-scoped Firestore account data; YouTube subscriptions remain managed through the connected YouTube account/API.
- Connected YouTube accounts can subscribe/unsubscribe and like/dislike/clear ratings through the official YouTube Data API. The UI updates platform state only after API success.
- Connected YouTube accounts refresh public like and subscriber counts when each Home/Shorts page is loaded. This is page-load refresh, not a push-based real-time counter.
- Home inline fullscreen now requests landscape and restores the previous orientation; MainActivity handles orientation changes without recreating the feed. The fullscreen download action is wired to the existing download options sheet.
- External subtitle tracks are attached to Media3 items and the first available track is marked as default. This still requires device verification with sources that actually expose captions.
- Stream resolution routes through the integrated MobsterExtractionEngine, with native direct-media and public Reddit JSON adapters, shared in-flight/cache reuse, signed-URL expiry-aware TTL, HLS/DASH manifest handling, progressive fast-start selection for short clips and one retry after recoverable Shorts stream failures.
- yt-dlp remains the generic fallback for provider pages without native adapters. AVC/H.264 is preferred before VP9 when compatible choices exist; VP9 remains a fallback rather than being globally disabled.
- Media3 Home/Shorts preload managers reuse prepared sources, share a disk cache, and adjust preload depth for network/memory/Data Saver conditions.
- Playback telemetry records resolver latency, cache/preload events, first-frame timing and rebuffering.
- Durable downloads include queue controls, scheduling, Wi-Fi transport constraints, resumable range downloads and the native BitTorrent engine.

- Backend v1 identity/profile foundation now includes verified Firebase-token principal checks, private account-profile synchronization through the Mobster API, username reservation, public-profile read/update, discoverability, follow/block/report operations, and consent-gated recommendation-model sync.
- Private `users/{uid}` root documents are owner-readable but no longer client-writable; the API replaces the root with an explicit schema, stores email only when the verified token says `email_verified=true`, and strips unexpected legacy root fields. Existing user subcollections are unaffected.
- Profile-picture support uses owner-scoped `profilePictures/{uid}/` objects, JPEG/PNG/WebP-only uploads up to 5 MB, server-side path, metadata, extension and file-signature validation, and Storage rules that allow reads for public discoverable profiles, or for private discoverable profiles only when the viewer has an approved follow edge; either-direction blocks deny access. Replacing/removing a picture also cleans up the previous owned object after the profile update commits. Android has a Me-screen picker/display flow; images are downsampled and decoded off the main thread. Device verification remains pending.
- Follow requests now require the target profile to be discoverable, and social actions verify that a username reservation still matches the profile document. Private-but-discoverable accounts remain followable through approval requests.
- Download recovery now treats temporary failures during the range-capability probe as retryable transport failures instead of silently falling back to a separate downloader. Existing range fragments remain available for the same job's retry.
- Segmented HTTP resume now selects a strong ETag for `If-Range`, or falls back to `Last-Modified` when the server only provides a weak ETag. Resume manifests record the validator type and use a new version so older partial state is safely restarted rather than resumed under an incompatible validator policy. The segmented path is skipped when progress/control files are not supplied. Focused validator-policy tests were added but have not been run.
- Account deletion is implemented as a recent-authentication-protected API and Android confirmation flow. A server-only deletion-job marker and three-minute lease prevent concurrent cleanup and allow a signed token from the original recently authenticated request to resume after a process interruption. The Firebase Auth identity remains enabled until final deletion; ordinary cleanup failures release the lock and require fresh reauthentication for another attempt. Authenticated API routes, identity/social/recommendation mutations and staff operations check the deletion lease; Firestore and Storage rules also block direct client access to private data and profile images while cleanup is in progress. Cleanup removes the user's profile/private Firestore tree, username reservations, recommendation snapshot, profile media, social edges and staff membership; moderation reports and staff audit records are retained with account identifiers removed. Firebase Auth deletion occurs last and treats an already-removed Auth identity as a successful retry, covering interruption between Auth deletion and job-marker cleanup. The Android client now allows 130 seconds for this endpoint against the server's 120-second function timeout. Ordinary cleanup failures release the lock and mark the job retryable; a fresh authentication is required for another attempt.
- Staff authorization now has server-only `staffMemberships` and `staffMembershipAudit` records, bootstrap-admin-only manager/employee assignment callables, bounded explicit namespaced permissions, and a shared fail-closed permission evaluator. Staff permission checks, assignment/removal operations and administrator changes also reject accounts whose deletion lease is active. This is the backend access-control foundation; staff-facing panels and domain-specific protected APIs are still outstanding. A caller-scoped `getMobsterStaffMembership` callable now returns only the signed-in user's current membership and reads administrator claims from Firebase Auth to avoid stale-token privilege display.
- Added account deletion lease/retry, API access-gate, identity mutation, social transaction, recommendation-sync, staff authorization and Firestore/Storage policy tests; the modules are included in backend lint. Earlier focused account-deletion and social-discoverability logic tests passed in an isolated Node harness with Firebase Admin primitives stubbed. The newly added race-condition and file-signature tests have not been executed. The complete backend suite, Firebase emulator behaviour, Android compilation and device verification remain pending; CI/build work is deferred per user instruction.

## User-reported correction audit

Status vocabulary: reported = reproduced/reviewed as a source path but no fix claimed; implemented = code change committed; tested = automated test executed successfully; device-verified = reproduced and confirmed fixed on a physical device.

- Search suggestions crash — **implemented, not yet tested/device-verified**. Connection creation is now inside the guarded block, non-2xx responses return an empty suggestion list, and cleanup tolerates connection creation failure. Commit: `d6327576032c6d1eedcf2d788c5ca0cfe14f53e6`.
- Fullscreen/compact native-player transition — **source-level hardening implemented; device verification pending**. The native PlayerView is no longer moved into a Dialog and recreated on fullscreen changes; the existing view stays in the same Compose position while its parent expands. Commit: `177fe4234fb16a55fd0986414ea72096b264db85`.
- Native player subtitle/quality controls — **implemented, not yet tested/device-verified**. Subtitle toggling now catches stale/released-player state failures; the overflow menu exposes a video-quality selector; track inspection is guarded and requires more than one supported video track before presenting quality choices. Commit: `9ee4a6153af70d34b78d86ba405dcd4bf90303fc`.
- Google sign-in "no credentials available" — **implemented, not yet tested/device-verified**. Credential Manager now falls back to Google's explicit sign-in option only when the ID-option flow throws `NoCredentialException`; other failures still surface normally. The same helper is used for fresh reauthentication. Commit: `bd3515763463ef71137045ec1399d21a283f2609`.
- Subtitle/quality control crash, fullscreen/compact white screen, Shorts latency and download failure after notification removal — **reported; not yet closed**. Existing code paths require targeted regression tests and physical-device verification. Do not treat prior implementation notes as proof these reports are resolved.
- Live search — **partially implemented; provider coverage not verified**. The Live surface now queries only YouTube and PeerTube, the currently integrated providers whose search responses can carry explicit live-state metadata; generic web-index providers were consuming the deadline but their results were discarded as unconfirmed. Added routing regression coverage, including a regional query that previously could be misclassified as Home; test execution is still pending. Commits: `520ec0a84efc2d7b7170e92a84c8fb9892f57d22`, `cb0d65da62b1dd71b19bd7b1e0f120ad1201f9ce`, `9ad41419f0f4dd2a736457ba20d1d558ceae4b1c`. The backend only returns streams whose provider explicitly confirms `is_live` / `live_status=is_live`. Public-index results for providers that omit live-state metadata are intentionally excluded, so the tab may be empty even when those providers have live content. Add provider-specific, policy-compliant live discovery with verified state rather than guessing from titles or URLs.

## Extraction engine status

- The provider-neutral Kotlin engine is integrated into PlaybackStreamResolver.
- Direct media and public Reddit-hosted video use native adapters. Reddit's adapter uses public post JSON only and does not import cookies or bypass account gates.
- The generic yt-dlp fallback remains active for providers without native adapters. Removing it before replacing its coverage would break provider playback.
- NewPipe Extractor remains excluded pending an explicit GPL-3.0 licensing decision.
- Bounded concurrency, adapter timeouts, cancellation propagation, invalid descriptor rejection and circuit-breaker handling are implemented; integration tests and real provider fixtures remain outstanding.

## External/platform limitations

- Instagram, Facebook, TikTok and other platforms do not share a common public follow/like API. Their generic Mobster Follow and Like actions remain local unless a platform-specific approved API integration is added.
- YouTube does not expose a feed-wide push stream of like/subscriber counts through this integration. Counts are refreshed on feed-page load; hidden statistics remain unavailable.
- A search result is not proof that the source exposes a playable stream. DRM, private/login-gated media, anti-bot challenges and provider changes remain source-controlled.
- NewPipe Extractor has not been added. Its GPL-3.0 obligations need an explicit licensing decision before it can be linked into the distributed app.

## CI and build verification

- Staged validation is explicitly authorized once the integrated implementation reaches the readiness gate. Do not run automated tests, builds, emulator/device checks, or APK creation before that gate. No current Android build, backend suite, emulator run, deployment, or physical-device test is being claimed as successful.
- Continue source-level implementation and review in this branch without spending the current work cycle on GitHub Actions runner allocation.

## Still requiring external verification

1. Run a fresh Android build and Python test suite after the latest changes. The latest inspected GitHub Actions job fails before runner allocation and has no steps or log blob; it does not identify a source compilation error. The earlier Codespaces build predates these latest changes.
2. Verify the configured Google OAuth Android client against the exact installed APK's application ID and signing SHA-1, and confirm the YouTube Data API is enabled in that Cloud project. Do not create a replacement client blindly.
3. On a physical Android device, measure first-frame latency and swipe transition latency across Wi-Fi, metered mobile data, low-memory conditions and Data Saver.
4. Verify provider-specific HLS/DASH manifests, progressive files, signed URL refresh and cache reuse with real source URLs.
5. Exercise pause/resume/retry/schedule/Wi-Fi-only and BitTorrent recovery across app restarts and Android process death.

## Acceptance targets

- Home and Shorts must not display a false successful subscription/like when the platform API rejects the action.
- The feed must never claim a fixed first-frame guarantee for arbitrary providers.
- No media/cache/engagement change is considered verified until a successful build and physical-device test are recorded.

## Latest live-discovery correction (2026-11-23)

- YouTube Live discovery previously reused ordinary `ytsearch` results with a text suffix ("live stream"). Those search results frequently lack an explicit live-state field, so the final strict live-state filter discarded them. The Live tab could therefore return no YouTube streams even when ordinary YouTube search worked.
- Added a dedicated YouTube Live-filtered search URL (`sp=EgJAAQ==`) and retained only entries whose extractor metadata explicitly reports `is_live` / `live_status=is_live`. Upcoming, ended, and title-only "LIVE" results remain excluded. PeerTube continues to use its explicit API live-state fields.
- Added mocked regression tests for the YouTube Live filter and rejection of upcoming/unconfirmed entries.
- Status: **implemented in source; tests added but not executed; no physical-device verification**. Commits: `a0defbe0d02643474973ddd1b85fd93fc99d6f04`, `d834c1175597a4eede139ee3efff453246484a7d`, `c5b1d71cb9d91d56417912d05bb3e381403a6d08`, `a491c166a0cfb2e0265b6fbe2aa0cee2e64b1a2a`.

## Shorts playback handoff guard (2026-11-23)

- Audit finding: `ShortsPlaybackCoordinator.activate()` previously continued into the normal play path when a requested media ID had not yet been registered. In a page-swipe/source-resolution race, this could leave the previous Short playing beneath the newly selected page.
- Change: when playback is requested for an unregistered media ID, pause the current player and return without handing off the stale source. Once the requested source is registered, a subsequent activation can perform the normal preload/player handoff.
- Status: **implemented in source; automated Android test not added/run; physical-device verification pending**.
- Commit: `d4a4d3d48f9fc95a51451efff3e4d43ed9192928`.

## Download publication integrity guard (2026-11-23)

- Audit finding: the MediaStore publication path treated a null output stream as success because the copy was safe-called. It could then clear `IS_PENDING`, delete the temporary source and report completion without having written the media bytes.
- Change: both MediaStore and user-selected SAF folder publication now reject missing/empty source files, require a non-null output stream, compare copied byte count with the source length, and only delete the temporary source after the destination write succeeds. MediaStore publication must also confirm that the pending-state update affected a row; failures delete the incomplete destination and retain the source for diagnosis/retry.
- Status: **implemented in source; Android compilation and device/storage-provider verification pending**.
- Commits: `2111a20765b9b316a493e1f96514576efd791459`, `f978d52ad3bcf0e3c0feeeb706d9ee1e6b6a8330`.

## Queued-download metadata recovery (2026-11-23)

- Audit finding: the direct `MainActivity.startDownload()` entry point enqueued work without calling `DownloadTaskManager.record()`. If the app reopened before WorkManager emitted progress, the Downloads screen could not recover the title, URL, or job directory for that queued task, leaving it difficult or impossible to control from the UI.
- Change: construct one immutable request-data snapshot, persist it before enqueueing, and align the direct path's job directory with the current `mobster_jobs` layout.
- Status: **implemented in source; Android compilation and queue/process-restart verification pending**.
- Commit: `01eaa97d5bbc7135d55d9935627adfc0f76a50ca`.

## Synchronous download-task snapshot persistence (2026-11-23)

- Follow-up audit: `DownloadTaskManager.record()` used asynchronous SharedPreferences `apply()`. A process death immediately after enqueue could occur before the queued task's recovery metadata was durably flushed.
- Change: persist the compact task snapshot with synchronous `commit()` and fail the enqueue path explicitly if persistence fails. Callers record before enqueueing, so a queued task is never intentionally created without its recovery metadata.
- Status: **implemented in source; Android compilation, main-thread latency and process-death verification pending**.
- Commit: `c2d35a3d49e6b35ece0abc6e50e22d82c5a27613`.

## Notification cancellation consistency (2026-11-23)

- Audit finding: the notification's Cancel action unconditionally called `cancelUniqueWork()`, unlike the Downloads screen, which lets a running worker observe the cancel marker. Direct cancellation could mark a CoroutineWorker cancelled while its Python/native IO operation was still unwinding.
- Change: the receiver now reconciles the unique work state off the broadcast thread and delegates running/queued cancellation to `DownloadTaskManager.cancel()`. Running tasks stop through the control file; queued tasks are cancelled safely; paused terminal tasks have persisted headers cleaned and are removed from the visible history.
- Status: **implemented in source; Android compilation, notification-action and process-race verification pending**.
- Commit: `9ec6626fbc36427a8bde6874b450a11c42948aeb`.

## Shorts resolver retry discipline (2026-11-23)

- Audit finding: Shorts retried every non-official-player extraction error twice, even when the provider explicitly marked it non-retryable (for example, access denial or rate limiting). The retry loop also had no backoff; a transient outage could trigger immediate repeated extraction.
- Change: retries now require an explicit transient/retryable signal or a compatible-stream/codec fallback case. Transient retries use a short increasing delay; access-denied, authentication-required and rate-limited results fail gracefully without hammering the provider. Unexpected thrown errors retry only when their message matches the transient network classifier.
- Status: **implemented in source; Android compilation, resolver regression tests and real-provider latency measurement pending**.
- Commit: `d8e73e3b7081929e55db23d83906d9b94f486887`.

## BitTorrent task-registry durability (2026-11-23)

- Audit finding: the native torrent engine persisted its accepted task list, paused IDs and sequential-download IDs with asynchronous SharedPreferences `apply()`. A process death immediately after adding or changing a transfer could occur before those recovery identities reached disk.
- Change: torrent registry writes now use synchronous `commit()` on the engine's serialized command executor and log an explicit error if Android cannot persist the registry.
- Status: **implemented in source; native-engine compilation, process-death recovery and storage-failure handling pending**.
- Commit: `5c88c719e787ffae3b8facfb9db229436ab9ffba`.

## BitTorrent acceptance requires durable recovery state (2026-11-23)

- Follow-up: merely logging a failed registry write still allowed the engine to accept a magnet or .torrent transfer that could be forgotten after process death.
- Change: `persistTasks()` now reports success. New magnet and .torrent transfers are not handed to libtorrent unless their recovery identity and options have been committed; failed persistence rolls back the in-memory entry and removes the copied descriptor where applicable.
- Status: **implemented in source; Kotlin/native compilation and storage-failure simulation pending**.
- Commit: `34e0f34b533f9e5eb90a54d1d2ace23113fa1a5a`.

## Download queue persistence moved off the UI thread (2026-11-23)

- Follow-up performance audit: the new synchronous task snapshot commit was being called directly from a Compose click handler. That protected recovery metadata but could block the UI during storage stalls.
- Change: download snapshot persistence and WorkManager enqueue now run on `Dispatchers.IO`; the analysis card is cleared and success is shown only after both operations complete. Queue errors remain visible and are logged rather than being reported as successful.
- Status: **implemented in source; Android compilation, UI responsiveness and enqueue-failure tests pending**.
- Commit: `1467c390aa71c77090c7ce920340abe544c9716e`.

## Notification resume moved off the broadcast thread (2026-11-23)

- Audit finding: the paused-download notification's Resume action synchronously committed recovery metadata and waited for WorkManager enqueue on Android's broadcast thread. Slow storage or WorkManager initialization could stall the receiver and risk an ANR.
- Change: Resume now uses `goAsync()` and a background thread for control-file cleanup, durable metadata persistence and WorkManager enqueue; the paused notification is dismissed only after enqueue succeeds.
- Status: **implemented in source; Android compilation, notification ANR and resume/process-race verification pending**.
- Commit: `155ac5a2c213b596fb4b764b8ad7315ec816ae30`.

## HTTP byte-range parser testability (2026-11-23)

- Change: extracted Content-Range parsing into the dependency-free download policy module and added tests for valid inclusive ranges plus malformed, reversed, zero-length and out-of-bounds responses. The downloader keeps its existing call-site helper but delegates to the tested parser.
- Review caught and corrected an escaped-regex issue before recording the change.
- Status: **source and tests committed; Python test execution still pending**.
- Commits: `11293f4dbe42d0083ff8cded26b94fe802cccff1`, `bca610537b3f3565f1e57baa9737ead643a6f4f9`, `5e18e70ee84001b189569da7aa496ff43a800343`, `578fab21db546b07419553756e1f59b8101d11c6`.


## Download options queue moved off the Compose thread (2026-11-23)

- Audit found a second call path for the synchronous durable metadata commit: the Download Options sheet invoked `DownloadTaskManager.record()` directly inside its click handler.
- Change: selected formats are snapshotted, then header-file persistence, recovery metadata commit and WorkManager enqueue run on `Dispatchers.IO`. The sheet reports success and dismisses only after all selected enqueue operations complete; failures restore the button state and surface an error.
- Status: **implemented in source; Android compilation, UI responsiveness and multi-format partial-failure behavior pending**.
- Commit: `29219654351e669f258c8b5fc7b9ce1999fff4e1`.

## Social publishing gap confirmed (2026-11-23)

- Source audit confirms the backend currently implements profiles, follows, follow requests, blocks and reports, but no post create/list/delete service or API route exists. The Android `MobsterApi` likewise has no post operations.
- The current account-deletion workflow also has no dedicated post/audio collection or post-audio object prefix to clean up because publishing is not implemented yet.
- This is an outstanding stage-6 feature, not a completed capability. Implement only text posts, Mobster-recorded voice and uploaded audio; reject image/video post attachments at both API and storage boundaries. Add privacy-aware timeline reads, block filtering, moderation/report integration, bounded pagination, retention/deletion cleanup and cross-platform API contracts before calling publishing complete.


## Social publishing foundation and audio-only post boundary (2026-11-23)

- Added a backend post service for text, Mobster voice, and uploaded audio posts. Post IDs are owner-scoped through verified API identity; audio posts require a UID/post-specific Storage object whose server metadata, MIME type and size are verified before the Firestore post is created.
- Added authenticated API routes for creating posts, listing a profile's posts with bounded cursor pagination, deleting the caller's own posts, and reporting posts for moderation.
- Profile timeline reads enforce discoverability, public/private visibility, existing follow relationships, account-deletion state and both-direction block edges. Audio object reads repeat privacy/follow/block checks in Storage rules; Firestore post documents and moderation reports remain backend-only.
- Added a composite Firestore index, configured the existing Firestore rules/index files in `firebase.json`, and extended account deletion to remove authored posts and audio objects while anonymizing retained post-report identities.
- Added Android API methods for text publishing, audio upload/publishing, profile post pagination, deletion and reporting. Image/video post fields and MIME types are rejected by the API/storage boundary.
- Added API and Storage policy tests plus basic post-service validation tests.
- Status at initial API commit: **source committed; tests not executed**. The later “Social post composer, voice capture and protected audio playback” entry records the subsequent Android UI implementation and remaining device-validation/deployment work. The API is not live until the user separately authorizes deployment.


## Social post composer, voice capture and protected audio playback (2026-11-23)

- Added the Android Me → Account & settings → Profile & Community post composer for text posts, uploaded audio, and in-app AAC voice recordings. Microphone permission is requested only when the user starts recording; recordings are capped at 25 MB and uploaded through the same verified audio-post pipeline.
- Added an audio player to the owner's post list. Playback URLs are issued by the authenticated API only after checking the post, author account state, public/private visibility, follow edge and both-direction blocks.
- Security refinement: direct client reads of `userPosts` Storage objects are denied. The API returns a one-hour expiring signed URL after authorization, avoiding a long-lived Firebase download token and avoiding complex cross-service Storage-rule lookups.
- Post reports are deduplicated per reporter/post pair. Account deletion removes authored posts and audio objects and anonymizes retained post moderation reports.
- Status: **source committed; no Android compilation, emulator/device recording/playback test, Storage/Firestore emulator test, or Node test execution yet. Voice recording is an initial foreground-only implementation; interruption/recovery and upload progress UX still need device validation.**


- Follow-up hardening: audio players now request their signed URL and allocate an ExoPlayer only after the user taps Play, avoiding one network request/player per post card. Signed URLs expire after one hour. Direct Storage deletion is allowed only for an un-published orphan upload; published post audio cannot be removed outside the API.
- Deployment prerequisite: verify the Cloud Functions runtime identity can sign Cloud Storage URLs (IAM `signBlob` permission) before enabling this endpoint in production.


- Remaining stage-6 work after the following-feed, reactions and comments: moderation queue/review operations and web/iOS client integration remain outstanding. The current following feed is surfaced in Me → Account & settings → Profile & Community; it is not yet a dedicated top-level Community tab or a merged Home feed. Do not treat the social layer as complete until the remaining capabilities are implemented and verified.

## Social audio publishing audit follow-ups (2026-11-23)

- Static audit found that functions/package.json omitted posts.js and posts.test.js from the backend lint syntax-check list even though the test runner would discover the tests. Both are now included so the regular lint command at least parses the newly added post service and tests.
- Added an API route test for the signed post-audio URL endpoint: unauthenticated requests are rejected, non-GET methods are rejected, and the service receives only the verified UID plus decoded post ID.
- Recorder startup failure now stops/releases any partially initialized MediaRecorder and deletes the temporary output file, including failures that happen before recording state is committed to Compose.
- Status: **source committed; test execution, Kotlin compilation, Firebase emulator validation and physical-device checks remain pending. No APK build or Firebase deployment was run.**
- Commits: bf57d6833f8ba421816e4dc6332c72e160757f21, db297f83ca69995bb830146fb47a435ad5df1186, 6018ef5428d10c8f5bf07dfa5909452366edbd27, da1b2b3d5b6d6f83ca5c8337edea9d12edb41ad4.

- Further security audit: server-side audio publishing now reads the first 16 bytes from the uploaded object and checks the file signature against the declared audio MIME type (AAC/ADTS, FLAC, MP4, MP3, Ogg Opus and WAV). A client-supplied MIME declaration alone is no longer sufficient to publish a post. Added focused signature fixtures, including mismatched and image content.
- Status: **implemented in source; tests still not executed.**
- Commits: aba35a6123c5a76c04e700fa81ebb73ad86cc476, d0acb72ec015dae97c019d29aa5662d2c4de69b7, fdadf3d122faa60d5bef2af1311c3b4f983fb452.

## Following community feed (2026-11-23)

- Added an authenticated `/v1/me/feed` endpoint that returns recent posts from currently followed, discoverable creators. It re-checks both-direction block edges by deterministic document IDs (without truncating privacy filtering at a query limit), ignores authors in account-deletion cleanup, and enforces a bounded 1–30 item page size.
- Feed queries are grouped into Firestore `in` batches of at most 30 authors, merged by exact Firestore timestamp plus document ID, and use an opaque cursor that preserves timestamp nanoseconds to avoid duplicate/skipped posts when timestamps collide.
- Added Android `followingFeed()` parsing and a Following feed section in the Me → Account & settings → Profile & Community screen, with refresh and load-more controls. Feed results are discarded if the signed-in account changes while a request is in flight.
- Added API tests for authentication/method/limit handling and service tests for anonymous callers, empty feeds and both-direction block filtering.
- Status: **source committed; Node tests, Firestore index/emulator validation, Android compilation and device UX verification remain pending.** The feed API is not deployed.
- Commits: ffdc7d887f2a96049655f2987e60ee58f7411066, 018e2f91befb83453641fa155e6e09273c6cc566, 7b25aee6c92b355d64630a0c77fa2fd0ce6a281b, 4c0e3de1a37b0d025a98693b47f873b564ed86ad, 2dd180a8a1eda69b6c17c039d3b8b6beae590ab2, e957500a11d9274740cede51f8ef94218cda7aee, 684da20d340272c8e537f625b9add0316ee3d8dd, 291a37220d6f53099e527e7ef7a6c2cf690537cc, 63b104d63f135119170b293a8a99f79ff940a815, 6b9b07b597909527ec9b3e28ccd05c8a6c7eb302, def0fe8e5c22519f141d4566a58e07b693449a5e.

- Platform contract follow-up: the OpenAPI v1 document now describes the authenticated following feed, post create/list/delete operations, moderation reports and short-lived audio URL issuance. The same audit found a malformed duplicated tail in the existing OpenAPI document; the duplicate was removed while preserving the single canonical components section. API contract validation is still pending.
- Commit: ef40a84b133239521face28221adaa0eb8595e5d.

## Community post reactions (2026-11-23)

- Added idempotent like/unlike transactions keyed by post and viewer, with a transactionally maintained non-negative like counter. Reactions re-check caller/author deletion state, post publication, discoverability, private-profile follow access and both-direction blocks before mutation.
- Profile-post and following-feed responses now include `likeCount` and `likedByViewer`. The Android client parses this state and exposes a Like/Liked control in the Following feed.
- Deleting a post removes its reaction documents in bounded batches. Account deletion removes reactions authored by the deleted account and reactions attached to posts authored by that account. Firestore rules explicitly keep reaction documents server-owned.
- Added API route tests, service tests for idempotency and privacy, Firestore policy tests, and account-cleanup fixtures. Updated the OpenAPI contract.
- Status: **source committed; Node tests, Firestore emulator checks, Kotlin compilation and device verification remain pending.**
- Commits: c1a2200ac0c413c0aa995890c768d2df8757b4ab, 4769f96d2373425ddb6d6fa521d1435f104b21c2, 3acbcd8a8e71da4238c8fd7efbb51d90ed910d31, 19d3a8455ca47e9e8eaff8c5ce2744e18c95057a, 62696a7ecb0dfbe0169b9ff5776fda32ee7626cb, 31d6d27141d5576ed63ace9af2a165d3af80ab2a, 91af8d5f6a171510a08d54216baaf7c3409d1adc, d3e3f7fce23262dcb36fea8cd104c33ab73cb6fd, 77b0af3e1c60824e5634d1c3bbfd1a83a40d30ad, 26274969f101088c7f1716b4ae54d80a5558c87e, 14d114d6f2979242e16929c7d15c9880ef87b98b, 88a4399028d47942661185eec3deceb2bb9e6722, 34916db5609a77b3999f1863bace209c8c38f6b4, ae5233f68692333ec13ecb47210346fe9c9b15bb, 0baa05474b5e9a5dad8f25338e7a096eff341f9c.

- Reaction hardening follow-up: reaction document IDs now use SHA-256 over the post ID and viewer UID rather than delimiter concatenation, avoiding ambiguous composite keys. Feed cursors and reaction-key helpers have focused unit fixtures. Account-deletion tests now assert that both reaction ownership directions and both media prefixes are cleaned up.
- Status: **source and test fixtures committed; automated execution remains pending.**
- Commits: 8c7d2c3ffeddd19ec137f5d702f67260ac6cbec1, 698777033efceee266ba5a909ae00e90ed83e112, 69d4f9664e98b816fffeb811befc46d443d618f0, ed5260725ba0cb36d8283bb82aea39e902dded0b, d29d4cf7466e443037a450de98aa9b874351a1ce, 3ceb0cbf40aeab3c3ee86d2d9ff3f8fb87b2fd35.

- Post deletion reliability follow-up: deletion now first transitions the post to a non-readable `deleting` state, which immediately blocks listing, playback URL issuance and new reactions. Reaction and media cleanup then run before the document is removed. If cleanup fails, the owner can retry the same delete endpoint; the post remains hidden and its remaining cleanup work is retained for retry. Added a failure/retry service test.
- Status: **implemented in source with a focused retry test; execution remains pending.**
- Commits: 956ca871bbf4be602faedfe87905d39cb3b2b9d4, d99f4c2e79827cc99efca03c156b9604fe0ee7a2.

- Android relationship consistency: the Following feed now refreshes after follow/unfollow, private follow-request approval, block and unblock actions. This prevents stale cards from remaining visible after the local relationship state changes.
- Commit: 6d68151964883b3055f51e01ae32b686fa929a49, 8994c6f9e0b937643c6b2367260681eca8893cfc.

- Strict audio-only boundary follow-up: WebM remains excluded because its container can carry video; the generic Ogg MIME is accepted only after the backend proves it contains a single Opus logical stream. Ogg uploads are now limited to a single Opus logical stream; a complete bounded page parser validates BOS/EOS, page sequencing and the OpusHead packet while rejecting multiplexed/chained streams. MP4/M4A validation now parses the bounded `moov` atom and accepts only `soun` tracks; any video, timed-image or other non-audio track is rejected. Storage rules and Android's picker allowlist were narrowed to the same formats.
- Added MP4 track-layout tests for audio-only, video-only and mixed-track containers. Status: **source and fixtures committed; test execution and real-device MediaRecorder compatibility verification pending.**
- Commits: 4e042614530a0013557dc9605c7b1a44ae25d7a7, 476f12b8f377a84d2ae751a7de282d43811a0c61, 1e6300ddf050235264f318f8b7c568772918c829, 9b49393995f83023d437ac3ee3dd475340669c4b, b34e54f934843b85f1a331c4b6c20ac4325b5c45, ab8784a888c358c5d4fc114f53c034bd657ca3dd, 880d28a2b2049a47523bc6e427b5e19c42f29f35, 37e63214ca6929ec24e0134a2c44103baabaf434.
- MP4 parser hardening: duplicate `mdia` boxes in a track are rejected rather than allowing ambiguous track metadata to bypass the audio-only check. Added a mixed duplicate-media fixture.
- Commits: 7abc29934dab2cd992890f6fd0fee5592ba37202, 58d1c42e5c328155b8cf5cf3f881265a6445973c.
- Upload UX hardening: Android now checks known content/file sizes before starting an audio upload and rejects empty or over-25-MB files locally. Providers that cannot report a size still rely on the backend/storage hard limit.
- Commit: cfba8193fb4456bc1fefdb8c30e6c6577b0e55b6.
- Added range-backed MP4 object inspection and Ogg Opus/Theora fixtures, not just in-memory signature checks. The MP4 test exercises a realistic top-level ftyp/mdat/moov layout; the Ogg test verifies rejection when a Theora stream marker is present.
- Commits: 32e9951899f3a340e6536b6edebbed2910ef9a0f, 0da8426031d0a65e4acd30933571a124f447ab6e, 6a26f7cfb7876f4c2d583972ab343a19394e9e5d.

- Android source audit found the social publishing composable referenced `context` for voice recording and audio upload without obtaining `LocalContext.current` in that composable's scope. Added the missing context binding. This is a source-level fix only; Kotlin compilation remains unverified.
- Commit: 5d695edd5bd080f7fe240198a26e9e4cba15b92f.

- Ogg container validation hardening: replaced a prefix-marker check with a complete bounded Ogg page parser. It validates page boundaries, one logical stream, BOS/EOS and monotonically increasing page sequence numbers, and requires the first packet to be a valid OpusHead. Multiplexed/chained streams and Theora/video headers are rejected even when the offending stream appears after the initial header region. Added fixtures for valid Opus, Theora, multiplexing and invalid page sequence.
- Status: **source and fixtures committed; Node test execution remains pending.**
- Commits: 1326511d6b1559b3eafa2b3457ef7ef5f4d62f5b, d26ef80e03caa32dbb515e5a660919ce8f6327e8.

## Community post comments (2026-11-23)

- Added authenticated comment create/list/delete endpoints. Comments are text-only (1–1,000 characters), paginated chronologically with an opaque timestamp-precision cursor, and visible only when the caller can view the underlying post under the same discoverability, public/private follow, account-deletion and both-direction block rules.
- Comment deletion is allowed to the comment author or the owner of the post. Comment counts are updated transactionally on create/delete and are included in profile and Following feed post objects.
- Android now has expandable comment sections on own posts, Following feed cards and discovered profile posts, with comment creation, pagination and authorized deletion.
- Firestore rules keep comment documents server-owned. Added the chronological composite index, API contract, API route tests, service tests for text bounds/privacy/counters/ownership/author discoverability, and account-deletion cleanup for comments authored by a deleted user or attached to their posts. Post deletion also removes comments in retryable cleanup.
- Status: **source and test fixtures committed; Node test execution, Firestore emulator/index deployment, Kotlin compilation and device UX verification remain pending. No APK build or Firebase deployment was run.**
- Main implementation commits: a3fc7d506d540de3574a59d2bafeed2122c0c18c, cfdaa2fa177d99d08ed59321c21e49300a527f55, 787d5eaa588e729e5ce98dfd09d7369344b377ca, 3a56e7cb5edcb1b9152864f4a585f3d71cdaf7f6, 6e98ad551b9c176a9d8fbc2f48ec5851be2ffa6a, d75ebb82bd0fda478f28dc9f94da9a541672948d, a8152d9f17a6a3d7336a6e0b661d68b754f78b78. Test and UI follow-ups: bc49957eb9f0efc30375c8c8912b59179a06473b, 5220dfbacd83fabaf537986e620aa54d64638f64, f1de64a5b9f87b917e1129a5e1f6589dc75208a8, e2e4c6bfc21ebeb16fa96ffebf33e02ec2361cbc, f96236afa37d3a26f51e7cc142648289fbb91b25, 60f1a896391f803294b85c58e615b7312a9c40fd, 0b848c8b2dfa30f8a72e310b6d52f3e6fa41f4cf, 658cdec702072fc17f1acdbdddd00695181338de.
- Account-deletion counter consistency: comments authored by a deleted user are now removed in bounded 200-document transactions that also decrement `commentCount` on surviving posts. Comments attached to posts owned by the deleted account are removed with that owner's content. Added a regression fixture proving a surviving post's count is decremented.
- Commits: f5ec31d1d91ceae23677c60105a41794ede1a136, 3c94f87d084e256c7010e7e38430217a02d6989f.
- Comment privacy follow-up: comment listing now filters authors blocked in either direction by the viewer, and does not expose username/display name for undiscoverable comment authors. The UI uses a “No visible comments” empty state so hidden comments are not mistaken for a genuinely empty post.
- Commits: b17483513009762d6938dca2570b3400b2262626, d0b32d7c33829017f4c8dc2e0ceb69cf313b1337, 7c3975e413576e08fe317286d05b153e8241a169.
- Moderation-report key hardening: post-report deduplication now uses a SHA-256 key over the reporter UID and post ID instead of delimiter concatenation, preventing ambiguous composite identities. Added a collision-resistance fixture.
- Commits: 67efff95db910405776e1762bcf2a6c18be346bf, 72aa7bbd7bdaa45ac6562e336412b1c5fd50e262.
- Comment retry safety: comment creation accepts a caller-generated stable comment ID and transactionally returns the existing comment when the same author retries the same text. Reusing that ID for different content is rejected. Android retains the request ID across ambiguous network failures and clears it only after a confirmed publish or when the draft changes; this prevents duplicate comments after a lost response. Added idempotency service coverage and documented the optional OpenAPI field.
- Commits: dd35cb650d53d6d3a7d2311ba87bcf2d73ec81e0, 9aedd16e42b98242b7c7b082c1162065c8e9f8de, 0dc58c5bb7158ab5ce3b2632b1bbdbc6a6c64121, 3ca8a65f4a2b09dc4722b5a038ac7da907e36521, 3d3685c387905713f1f0cbec24988c71890bff56, 73118d101b8cd37aeb0529d71eaa83aca28f1024, c2ff6b8cfc6edb0d393bca5739e0bab358cdb0eb, 34d5a5955e84cf809e78ebeb6ed702729117351f.
- Ogg compatibility refinement: Android content providers commonly label `.opus` files as `audio/ogg`. That MIME is now accepted at the upload boundary, but publication still requires the full Ogg parser to validate one Opus stream and reject Vorbis/Theora, multiplexing or chained streams. WebM remains rejected. Updated Storage and signature tests to match.
- Commits: cb3c0a98e631af946522a22153af8b5a71c59c7b, 59acaf7dc092ca91238806d49a443e854ae0e1f9, 76ff5c83939dd399d0a3b8bd48e623866b2a9ef4, 60f1dace41b190e1030b1e641771c853ad2a4981, 6e794a5730228aff71cafdb2679c3c469b815cd2.
- Idempotency privacy check: retries now repeat the post's current discoverability, follow, block and account-deletion authorization checks before returning an existing comment. A stale retry cannot use an old comment request ID to bypass newly changed post visibility.
- Isolated source harnesses with Firestore primitives stubbed passed for comment create/retry/list/delete and counter consistency, comment API route dispatch/ID forwarding, and account-deletion comment cleanup/count decrement. These are focused harness checks, **not** the repository's Node test suite; the full suite and Android compile remain pending.
- Commit: 403735a766e1ccf9ca1508ab3769e7a5eef6666d.
- Container-parser harness: the actual service functions were exercised with a small Buffer-compatible test shim; MP4 audio-only `moov` parsing, ranged `ftyp`/`mdat`/`moov` inspection, valid single-stream Ogg Opus acceptance and multiplexed-stream rejection all passed. This supplements (but does not replace) the committed Node tests, which remain unexecuted in the repository environment.
- Social privacy audit: comment listings now anonymize discoverable-but-private authors unless the viewer follows them (self-view remains visible), while continuing to suppress blocked/deleting authors. Post reports now enforce the same current discoverability, private-follow and two-way block checks as reading the post; an authenticated user cannot report a hidden post merely by guessing its ID.
- Profile-photo Storage access now follows actual profile visibility: public discoverable profiles are readable by signed-in users; private discoverable profiles are readable only by approved followers; either-direction blocks deny access; owners retain access to their own images. This closes the earlier gap where `discoverable=true` alone exposed private profile pictures.
- Regression tests added for private comment identity, post-report visibility/block checks and profile-picture access rules. Focused isolated harnesses passed for the comment/report privacy logic. Firebase Storage emulator evaluation and full Node suite remain pending.
- Commits: 85f25e21a4c690e43d83a56677080d1c0ac81a6e, 52527c1ee71772e959dc1966bdcd872afd1b0398, a69dfaa15df8c2f174396a6799b4dacd6537ab2f, 241f808b17a1f9002bdfdb4e4cb0d550225d2afd, 3ad5325128b37e26e7261336f56a2a300349a97c, 78be9903f63ae819c02a109de9bd63e31a379b36, 2b89050b14d1986291a6c6b9a4d0035365db1729.
- Android profile usability: the Me screen now paginates the signed-in user's own post history using the backend cursor instead of silently stopping at the first 20 posts. Refresh after publishing reloads the first page; older posts append without replacing the current list. Android compile/device validation remains pending.
- Commit: f05ded9e619d366a5ee082db38d09ce33c540098.
- Android profile pagination follow-up: own-profile and discovered-profile post histories now support cursor-based “Load older posts”. Request tokens prevent stale responses from an earlier account/profile lookup or earlier page from overwriting newer state; switching profiles clears the previous profile's posts immediately. Refreshes after username claim and successful publishing use the paginated loader.
- Commits: 220c1157b00996c6ec749d3548a927ebde4178ea, 346cda89418481e64bd5e81a256339a1ee982bb9, 381817ca5a821f83bc075a9b9cf0c88e213e7489, 34f29cbbd9e2fa6bcbd749773637bb11550889fa, 755e17ebe3dd85daed63d6652a012d8e013083e1.
- Pagination/account-switch race hardening: own and discovered profile loaders use monotonically increasing request tokens so a newer refresh/search supersedes stale pages. Changing the signed-in Firebase identity now clears profile details, found-profile posts, follow inbox, blocked-user list and both feeds before loading the new account; async profile/inbox responses are applied only if the same UID is still active.
- Commits: 381817ca5a821f83bc075a9b9cf0c88e213e7489, 34f29cbbd9e2fa6bcbd749773637bb11550889fa, 755e17ebe3dd85daed63d6652a012d8e013083e1, fba853200acdd0f5841f8ddf4052e67e29d82e36, c421a57f0de976a72c61424ede0d7e5aa10b72e1.
- Private-profile feed UX: profile lookup now includes an explicit `visibility` field. The Android client does not request private posts until an approved follow exists, hides private posts after unfollow/cancel, and continues showing public posts after unfollow. This avoids treating public posts as private merely because the viewer stopped following. Identity tests and OpenAPI schema were updated.
- Commits: b026eb6bb5d722b7edfbe15a54932b47bbffabeb, 41dbf398e1ad290ce8f7f702b1d4443d4494ca35, b123565fd82ce7183cc6bc7cc4323c54d631ed91, a557fd6ce2d390c8c6d4072d14214868607d0c68, 277d77e6a53000a343bff526ba0527ffe83b83ce, b197f597ec16f650e390d1080221f2f643f98de8.
- Identity response verification: a focused harness against the current identity service passed for private-profile minimal projection, hidden bio, pending follow request and approved-follow state. The harness does not replace the committed Node test suite.
- Additional pagination refresh commit: `76b9d8db5ea39f7d0785b436d31ad7173998a98c`.
- Profile lookup account-isolation follow-up: in-flight username lookups are invalidated when the signed-in UID changes; stale profile results/errors cannot repopulate a previous viewer's private preview or leave the new account's search UI stuck in a busy state.
- Commit: f1b76b9437b48746959d5965740419d3ca2fa293.
- Profile visibility contract: the public-profile lookup response and OpenAPI schema now include `visibility: public|private`; Android uses it to distinguish public posts from private posts requiring an approved follow. Identity and API response fixtures assert the new field.
- Commits: b026eb6bb5d722b7edfbe15a54932b47bbffabeb, 41dbf398e1ad290ce8f7f702b1d4443d4494ca35, b123565fd82ce7183cc6bc7cc4323c54d631ed91, a557fd6ce2d390c8c6d4072d14214868607d0c68, 277d77e6a53000a343bff526ba0527ffe83b83ce, b197f597ec16f650e390d1080221f2f643f98de8, 84235cfa8a66b42fd3a32f415ea251c25b8ce98d.
- Audio-picker compatibility: legacy Android document providers that report `audio/x-m4a` are now accepted, but are still subjected to MP4 box parsing and rejected if any non-audio track exists. Updated client allowlist, Storage MIME allowlist and signature/rule tests.
- Commits: 1c2d4a1df155d54e28b4ae8c00b7322509c7a94d, e8a500ae7362e8c54459741b422beedbc699d51f, 8297e2d68be20fe44f3402f362685904c6374e41, 355002f1c49d66bd4607cd96c5b3a6e36c706569, 972bec2d9934b6bdfe51aa79d2295257e9bec87f.
- Social profile imagery: discovered profiles and following-feed authors now show profile avatars with initials as a fallback. Avatar loading is lazy, shared per viewer/photo path, bounded by an 8 MB decoded-image LRU cache, deduplicated across repeated posts, cancellation-safe, and hidden for private profiles when the viewer is not an approved follower. Storage rules remain the final authorization boundary.
- Commits: 184d9a096b22b1c073fd92fa1d4126f168ad268a, 5043144694d31dd44a8ab8aa3817c201a4b64f68, b3931ea502cf0afc1193d63f079c75fc74f027f1, 2b88835e28c1431dc8f353b0c82f1741bd952c4d.
- Avatar memory refinement: social avatars are downsampled to 128×128 before caching, and concurrent cards share one per-viewer/photo load guarded by a cancellation-safe mutex. The decoded-image cache is capped at 8 MB; full profile-picture display retains its separate 512-pixel decode.
- Commit: 7b58540c77627533d7370371509eac2487eb08c6.
- Publish-response recovery: added authenticated owner-only `GET /v1/me/posts/{postId}`. After an ambiguous text/audio publish response, Android checks whether the post was committed before showing failure or deleting the uploaded audio object. This prevents a lost HTTP response from being misreported as a failed publish when the server actually created the post. Service/API tests and OpenAPI docs were added.
- Commits: 66b2b973f1cd13a1feefb6203974a4bae1407482, e4858a7baae4edf5100a76048c652ece0497dccc, 51c330302ccff0e166127e8d711f428244476bd8, 0f5e354c14ced3196a16340a93bacda4d5c30234, 2cff8f8b26f8c056b09be02863f3925003e69c19, 2360df81cb0b37ac795cf15f71229efdaa80e30c, d73078e575f8f65587b484391e6ec512dd24aa18.
- Publish recovery verification: focused service and API harnesses passed for owner-only lookup, hiding non-owner/deleting posts, and dispatch using the verified Firebase UID. The full Node suite and Android compilation are still not run.
- Cross-account action isolation: social follow/block/report/reaction handlers capture and recheck the initiating UID before applying results. Account changes stop and discard an in-progress voice recording, clear the text draft, invalidate pending audio-picker results and reset upload state. The API client also supports an expected UID for text/audio publishing and post-confirmation reads, preventing an in-flight publish from silently switching to a different signed-in account.
- Commits: 8c5fb8196a7492eb1c62d302f49c07c89652ec35, 55cb954587d405473f5cb8459df79a95205edf2d, d4fad11d34de2c95604588dd76a2861e22ca2138, 00c4f0668ea441837baa5355edac56e1c9240161, 102feb2c89290fba76b4e231893c4364a126ceda, 7b982dd8197fb86001aecfccba5b826325a7e2e4, 8b4601f1b6bcd73cca8a1a1bba2513f9f50a895b.
- Comment account isolation: comment pagination, creation and deletion now carry the viewer UID captured by the owning post card; the API client refuses to issue those requests if FirebaseAuth has switched accounts. Comment UI state is keyed by both post ID and viewer UID so drafts and pending idempotency keys are not reused across accounts.
- Commits: 23e3996b4fcb504d73d259dfe1b8cefd72e0e5f6, 68f94f45f36b86cd802d226de7b8524960a5c9dd, 40e99c013cac639c0529e475541a7281534ed7a8.
- Viewer identity hardening: profile-post pages, following-feed pages, audio signed-URL requests, likes, post reports and post deletion now accept an expected UID and reject a Firebase account switch before sending the request. The Android UI captures the initiating UID for destructive actions and resets audio player state per viewer. This complements the existing comment/follow/report/publish identity guards.
- Commits: afb19e813d9b671e0e0d2e9fe8526eec196d57ae, 5a4f2278958925eff67ba1785c836e25ff44af2e, 0682f8aed44b75360cf2cc580e6912639eff7580.
- Verification: JavaScript source/test files pass syntax parsing; `MeScreen.kt` has balanced delimiters and no duplicate imports. No Android compile, full Node test suite, Firebase emulator run, device test or APK build was performed.
- Owner-post recovery deletion guard: the owner-only publish-confirmation lookup now has a regression assertion that an active account-deletion lease blocks recovery. A focused current-source harness passed owner, non-owner and active-deletion cases.
- Commit: 8dc150a55e4071c1cf2d74d8e75e8200cdd76f0b.
- Avatar privacy cleanup: the bounded in-memory profile-image cache is now evicted when the signed-in Firebase UID changes, so private-profile thumbnails from the previous viewer are not retained for later account sessions.
- Commit: 63752eb133b8661e61045f95bf1430520d71aa1c.

## User-reported playback, Shorts, library and share fixes — 2026-11-23

- Completed-video replay: the native Media3 player seeks to the beginning before Play when playback has ended. The YouTube embed uses its replay command and marks its position at the end state.
- Fullscreen seek gestures: left/right double-taps seek backward/forward by 10 seconds and show an animated 10-second direction indicator.
- Provider visibility: provider/source labels were removed from the player and Watch History UI, and the extractor-diagnostic source match is no longer rendered in the link analyzer. Provider metadata remains internal for routing and telemetry.
- Your library: Watch later and Liked now use a two-column thumbnail grid instead of horizontal rows with play icons. Thumbnail URLs are persisted with saved/liked state; older entries recover thumbnails from engagement events and then fall back to Watch History. The Downloads > Saved files view also uses a thumbnail grid.
- Shorts duplicates: feed initialization, cached-page restoration and pagination merges now deduplicate using canonical video identity (including YouTube video IDs and query-insensitive page URLs), rather than raw URL equality alone.
- Android Sharesheet download queue: the share inspector now accepts HTTP(S) links delivered through `EXTRA_STREAM` as well as `EXTRA_TEXT`, and the analyzer waits for WorkManager's enqueue operation to complete on an IO dispatcher before closing the screen. This addresses both a missed-link intent shape and a queue/exit race; device retest is still required to confirm the reported shared-link case.
- Background playback: app-wide Activity lifecycle handling pauses the service player when the last app Activity backgrounds; the external media session is released, YouTube WebView playback is paused on stop, Shorts stop being active when their screen leaves RESUMED, and process restoration no longer auto-plays.
- Verification status: repository source edits committed; Android compilation, unit/instrumentation tests and physical-device verification have not yet been run. No APK was built, no Firebase deployment was performed and no billing was enabled.
- Static source audit after these changes: all ten touched Kotlin files have balanced delimiters and no duplicate imports. This is not a substitute for Kotlin compilation or device testing.

- Shorts overlay source-label follow-up: removed the visible `Source: <provider>` label and its provider-link action from the Shorts player overlay. Required license attribution remains visible/clickable when supplied, so hiding provider diagnostics does not discard license information. Status: **source change committed; Kotlin compilation and device verification pending**. Commit: `d775378628a1fe6c173dda4804c6f7f362e8bae8`.
- Shorts subtitle crash hardening: guarded stale/released-player track inspection during initial state sync and subtitle-toggle interaction; player listener attach/detach is now defensive, and subtitle state changes only after the track-selection update succeeds. The standalone Shorts subtitle-dialog helper also guards track inspection and dialog creation. Status: **source changes committed; regression test, Kotlin compilation and device verification pending**. Commits: `12aa1fe85db30c65528ef14023eb7cffb3f01adc`, `e1cdadf3f91129abb2a41b252d505c7a1c2c07cf`.

- Native player subtitle-toggle consistency: compute the next enabled state, apply the Media3 track-selection parameters first, and update Compose state only after the player accepts the change. A released/stale player can no longer leave the caption button visually toggled when the underlying selection failed. Status: **source change committed; Kotlin compilation and device verification pending**. Commit: `766c365b2f675adb742c8d6c570c6f88ccda0521`.
- YouTube player background efficiency: the embedded-player progress poll now runs only while the Activity is RESUMED and suspends automatically in the background. It also avoids starting a polling coroutine before the WebView exists. This removes an unnecessary 400 ms JavaScript bridge wake-up loop while the player is backgrounded. Status: **source change committed; Android compilation and device/lifecycle verification pending**. Commit: `7717115a157e82e585b94d17717089da77acbd54`.
- Shorts watch-time attribution: watch-duration polling now verifies that Media3's current media item ID matches the page URL before crediting watch time. This prevents the outgoing video's final playback position from being attributed to the incoming page during a fast swipe/source handoff. Status: **source change committed; Android compilation and rapid-swipe device verification pending**. Commit: `56d11b82f234fd905dbe25c343c20381c4cfbdc1`.
- Download finalization control handling: pause/cancel requests are rechecked after stream merge/audio conversion and before optional subtitle retrieval, then checked again immediately before publishing the completed file. A late cancel can no longer silently publish a download after the user asked to stop it; a late pause preserves the completed temporary media for resume. Status: **source committed; Kotlin compilation and device race testing pending**. Commit: `e480aad57e3cadbef60555f1505076411a1ddb85`.
- Cancellable download publishing: copying a finished media file into either the user-selected SAF folder or MediaStore now checks pause/cancel control markers between 256 KB chunks. If interrupted, the partially-created destination is removed while the verified temporary source remains available for resume; the worker then reports the requested paused/cancelled state. Status: **source committed; Kotlin compilation and large-file device testing pending**. Commit: `b2e65f1300fff44614c17eb43da8da4f6422f23d`.
- MediaStore cancellation parity: applied the same chunk-level control-aware copy path to the default public Downloads/Movies destination, not only custom SAF folders. Both save destinations now honor pause/cancel during large-file publication. Commit: `091f42834b8b1a04494383fcbafd1e32e9f1f687`.

- Subtitle-sidecar publication now passes the active download control file into the cancellable publisher, matching the updated method signature. This closes a stale call site left behind when publication became pause/cancel-aware; subtitle copies now use the same cancellation checks as the main media file. Status: **source correction committed; Android compilation and subtitle/device verification pending**. Commit: `0ffee476d73260d450ae12a1e5b1034ea96c1e1c`.
- Download control/network ordering: the worker now checks queued pause/cancel commands before applying the Wi-Fi-only gate, and rechecks terminal controls before returning a Wi-Fi retry. This prevents an older WorkRequest's cellular constraint from delaying a user's cancel/pause after the preference changes. Status: **source correction committed; Android compilation and network-transition/device verification pending**. Commit: `caea06c02882478f759a1abbae616730196e1c55`.
- Paused-download discard: added an explicit permanent-discard path for already-paused tasks. It removes the persisted request headers, recursively deletes the task's private working directory, and hides/cleans its metadata; the Downloads screen now exposes this separately from Resume/Retry, and notification cancellation uses the same cleanup path. This avoids leaving partial media and request-header files behind when users cancel a paused task. Status: **source committed; Android compilation and storage/device verification pending**. Commits: `8a40d009bd6820b41b783bb6955f7d6bd8943708`, `2a6c703cfc5f90b7f1eedfe6643ad62164bccfd7`, `f0a027b6215c05b7f48f1a7fce914019d8c544b1`.


## Backend completion work — 2026-11-23

- Added a staff moderation report API on the shared versioned backend: `GET /v1/staff/reports?type=posts|users` returns bounded, paginated, explicitly projected report data and requires the live staff permission `reports:read`; `PATCH /v1/staff/reports/{type}/{reportId}` requires `reports:resolve`, permits only `dismissed` or `actioned`, prevents double-processing with a transaction, and appends a server-only `moderationAudit` record.
- The HTTP layer verifies Firebase ID tokens with revocation checking, derives the actor UID from verified claims, applies the account-deletion access gate, rejects extra request fields, and maps authorization/report errors to stable HTTP responses. Firestore rules default-deny the new moderation audit collection, so client SDKs cannot read or write it.
- Added moderation service tests for bounded projection, pagination cursor, non-staff denial, transactional status/audit writes, duplicate processing and invalid inputs; added HTTP route tests for authentication, verified actor identity and payload allowlisting. Added the endpoints to the OpenAPI contract and backend README, and included new files in the Functions lint command.
- Status: source and tests committed; GitHub Actions runs were observed failing before any job steps were reported in the latest available results. The test suite has therefore **not been verified as passing**. Do not treat this increment as production-deployed; no Firebase deployment or billing change was made. Next backend priorities remain staff account/content actions, notifications and inbox, account discovery/search, and production integration/security verification.

- Staff-console read APIs added: `GET /v1/staff/members` requires `staff:read`; `GET /v1/staff/audit` requires the separate `staff_audit:read` grant. Both use bounded cursor pagination and explicit field projections, never raw Firestore documents. HTTP token verification, account-deletion gating, stable permission errors, OpenAPI docs, README and route/service tests were added. Staff membership/audit records remain server-only.

- Administrator staff-management HTTP routes added: `POST /v1/admin/staff` assigns a manager/employee with an explicit permission list; `DELETE /v1/admin/staff/{uid}` removes membership. The existing authorization service re-reads the acting administrator from Firebase Auth, rejects disabled/non-admin actors, checks deletion leases for both accounts transactionally, and appends server-only membership audit events. Added strict request allowlists, API tests and OpenAPI/README documentation. This removes the need for platform clients to depend on Firebase callable-specific payload contracts for routine staff membership management; the callable compatibility surface remains available.

- Content moderation now includes `PATCH /v1/staff/posts/{postId}` for `content:moderate` staff. Hide/restore transitions validate the expected current state, update published visibility in a transaction, and append a server-only audit event. Existing public-profile post lists, following feeds, comment access and signed audio access already require `status == published`, so hidden posts are no longer exposed by those API reads. Added service and HTTP tests plus OpenAPI/README documentation. This does not yet implement account suspension, content takedown appeals, or moderator UI.

- Follow-up consistency fix: owners can still permanently delete their own posts after staff has hidden them. The deletion worker continues to move the post into its `deleting` state before cleanup, and a regression assertion covers the hidden-post deletion path.

- Authorization race hardening: mutating moderation operations now re-read the staff membership/permission grant inside the same Firestore transaction that changes the post or report. A manager/employee permission revocation that races with a moderation write now conflicts with or is observed by that transaction rather than relying only on an earlier permission read. Added transaction-snapshot authorization tests and verified the `staff_audit:read` grant follows the existing one-namespace/one-action permission syntax.

- Notification inbox backend added: recipient-scoped paginated reads, page-scoped unread count, mark-read/unread, and owner-only deletion. New-follower, private follow-request, accepted-follow, post-comment and post-like events are written atomically with the underlying relationship/content mutation. Added Firestore default-deny rule and recipient/time composite index, authenticated HTTP routes, OpenAPI contract, backend docs, service tests and route tests. This is backend support only; mobile/web notification UI, push delivery/device-token registration, preferences and retention policy remain outstanding.

- Push notification preparation added: authenticated device registration for Android/iOS/web, SHA-256 token-derived device IDs, owner-only unregister, server-only token storage, safe notification preference defaults and strict partial preference updates. Account deletion removes push tokens/preferences and anonymizes actor identity snapshots in other users' retained notifications. Added Firestore default-deny rules, API routes, tests and OpenAPI/README docs. Actual FCM delivery, invalid-token cleanup, client permission prompts and token refresh integration remain to be implemented.

- Firebase Cloud Messaging delivery trigger added for newly created inbox notifications. It targets up to 100 registered devices, honors global and per-event push preferences, stores delivery status/attempt metadata, uses a processing lease to reduce concurrent duplicate sends, and removes invalid/unregistered tokens. Added delivery service tests and lint coverage. Real FCM delivery, Android notification-channel creation, APNs/web credentials, and end-to-end device testing remain unverified; no deployment performed.

- Account discovery API added: authenticated username-prefix search (`GET /v1/discover/users`) over explicitly discoverable profiles, bounded cursor pagination, block filtering in both directions, active-deletion filtering, and safe profile projection. Private-but-discoverable accounts remain discoverable with `visibility=private` so the client can initiate a follow request. Added composite Firestore index, service/HTTP tests, OpenAPI contract and docs. Full-text display-name search, ranking, suggestions and client integration remain pending.

- Additional staff authorization hardening: every permission-gated staff read now verifies the actor against current Firebase Auth state and rejects disabled users; an ID token's stale `admin=true` claim alone is insufficient. Moderation writes re-check staff grants and account-deletion leases inside the same Firestore transaction as the write. HTTP handlers map deletion-lease denials to 423. Regression coverage includes revoked/disabled administrator claims and transaction-snapshot permission checks.
- Notification identity/privacy consistency: follow and post-interaction inbox entries now snapshot the actor's username/display name for a usable inbox presentation. Account deletion removes the user's own inbox entries and push devices/preferences, and anonymizes actor identity and comment preview data in other recipients' retained notifications. Push delivery refuses to start when the recipient has an active account-deletion lease.

- Future extensibility boundary recorded in `docs/MOBSTER_PLATFORM_EXTENSIBILITY.md`: reserve separate bounded contexts for advertising and creator-platform capabilities, including privacy, organic-vs-sponsored separation, creator eligibility, rights, auditable earnings and payout controls. Explicitly deferred: no ad placements/SDKs/tracking, campaign services, subscriptions, billing, creator dashboards, earnings or payout implementation in the current phase.

- First-class audio post metadata extended: optional bounded title (120 chars) and artist/performer attribution (80 chars) are validated server-side, stored with audio/voice posts, and returned consistently through own-post lookup, profile post listing and followed-user feed. Text posts cannot attach audio metadata. Updated authenticated API allowlist, error mapping, OpenAPI contract and regression tests. Server-derived duration/waveform extraction and client player presentation remain future work; no client-supplied duration is treated as authoritative.

- Social feed filtering added: both followed-user feed and profile post-list APIs accept `type=text|voice|audio` (or `all`/omitted). Filters execute in Firestore rather than post-fetch filtering, a composite index was added, and profile/following-feed cursors are bound to the selected type. Added HTTP/service regression tests and OpenAPI parameters. Android/web UI tabs and end-to-end query integration remain pending.

- Audio rights/moderation baseline added: publishing uploaded audio (`type=audio`) now requires `rightsConfirmed=true`; the server stores the declaration and server timestamp. Post reporting accepts a dedicated `copyright` reason, and the OpenAPI contract documents both. This is an uploader declaration and triage signal only—not independent rights verification or a complete formal takedown/appeals process. Formal copyright notice intake, counter-notice/appeal workflow and repeat-infringer policy remain outstanding.

- Product direction clarified: Mobster is relationship- and collaboration-first (identity, friendships, communities and creative collaboration across both public figures and emerging creators), not merely a media discovery app. Live streams exclude separate built-in like/dislike buttons, generic emoji rails, applause counters and competing reaction systems. Pulse is the sole approved built-in live audience-expression feature; see the current decision and implementation record below.


## Live-stream Pulse and Home full-length feed UX decisions (2026-11-23)

- Clarification: Pulse is the **only** approved built-in live-stream audience-reaction feature. Do not add separate Mobster live like/dislike buttons or additional reaction systems. Pulse interaction details and safety/aggregation behaviour require design review and testing before implementation. No other live-stream feature expansion is included.
- Home full-length video feed: source audit and UX proposal recorded in `docs/MOBSTER_HOME_VIDEO_FEED_UX_PROPOSAL.md`. Proposed changes remove permanent creator avatar/username/follow/source rows and the separate action row from the video card; expand video to full available content width; move title and existing actions into a transient on-player overlay; hide after about 3 seconds of idle playback; reveal on tap; keep visible while paused or interacting.
- This is a proposal, not a code implementation. Shorts and unrelated surfaces are explicitly out of scope. Review the proposal and test the interaction model before modifying the Home feed source.


## Repository-wide continuity ledger (2026-11-24)

This is the persistent implementation record for the **entire GitHub repository**, not a claim that one branch contains every useful change. Review all branch heads before each implementation session. Preserve unique work through deliberate comparison/cherry-picking or integration; do not merge divergent branches blindly. This ledger lives on the active Mobster integration branch and must be updated in the same implementation cycle as meaningful code changes.

### Repository branch inventory at this checkpoint

| Branch | Head | Tracked files | Current role / handling |
|---|---|---:|---|
| `feature/mobster-discovery-feed` | `749722589001904bf53e3aa77d454db93d7215e7` | 162 | Current Mobster integration branch; primary implementation and continuity ledger (26 docs at checkpoint) |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 | Earlier playback/Shorts stability line; compare for fixes not yet integrated |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 | Legacy Vidzap-era baseline; does not yet contain the current Mobster implementation |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 | Earlier browser/search experiment; compare for unique useful work |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 | Playback/download recovery line; compare before retiring |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 | Research/analysis line; preserve source findings and reusable implementation |

Counts are tracked blob paths from each branch's recursive Git tree at the recorded head; they are inventory indicators, not quality or completion scores. The repository is private. No branch was merged, deleted, or force-updated during this inventory.

### Implemented source areas on the active Mobster integration branch

- Android client: discovery/search, Home and Shorts surfaces, Media3 playback and routing, download management, torrent engine integration, profile/social screens and Mobster-specific design/playback components.
- Python media layer: extractor bridge, feed bridge, format selection, range policy, recommendation engine and provider locator.
- Firebase backend: authenticated versioned API, account lifecycle, identity/profile, relationships, posts/comments/likes, moderation, staff authorization, notification inbox/push preparation, recommendation sync, discovery and Pulse services.
- Security/data infrastructure: Firestore and Storage rules, indexes, account-deletion gates, server-only staff/audit/participant data and privacy-aware profile/media access.
- Browser extension: Firefox background/content/popup capture/search integration.
- Documentation/contracts: product vision, platform architecture, extraction/playback plans, security baseline, Pulse specification, completion tracker and OpenAPI v1.
- These are **source-presence/implementation claims**, not proof of successful build, runtime, provider compatibility or device behaviour. See the verification status below.

### Product capabilities still requiring implementation or integration

- Platform clients and operations: web client, iOS client, and dedicated admin, manager and employee panels using the shared versioned API and permission model.
- Social depth: communities and membership/moderation, direct and group messaging, collaboration invitations, project workspaces, team formation, milestones and contribution attribution.
- Client integration: complete account discovery and notification inbox/push UX; device token lifecycle, permission prompts and notification channels; richer audio-post presentation and feed filters.
- Provider reliability: provider capability/credential registry, policy-compliant official API integrations where available, live-state coverage beyond verified providers, robust pagination/deduplication/ranking/freshness and graceful provider-specific playback fallbacks.
- Playback/download reliability: lifecycle and network-change recovery, signed URL refresh, live DVR/seek-to-live, Shorts transition resilience, durable queue/torrent recovery, storage publication and resource/battery behaviour.
- Pulse scale and safety: replace shared aggregate write hotspots with a sharded/partitioned aggregation design and matching client subscriptions; accessibility, low-bandwidth and creator ownership controls.
- Governance: copyright notice/counter-notice/appeal and repeat-infringer process; moderation appeals and account-suspension workflow; production monitoring/alerting and operational recovery.
- Cross-device personalization evaluation remains individual-user scope. Community-wide aggregate ML remains **last** in the approved roadmap.

### Explicit verification boundary

- The user has instructed that no tests, builds, emulator checks, APK builds or deployment validation are to be run until implementation is ready for that stage. Continue source review and implementation only.
- Do not report a source change as tested, device-verified or deployment-ready. Preserve the distinction: implemented / test added but not run / test passed / device verified / deployed.
- Do not manually trigger CI or deployment workflows. No production deployment without explicit user authorization.
- At implementation readiness, notify the user and request authorization for the deferred validation/deployment sequence.

### Next repository-wide working rule

At the start of each work session, refresh repository metadata, enumerate every branch and head, inspect the full active integration tree, and compare meaningful branch-only commits/files before choosing work. Continue the highest-priority safe implementation without waiting for a repeated “continue” instruction. Update this ledger with exact paths, commit SHAs, status and changed remaining scope. Do not claim background execution between sessions unless an automation actually ran.


## API contract reconciliation (2026-11-24)

- The live Pulse HTTP routes were present in `functions/api.js` but absent from `docs/openapi-v1.yaml`. Added OpenAPI definitions for active-moment listing, moment creation, joining/changing expression, and leaving participation, including bearer auth, path/request validation, expression vocabulary, and the implemented error status families.
- Reconciled the stale tracker statement that Pulse was excluded. Current product boundary is unambiguous: Pulse is the sole approved built-in live audience-expression feature; conventional parallel reaction systems remain excluded.
- Status: **documentation/contract implementation committed; no tests, builds, emulator checks or deployment validation run**.
- Commits: tracker-wide inventory and product-boundary correction `c8253dec7970e6c875ae14535d08b97c420b49ce`; OpenAPI Pulse route coverage `e7ddb44253f57e3f98a697ae9ccd5696134e154d`.

### Branch ancestry caution

GitHub compare reports the active integration branch and the legacy/recovery/research lines as diverged, not clean fast-forward successors. In particular, `main` contains at least one commit not present in the current integration branch. Branch tree size alone does not establish which changes are safe to merge. Before integrating or retiring any branch, inspect its unique commits and file-level diffs, preserve valuable changes, and resolve conflicts deliberately. No branch merge, deletion or force-push is authorized by this ledger update.


## Android notification client integration (2026-11-24)

- Added typed Android client models and API methods for cursor-paginated notification inbox retrieval, marking notifications read/unread, deleting notifications, reading/updating per-category push preferences, and registering/unregistering push devices.
- Added an expandable Notifications section to Account & settings with recent activity, mark-read/delete actions, pagination, and switches for global push, new followers, follow requests/acceptance, post comments and post likes.
- This connects the Android client to the existing authenticated backend endpoints. It does not yet claim that Firebase Messaging token refresh/rotation, Android 13+ runtime notification permission, notification channel creation, tap/deep-link routing or sign-out token cleanup are fully wired.
- Status: **source implementation committed; compilation and device/runtime checks intentionally not run**.
- Commits: API client `d04b0d0a304f1d65827b7fecd3473487f3bc45d0`; inbox UI `b3e7718aefbd3ac8ab4e97e2491f8bc26c2a2a59`; rendering correction `8f308c94a58d078fdd09b0061ceba01993a6ceac`; settings integration `ccef6e3acba0418c32257d3fa9bcf1f8953a62c6`.


## Firebase Cloud Messaging lifecycle and Android delivery (2026-11-24)

- Added Firebase Messaging dependency and declared the app's non-exported FCM service.
- Added token registration and refresh handling, with registered device IDs retained locally so all registrations can be removed before Mobster sign-out.
- Mobster sign-in now performs best-effort token registration; notification infrastructure failures do not block account sign-in. Sign-out attempts server-side device unregister before invalidating the Firebase session.
- Incoming push messages now create the Mobster notification channel and display a system notification that opens the app. Android 13+ permission is requested from the notification settings control when the user enables push; the inbox remains available when OS notifications are denied.
- Status: **source implementation committed; Gradle/build/runtime/device verification intentionally not run**. Notification taps currently open the app; deep-linking directly to a specific inbox item remains a separate client-navigation integration.
- Commits: Firebase dependency `199acf5bd31254c53964ce1a52e5751fe0cbd4d8`; manifest service `6e41fdee18f7f44b9d506554f0972fbf1c92176d`; FCM service and registration `57c6c348fdc9627784f7e87a28c2b6592b6e7a0d`; sign-in/out lifecycle `a3930ddabeed5b266049162b980f4eeb336cd19d`; runtime permission handling `f79234465753184cbb738ccdcbbf2cdba63140fa`; permission-state correction `0c16c1fb06db274c2497471c604c8bbb3a788ad1`.

## Repository source scan (2026-11-24)

This scan examined the repository metadata, recursive tracked-file trees, core application/backend/security/configuration files, API contract, workflows, and branch-specific files. It is a source inspection only; no build, test, emulator, APK, CI, or deployment action was run.

### Repository snapshot

- Repository default branch: `main`.
- Active Mobster integration branch: `feature/mobster-discovery-feed`, head `3ea2f851e9cc7c5acf6028f7e6814529b1e491aa`, **160 tracked files** at this scan.
- All six branch heads were enumerated and their recursive trees were read. Counts at this scan: feature/Mobster 160; playback/Shorts stability 85; main 37; browser-search experiment 37; playlist/playback recovery 83; VidMate research 48.
- The current active tree contains Android/Kotlin, Python extraction/feed code, Firefox extension, Firebase Functions, Firestore/Storage rules and indexes, OpenAPI, workflows, tests, and product/architecture documentation.
- Branch-only paths found outside the active tree: `CreatorSubscriptions.kt` and `ShortsPlayerActivity.kt` on `fix/playback-shorts-stability`; `scripts/build-apk.sh` on both fix/recovery lines; and `.github/workflows/vidmate-analysis.yml` on `research/vidmate-apk-analysis`. These were inspected, not merged. The APK script runs tests/builds and therefore must not be invoked under the current verification hold. The research workflow is isolated analysis automation, not runtime Mobster functionality.
- Shared paths differ substantially across the fix/recovery/research lines. Branch heads are not interchangeable; do not merge by tree size or branch name.

### Source-level findings

1. **User discovery is backend-ready but not wired into the Android API client.** `functions/discovery.js`, `functions/api.js`, and `docs/openapi-v1.yaml` implement/document authenticated `GET /v1/discover/users` username-prefix search with bounded cursors and block/deletion filtering. `MobsterApi.kt` currently exposes exact profile lookup and following/follow-request methods but has no discoverable-user search method. The Me screen's existing profile interaction is not a complete prefix-search/discovery client.
2. **Notification API contract is already documented.** OpenAPI contains inbox, read/delete, device registration, preferences and user-discovery paths. Do not add duplicate notification route definitions. Android inbox/preferences and FCM token lifecycle are present in source.
3. **Notification tap routing is not complete.** FCM data carries a notification ID and the Android service places it in the launch intent, but `MainActivity.kt` has no handling for that extra. The current tap therefore opens the app rather than navigating to the matching inbox item. The inbox UI also does not surface a global unread badge; backend `unreadCountInPage` is page-scoped, not a global unread total.
4. **Security boundary is substantially server-authoritative in source.** Firestore denies client writes for identity, social graph, posts, moderation, notifications, staff and Pulse records; Storage restricts user-post media to bounded audio and profile pictures to bounded JPEG/PNG/WebP; API modules apply authentication, ownership, account-deletion gates and explicit staff permissions. This is a source observation, not emulator or penetration-test evidence.
5. **Documentation drift exists.** `docs/privacy-security-baseline.md` still describes profile-picture upload/delivery and follower/following/notification capabilities as not yet implemented, while current source and OpenAPI include those capabilities. That document needs reconciliation before it is treated as the current implementation baseline.
6. **Cross-platform architecture remains a target, not shipped clients.** The backend and versioned API provide a foundation, but no web or iOS client or dedicated admin/manager/employee UI exists in the active tree. Staff backend APIs/permissions are present.
7. **Live/Pulse remains provider-limited by design.** Backend verification currently wires the official YouTube live-status adapter; other providers fail closed unless a verified adapter is added. The Pulse aggregate shared-write hotspot remains a scale design concern recorded elsewhere in this tracker.
8. **The active tree has source tests but this scan did not execute them.** The CI workflows are configured to run backend lint/tests and Firestore emulator checks on pushes/PRs; the APK build is a separate manual workflow path. No test/build result is inferred from source presence.

### Follow-up implementation targets derived from this scan

- Android discoverable-user prefix search, relationship-state controls, safe result projection and profile handoff are now implemented in source. Source regression coverage was added for backend privacy projection and relationship states, but not executed.
- Push notification tap-to-inbox routing is implemented for the Android notification inbox; direct routing to a specific post/profile entity and a globally accurate unread-count contract remain separate follow-up capabilities.
- Privacy/security baseline corrections are committed. Continue reviewing other documentation for stale implementation claims.
- Continue deliberate review of branch-only fixes and divergent file changes before integrating any candidate.

## Android people discovery integration (2026-11-24)

- Added authenticated Android username-prefix search against the existing `GET /v1/discover/users` endpoint, with 2–20 character validation, bounded 20-item pages, cursor pagination and expected-account guards.
- Added a Me-screen **Find people** entry and discovery surface. It explains opt-in discoverability, searches usernames only (no contacts/email), shows private-profile status, and supports follow/unfollow or follow-request cancellation.
- Backend discovery now returns the caller's relationship state (`none`, `following`, `requested`) using batched follow-edge/request reads. It continues to exclude self, either-direction blocks and active account deletions.
- OpenAPI now documents the actual user-result fields and relationship enum.
- Reconciled stale privacy-baseline statements about profile-picture delivery, private discoverable profiles, notifications, moderation and account deletion.
- Source changes are committed; **no build, test, emulator, APK or device validation was run**, per the implementation hold.
- Commits: `111504f9978017b640f9381f2ec1f8f71c03f609` (backend relationship projection), `dc8ca2933aec9ea172beba862158c68192064159` (Android API client), `04563dfc6a6fd283ceb3acf32cec093a3420cddd` (Me-screen discovery), `b380d289de0f52a62ed30ced06ed017814cfcab0` (account-bound follow action), `effa3a1aa9804ba2044b256d8e735eac93c27078` (query/pagination state guards).

## Push notification deep-link handoff (2026-11-24)

- MainActivity now reads a bounded notification ID from the FCM launch intent on both cold start and `onNewIntent`, then routes the app to the Me area.
- MeScreen opens Account & settings when launched from a notification; the notification card auto-expands and loads the inbox.
- If the target notification is present on the first inbox page, the client marks it read and acknowledges that it opened from the push alert. No global unread count is inferred from the page-scoped backend count.
- Source implementation only; Android compilation, foreground/background FCM delivery and tap-through device checks were not run.
- Commits: `eaeca36d8e934df3694e2f392f20980d0511dc26`, `6d1cc2a04b04a1f17c88abff44f5fc0025fae17a`, `f2a2863a02a80b0ddf5e20f66e377b85d0b49682`.

## Discovery privacy and relationship-state refinement (2026-11-24)

- Tightened the discoverable-user projection after reviewing the privacy baseline: the discovery endpoint no longer returns Firebase UIDs or profile-picture Storage paths. The Android list keys rows by username and displays only the safe public fields needed for discovery and follow actions.
- The endpoint still returns relationship state, using bounded batched reads of the caller-to-target follow edge and pending request. Firestore already has the required `publicProfiles(discoverable, usernameNormalized)` composite index.
- Expanded the discovery unit-test source to cover existing following/requested states and assert that UID and Storage paths are absent. **Tests were authored but not executed.**
- Updated OpenAPI and privacy documentation to match the minimized response.
- Commits: `e45a406afbb374c65c2dee8f354e79cacc4a5b71`, `1e472cbdb4ca5a24950a20a49773de05e7a0be77`, `477d0c2fa01f101f361f06168f2d019b88a45fee`, `151d58fe1b885043f2871dbbff858cb4ec03b483`, `a2242e13aeabe6c21420a47a1944c3ed150f6f72`, `9a2613725c0a64cbbc90487bdab3d945f6e23098`.

- Follow-action response normalization maps the backend's `not_following` state back to the discovery UI's canonical `none` state, so a user can follow again after cancelling a follow/request. Commit: `8df235194f0077e5621f5e34b33638cef385f92e`.

- Push handoff now carries a monotonically increasing launch sequence so tapping the same notification again after leaving the inbox triggers navigation/reload rather than being swallowed by unchanged Compose state. Notification navigation also clears competing Me-screen subviews and places the inbox first in Account & settings. Commits: `5d53234ee365c4e187bf0ddcce854a8e84fa7683`, `3f8126b103420f5bd7a0dfbde9f2d306e38ca5b3`, `715898d491e2ef784001039c337c35882588c34c`, `7cb16a8c44b63fe1a46dc19f6512b9fd7c17ba3d`.
- Follow-up source review caught and corrected one stale UID-based deduplication reference after the discovery projection was minimized; paging now deduplicates by username. Commit: `6a89e6a093ce65dacaddec26615901cc1b144cb9`.


## Notification deletion lifecycle guard (2026-11-24)

- Aligned notification deletion with the account-deletion gate used by inbox listing and read-state updates: a `retryable` deletion job with `recoveryFailed: true` is still treated as an active deletion lock. Previously, the delete path checked only the status and could permit a notification mutation while recovery had failed.
- Added source-level regression coverage for both failed-recovery denial and genuinely retryable deletion allowance. Tests were authored but not run under the current no-validation instruction.


## People discovery to public-profile handoff (2026-11-24)

- Discovery result rows now open the existing profile view rather than limiting the experience to follow controls.
- The selected username is handed back to the Me screen, which loads the profile and its permitted posts through the existing privacy-aware profile/posts endpoints. Private profiles remain gated by the backend relationship rules.
- Exact profile lookup now accepts an expected Firebase UID and the Android client supplies it, preventing a response started under one signed-in account from being applied after an account switch.
- Source-only implementation; no Android build, tests or device validation were run.


## Notification account-switch safety (2026-11-24)

- Notification inbox loads, pagination, read/unread changes, deletion and preference updates now carry the signed-in UID captured by the Me screen. Requests are rejected client-side if the Firebase account changes while an operation is in flight.
- This closes a stale-session UI race across the notification card; server-side recipient ownership checks remain authoritative.
- Source-only change; no Android compilation or runtime checks were run.

- A follow-up source review corrected Compose effect ordering: account-change reset/profile loading now completes before a discovery-selected profile lookup runs, preventing the account reset from invalidating the newly requested profile.
- People search now uses a request generation guard so a late page from an old query cannot overwrite results for a newer query; responses are also discarded if the active Firebase UID changed. Commits: `6a9d1e04eabfe6edc07e465c03d67b80532e405e`, `5770f0622029c48cc7fcc2c6844cb899cb0ca66b`.

- Notification preference switches now serialize writes and disable the controls while a save is in flight. This prevents rapid changes to different categories from racing full-preference PATCH requests and overwriting one another. Commit: `b8ac05e376a7fb38dfe0cf7f2373ba884807f6d8`.

- Added post-response account checks to notification loading, pagination, preference saves, read updates and deletion UI state. A request that began for one account can no longer repopulate the inbox after the Firebase session changes. Commit: `17141ea420fce6ca9ad6b0c8176b47b89acb73cb`.

- People search now exposes a **Search more** action when an entire backend page is filtered by privacy/block/deletion rules but a continuation cursor exists. Previously that empty page could look terminal even though later matching accounts remained. Commit: `816c19bfa7f6c74fd98b6202a7e482e2ac89df8e`.

### Implementation commit references

- Notification lifecycle guard: `b0c76f0336d498ed707315af9a10fc1ccd671849`, `94be694c8f5b3adc3e62199fb1af5138c5f2f0ee`.
- Discovery-to-profile handoff and expected-account lookup: `02cffe88745351adad8760176cfb4a0be92eac1f`, `7f92e1412a794984beed12c0cd7b63552eb63429`, `7d091b6749976d39c24122896ca4f9e9ff546581`.
- Profile lookup effect ordering and stale search response guards: `6a9d1e04eabfe6edc07e465c03d67b80532e405e`, `5770f0622029c48cc7fcc2c6844cb899cb0ca66b`, `fa789047110de117c7cd6447a26eec0bf64c9acc`.
- Notification account-switch and preference-write guards: `f7f231df91ae200ea8ffa4e3ba77703bed72bfa6`, `79192f341fa980a82215058ad9fd5f8c490ad122`, `5155e7ffaf1c176afa6fc6e33585fdb9702a125a`, `b8ac05e376a7fb38dfe0cf7f2373ba884807f6d8`, `70c176698628ab0f93b029f2f738529f729d0b59`, `17141ea420fce6ca9ad6b0c8176b47b89acb73cb`, `7248879896f833a50c1dc0f22840933cab855f48`.
- Filtered-page people search continuation: `816c19bfa7f6c74fd98b6202a7e482e2ac89df8e`, `67c70d9cc1448450b422b1452dfaaa557bedcaee`.



## Android review APK preparation (2026-11-24)

- Confirmed the active Android application ID `com.inzyhere.universalvideoextractor` matches the package configured in the bundled Firebase Google Services file. The current build is ARM64-only, with minSdk 29, targetSdk 36, compileSdk 37, Java 17 and Chaquopy Python 3.11.
- The existing Android workflow combined APK packaging with backend lint/tests, Python tests, browser-extension checks and other validation. Added a separate manual-only review workflow at `.github/workflows/review-apk.yml`: it provisions Java 17, Android API 37 and Python 3.11, obtains the pinned ARM64 QuickJS runtime, builds `:app:assembleDebug`, verifies the debug APK signature and uploads `Mobster-Android-Review-ARM64` for 14 days. It deliberately does not run backend/unit/emulator tests and does not deploy.
- Removed automatic push triggers from `.github/workflows/android.yml` and `.github/workflows/functions.yml` so implementation commits do not launch the deferred validation pipelines. Pull-request validation and the existing explicitly dispatched full-validation workflow remain available.
- The workflow is prepared but has **not** been dispatched; no APK, build, test, emulator check or deployment has been run.
- Commits: defer Android push validation `c9adaf254efa42dc875b9ebbab0ad02e7ec80982`; defer Functions push validation `73e064f1fc386e0b655729805bec65a3c7546609`; add review APK workflow `bc64d31fa4510e382a3a7b11838d53dc80c23dde`; provision API 37 and correct build shell `f0a5b34c1c6c6acd9be91a00f04ef5060f853853`, `ca81f40556b3b9ab5dcd6a328e37caccc2e98392`.


- Updated the README build instructions to distinguish the manual review APK from the later full-validation workflow and to document ARM64/Android 10+ installation requirements. Commit: `feee4d73e42aee69e3cc52bf93f8515418f8d4d9`.

- Additional static build-input review confirmed that the manifest-declared app components resolve to Kotlin declarations across the source tree (including the torrent service classes declared in their service files), the launcher icon resource exists, and the Firebase package identity matches the Android application ID. This is source inspection only; no compiler or Gradle invocation was made.


## Switch review APK build to local Termux (2026-11-24)

- User confirmed GitHub Actions artifact storage is exhausted and Termux already has the Android build toolchain. The review APK path is now local-only; do not use GitHub Actions artifacts for this milestone.
- Added `scripts/build-android-termux.sh`. It checks Java 17+, host Python 3.8–3.13, Android SDK Platform 37 and `apksigner`; downloads the pinned ARM64 QuickJS library if missing and validates its ELF architecture; invokes only `:app:assembleDebug`; verifies APK signature; prints SHA-256; and copies the APK into Android Downloads when Termux shared-storage access exists.
- Updated README with the Termux build procedure and local output paths.
- Deleted the GitHub Actions review-APK artifact workflow. The earlier section above describing that workflow is historical and superseded by this local Termux process. Existing full validation workflows remain separate and were not run.
- Commits: Termux build script `d07f5046d656b30b22eb66a8111f0cb1570c4131`; README update `fc658f052451a8f3cd2bb2b42b14c78e26c351fe`; remove artifact workflow `bfd76c746c3664434486c6813f8c34b5d45269c6`.
- No build has been executed from this session. The script must be run in the user's configured Termux environment; no local Termux shell is available through this GitHub connection.

## Termux APK build failure diagnosis and source fixes (2026-11-24)

- Inspected the complete user-provided mobster-build.log (21,514 lines). Gradle reached Kotlin compilation and Android resource processing. The log reported four Kotlin errors:
  - DiscoverySearchActivity.kt: nullable Pulse stream identity was checked with isNotBlank(); changed to isNullOrBlank() and now carries provider plus external provider stream ID into the player.
  - MobsterNotificationsSection.kt: removed the invalid import of the scoped Compose weight extension.
  - VideoPlayerActivity.kt: supplied the required provider and providerStreamId to MobsterPulseOverlay; values are validated and Pulse is mounted only when all three identity fields are present.
  - VidzapScreens.kt: imported the foundation background modifier.
- The log also proved the resource-processing failure was environmental: Gradle attempted to launch its bundled Linux x86-64 AAPT2 binary on Android ARM64/Termux. Updated the local build script to require a runnable Termux-native aapt2 and pass it through android.aapt2FromMavenOverride, rather than attempting to use the incompatible Maven binary.
- The user's SDK has Platform 37 at platforms/android-37.0/android.jar and Build Tools 36.0.0 with apksigner; the user created the android-37 symlink for the existing script check.
- Source changes and static presence checks completed; the corrected build has not yet been rerun, so APK success is not claimed. On Termux, install the native resource compiler if absent with: pkg install aapt2, then rerun the build script.
- Commits: nullable Pulse and provider extras 01ae55d92f109989ee3cdd84533980251ca91d76; notifications import fb3484d34d2495a86d02f1975caac30d7ca87243; background import 735055f24fc1c2d8645e93b5f148dd3c399293f5; Pulse provider plumbing 3c72c3006417b3264f8d58dc705612dcb559c652; Termux-native AAPT2 override 9dd9a0307bc2f72cdd8ff76fae808e43f24f8f2c.


## Repository reconciliation audit (2026-11-24)

- Added `docs/REPOSITORY_RECONCILIATION_AUDIT.md` with the six-branch inventory, exact branch heads and tracked-file/document counts, PR #4 state, recent Actions evidence, documentation drift, implementation-versus-validation boundaries, and a safe reconciliation work order.
- Corrected the active-branch inventory row above: the current `feature/mobster-discovery-feed` head is `039afc9599b0cfe0beb77354e003cebf38dd0930` and its recursive tree contains 161 tracked files (25 under `docs/`). The older `79f09e83...` / 158-file value was stale.
- Confirmed PR #4 is open, draft, targets `main`, and GitHub reports it as not mergeable. No branch was merged, deleted, reset, or rewritten.
- Audited 200 recent workflow runs: the newest 100 contained 91 failures and 9 cancellations; the preceding 100 contained 95 failures and 5 cancellations. No successes appeared in those 200. The newest inspected run had no runner and no steps, so its cause is not proven to be a source/build failure. This is not a claim that all 5,477 total runs failed.
- Home full-length feed UX proposal was explicitly approved for implementation on 2026-11-24; first media-first/full-width Android layout slice is now committed. Visual-system documentation remains a contract, not proof of complete screen migration.
- This audit did not run tests, builds, emulator checks, APK builds, CI workflows, or deployment.
- Reconciliation remains in progress. Unique-path archaeology across all six branches is complete with explicit dispositions; full commit-by-commit/same-path patch review, screen-by-screen Android integration, staged automated validation, and physical-device validation remain.
- Audit report commit: `6ba1d0c7c23299a3ed6321fdcef942c0e2d64823`.


## Home full-length feed implementation (2026-11-24)

- The user authorized implementation of the existing Home full-length feed UX proposal; its previous proposal-only implementation hold has been replaced with an approved/in-progress status.
- Home video items now use the full available feed width, a tighter vertical rhythm, and a 16:9 fallback media frame. Header and category controls retain intentional horizontal insets.
- Removed permanent creator avatar/name/follow row, source/license row, and separate below-player action row from Home video cards. Title and platform are displayed over the media; creator/source/license details remain reachable through the overflow menu.
- Active player has a compact title/action overlay. Live Home cards do not expose like/dislike/save reactions; Pulse remains the only live audience expression feature. Download/share remain utility actions.
- Commits: `c4c1704cbb910290f63694c9ed83cd3f17543675` (media-first full-width feed), `fef0443f401ffde98481ea4bd0fbffefd1132309` (overlay contrast), `2e7d04665adca285609c940d7583ceecee3db94c` (creator/source/license metadata in overflow), UX approval `24d8aeb141c64aa8aa164dea3cd51334670f7930`, visual contract `25a7d4cdb370529f9b8dcc3e92572825a3d876c0`.
- Not yet complete: auto-hide/reveal state machine, preservation of source-specific aspect ratios, accessibility and responsive review, Android compile, and physical-device playback validation. Do not describe this slice as fully verified.

- Restored the existing YouTube OAuth-backed like/rating and channel subscribe/unsubscribe actions in the Home overflow menu while removing the permanent creator row. Non-YouTube Home cards no longer present the previous device-local follow toggle as if it were a Mobster server relationship. Commit: `e5157a1ddc8a893349fb1ad896026d5fc991c5ca`.


## Historical branch unique-path review (2026-11-24)

- Compared recursive tracked-file trees for all six branches against the active Mobster branch.
- Historical-only paths on `fix/playback-shorts-stability`: `CreatorSubscriptions.kt`, `ShortsPlayerActivity.kt`, and `scripts/build-apk.sh`.
- Historical-only path on `recovery/f8bc40a-playlist-playback`: `scripts/build-apk.sh`.
- Historical-only path on `research/vidmate-apk-analysis`: `.github/workflows/vidmate-analysis.yml`.
- `mobster/browser-search-v1` has no paths absent from the active branch.
- Dispositions: do not port the local SharedPreferences creator-follow implementation because it conflicts with server-authoritative Mobster relationships; do not port the older Shorts activity because the active branch already has its current Shorts search player path; do not port the Linux/Codespaces APK script because Termux is the current local review build path; keep APK reverse-engineering workflow isolated on the research branch.
- This is unique-path review only. Same-path historical patch archaeology is still required before declaring all branch history reconciled. No cherry-picks or merges were made.

- Added player callbacks for playback-state and user-interaction events, then connected them to the Home feed overlay state: controls remain visible while paused, reveal on player interaction, and auto-hide after approximately three seconds of active playback. Commit: `a48bf3d0d78c600015c97e5b97f7da0e4a192fb0` (player callbacks) and `8b3b55b270634f8c5f8a09210df454ea14ec006c` (Home overlay state). This is source-implemented but not yet compiled or device-verified.

- Added the full video-details dialog to Home overflow so long titles, creator, platform, source and license remain accessible without permanent below-player metadata. Commit: `76300e1d618371987b31a16a2749d3b593bf3535`.
- Static source-presence checks passed for full-width feed layout, 16:9 fallback, removed permanent creator row, details/source/license access, live reaction suppression, Pulse live-only mount, three-second overlay timeout, paused/menu visibility conditions, preserved YouTube OAuth actions, player interaction callbacks, automatic `popular videos` search, and dedicated Live search tab. These are source checks only, not Kotlin compilation, automated tests, or device validation.

- Updated Downloads header to the shared Mobster editorial page heading while retaining the active/queued summary and torrent action. Commit: `2c2aab773a85489594cdea1a3902e7a6d634509f`.
- Sampled high-signal historical fixes against active source: Shorts canonical dedup and candidate filtering, authenticated YouTube dislike sync, pause-aware controls, Home engagement positions/thumbnails, browser/share routing, native playback headers/recovery, and desired-state YouTube subscriptions are present in active source. No historical branches were cherry-picked. This is a sampled check, not exhaustive same-path patch review.

- PR #4 currently reports 2,840 commits, 143 changed files, +47,915/−696 lines, remains draft/open, and GitHub reports it as not mergeable. Do not merge or retarget it blindly; branch ancestry and conflict resolution need a deliberate integration strategy.
- Current active head `11403f73d3fcfc6ceb9685f127e40d641e3b9877` has no combined status checks reported by GitHub. No CI validation has run for this implementation checkpoint; the latest source commits are not build-verified.

- Corrected the YouTube OAuth scope naming: `PLAYLIST_WRITE_SCOPE` was misleading because `youtube.force-ssl` supports channel subscription and video rating writes too. Renamed it to `YOUTUBE_WRITE_SCOPE` in the API client and Me screen, and clarified the write-capable scope in platform engagement docs. Commits: `a0d826e530a97455b69ab06f8aa7441a2061a7f3`, `424e8f0500dad69167047067a5c092d2cfdf96f7`, `9d66566f552f0dd5152ab4838b617d8129e76077`.

- Me profile header now displays the authenticated public username when available instead of the generic subtitle. Profile metadata/photo loading is cleared on account changes and checks the expected Firebase UID before applying results. Commit: `e848b6acb49453c6fb71ce1eddac134c1bda704e`. Source-only; no build/device validation yet.

- Signed-out users now see an explicit “Sign in to Mobster” entry in Me, leading to Account & settings, instead of needing to discover sign-in inside settings. Commit: `a32b5efb387cb78dd2f6805e60d1113353cf075e`. Source-only; no device verification yet.


## Continued implementation slice (2026-11-24)

### Home feed integration
- Implemented the approved full-width, media-first Home feed slice and overlay behavior. Player controls remain visible while paused, reappear on player interaction, and auto-hide after approximately three seconds of active playback.
- Preserved YouTube OAuth-backed like/rating and channel subscription actions in overflow. Non-YouTube creator follows were subsequently moved to UID-scoped Firestore account data in the 2026-11-26 account-auth implementation.
- Kept creator/source/license details available through the video details/overflow UI rather than permanently consuming Home feed height.
- Relevant source commits are recorded in the Home feed section above; the source is not yet compiled or device-verified.

### Account-switch safety: profile operations
- `MobsterApi.setProfilePicture` now accepts an optional expected Firebase UID and passes it through the common request guard.
- Profile picture storage binds its authenticated upload and API attach operation to the initiating UID; Me screen discards stale photo results after account changes and resets the busy state on account transitions.
- `MobsterApi.myProfile` and `updateProfile` now accept an optional expected UID. Me screen uses it for profile header reads and display-name updates, preventing an account switch from applying a request/result to the wrong signed-in session.
- Commits: `9ef45365832369ed79b6c48a4e5bf605f6a34039`, `12e5b5e10fe9bc2bde34980d886d62785095149f`, `fe8b89c1de8461d2442190c0d3030641080d04c9`, `edf60cac5650fa7e584b69a104d1ac0aee6ea383`, `654274068882f76319e6bf3a7b4a46884f35b2e5`.
- Validation boundary: source-level API/call-site inspection only. No Kotlin compile, unit tests, Firebase emulator, or device test has been run for these changes.

- Active branch head at tracker update start: `654274068882f76319e6bf3a7b4a46884f35b2e5`. Re-fetch the branch head after this tracker commit for the authoritative final SHA.


## Termux build diagnostics improvement (2026-11-24)

- Updated `scripts/build-android-termux.sh` to discover API 37 SDK platforms under versioned directory names such as `platforms/android-37.0`, while still accepting `android-37`.
- The script now writes the complete stdout/stderr transcript to `~/Mobster-build-logs/mobster-termux-<timestamp>.log` (or `MOBSTER_BUILD_LOG_DIR` / `MOBSTER_BUILD_LOG` overrides) and echoes it to the terminal.
- On exit it prints the log path and copies the log to Android Downloads when Termux storage is already available. This applies to failed builds too.
- Existing ARM64 AAPT2 override and APK signature verification remain in place.
- Commits: `bf8a097bd8e8cb903376ba0ef1307a23c8eb385c`, `d2d9043b735d1848b49b8bc2960cd5d5b5dff889`, `0213ff6ded40458104d0ea4ba1e4267dd1790475`.
- Validation: script source inspection only. The script has not yet been executed on the user's Termux device; the next local run will generate an uploadable log automatically.


## Authentication/profile session-boundary hardening (2026-11-24)

- The common Mobster API request layer already supports an `expectedUid` guard. Extended profile reads/updates, profile-picture attachment, and private account-profile sync to use it where the initiating Firebase UID is known.
- Profile picture upload now captures the initiating UID, refuses to begin if the current account already differs, sends the same expected UID to the API attach request, and drops stale image/UI results if the account changes during upload or image loading.
- Display-name editing now uses an expected UID for both profile read and update and only applies success/error UI to the same still-active account.
- Private account profile synchronization now passes the Firebase user's UID through the API guard after sign-in.
- Commits: `9ef45365832369ed79b6c48a4e5bf605f6a34039`, `12e5b5e10fe9bc2bde34980d886d62785095149f`, `fe8b89c1de8461d2442190c0d3030641080d04c9`, `edf60cac5650fa7e584b69a104d1ac0aee6ea383`, `654274068882f76319e6bf3a7b4a46884f35b2e5`, `49e2ccc78e2033fabfd7caecee092664ac9f2abc`, `aefdcfc857f2b382d4379fa7cdfef8688b1f6c48`.
- Static review boundary: API signatures and call sites were inspected; compilation, automated tests, Firebase emulator checks, and real account-switch testing remain unperformed.


## Current branch checkpoint (2026-11-24)

- Refreshed the active-branch inventory to head `749722589001904bf53e3aa77d454db93d7215e7`; recursive tree count is 162 tracked files, including 26 under `docs/`.
- Latest committed Android work includes account-bound profile photo, profile read/update, and private account-profile synchronization. The Termux script now supports the user's versioned API 37 platform directory and preserves a full build log outside the repository, with optional copy to Android Downloads.
- Static presence checks for the new API guards and build-log/platform detection passed against the committed files. These are not compilation or runtime tests.


- Additional API session guard: after Firebase asynchronously refreshes the ID token, the common request helper rechecks that the current Firebase UID still matches `expectedUid` before opening the HTTP connection. This closes the account-switch window between the initial identity check and token acquisition. Commit: `a9c48b4b2faffa5ad3a43f5c918b66eb84af261b`.


## Termux Kotlin compile errors from user build log (2026-11-24)

- Inspected the attached Termux build log. Gradle reached `:app:compileDebugKotlin`; the compiler reported missing Material 3 `TextButton` and `AlertDialog` symbols in `VideoDiscoverySection.kt`, with cascading composable-context errors, plus an incorrectly bound trailing lambda in `VideoPlayerActivity.kt`.
- Added the Material 3 imports for `AlertDialog` and `TextButton`.
- Changed the resolved player description callback to the explicit `onMetadata = { description = it }` parameter instead of binding the lambda to the final no-argument callback.
- Commits: 9620369d79136547bc8e661d648af20ccbd4f6f8, 16828140718015b4aa792dd71a7fd9f427ae3074.
- These are targeted source fixes based on the uploaded compiler output. A subsequent Termux build is still required to reveal any additional compiler or packaging errors; APK success is not claimed.

## Android review feedback and premium UI direction (2026-11-24)

- Review APK installation succeeded on the user's device. The user reports that the visible changes were limited to the Home feed/player; this is a device observation, not evidence that the other Mobster screens were fully redesigned.
- Home inline-player overlay correction: removed the portrait-mode title from the active-player overlay; replaced the opaque full-width bottom panel with icon-only transparent controls; moved the single contextual overflow menu into the same control cluster to avoid a second menu anchor and separated controls from the bottom transport area. The overflow trigger no longer paints an opaque circular background. Commit: `a057756364008df21ad3082aefc8a312db399a7a`. Android rebuild and visual verification are pending.
- Product/design decision: use a restrained premium material system, not blanket glassmorphism. Liquid-glass-style treatment belongs primarily to navigation and transient controls; content cards, feed surfaces, profile content and text-heavy panels remain solid/standard surfaces for clarity. Clear/translucent controls are reserved for media-rich backgrounds and require contrast safeguards; use regular/opaque material when text density or variable backgrounds make transparency unsafe. Avoid glass-on-glass stacking, excessive blur and decorative motion.
- UX evidence reviewed: Apple Human Interface Guidelines recommend Liquid Glass as a distinct functional layer for navigation/controls and warn against applying it throughout the content layer or overusing custom effects. Research on interface aesthetics finds that visual appeal can shape early preference/impressions, but after interaction experienced usability strongly affects perceived attractiveness; a 1,530-participant webpage study found prototypicality strongly affected perceived trustworthiness. Therefore premium styling must reinforce familiar information architecture, reliable interactions, legibility and speed—not substitute for them.
- Scope clarification: the Android shell currently routes Home, Watch History, Shorts, Downloads, Settings and Me. It does not yet constitute the complete social-network UI shown in the Flowstate reference. The reference is a visual direction only; its sample branding, text and fabricated profile metrics are not product requirements. The current APK did not magically acquire new destinations because only the Home feed/player source was changed in the recent UI pass.
- Validation status: source patch committed; no subsequent Termux build, screenshot review, device interaction test, accessibility contrast test or performance measurement has yet confirmed the overlay correction.

- User explicitly approved the visual direction: Player = transparent icon-only controls; Navigation = Liquid Glass; Profiles and social screens = selective glass. Do not apply blanket glassmorphism. Feed/content remains content-first and legible. Treat this as the locked direction for subsequent Android UI implementation.
- Android acceptance checklist remains the full seven-section device review: installation/launch; Home feed/playback; search/discovery; account/profile; social/notifications; live/Pulse; downloads/stability. Installation was reported successful and the player overlay correction was visually confirmed by the user. All other checklist items remain unverified until device evidence is provided; do not mark them passed based on source presence or a successful build.
- To reduce upload friction, request focused screenshots or filtered error excerpts rather than full build logs. Batch related source fixes where safe, but retain exact error context and verify each fix with a new build.

## User-confirmed Android review status and continued UI implementation (2026-11-24)

- User explicitly confirmed the installed APK opens without crashing and no Vidzap branding/legacy screens are visible. These two device checks are now user-confirmed PASS.
- User has not yet confirmed all other launch/navigation/back, feed/playback, discovery, account, social, live/Pulse, downloads or stability checklist items. Do not mark them passed until device evidence is received.
- Approved visual rules remain locked:
  - Player: transparent, icon-only controls.
  - Navigation: Liquid Glass-inspired translucent floating navigation surface.
  - Profiles and social screens: selective glass only.
  - Feed/content: content-first, readable surfaces; no blanket glassmorphism.
- Implemented on active Android branch:
  - Bottom navigation now uses a floating translucent surface with restrained outline, tonal depth and shadow; selected destination treatment remains clear.
  - Added reusable `MobsterGlassSurface` primitive with translucent surface, subtle border and elevation.
  - Applied selective glass to the current user's profile identity header, profile/community panel and notifications inbox.
  - No blanket glass treatment applied to feed or general content cards.
- Commits:
  - `020d333f5bebac4a2d16b961ed1170b7a349b2e6` — Liquid Glass-inspired navigation.
  - `dc79ee1cc74e0da1639896fa6f7e6eea70089653` — reusable selective glass surface.
  - `a6804324b951fb98d529c872e6cfa1cadd2a5c02` — profile identity header.
  - `6ea1cfd59c3e59f1ae1318fb4a5a11cb867e3551` — profile/community panel.
  - `421704122cf9b9a0269fa711684507162fc687ba` — notifications inbox.
- Static source inspection confirms the search screen defaults to `popular videos`, runs the initial query on entry, and exposes All, Videos, Music, Shorts and Live filters. This is source inspection only; category result quality and real playback remain device tests.
- Static source inspection confirms notification inbox has read/delete operations and account-bound expected UID guards; Pulse and BitTorrent engine sources are present. Presence is not proof of successful device operation.
- Do not build the next review APK yet. User explicitly wants the approved UI and all seven acceptance sections implemented/verified before the next review APK. Rebuild only after implementation readiness and pre-build checks are met.

- Additional selective-glass applications:
  - Authored social post cards and Following feed post cards use the shared glass surface.
  - Mobster account sign-in/account-management panel uses the shared glass surface.
  - Commit `54ba8acd0419639c8e05c9d58f5223a3f81a4b5c` (social post cards) and `682789d0350f1818346b6d2a0c07c39ea8a8235c` (account panel).
- The navigation surface is a restrained Android-native Liquid Glass-inspired treatment (translucency, outline, tonal depth and floating elevation). It is not claimed to reproduce Apple's exact refraction/backdrop sampling. Keep performance and text contrast ahead of visual imitation.

- Notification interaction refinement:
  - Inbox notification rows are now tappable and route to the appropriate Mobster social destination. Follow-related notifications open the actor's profile when the actor username is available; post activity opens the authenticated social area and the user's posts/comments context.
  - Opening an unread notification marks it read with the existing expected-UID session guard; failures are surfaced only if the initiating account is still active.
  - Commits: `c9784661cb927798fe73a3ed65ef659c2a224e36`, `e4f78246cb97bd9da3fa358ccc1ad3135631fe51`, `2ed2194a85b16451360c0bd00ed1ad58f0085631`.
  - This is source-level navigation wiring; notification-specific destination behaviour still needs device verification.

## Notification deep-link and nested Back handling (2026-11-24)

- Post-like and post-comment notifications now use their `entityId` to request the exact post through the authenticated `myPost` endpoint, insert it at the top of the user's post list, and label it as opened from the notification. The request is bound to the initiating Firebase UID and stale-account responses are ignored. Follow-related notifications continue to open the actor's profile context.
- Added Compose system-Back handling for nested Me destinations (Discover People, Library, Account & Settings). Back closes the active nested destination first; the handler is disabled on the root Me screen.
- Commits:
  - `47c013ea4bb0be890c2cef1b644daa04ed0f79b4` — post notification deep-link.
  - `bdc09bc02e8e29eaebc32955ff8b969d4b6eed76` — nested Back handling.
- Validation: source changes committed. No Kotlin compile, automated tests, APK build or device verification has been run for this slice.

## Download queue pause/resume reliability (2026-11-24)

- Fixed a queue-control gap in `DownloadTaskManager`: scheduled or network-blocked WorkManager requests could receive a pause marker but remain enqueued indefinitely because no worker was running to consume it.
- Pausing ENQUEUED or BLOCKED jobs now persists the pause marker and cancels only the queued WorkRequest. Running workers are not forcibly cancelled; they continue to observe the control marker and stop through their normal pause path.
- Resume All now recognizes a CANCELLED WorkRequest carrying the persisted pause marker and recreates it from the saved request metadata. Pause All and Cancel All now include BLOCKED work as well.
- Commit: `bb358f8b20b1e476270571f46c8d80cb1bbb771d`.
- Validation: source-level change committed. WorkManager state transitions, partial-file resume and actual network switching still require automated/device testing; no build was run.

## Download branding and legacy-job migration (2026-11-24)

- New download jobs now use the `mobster_jobs` private working directory; download notification channel/tag/default title and visible destination folder/file suffixes use Mobster branding rather than Vidzap.
- Existing app preference keys are intentionally retained for compatibility with already-installed settings and queued downloads; this is storage-key compatibility, not visible Vidzap branding.
- Safe paused-job cleanup accepts only direct children of either the current `mobster_jobs` directory or the legacy `vidzap_jobs` directory. This preserves cleanup for jobs created by earlier installed builds without allowing arbitrary persisted paths to be recursively deleted.
- Commits:
  - `a40a7d6919f2838857d7e7b451a49f191281a978` — Mobster download naming and paths.
  - `ee1a0137b93f3bf034ece64a71652f00d883e1b2` — safe cleanup compatibility for existing jobs.
- Validation: source edits committed; no build, migration test, or device verification run yet.


## Download migration follow-up (2026-11-24)

- A focused audit after the download-branding pass found one missed fallback path in notification action intents: when a legacy WorkRequest omitted `KEY_JOB_DIR`, its fallback still pointed at `vidzap_jobs`. New fallback paths now point to `mobster_jobs`.
- Renamed internal pause/cancel sentinel strings from Vidzap to Mobster. These are internal worker control markers, not persisted user settings.
- The remaining `vidzap_settings` preference namespace is intentionally retained because installed builds already persist Wi-Fi-only and destination-folder preferences under that key; renaming it without a migration would silently reset user settings. The legacy `vidzap_jobs` directory remains accepted only for safe cleanup of pre-migration jobs.
- Commit: `93eff209a33ce54b1f7077de18ee645f54275d86` — fix remaining Mobster download fallback paths.
- Validation: source inspection only; no build, tests, or device migration test has been run.


## Saved-download library migration fix (2026-11-24)

- Found a user-visible regression in the saved-media library: its MediaStore scan still filtered exclusively for the old `Vidzap` folder, so downloads saved to the new `Mobster` folder would not appear in the in-app library.
- The library now includes both `Mobster` and legacy `Vidzap` MediaStore paths, preserving visibility of files from earlier installs while showing newly saved downloads.
- Settings now default and reset the built-in storage destination to `Downloads/Mobster`; the persisted `vidzap_settings` preference namespace remains unchanged to preserve existing user choices.
- Commit: `8cfc9dadba1dfbcca8e1feecea961c16e6fc5887` — show Mobster downloads in saved media library.
- Validation: source inspection only; MediaStore indexing, custom-folder listing and on-device library refresh have not been exercised.

- Follow-up correction: the first settings edit changed the initial preference default but left the nullable fallback and Reset action on the old folder. Both remaining literals are now `Downloads/Mobster` as well. Commit: `05d02d9a8086093e59e1905db715f60b1969f4c6`.


## Download UX requirements (2026-11-24)

- Automatic subtitle sidecar downloading has been removed from the worker completion path. The worker now publishes only the selected media output; the unused Python `download_subtitles` helper was removed so no accidental caller can trigger a bulk subtitle fetch. This does not remove subtitle track playback for sources that provide captions during streaming.
- Successful download notifications now open an internal Mobster local-media player using the published content URI and title. Added `LocalVideoPlayerActivity`, registered it in the manifest, and sized the embedded Media3 PlayerView to the remaining screen area.
- Saved files remain displayed as a two-column thumbnail grid. Each card now has a three-dot overflow menu with text-only `Play` and `Delete` actions; video playback opens the internal player, while other file types use Android's appropriate viewer. Delete tries ContentResolver first and DocumentFile for user-selected folders, then refreshes the grid.
- The local player now uses the custom transparent overlay described in the later `Local downloaded-player visual consistency` entry; the older standard-controls statement below is historical and superseded.
- Commits: `b77397519b1bc67420151d0f06532a23f9454632` (no auto subtitles + notification intent), `f4cf10358d34948356a3dc2499064f8832df0299` (local player), `d89b410ccb2b8f630f0dd686e8eb177368f3fa9b` (manifest), `b0eb5776c01d41042a002cb9ed8bd74e30ad9ece` (saved-file grid actions), `1009347ada7ebdfd8c6799667d545681ddb0080e` (player layout), `f1120d60a20cf6fbc9676fcc0785e78e670252e6` (remove unused subtitle helper).
- Validation: source review only. No Gradle build, unit test, notification tap test, MediaStore/SAF deletion test, or device playback test has been run yet. The local player currently uses Media3's standard controls; no custom player overlay has been claimed for this separate local-media activity.


## Storage fallback consistency (2026-11-24)

- The legacy analyzer's direct download queue and the worker's default/resume job-directory paths now fall back to `context.filesDir` when Android returns no app-specific external Downloads directory. This matches the owned-directory validation and the fallback already used by the multi-format download sheet.
- Status: implemented in source; Android compilation and forced-null external-storage fallback test pending.


## History navigation origin (2026-11-24)

- History now records whether it was opened from Home or Me and Android Back returns to that originating surface, instead of always forcing Me. The Me bottom-navigation item remains selected while History is open.
- Status: source change committed; navigation/back-stack regression still requires device verification.


## Downloads navigation origin (2026-11-24)

- Downloads now remembers whether it was opened from Home, Me, or the bottom navigation. Android Back returns to that source surface rather than always forcing Home. Bottom-navigation entry stores its previous tab as the return destination.
- Status: source change committed; all entry paths and Android Back behavior still require device regression.


## Live discovery cache freshness (2026-11-24)

- Live search metadata now uses a 10-second cache lifetime instead of the generic 20-second fallback. This reduces the chance of presenting a stream as currently live after it has ended while retaining a short repeat-search speed benefit.
- Added a deterministic unit test proving live cache entries expire before regular video-search entries.
- Status: source and test committed; Python test suite has not yet been executed in this session.


## Downloaded-player background lifecycle (2026-11-24)

- The internal saved-media player now observes the Activity lifecycle and pauses playback on `ON_STOP`; its observer is removed and ExoPlayer released on disposal. This prevents local downloaded audio/video from continuing unexpectedly after the app is backgrounded.
- Status: source change committed; physical background/foreground playback regression pending.


> Historical note: the 2026-11-24 entries below describe the earlier UID-isolated local-storage implementation. They were superseded on 2026-11-26 by the account-auth branch, which stores account-owned interactions in Firestore and keeps only device-specific ranker/settings caches local.

## Account-scoped local engagement data (2026-11-24)

- `FeedEngagement` now stores watch events, recommendation signals, likes, dislikes, saved items, adaptive ranker state and related local caches in a Firebase-UID-specific SharedPreferences namespace. Signed-out activity uses a separate anonymous namespace. The old unscoped preference bucket is deliberately not migrated into any account, because its historical owner cannot be established safely.
- This closes a local cross-account data/personalization leak. Existing unscoped local engagement history may no longer appear after this change; server-backed account data remains independent.
- Status: source committed; account-switch/sign-out/sign-in isolation regression and Android compilation still required.


## Account-scoped watch history (2026-11-24)

- `WatchHistoryStore` now uses the same Firebase-UID isolation boundary as local engagement state. Each signed-in account has its own watch-history entries and clear/remove operations; signed-out history is stored separately. The old unscoped watch-history bucket is not assigned to an account because its owner cannot be determined.
- Status: source committed; account-switch/sign-out/sign-in history regression and Android compilation still required.


## Expanded account-scoped local state (2026-11-24)

- Centralized local preference namespacing through `mobsterAccountPreferences(context, namespace)`, keyed by the active Firebase UID with a separate `anonymous` namespace.
- Applied the account boundary to Home discovery caches and restored feed items, Shorts caches and auto-scroll preference, locally followed Shorts creators, and the cached YouTube account recommendation profile (likes/subscriptions/connection state), in addition to FeedEngagement and WatchHistoryStore.
- Legacy unscoped local caches are not copied into a signed-in account; their prior owner is ambiguous. This avoids cross-account personalization/profile leakage, at the cost of not automatically restoring those old local-only caches.
- Status: source committed; sign-in/sign-out/account-switch regression and Android compilation are still required.


## Account-switch isolation hardening — follow-up (2026-11-24)

- Profile display-name cache and cached YouTube connection state in Me are now account-scoped. The YouTube section listens for Firebase auth changes, clears the previous account's in-memory token and profile, reloads the new account's connection state, and guards authorization/refresh callbacks against stale account results.
- Smart download recommendation workers now capture the originating Firebase UID in WorkManager input, use that account's engagement and cooldown preferences, use per-account unique work names, and abort if the active account changes before notification delivery.
- Source audit confirmed account-scoped preference access in FeedEngagement, WatchHistoryStore, Home discovery cache, Shorts cache/creator follows, YouTube recommendation profile, and Me profile/YouTube state.
- Status: static source checks passed; Android compilation and real sign-in/sign-out/account-switch end-to-end regression remain unrun.


## Process-lifetime YouTube token isolation (2026-11-24)

- `YouTubeAccountSession` now observes Firebase authentication changes and clears its in-memory YouTube access token whenever the active Mobster UID changes. This prevents a token from the previous Mobster account being reused by Home/Shorts YouTube actions after an account switch, even if the Me settings screen is not mounted.
- Status: source committed; auth-switch token lifecycle still requires end-to-end Android verification.


## YouTube account-switch async-operation guards (2026-11-24)

- YouTube playlist reads and mutations now capture the initiating Mobster UID and verify it after each network await before applying returned playlist/account data to Compose state. This covers playlist selection, add/remove video, create/delete playlist, and account refresh.
- Stale success/failure callbacks from Google authorization and access revocation are ignored after a Mobster account switch. Loading/error state updates are also gated so an old request cannot overwrite the new account's screen state.
- Switching accounts clears transient playlist drafts/dialog state as well as the cached channel, playlist and token state.
- Status: static source assertions passed. Android compilation, mocked network-race tests, and real Google/Mobster account-switch testing remain unrun.


## Explicit UID for asynchronous YouTube cache writes (2026-11-24)

- `YouTubeAccountClient.saveRecommendationProfile` and `clearRecommendationProfile` now accept the initiating account UID explicitly. Me passes the captured UID rather than resolving whichever Firebase user happens to be current at the instant a delayed callback writes preferences.
- This closes the remaining check-then-switch window in recommendation-profile writes and disconnect/authorization failure cleanup.
- Status: static source assertions passed; runtime auth-race and Android build verification remain pending.


## Local downloaded-player visual consistency (2026-11-24)

- Replaced Media3's default local-player control panel with a transparent, icon-led overlay: back/title, 10-second skip controls, play/pause, and a seek bar with elapsed/total time.
- Controls auto-hide after playback resumes and can be toggled by tapping the video surface. The local player still pauses on Activity `ON_STOP` and releases ExoPlayer on disposal.
- This aligns downloaded-media playback with the locked player visual direction; it does not change the main streaming player or add a new background-playback path.
- Commits: `158da99a088c3d10ca2b175db32711b458128054` (overlay implementation), `95256db6676147340e5abfb1c3ac9021dc09560d` (touch handling/import correction).
- Validation: source review only. Android compilation, local file playback, seek/skip accuracy, control auto-hide/tap behaviour, and background pause still require device verification. No APK was built.


## Download queue persisted-path boundary hardening (2026-11-24)

- A focused security review found that pause/cancel control-marker writes trusted the persisted job-directory path, and queue restart could pass a persisted request-header path back into a worker without verifying its ownership.
- Added canonical path validation requiring each job directory to be a direct child of the app-owned `mobster_jobs` or legacy `vidzap_jobs` root (external app-specific storage or internal fallback).
- Pause/cancel marker writes, paused-task discard, resume/restart, and persisted request-header cleanup/reuse now enforce that boundary. Header files must be direct children of the validated task directory; untrusted paths are rejected instead of being written, deleted, or passed to a replacement worker.
- Commits: `def7e101e7c51a62738a0a585012d35d84aaca74` (job-directory validation), `1644134d056f39fc6979043eb1bd00886c008fb2` (header-file validation).
- Validation: static source assertions and manual path-flow review passed. No Kotlin compilation, WorkManager state-transition tests, filesystem adversarial tests, or device download regression has been run.


- Follow-up worker-boundary audit: `DownloadWorker.doWork()` also consumed WorkManager's persisted job and request-header paths before validation. It now canonicalizes both and rejects jobs outside direct children of the app-owned Mobster/legacy Vidzap job roots, and rejects header files outside the validated task directory before creating files or reading headers.
- Commit: `775d793c35312da38f1fff6c94b7a2d64bcb1e33`.
- Validation: static source inspection only; malformed-path, symlink, legacy-job migration and normal worker execution tests remain pending.


## Resume All persisted-path validation (2026-11-24)

- The Resume All eligibility check previously read a `control` marker using the raw persisted job-directory path before the normal resume method validated it. It now resolves that path through the same canonical app-owned job-directory check first, so every queue control-path read follows the ownership boundary.
- Removed overlapping KDoc blocks around the shared path-validation helpers and consolidated the ownership contract.
- Commit: `e78937f3d15f0cdeeae477fc43489185bf83cece`.
- Validation: source-level path-flow inspection only; Kotlin compilation and WorkManager queue tests remain pending.


## BitTorrent descriptor path ownership (2026-11-24)

- Persisted `.torrent` descriptor paths are now canonicalized and accepted only when they resolve to the exact `<info-hash>.torrent` file directly inside Mobster's app-private torrent directory.
- Torrent restoration refuses a missing or out-of-root descriptor instead of opening an arbitrary persisted path. Removing a torrent deletes its descriptor only after the same ownership check.
- This closes the remaining persisted-descriptor read/delete path that was not covered by the download-worker path hardening.
- Commit: `952acd9895791ee124d45c2396e73bcce2f283f9`.
- Validation: source-level path-flow inspection only. No Kotlin compile, filesystem adversarial tests, libtorrent integration test, or device regression test has been run.


## Torrent descriptor persistence failure handling (2026-11-24)

- `writeAtomically` now returns an explicit success/failure result, creates its parent directory safely, and removes a temporary file after failed writes or renames.
- `addTorrentFile` now rejects the import before starting the transfer lifecycle if the descriptor cannot be durably stored. Previously the helper swallowed write failures, allowing a task record to point to a missing descriptor.
- Resume-data and session-state checkpoints remain best-effort, but failures are logged by the shared helper.
- Commit: `dfcb5b9d7bbc7c35f6b43d4ac44341acec231665`.
- Validation: source review only; Kotlin compilation, filesystem failure-injection, libtorrent integration and device tests remain pending.


## Torrent foreground-service shutdown race hardening (2026-11-24)

- The legacy foreground-service idle monitor now uses `stopSelfResult(startId)` after the native session checkpoint completes. An older start request therefore cannot stop a service instance that has since received a newer Add/Resume start request.
- Android 15 foreground-service timeout marks shutdown as already requested, and `onDestroy` no longer queues a duplicate native-session stop after the idle monitor/timeout has initiated orderly shutdown. This avoids a stale teardown command being queued behind a newer transfer start.
- Commit: `ed925308db428a009761e2bc5cd5765761be2ca5`.
- Validation: source-level lifecycle review only; Android compilation, JobScheduler/Service lifecycle tests, process-death recovery and physical-device transfer tests remain pending.


## Torrent removal registry ordering (2026-11-24)

- Torrent removal now commits the task-registry change before removing the native handle or deleting descriptor/resume recovery files.
- If the durable registry write fails, the in-memory source/paused/sequential state is restored and the transfer remains recoverable instead of leaving preferences pointing to deleted recovery data.
- Native removal failures are logged; descriptor deletion still uses canonical ownership validation.
- Commit: `9c07e6f0a2eaba49dc7563a03cacf8bcbdd6c13b`.
- Validation: source-level ordering review only; Kotlin compilation, SharedPreferences failure injection, libtorrent integration and device recovery tests remain pending.


## Torrent pause/resume persistence ordering (2026-11-24)

- Individual Pause now persists the paused flag before pausing the native handle; if the registry commit fails, the previous in-memory state is restored and the native transfer is left running.
- Individual Resume and Resume All now persist the runnable state before resuming native handles; on commit failure, the prior paused set is restored.
- Pause All now persists all paused IDs before pausing handles or cancelling the background transfer lifecycle; on commit failure, the prior paused set is restored and the lifecycle remains active.
- Unknown task IDs are ignored by individual Pause/Resume rather than creating orphan paused-state entries.
- Commit: `43ad68bc888a3207eea6e25555a2d73924efe06a`.
- Validation: source-level ordering review only; SharedPreferences failure injection, queue state tests, Kotlin compilation and device tests remain pending.


## Torrent resume-data checkpoint observability (2026-11-24)

- Resume-data alert handling now checks that the torrent is still registered before writing a checkpoint, reports empty libtorrent payloads and failed atomic writes, and always releases the shutdown checkpoint latch in a `finally` block.
- A failed checkpoint is no longer silently treated as successful; the log makes clear that the next startup must recheck payload files. This does not claim resume data was saved when storage failed.
- Commit: `1ea16b25e8fc33ddbefc67c44498bfdd0cd73fff`.
- Validation: source-level review only; Kotlin compilation, injected storage failures, libtorrent alert integration and interrupted-shutdown device tests remain pending.


## BitTorrent fast-resume identity validation (2026-11-24)

- On startup, decoded libtorrent fast-resume data is now checked against the task registry's expected info hash before it can be asynchronously re-added to the session.
- A mismatched/corrupt resume record is rejected and removed; the existing recovery path then re-adds the original magnet or validated app-private descriptor so libtorrent can recheck the payload instead of restoring a different swarm under the task's identity.
- Commits: `146de47f306c4d8e4aeac23ffdd856f790aa5fbd` (identity check), `17e6a689e265dfbe33f27e7707d66423198e5ea2` (libtorrent Java accessor correction).
- Validation: API signature checked against the repository's pinned `org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39` source (`AddTorrentParams.getInfoHashes().getBest()`); source-level review only. Kotlin compilation, crafted mismatched-resume tests, libtorrent integration and device recovery tests remain pending.


## Torrent alert-thread command serialization (2026-11-24)

- The libtorrent alert listener previously changed native session/handle state directly on libtorrent's alert thread when a torrent was added, including removing late-added torrents and applying pause/resume flags. This bypassed the engine's single-thread command serialization and could race user Pause/Remove or session shutdown.
- ADD_TORRENT handling now captures the alert handle and enqueues identity validation, stale-handle removal, handle registration, AUTO_MANAGED clearing, pause/resume application and snapshot refresh on the engine command executor. TORRENT_FINISHED snapshot refresh is also serialized through that executor.
- Resume-data alert persistence remains on the alert thread intentionally: shutdown waits for those callbacks while the command executor is synchronously awaiting the checkpoint latch, so queueing checkpoint writes there would deadlock until timeout.
- Commit: 57366036cfde5c8a6d5ee08ab31e3ec29f066441.
- Validation: source-level control-flow review only; no Kotlin compilation, alert-thread integration test, libtorrent runtime test or device transfer test has run.


## BitTorrent v2 identity preservation (2026-11-24)

- Corrected BEP 52 magnet parsing to retain the full 32-byte SHA-256 digest rather than truncating it to 20 bytes.
- The torrent task registry and app-private descriptor ownership checks now accept canonical 40-character v1/hybrid identities and 64-character v2 identities. This prevents valid v2-only descriptor tasks from being rejected during restoration and descriptor cleanup.
- Commit: f13dc90e376c444b9483c488082e18d354cd516b.
- Validation: static source assertions only; v2 magnet fixtures, libtorrent metadata alerts, Kotlin compilation and real transfers remain untested.


## Torrent-handle v2 identity alignment (2026-11-24)

- The pinned libtorrent4j 2.1.0-39 API confirms `TorrentHandle.infoHash()` returns the legacy SHA-1 accessor, while `TorrentInfo.infoHashes().getBest()` exposes the full v1/v2 identity.
- ADD_TORRENT and resume-data alert identity resolution now prefers the full metadata identity and falls back to the legacy handle accessor only while metadata is unavailable.
- Commit: 91d7ff4271ec4fab9390cb4c7ad5854f855702f9.
- Validation: pinned Java API source inspected and source-level checks only; pure-v2 alert timing, runtime metadata availability, Kotlin compilation and device transfers remain untested.


## V2-only magnet metadata timing (2026-11-24)

- Found a follow-on edge case in the v2 identity work: libtorrent's ADD_TORRENT alert can arrive before magnet metadata. At that point the handle's legacy SHA-1 accessor cannot identify a v2-only task; treating the mismatch as stale would remove a valid transfer.
- Added the pinned libtorrent4j METADATA_RECEIVED alert and defer unmatched metadata-less handles. Once metadata arrives, Mobster resolves the full v2 identity and registers the handle, or removes it if its durable task was actually removed.
- Commit: 3a8afab9140ccfd63c34fd6ac647ce731ce8463a.
- Validation: exact AlertType and MetadataReceivedAlert API verified against pinned libtorrent4j 2.1.0-39; no Kotlin compile or live v2 magnet transfer test has run.


## Download worker cancellation checkpoint signal (2026-11-24)

- When Android/WorkManager cancels a running CoroutineWorker for lifecycle or execution-window reasons, the Kotlin coroutine now writes the non-destructive `pause` control marker before rethrowing cancellation.
- The Python yt-dlp and segmented-download progress hooks already recognise this marker and preserve resumable fragments/range manifests. The worker deliberately does not write `cancel`, which would mean user-requested deletion.
- Request headers and task metadata remain available for a later retry/requeue.
- Commit: 82ce0c0143003ec958289ddd03bb7e7b5f0fa828.
- Validation: Python control-marker paths inspected; no forced WorkManager cancellation integration test or Android build has run.


## Post-like notification actor identity fix (2026-11-24)

- Fixed a production-path runtime error in `setPostLike`: the transaction fetched the viewer's public profile as its sixth read but destructured only five values. A first like on another user's post therefore reached notification creation with an undefined `actorProfile` and failed before the transaction could commit.
- The viewer profile is now included in the destructuring, and the regression test verifies the generated notification carries the acting user's UID, username and display name.
- Commits: `099971538aa816871059e2bb2be921942494e5bb` (backend fix), `5ed759fba981e14dbb9cbb960d98a8faee22fc94` (regression test).
- Validation: source-level control-flow review only. The Node test has been authored but not executed; no deployment or live like/notification test has run.

- Follow-up source hygiene: removed an unused `actorProfile` binding from `readPostAccess`; that lookup fetched only five snapshots, so the sixth destructured value was always undefined and served no purpose. Commit: `98c7d9518707f3a8b366e301ce4c34bf68f79ca9`.


## Profile-picture filename extension validation (2026-11-24)

- Fixed both profile-picture filename checks in `functions/identity.js`. The extension regex had an over-escaped dot, so ordinary uploaded filenames such as `1234567890abcdef.webp` and prior `.jpg` objects did not match the intended extension pattern. This blocked valid profile-picture uploads and prevented cleanup of superseded images.
- Existing identity tests already cover a valid WebP upload and replacement of an old JPEG; they now exercise the corrected regex. No new test file was needed.
- Commit: `c3e78b8cdb6ef9b271b3d3cbcc808cd4ab7b86c2`.
- Validation: exact source-character inspection and regex behavior checked independently. The Node test suite has not been executed; no Storage integration or device profile-picture flow has been tested.


## Download worker undefined subtitle-result reference (2026-11-24)

- A source audit found that `DownloadWorker.doWork()` referenced `subtitleUris` when building the successful WorkManager result, but no declaration or assignment existed anywhere in the class. This is an unresolved Kotlin symbol and prevents Android compilation.
- Removed the stale result-field write. This matches the locked policy: subtitles are not downloaded automatically, and no subtitle URI collection is currently produced by the worker.
- Commit: `5dc7932237e5e39768b516d9ac21d73adfabc611`.
- Validation: whole-file source scan confirms the dangling identifier is gone. No Kotlin compilation or device download test has been run.


## Push payload freshness after actor account deletion (2026-11-24)

- The Firestore push trigger was using its creation-time event snapshot for notification copy even after the current notification document had been anonymized by account deletion. A delayed/retried trigger could therefore send the deleted actor's old display name or username to another user's device after the inbox record had been scrubbed.
- Push delivery now returns the current notification data from the transaction that claims the delivery and builds copy/data fields from that current document. A stale event snapshot is no longer used as the payload source.
- Commits: `bac5c605ba55b3f75d9d76ce1cc6da3918a5bfda` (fix), `21fd3850724f5b2b53678bd1086b0699f462fb49` (regression test).
- Validation: source review only. The Node test has been authored but not executed; FCM integration and deletion/push race testing remain unrun.


- Follow-up privacy hardening: the delivery-claim transaction now also reads the actor's account-deletion job. If the actor's deletion lease is active, push copy is built with actor identifiers and preview removed, even before the asynchronous account cleanup reaches inbox anonymization. This closes the window where a delayed push could expose actor identity while deletion was still running.
- Commits: `996453faf871165570cb6b474d9380e0296f3533` (fix), `76d4349c7b0eeec450da0a8aef30c1cc99a16bc4` (regression test).
- Validation: source review only; the new Node test and FCM/deletion concurrency test have not been executed.


## Six-branch reconciliation and Home aspect-ratio implementation (2026-11-24)

- Reconciled all six branch heads and recursive path inventories. The refreshed snapshot is recorded in `docs/REPOSITORY_RECONCILIATION_AUDIT.md`; it includes exact heads, tree counts, compare commit counts, changed paths, unique paths, compare links and selective-port decisions.
- The active branch contained 163 tracked files and 26 docs at head `6c48410a3b70b673a44a7a077698ce93ba24d087`. Historical-only commit counts versus active: playback/Shorts 78, main 1, browser/search 8, recovery 29 (the first 29 of the playback/Shorts history), research 6. No branches were merged, deleted, reset or force-updated.
- Selectively ported the main branch's deployment-source selection and exact SHA recording into the guarded manual workflow. The free-form source ref is not interpolated into shell text. Commit: `6c48410a3b70b673a44a7a077698ce93ba24d087`. No deployment was run.
- Home feed aspect-ratio slice: Python discovery results now expose provider dimensions, including Wikimedia Commons and PeerTube where supplied. Android discovery result handoff and account-scoped Home cache retain width/height. Player and thumbnail containers use a validated source ratio (0.45:1–2.4:1) with 16:9 fallback; thumbnail rendering uses fit to avoid forced cropping. Commit: `32a1a97782a76163c57472dee0ab7fb2d053f5c9`.
- Documentation updated: `MOBSTER_HOME_VIDEO_FEED_UX_PROPOSAL.md` records the ratio behavior and pending validation; `MOBSTER_FIREBASE_DEPLOYMENT.md` now documents source-ref/SHA verification; this tracker and the reconciliation audit record the branch inventory and evidence.
- PR #4 snapshot at the time of the reconciliation refresh: open, draft, base `main`, head `6c48410a3b70b673a44a7a077698ce93ba24d087`, 3,013 commits, 144 changed files, +49,454/−713 lines, not mergeable. Keep it draft.
- Validation boundary: static source inspection only. No tests, builds, emulator checks, APK build, device validation, billing enablement or deployment were performed. This implementation is not yet at the final staged validation gate.

### Next implementation priorities

1. Continue the high-risk same-path review of the playback/Shorts/download historical diffs; only port fixes that are still missing and compatible with current Mobster contracts.
2. Finish the approved Android Home/search/Shorts/Live/Pulse, authentication/profile/social, notification and download acceptance surfaces without replacing current downloader/player behavior.
3. Close Pulse provider-verification, privacy, expiry and aggregation-scale gaps; do not claim sharding until it exists.
4. Complete the remaining cross-platform and staff-panel API/client scope in the approved roadmap.
5. Once implementation is genuinely ready, run staged automated validation, Android build and physical-device acceptance, record exact evidence, then notify the user. Do not deploy production resources without explicit owner approval.



## Home aspect-ratio regression coverage added (2026-11-24)

- Added `DiscoveryFanoutTests.test_home_search_preserves_source_video_dimensions` in `tests/test_feed_engine.py`. It feeds a synthetic 1080×1920 provider result through `search_videos` and asserts both dimensions survive in the public discovery payload.
- Commits: `907f514f78dc0a227f82e6cc42952055275d1897` (test added), `be4ea3692f4503e97402dcf26eef97f511b94f61` (corrected the Python context-manager continuation in the test).
- The regression test has **not been run**. It is added coverage, not a passing test result. Android compilation and physical-device aspect-ratio/playback verification also remain pending.
- Active branch head at this checkpoint: `be4ea3692f4503e97402dcf26eef97f511b94f61`.



## Home player title overlay slice (2026-11-25)

- Source review found that the Home thumbnail showed the title, but the title was absent from the active player overlay. Viewers could reveal controls without seeing the title of the currently playing item.
- The active Home player overlay now places the video title at the leading edge, capped at two lines, with like (non-live only), download, overflow and close controls alongside it. Share remains available in overflow, so the action was relocated rather than removed.
- The existing item-keyed overlay visibility state and three-second idle hide/reveal behavior are reused. No additional player, service, timer owner or playback handoff was introduced.
- Code commit: `f1d67eec9aef16bfd6c8e0d7931cb78080992f69`.
- Home UX documentation alignment: `b990cbcd743db3b8b5c182b1b778b25b7832ab04`.
- Status: source diff inspected and documentation reconciled. Automated tests, Android compilation, emulator checks and physical-device verification have not been run; the review-build gate remains closed.
- Branch inventory immediately before this tracker update: head `b990cbcd743db3b8b5c182b1b778b25b7832ab04`, 163 tracked files and 26 files under `docs/`. The tracker write itself advances the branch head.


## Reconciliation evidence refresh (2026-11-25)

- Refreshed the six live branch refs, recursive tree inventories, merge-base comparison counts, and exact historical-only/active-only path sets. The audit records all six heads and the selective-port decisions.
- Reconciliation audit commit: `f6dcbf626d1377849a344cfd2cec77cf091dfd87`.
- Confirmed PR #4 remains open/draft against `main`, points at the active branch, and is not mergeable.
- No historical branch was modified; no tests, builds, device checks, billing enablement or deployment were performed.

## Account authentication and cloud-interaction completion follow-ups (2026-11-26)

- Account-owned save/like/dislike/satisfaction, watch history, creator follows, search history, and bounded feed/search/playback learning events use UID-scoped Firestore collections. The Android in-memory maps are reactive UI caches; anonymous learning events remain session-memory-only. Device preferences and bounded ranker/model caches remain local by design.
- Background download suggestions read the signed-in account's Firestore engagement stream directly, including in a fresh WorkManager process.
- Search history supports per-term removal and clear-all; watch history removal/clear also removes the associated watch-learning events. Failed multi-batch cleanup restores the affected in-memory learning events.
- Authentication includes phone OTP, username/password linked to the canonical Firebase UID, Google sign-in/linking, phone-based password recovery, SMS MFA enrollment/challenge/resend, and account-deletion reauthentication with MFA challenge handling. Pending gated save/like/dislike/feedback actions resume after authentication and are recorded in the cloud learning stream.
- Signed-in Me navigation opens the dedicated own-profile screen with profile picture, bio, post/follower/following counts, paginated posts and edit-profile access.
- Security hardening: account-deletion reauthentication and MFA continuation are bound to the UID that initiated deletion, preventing an account switch during the challenge from redirecting the destructive action.
- MFA eligibility is gated to Firebase users with a verified non-alias contact email. The synthetic username/password alias is not deliverable and cannot satisfy Firebase's MFA prerequisite; a first-class verified contact-email path remains outstanding before SMS MFA can be offered to every account.
- Firebase Console configuration, deployment of the updated Functions and Firestore rules, Android compilation, automated test execution, Firebase emulator checks, real SMS/MFA delivery, provider collision recovery, account-switch testing and physical-device UX remain outstanding. No tests/builds/deployments are claimed as completed.

## Source reconciliation follow-up — 2026-11-27

This follow-up corrects implementation statuses that became stale after the 2026-11-27 checkpoint above. It is based on source inspection on the integration branch forked from the current `feature/mobster-discovery-feed` head. It does not represent a build or runtime test.

### Confirmed present in current source (still unverified at runtime)

- **Privacy-preserving provider discovery lanes:** `feed_bridge.py` derives provider search lanes only from whitelisted coarse `topic_affinity` categories, blends editorial fallback lanes, and keeps watch titles, search phrases and creator identities out of provider query strings. `PrivacyPreservingDiscoveryLaneTests` covers topic whitelisting, private-history exclusion, Shorts suffixes and cold-start fallbacks.
- **Complete playlist as one MP4:** the current Android path is wired through `SearchActivity` quality selection, the in-app browser's playlist handoff, and MainActivity's external shared-link routing. `KEY_PLAYLIST_MODE` is persisted by `DownloadTaskManager`; `DownloadWorker` invokes `ytdlp_bridge.download_playlist`, validates item count/order and the 1,000-item ceiling, normalizes each item and concatenates the ordered parts before publishing one MP4. The Python suite contains pause/resume, direct-media-without-height, incomplete-playlist rejection and manifest token-redaction tests. This supersedes the earlier statement that the Android worker/UI entry points were still pending.
- **Downloads filters:** `VidzapScreens.kt` currently renders All / Downloading / Completed filters and applies the corresponding job lists. This supersedes the earlier stale-tab mismatch note.
- **External sharing:** MainActivity extracts supported shared URLs from Android SEND / SEND_MULTIPLE / PROCESS_TEXT / VIEW payloads and routes the URL into SearchActivity. This is source evidence only; actual app chooser/share behavior remains unverified.
- **Download workspace fallback:** SearchActivity's single-video, selected-playlist and combined-playlist queue paths now use app-internal `filesDir` when Android's app-specific external Downloads directory is unavailable. This matches the worker's allowed storage roots and avoids creating a relative job path that the worker would reject. Compilation/device verification remains pending.

### Branch disposition update

- `feature/mobster-discovery-feed` remains the canonical implementation source. A separate working branch, `integration/mobster-nov27`, was created from it to keep subsequent reconciliation changes isolated.
- The recovery branch's privacy-preserving topic-lane change is now present in the canonical source. Its remaining changed Kotlin files overlap newer active Home, Shorts and player implementations; do not merge or cherry-pick those files wholesale. Any candidate must be compared against current source and proven to add a still-missing behavior.
- The playlist branch remains a historical source of the approved feature, but its whole branch must not be merged. The relevant Python and Android integration is now present in the canonical source.
- No source changes were made to the original feature branch. No branches were reset, force-updated or merged.

### Verification boundary

- Python test cases are present in source but have **not been executed** in this session.
- Node/Functions tests, Android compilation, manifest/package/signature checks, emulator/device tests and the final OpenCode APK build remain outstanding.
- Do not treat the source-level confirmations above as acceptance passes. Preserve the existing build gate and OpenCode-only final APK policy.

## Playback branch and CI follow-up — 2026-11-27

### Older playback/Shorts branch review

Compared the current canonical ShortsFeedScreen.kt and VideoPlayerActivity.kt with fix/playback-shorts-stability. The older branch's 18-second Shorts timeout and previous player implementation do not form a safe drop-in patch: the current branch has since changed the feed request lifecycle, cache/preferences, engagement sync, ranking inputs, video model, playback callbacks and progress reporting. The current player also already contains the WebView transparent-background handling that appears as a fix in the older branch. No older Kotlin playback or Shorts files were cherry-picked. A timeout should be designed against the current coroutine/Chaquopy call boundary rather than copied over the newer flow.

### Integration CI attempt

- Added integration/mobster-nov27 to the push triggers for Android validation and Functions CI so the working branch can be checked without pushing to the canonical feature branch or building an APK.
- GitHub created both workflow runs for commit 946be86904993c855f9454d13ebdefbdbd033de2, but both jobs completed as failures within roughly 2–3 seconds. The Jobs API reports empty step arrays and no runner name; the connector could not retrieve job logs. This looks like a runner/job-start failure, but the available evidence is insufficient to identify the root cause. It is not evidence of a source compilation or test failure.
- The next source commit aligned the three download-root/job-directory declarations. It does not alter download behavior.
- No Android compilation, Python unit tests, Node tests, emulator/device tests, or APK build has been verified in this session. The APK remains an OpenCode-only deliverable.

## Integration branch UI restoration — 2026-11-27

Work continues on `integration/mobster-nov27`, based on the current `feature/mobster-discovery-feed` branch. The approved mockup is being restored through small presentation-only changes; the stale recovery branch is not being merged or copied wholesale.

- Home category chips now match the approved set: For You, Trending, Music and Live. Existing feed discovery, pagination and personalized ranking remain in place.
- Home video cards and playlist cards now use inset horizontal spacing and rounded content surfaces rather than edge-to-edge rectangular surfaces.
- Home header actions now expose Notifications and Search. Notifications routes to the existing inbox destination. Theme selection remains available in Settings.
- Search empty-state Popular Topics now match the mockup: Gaming, Music, Movies, Travel, Tech and Sports, arranged in two rows. Search remains blank on entry and the All / Videos / Music / Shorts / Live result filters remain intact.
- Me now has direct Activity and Library entry points; the existing own-profile and saved/liked library screens remain the destinations.
- The current theme palette and flat five-destination bottom navigation already match the visual contract. The old UI recovery branch is substantially behind current feed code and contains stale Home/Shorts logic; only safe visual details are being ported.
- Source inspection only. GitHub Actions jobs for this branch continue to fail before exposing any steps; the latest job has no step data and its log endpoint returns 404. This does not establish whether the Android source compiles. No tests, Android build, emulator/device validation or APK build is claimed.

### Remaining before merge

- Finish a screen-by-screen comparison of Player, Shorts, Live/Pulse, Downloads, Me/Profile, Create Post/Community, Notifications and Settings against the approved mockup and visual contract.
- Review both light and dark states, small screens, large text, navigation/back behavior and accessibility.
- Obtain a usable Android validation run and resolve any source failures it reports. Device playback and download behavior still require real-device verification.
- Recheck the complete integration diff against the latest canonical head. Merge only after these gates are satisfied; do not merge the stale recovery branch or claim unverified behavior as complete.

## Latest screen audit — 2026-11-27

- Me now exposes Activity and Library entry points. Settings is reachable from Me and returns to Me through both the screen's Back control and Android Back. Account/privacy controls remain in their existing nested surface.
- The native player details area now exposes Like, Dislike, Save and Share using the existing FeedEngagement state/actions. Like and Dislike are hidden for verified Mobster live sessions so Pulse remains the only native live reaction surface.
- The earlier mockup review identified missing player creator actions and Up Next/autoplay. Those gaps were subsequently closed by the creator identity and bounded queue commits listed in the 2026-11-29 correction below. Generic video comments remain unavailable because no provider-authorized comments data source has been approved or implemented.
- Create Post and the following Community Feed are implemented in the account/social section and now also have a direct Me → Community & posts entry point. They are not a separate bottom-navigation destination. Live playback/Pulse exists; a separate native live-chat surface is not present. Account & privacy remains separate from app Settings because the controls belong to different permission/data domains.
- These are explicit remaining UI/product integration items. Do not invent comments, viewers, chat messages, creator counts or live status to make the mockup look populated.

Current integration comparison: 25 commits ahead of `feature/mobster-discovery-feed`, 0 behind. Latest Android Actions run (`46044782062`) failed with no job step data; its job logs are unavailable (404). This remains a validation blocker, not a source-level pass or compile diagnostic.

### Screen-by-screen review update — 2026-11-27

Additional presentation work:
- Shorts now exposes Share directly in its vertical action rail; the existing event tracking and Android share sheet are retained. The duplicate Share item was removed from the overflow menu.
- Home's selected category label now matches the mockup's exact capitalization: For You.
- Player details now expose Like, Dislike, Save and Share using existing engagement storage/cloud synchronization. Live streams keep Like/Dislike hidden; Pulse remains the live audience-interaction surface.
- Me already contains working text-post publishing, audio-post upload, voice recording/publishing, own-profile activity, community post display and post comments. The new Activity and Library entry points surface existing destinations rather than creating duplicate systems.
- Downloads already has All / Downloading / Completed filters.
- Notifications already has an inbox and notification detail routing. Live interaction is implemented as the Pulse overlay on eligible live streams, not a separate Live tab screen.

Known mockup gaps that are intentionally not fabricated:
- The current full Player screen exposes Up Next only when an already-loaded Home/Search queue is supplied; it does not run a new provider search. Autoplay is explicit and off by default. Generic video comments remain unavailable; existing comments are tied to Mobster community posts and are not a substitute for a provider-authorized video-comments source.
- Settings currently has functional General, Downloads and Automatic Detection groups. The mockup's broader Privacy, Playback, Notifications, Accessibility and Help groupings are not all backed by separate settings controls; do not add inert rows merely to imitate the screenshot.
- Shorts has Like, Share, Download, Save/Dislike/Feedback in More actions, and creator follow/subscribe controls. It does not have a Shorts comments system in the current feature contract.

Validation status remains blocked: the latest Android Actions run (`46045268741`, commit `6829b26`) failed before exposing any job steps; its job record has no step data and the log endpoint returns 404. This still does not establish a Kotlin compilation result. No tests, emulator/device validation or APK build are claimed.

### Settings and Me navigation follow-up — 2026-11-27

- Removed the nonfunctional Language row instead of presenting a setting that does not work.
- Split notification controls into a Notifications group: smart download suggestions retain their existing permission-aware behavior, and App notifications opens Android's app-notification settings.
- Added a Playback group with a Media session access entry that opens Android's notification-listener settings and refreshes its enabled state on return. This exposes the existing media-session capture permission rather than creating a duplicate permission flow.
- Connected the existing About Mobster screen from Me and added a Back to Me route; Android back navigation also returns to Me from About and Settings.
- These are source-level navigation and settings changes. Compilation and device behavior remain unverified because GitHub Actions jobs continue to terminate without runner/step/log information.

### Latest integration checkpoint — 2026-11-27

- Integration branch head at this checkpoint: `c001885c05860af97bde3cf00470e206d571d476`; canonical base head: `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00`.
- Compare result: 45 commits ahead, 0 behind; 12 changed paths. The 43 commits are the isolated working branch's accumulated source/documentation edits, not 43 unrelated feature merges.
- Static source audit confirms the approved Home category set, inset Home cards, Search empty state/topics/result filters, Shorts Share rail, Player Like/Dislike/Save/Share with live reaction guard, Me Activity/Library/About and Community & posts entry points, Notifications/Playback/Downloads/Automatic Detection settings groups, About back route, and download storage fallback.
- Latest Android Actions run `46047565088` for the current integration head failed in approximately three seconds. The Jobs API exposes no runner name, no steps and no log URL; the log endpoint returns BlobNotFound. This is a validation blocker with no source-level diagnostic. Repeated pushes and one job rerun have shown the same pattern.
- Android pull-request validation now also targets `feature/mobster-discovery-feed`, so a future PR into the canonical branch will trigger the Android workflow.
- Remaining product gap that must not be faked: generic video comments. Bounded Up Next/autoplay and creator Follow/Subscribe are implemented for supported player launch sources. A separate native live-chat surface remains intentionally excluded because Pulse is the sole native Mobster live-audience expression system. Existing post comments and Pulse reactions are not substitutes for generic video comments.
- Still required before merge: successful Kotlin/backend/Python validation, screenshot and interaction review in both themes and responsive sizes, and physical-device regression of playback, Shorts, downloads, live/Pulse, account and navigation. No APK has been built; final APK creation remains OpenCode-only.

## Active-branch implementation checkpoint — 2026-11-28

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source/documentation checkpoint before this tracker update:** `f7569d02abc8d52d668c786e9502aa02756a585f`  
**Reconciliation audit:** `docs/REPOSITORY_RECONCILIATION_AUDIT.md` at `f7569d02abc8d52d668c786e9502aa02756a585f`.

### Implemented and committed on the active branch

**Mobster branding and UI cleanup**
- `f8929901162038ea0e5169db9f3d803fcfc6f1ba` — About Mobster now describes the relationship-first platform rather than presenting the app as only a video downloader; installed version is read from PackageManager instead of a stale hard-coded string.
- `5eb887fd766d15b24b69aa23700d60ff79aa5479` — MediaStore fallback folders and merged-file suffix use Mobster naming.
- `6ef331e94fd8ad00a0176ff21e913f748f29cdd1` and `48a1177e1dc7fc1737a4eb702ef40bf4181d190c` — theme/surface documentation now matches the actual sans-serif and solid-surface implementation.
- `db7b6da4e7951ee971ca2f4bd427a1149a76023e`, `e4c9cf33b2bee348e7f9422a8d9d7212e9b8e74d`, `ebd04127ca95d9f9ba0514c10646a1d9c8d15f98` — added `ic_mobster.xml`, updated the Android manifest and removed `ic_vidzap.xml`.
- `4723c9fc564f9f8bcf8cdf18a851053d614abd0b` — README now documents both separate-file playlist downloads and the ordered single-MP4 option, including its 1,000-item cap and fail-closed behavior.

**Player creator identity and social actions**
- `95eb9dc88b7bbf670aecefc688d89ab8419624f3` — native player details now expose Follow for supported non-YouTube creators and Subscribe for YouTube channels, using the existing Mobster account follow state and official YouTube subscription client.
- `612d9e22ee3b244a92b729ee92c6343ee9c53ac8` — Home passes provider channel ID/URL into the player.
- `88df482b316c53a044dd4d03b7fb8432d3ee4a66` — Search passes provider channel ID/URL into the player.
- `54cfa1fd4114fe1a7cf08d1fe56eafc61e43d046` — Shorts passes provider channel ID/URL into the player.
- The new player control uses existing auth/account state and does not add a new backend endpoint or persist access tokens. Older Watch History/Library entries without channel identity continue to open normally; the creator action is omitted when the launch source has no usable identity.

### Repository reconciliation status

The current live repository has 10 branches: the original six-branch baseline plus `feature/mobster-account-auth-cloud-data`, `feature/playlist-single-video-download`, `integration/mobster-nov27` and `recovery/mobster-ui-mockup`. All 10 refs, recursive trees and compare results are recorded in the reconciliation audit at the SHA above.

Key corrections to earlier tracker statements:
- The single-file playlist feature is **already present** in the active source. `SearchBrowserActivities.kt` exposes selected-item and single-MP4 modes; `DownloadTaskManager.kt` persists mode; `DownloadWorker.kt` validates complete output and only publishes after successful assembly; `ytdlp_bridge.py` enforces the 1,000-item limit and maintains a resumable manifest. Python tests cover resume, direct-media entries and incomplete-playlist rejection. The tests have not been executed in this run.
- `integration/mobster-nov27` had an identical tree to active head `2b014703a419dbb2c1aff616de79c1afd65c0aed` before this source slice. It is not a missing code branch to merge.
- The account/cloud branch has no unique runtime module missing from active. Auth, account, API, social, notifications, Pulse and Firestore security foundations are already present.
- The UI-recovery branch is stale; the active branch retains newer feed/player code and the privacy-preserving discovery-lane logic. Tests assert that private watch titles, search phrases and creator identities are not sent in provider search lanes.
- The playback/Shorts branch's device-local `CreatorSubscriptions.kt` and duplicate `ShortsPlayerActivity.kt` are not copied. The recovery playlist branch is a strict 29-commit prefix of that playback branch.
- The old VidZap launcher asset is replaced. The `vidzap_settings` preference namespace and legacy job-directory recognition remain for backward compatibility. `VidzapTheme`, `VidzapApplication` and `VidzapScreens.kt` are internal source identifiers, not visible old-brand screens.

### Current screen/product status

Source inspection confirms the active app routes the Mobster experience through Home discovery/feed, blank Search and result filters, Shorts, eligible Live/Pulse, player, downloads, Me/Activity/Library, Community & posts, Notifications, Settings and About. Authentication, profiles/social and the backend API modules remain integrated in the active source.

The player Follow/Subscribe gap is closed for supported Home, Search and Shorts launch sources. Bounded Up Next/autoplay is also implemented for Home/Search: queue items come only from already-loaded results, are capped at 20 and validated before launch, and Live/Shorts items are excluded. Autoplay is persistent, opt-in and off by default, with end callbacks wired for the YouTube iframe and Media3 player. This is not a global queue for every launch source. The remaining unimplemented player surface is **generic video comments**; no provider-authorized video-comments source/data contract exists. Do not add fake comments or infer/scrape provider comments. A separate native live-chat/reaction system is intentionally excluded: Pulse remains the sole native Mobster live-audience expression system. Do not add chat, generic reaction rails, likes/dislikes or applause alongside Pulse.

The backend remains modular at the API/domain-service level, with Firebase Functions/Firestore as the current deployment adapter. Do not claim that a fully interchangeable non-Firebase storage adapter is already proven. Pulse is still an initial functional aggregate implementation with a documented shared-document write hotspot; its sharded/coalesced privacy-filtered materialization and large-audience load validation remain production blockers. Non-YouTube live providers fail closed until official verifier adapters exist.

### Validation evidence — not acceptance passes

- Latest Android Actions run: `46135260478`, head `f7569d02abc8d52d668c786e9502aa02756a585f`. Job `140949017953` completed as failure with an empty runner name and **zero steps**. No Android/Node/Python command ran.
- The documentation-only tracker checkpoint `c1ead05de5e465f41bf06e36010f48d4cec296fb` triggered run `46135335647`; job `140949262559` also failed before runner allocation with an empty runner name and **zero steps**. This adds no source-validation evidence.
- Latest available Functions CI run: `46048552021`, source head `2b014703a419dbb2c1aff616de79c1afd65c0aed`. Job `140673825826` completed as failure with an empty runner name and **zero steps**.
- Combined status for the active source checkpoint returned no status entries. These failures are runner/job-start evidence, not source diagnostics and not test passes.
- The Android workflow is configured for Node 22 lint/tests, Java 17, Python 3.11, Gradle 9.7.1 Kotlin compilation, Python unit tests and extension syntax checks. Project configuration pins AGP 9.4.0, Kotlin Compose 2.4.10, Chaquopy 17.2.0, Python 3.11 and compileSdk 37. The Termux build script requires Python 3.11, Android SDK Platform 37 and native AAPT2. There is no Gradle wrapper; CI provisions Gradle and the local script uses system Gradle.
- No Functions tests, Python unit tests, Kotlin compilation, APK build, emulator/device test, install or playback/download regression has been executed or verified in this run. The final review APK remains OpenCode-only; this automation has no OpenCode Android GUI or connected device/ADB session.
- No production deployment, Firebase secret provisioning, billing enablement or release build was performed.

**Completion state: incomplete.** Branch reconciliation is documented and the source slice is committed, but review-build acceptance is not met. The next gates are a working validation runner, successful automated suites and Kotlin compilation, resolution of the generic video-comments source/contract (or an explicit decision to omit it), OpenCode fresh APK build, and real-device regression of authentication, Home/Search, Shorts, Live/Pulse, playback, downloads, profile/social and notifications. Do not send a completion notification until those gates are genuinely verified.

## Current checkpoint — 2026-11-28 (nested navigation and live-ref refresh)

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source commit:** `96166be3edd020056a655f20b9fe1b3dd97ff390`  
**Reconciliation audit commit:** `7a681ca6e250e46597bd27c10edf4f6a5501e8fb`  
**Source head immediately before this tracker update:** `7a681ca6e250e46597bd27c10edf4f6a5501e8fb`

### Implemented in this slice

- `96166be3edd020056a655f20b9fe1b3dd97ff390` updates `MainActivity.kt` so Watch History and Downloads retain the correct Home or Me selection in the persistent five-destination Mobster navigation. The return origin is used only for selected-state presentation; existing route and Back behavior remain unchanged.
- No downloader, player, playback resolver, backend, authentication or social behavior was changed.
- No fake player comments or native live chat was introduced. Real Up Next/autoplay is implemented only for loaded Home/Search queues; no queue or autoplay control is shown when no queue is supplied.

### Branch reconciliation refresh

- The live branch inventory contains **10 branches**, not six: the original six-branch baseline plus account/cloud, single-file-playlist, integration and UI-recovery branches.
- All 10 current refs, merge bases, commit divergence and compare path counts are recorded in `docs/REPOSITORY_RECONCILIATION_AUDIT.md` at `7a681ca6e250e46597bd27c10edf4f6a5501e8fb`.
- The account/cloud branch adds no missing runtime module; active API, rules, identity, social, notifications and global-discovery source remain authoritative.
- The playlist branch's one-MP4 mode is already represented in active Search/browser entry points, task metadata, worker, Python bridge and offline tests. No older branch copy or Linux build script was imported.
- The playback/Shorts branch's device-local follow store and duplicate Shorts Activity remain excluded; the active server-authoritative social graph and current player lifecycle are retained.
- The integration branch's sampled Home/Shorts/player/About differences are superseded by active source. Its Me screen is byte-identical to active at the sampled ref.
- Main's guarded deployment workflow remains a historical comparison only; no workflow was dispatched and no deployment was performed. Browser/search is superseded by discovery-first Home and dedicated Search. Research/analysis files remain isolated from runtime code.
- No branch was merged, deleted, reset, force-updated or rewritten. Only the active branch received this source/documentation slice.

### Validation evidence and blockers

- Combined commit status for `96166be3edd020056a655f20b9fe1b3dd97ff390`: empty status list.
- Pull-request workflow lookup for that commit: no workflow runs returned.
- No Node, Python, Firestore emulator, Kotlin/Gradle, APK, emulator or physical-device test was run. The available GitHub tool surface has no workflow-dispatch action; this runtime has no local checkout, OpenCode Android GUI, ADB session or attached device.
- Previous Android/Functions workflow failures had no runner allocation or executable steps. They are not test passes and do not identify a source error.
- The final review APK remains **OpenCode-only**. The user must build the fresh APK through the OpenCode Android GUI after branch reconciliation; this automation must not claim or substitute a different build environment.
- No production deployment, Firebase secret provisioning, billing enablement or release build was performed.

**Completion state: incomplete.** Source navigation correction and live branch/documentation refresh are committed, but the automated validation and review-build acceptance gates remain open. The active branch is not declared buildable or device-verified.

## Home top-level navigation implementation — 2026-11-28

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source head before the documentation updates:** `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1`  
**Reconciliation audit commit:** `7aef4c64c874599d3fc49ca6c965574f6221c9bd`  
**Source/documentation head immediately before this tracker update:** `7aef4c64c874599d3fc49ca6c965574f6221c9bd`

### Implemented

- `6620968ecbe3c5f85a4667f0b35bb377a4414b39` — add the mockup's Home-level Watch / Discover / Connect row while retaining the existing category chips below it.
- `25f716d5bbb7a41f5c34a05acad136a80004ea1b` — wire the new Connect callback through `HomeDashboard`.
- `dc334cc6f4a8800bbfd81bb0d018ed4cacd14bf1` — allow the existing Me/community surface to open directly in Community & posts and return to its caller without changing the normal Me route.
- `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1` — connect Discover to the existing blank Search activity and Connect to the existing social/community surface. The Connect route returns to Home and keeps Home selected in bottom navigation.
- Watch remains the current Home feed; For You / Trending / Music / Live filters and all discovery loading/pagination remain in place.
- The new tabs are entry points into existing Search and social systems. No new social graph, API endpoint, storage model or account credential path was introduced.
- No playback, downloader, WorkManager, extraction, resolver or backend behavior was changed.

### Source inspection

Static presence checks passed for:
- Watch / Discover / Connect labels and the existing Search callback.
- Community callback from the Home feed through HomeDashboard.
- MeScreen's initial Community state and dedicated exit callback.
- MainActivity's Connect route and Home-selected bottom navigation.

These are source-presence checks only. They do not prove Kotlin compilation, rendering, touch behavior, Back handling or account/session behavior on device.

### Reconciliation and validation refresh

- The live repository still contains 10 branches. The active branch remains the canonical implementation; exact current heads, merge bases, unique commit counts and compare path counts are in `docs/REPOSITORY_RECONCILIATION_AUDIT.md` at `7aef4c64c874599d3fc49ca6c965574f6221c9bd`.
- No whole-branch merge or destructive Git operation was performed. Historical branch-only code remains excluded where it duplicates or regresses the active account/social, playback, Shorts, Home or branding implementation.
- Combined commit status for `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1` is empty, and the available pull-request workflow lookup returned no runs.
- No Node/Python/Firestore tests, Kotlin/Gradle build, APK build, emulator test or physical-device test was run. This runtime has no workflow-dispatch action, local checkout, OpenCode Android GUI or ADB/device session.
- No production deployment, Firebase secret provisioning or billing change was performed.

**Completion state: incomplete.** The Home mockup's top-level navigation is now implemented in source, but the complete Android review-build acceptance gate remains open until the automated suites, Kotlin compilation, OpenCode fresh APK build and real-device regression are actually completed.

## Settings and Account & privacy integration — 2026-11-28

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source/documentation head before audit and tracker updates:** `c4b2fd83b5e8faa1f251acabf05ba56908f049cb`  
**Reconciliation audit commit:** `3a888251ae3dc4656e16a9a071dc8f8fcdade422`  
**Source/documentation head immediately before this tracker update:** `3a888251ae3dc4656e16a9a071dc8f8fcdade422`

### Implemented

- `bbdd05696341785d4c73fcf31b10e7a08e743b21` — `MeScreen` supports direct entry into its existing authenticated Account & settings surface and an explicit return callback.
- `ed962d18595bc9eceeae441e51dadfc2eb1aa85e` — Settings now has functional Account & privacy, Appearance, Notifications, Playback & Data, Downloads & Storage, Accessibility & Automatic Detection, and Help & Support groups.
- `3015b43e23333dce630d3ac3d9dc1c5dcb9491f7` — MainActivity routes Account & privacy to the existing account/security panel, keeps nested destinations out of the primary bottom bar, and tracks the origin for About.
- `f94aa4678a0f770e4b4cf0076c7a44f8bd64ff04` — About uses a neutral Back label so it works when opened from Me, Settings or Account & privacy.
- `c4b2fd83b5e8faa1f251acabf05ba56908f049cb` — visual-system documentation aligned with the implemented Home and Settings navigation.

The Settings shortcut reuses the existing authenticated account, profile, contact-email, username, two-factor, privacy/social, notification and YouTube controls. It adds no new account database, auth credential path or backend endpoint. About is a real information/project-links destination; no fake support form or inert setting was added.

### Verification performed

- Static source checks passed for the Account & privacy entry, Settings group names, MainActivity route, nested return behavior, About origin routing and the matching visual-system documentation.
- Combined commit status and pull-request workflow lookups returned no statuses/runs for the relevant source/document commits.
- No Kotlin/Gradle build, automated test suite, APK, emulator or physical-device test was executed. This runtime has no workflow-dispatch action, local checkout, OpenCode Android GUI or ADB/device session.
- No production deployment, Firebase secret provisioning or billing enablement was performed.

**Completion state: incomplete.** Settings and account navigation are implemented in source, but compilation, automated tests, OpenCode fresh APK creation and real-device validation remain mandatory before review-build acceptance.

## Account & privacy label correction — 2026-11-28

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source commit:** `e1382cd75ecab633e15b682a7d7d8a91f52928af`  
**Reconciliation audit commit:** `506d3bf6513a067465792e441f248a684adbf698`  
**Source/documentation head immediately before this tracker update:** `506d3bf6513a067465792e441f248a684adbf698`

The dedicated account destination now uses the matching **Account & privacy** heading when opened from Settings. The original Me → Account & settings entry keeps its existing heading. This is a label-only correction on top of the previously recorded route and does not alter account behavior.

The latest 10-branch comparison, exact heads, merge-base divergence and compare-path counts are recorded in `docs/REPOSITORY_RECONCILIATION_AUDIT.md` at `506d3bf6513a067465792e441f248a684adbf698`. No branch was merged or rewritten.

Combined commit status for `e1382cd75ecab633e15b682a7d7d8a91f52928af` was empty and the workflow lookup returned no runs. No build, automated suite, APK, emulator or device test was run. This remains source-only verification.

**Completion state: incomplete.** The Android review-build gate remains open pending a working automated runner and the required OpenCode fresh APK/device-validation workflow.


## Current checkpoint — 2026-11-28 (system appearance, compact Pulse picker and live branch audit)

**Canonical branch:** `feature/mobster-discovery-feed`  
**Source head immediately before this tracker update:** `a62c479a0cd48f910264275c390385087e49c12b`  
**Latest reconciliation audit commit:** `a62c479a0cd48f910264275c390385087e49c12b` (`docs/REPOSITORY_RECONCILIATION_AUDIT.md`).

### Implemented and committed

- `bb84377658fea10c3852b170b2d4503ca918a722` — `MainActivity.kt` now follows Android's system appearance on a fresh install until the user explicitly chooses light or dark. Existing persisted preferences still win, and the legacy preference namespace remains intact for existing installations.
- `dcfb94833e226baa4309d8d2d99ab1af4fb1bad7` — `MobsterPulse.kt` now shows four expressive choices by default. The other provisional choices appear only after the viewer selects “More feelings”; the existing join, change and leave API actions are unchanged.
- `03f14edd46a77daa689884dad6707f2725a0a1e3` — `MOBSTER_VISUAL_SYSTEM.md` records the system-theme fallback and persisted-choice precedence.
- `46f89895537d7a7daeb25a518df7a4e8033cc22c` — `MOBSTER_PULSE_SPEC.md` records the compact expression-picker behavior without treating the candidate vocabulary as frozen.
- `a62c479a0cd48f910264275c390385087e49c12b` — refreshes the live 10-branch comparison, path counts, reviewed dispositions and validation boundary in `REPOSITORY_RECONCILIATION_AUDIT.md`.

### Reconciliation result

The live repository has **10 branches**, not six. All 10 heads, tree sizes, merge bases, branch-only/active-only commit counts and compare-path counts are recorded in the audit at `a62c479a0cd48f910264275c390385087e49c12b`.

The account/cloud branch's API, cache, playback service, resolver, Shorts coordinator, Firestore rules and API tests are byte-identical to active source at the inspected refs. The active extractor and global-discovery implementation contain newer canonical playback and fail-closed configuration handling. The integration branch lacks current Home Watch/Discover/Connect wiring, nested Me destinations and player creator actions. The playlist branch's single-MP4 mode is already integrated in active source. The old device-local creator-follow store, duplicate Shorts Activity, stale browser experiment, research-only VidMate files, guarded deployment workflow and older build script remain excluded. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Verification performed

Static source inspection confirmed:
- the system appearance fallback is used only when no saved `dark_mode` value exists;
- the existing Settings callback still persists explicit user choices;
- four Pulse choices are shown initially, the remaining choices are conditional on the explicit expansion control, and the existing Leave moment action remains available;
- the visual-system and Pulse specifications describe those behaviors.

These are source checks only. No automated tests, Node/Python suite, Firestore emulator, Kotlin/Gradle compile, APK, emulator or physical-device test was executed. The final review APK remains OpenCode-only; this runtime has no OpenCode Android GUI, local checkout, ADB session or attached device. No production deployment, Firebase secret provisioning or billing change was performed.

**Completion state: incomplete.** The source slice and 10-branch reconciliation are committed, but automated validation, the OpenCode fresh APK build and device regression remain mandatory. Do not send a completion notification until those gates have verified evidence.


### Validation runner retry — 2026-11-28

- Push-triggered Android workflow run `46139099243` targeted tracker commit `49304c311b606b7844978cde24ccdcc35c82727d`.
- The first attempt failed before exposing any job steps. A single retry was requested through the available GitHub job-rerun action; attempt 2 also failed before any step ran.
- First-attempt job: `140960856659`. Retry job: `140961179780`. The Jobs API returned an empty step list for both. The job-log endpoint returned HTTP 404 / `BlobNotFound`; no runner or executable step was exposed.
- Combined commit status for `49304c311b606b7844978cde24ccdcc35c82727d` returned an empty status list.
- This is an Actions runner/job-start blocker, not a Kotlin, Node or Python test failure. No validation command ran, so there is no pass/fail diagnostic about source correctness. No further rerun was issued in this slice to avoid repeatedly spending attempts on a job that never starts.

The automated validation gate remains open. Continue source review and implementation independently, but do not mark any automated suite, Kotlin compile, APK, emulator or device criterion as passed.


### Latest push validation observation — 2026-11-28

- The tracker commit `e3c87c2ef38452cc9d1541634ba3d6447f4f6284` triggered Android workflow run `46139302706`.
- Run conclusion: failure. Job `140961474940` returned no steps and no log URL; a direct Steps API read returned an empty list. Combined commit status for `e3c87c2ef38452cc9d1541634ba3d6447f4f6284` was empty.
- This repeats the runner-start failure seen on run `46139099243`, including its retry. No Kotlin, Node or Python command executed. Treat this as unavailable CI infrastructure, not as source validation or a source-code failure.


## Appearance mode selection — 2026-11-29

- `36af9a426b1204c0951095c545f8cec15286a3af` + `aeb26665a94ce77907235efc1e50ae0ed3339c14` —: implement a persistent System / Light / Dark selector in Settings.
- Legacy `dark_mode` preferences are read when `theme_mode` is absent, so existing users keep their chosen appearance during migration. The old preference key is still written for compatibility.
- System mode follows the current Android appearance; Light and Dark remain explicit overrides.
- Evidence: source diff reviewed in `MainActivity.kt` and `VidzapScreens.kt`; visual contract updated in `MOBSTER_VISUAL_SYSTEM.md`.
- Status: **implemented in source; Kotlin compilation, theme-change recreation and device appearance checks pending.**

## Current checkpoint — 2026-11-29 (Mobster profile counts and playback queue contract)

**Canonical branch:** feature/mobster-discovery-feed  
**Profile source commit:** 4ba237b9f5dcb427f902a722f3708dd07ea8f165  
**Visual contract commit:** dcdfdf8c0a44106c53b43911c9c0b0a61ce99cd1c  
**Live branch audit commit:** 1003c3d36c1219b88ceb7ba77da366adf48db221  
**Source/documentation head immediately before this tracker update:** 1003c3d36c1219b88ceb7ba77da366adf48db221

### Implemented

- MeScreen now displays Posts, Followers and Following counts from the existing authenticated profile-post response. The request uses expectedUid and checks the active Firebase UID again before applying the result, so a late response from a previous account cannot populate the new account's profile.
- The Me screen retains Activity and Library entry points. Watch Later, Watch History, Downloads, Find People, Account & privacy, Settings, Community & posts and About remain reachable. Downloads is now an explicit signed-in quick action rather than occupying one of the three profile-count tiles.
- MOBSTER_VISUAL_SYSTEM.md now specifies that profile counts come from the authenticated server response and must not be inferred from local lists or expose relationship edges.
- The 2026-11-29 audit refresh re-read all 10 live branch refs, merge bases, branch-only/active-only commit counts and branch-side compare paths. Exact heads and dispositions are in REPOSITORY_RECONCILIATION_AUDIT.md at 1003c3d36c1219b88ceb7ba77da366adf48db221. The six-branch baseline remains present; four later branches are also included. No historical branch was merged or rewritten.

### Player queue contract review

- VideoPlayerActivity parses a bounded queue (maximum 20 items), validates each player URL, and displays Up Next only when an already-loaded Home or Search queue is supplied.
- Home and Search build that queue from their current result/feed list, excluding live and Shorts items. The player does not issue a new provider search for the current title.
- Autoplay is stored in the device-level Mobster player preferences, defaults to false, and changes only through the viewer's explicit switch. Playback completion advances only when that preference is enabled and a queued item exists.
- This was source inspection of the existing implementation, not a new playback feature commit or a device playback test. The player still needs regression testing for queue handoff, source failures, lifecycle cleanup and autoplay on/off behavior.

### Source verification

Static source review confirmed:
- the profile-count endpoint returns postCount, followerCount and followingCount from server-side Firestore counts;
- the Me screen requests those values with the signed-in UID and ignores a response if the current Firebase UID has changed;
- Downloads remains reachable from Me after the profile-count row was updated;
- Up Next uses only the current Home/Search queue and autoplay remains opt-in and off by default;
- the visual contract and live branch audit record the corresponding behavior and exact source commits.

### Validation and blockers

- No Node/Functions test, Python test, Firestore emulator test, Kotlin/Gradle compile, APK build, emulator or physical-device test was run in this slice.
- A read-only local Git checkout attempt failed because the runtime could not resolve github.com. GitHub repository access through the connector remains available, but there is no local source tree or test runner in this environment.
- The available GitHub tool surface has no workflow-dispatch action. Earlier push-triggered Actions attempts failed before exposing any executable job steps; that is a runner-start failure, not a source pass or source failure.
- The final APK remains OpenCode-only. This runtime has no OpenCode Android GUI or ADB/device session. No production deployment, Firebase secret provisioning or billing change was performed.

**Completion state: incomplete.** Profile counts are implemented in source and the branch audit is refreshed. Automated suites, Kotlin compilation, OpenCode fresh APK build, installation and real-device regression remain mandatory. Do not mark the review-build acceptance gate complete until those results exist.

## Profile-count refresh follow-up — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Source commit:** 022ebb99e95ce14aa8061ce8ae272648d154f2a5  
**Updated live audit:** 70e633c933fb6cc1428aa377103f2b48420e8601  
**Source/documentation head immediately before this tracker update:** 70e633c933fb6cc1428aa377103f2b48420e8601

The profile-count request now refreshes when the nested Settings, Community or own-profile destination opens or closes. This matters because posts and follow relationships can change inside those destinations; the Me root must not keep showing stale counts after the user returns. The existing account-bound request and response UID check remains unchanged.

The live audit re-compared all nine historical branch refs against active source. Branch-only commit counts and merge bases are unchanged; active-only counts increased by three commits from the previous audit snapshot because the audit, tracker and profile-refresh follow-up commits are now on the active branch. The exact current branch head at this point and updated divergence counts are recorded in REPOSITORY_RECONCILIATION_AUDIT.md at 70e633c933fb6cc1428aa377103f2b48420e8601.

**Verification:** source inspection only. No Android compile, unit/instrumentation test, Node/Python suite, APK, emulator or physical-device validation was executed. The profile count refresh and its account-switch guard still require runtime verification.

**Completion state: incomplete.** Do not treat the profile implementation as review-build accepted until the automated and OpenCode/device gates pass.

## Push validation result — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Latest source/documentation head before this tracker update:** ecb63ab17ffea911835216940051642f4f4249be

The configured push workflow did trigger automatically, but GitHub failed the job before any executable step became available:

- Run 46252497903 — commit ecb63ab17ffea911835216940051642f4f4249be, push event, conclusion failure. Job 141313699376 returned steps = [] and no log URL. The job-log request returned HTTP 404 BlobNotFound.
- Run 46252479510 — commit 70e633c933fb6cc1428aa377103f2b48420e8601, push event, conclusion failure. Job 141313637796 likewise returned steps = null/no executable steps.
- Combined commit status for ecb63ab17ffea911835216940051642f4f4249be is empty; the commit-to-workflow lookup also returned no workflow_runs because that helper does not expose these push runs. The repository Actions runs collection confirms both push runs and their failure conclusions.

The workflow file itself defines backend npm lint/tests, Python syntax/unit tests and Kotlin compilation steps. None of those steps ran in these two attempts. This is an Actions job-start/log-availability failure, not a failing source test and not a successful validation result.

No manual workflow_dispatch was issued. In particular, the optional CI APK build was not invoked: the final Mobster APK remains an OpenCode-only build. No retry was issued in this slice because the earlier checkpoint already recorded a retry that also returned no steps; repeatedly rerunning a job with no runner logs would not provide useful evidence.

**Completion state: incomplete.** Automated validation remains blocked by the Actions runner/job-start failure. Local test execution is also blocked because this runtime cannot resolve github.com for a checkout. Kotlin/Gradle compilation, OpenCode APK build and device testing remain outstanding.

### Player feature correction — 2026-11-29

The 2026-11-28 mockup-gap notes above are historical and are superseded by the following active-branch commits:

- 95eb9dc88b7bbf670aecefc688d89ab8419624f3 — add creator Follow and official YouTube Subscribe actions to player details.
- 612d9e22ee3b244a92b729ee92c6343ee9c53ac8 — pass creator identity from Home into the native player.
- 88df482b316c53a044dd4d03b7fb8432d3ee4a66 — pass creator identity from Search into the native player.
- 54cfa1fd4114fe1a7cf08d1fe56eafc61e43d046 — pass creator identity from Shorts into the native player.
- d77eda5fa9dac907ac192e85b8a2ef2bdf0b7da7 — add a bounded Up Next queue and opt-in autoplay.
- 259cda199f4aba369a3a0cf326e40fc6b9258a4f — pass the already-loaded Home feed context into Up Next.
- 7b8f5d32552017b99e3755ddba155379f8ee0fc6 — pass the already-loaded Search results into Up Next.

Current behavior: the queue is capped at 20 validated items and contains only later items from the current Home/Search list; Live and Shorts are excluded. The player never starts a new provider search to fill the queue. Autoplay is a persistent user preference, defaults off and advances only when an item is already queued. The YouTube iframe and Media3 completion callbacks both feed the same queue advance behavior. This is implemented in source, not yet compiled or device-verified.

Generic video comments remain the only missing long-form player surface in this mockup area. Do not add a fake comment list or scrape provider comments. A separate native live-chat surface remains intentionally excluded by the Pulse-only live-audience-expression decision.

## Player audit synchronization — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Latest reconciliation audit:** 93d00ea1f17838e663892f617c27e08a7aef8529  
**Source/documentation head immediately before this tracker update:** 93d00ea1f17838e663892f617c27e08a7aef8529

The older mockup-gap notes have been corrected. The current player source has creator Follow/YouTube Subscribe and a bounded Up Next queue with opt-in autoplay for already-loaded Home/Search results. The queue does not search for more content and does not appear when no queue is passed. Generic video comments remain unimplemented pending an approved provider-authorized source and privacy contract. Native live chat remains intentionally excluded because Pulse is the sole native live-audience expression system.

The visual system and repository audit now agree on that boundary. Exact implementation and documentation commits are listed in the Player feature correction section and the 2026-11-29 live reconciliation audit.

**Verification remains source-only.** No Kotlin compilation, player integration test, playback regression, Node/Python suite, APK, emulator or physical-device validation was executed. The push workflow still fails before exposing any executable steps; this does not prove or disprove source correctness.

**Completion state: incomplete.** The queue and creator actions require real playback tests; generic video comments remain an explicit product/data-source gap; OpenCode fresh APK and device acceptance remain outstanding.


## Search empty-state mockup alignment — 2026-11-29

**Canonical branch:** `feature/mobster-discovery-feed`  
**Search UI commit:** `40888cc96030fc920669468332daeba569387de1`  
**Visual contract commit:** `3ea8fb9ed02f2b715c870bfa72cbb4e9cfc785c3`  
**Live branch audit commit:** `084a2108a7181d0c5f4fb1ca4570f0526f1f8cec`  
**Source/documentation head immediately before this tracker update:** `084a2108a7181d0c5f4fb1ca4570f0526f1f8cec`

### Implemented

- Search's Popular Topics now match the uploaded mockup: Trending, Music, Gaming and Comedy.
- The empty-state subtitle no longer claims “millions” of videos. It now describes the supported discovery surfaces without implying a catalog size the current provider architecture cannot guarantee.
- The blank Search state, centered search prompt, recent-search controls, manual search, suggestions, All / Videos / Music / Shorts / Live tabs and existing provider/API paths are retained.
- The visual-system contract now records the exact topic set and the requirement to keep discovery copy factual.
- The live repository audit was refreshed against all 10 current branch refs. The original six-branch baseline and four later branches remain separately identified; exact heads, merge bases, branch-only/active-only commit counts and combined compare-path counts are recorded in the audit at `084a2108a7181d0c5f4fb1ca4570f0526f1f8cec`. No historical branch was merged or rewritten.

### Verification

Static source inspection confirmed the four topic labels and revised subtitle, and that the change did not alter the Search query execution or result/provider code. This is not a Kotlin compile or runtime test.

No Node/Functions tests, Python tests, Firestore emulator tests, Kotlin/Gradle compile, APK build, emulator or physical-device test was run. The GitHub Actions job-start/log-availability blocker recorded above remains unresolved; no executable validation step is available from those failed runs. This runtime has no local checkout, OpenCode Android GUI or ADB/device session. The final APK remains OpenCode-only.

**Completion state: incomplete.** Search now matches the approved mockup more closely, but automated validation, a fresh OpenCode APK, installation and device regression are still mandatory. Do not mark the review-build acceptance gate complete without those results.


## Me Library direct access and branding review — 2026-11-29

**Canonical branch:** `feature/mobster-discovery-feed`  
**Search UI commit:** `40888cc96030fc920669468332daeba569387de1`  
**Search visual-contract commit:** `3ea8fb9ed02f2b715c870bfa72cbb4e9cfc785c3`  
**Library label commit:** `88229e29fec2268e6d912c1d9abf8892afc4db3a`  
**Me quick-action commit:** `3562e73d6787334bd1c6539154aae6c5def918a6`  
**Live audit commit:** `799ec26a0b8eb20e44a66ab6d955796fba9f4762`  
**Source/documentation head immediately before this tracker update:** `799ec26a0b8eb20e44a66ab6d955796fba9f4762`

### Implemented

- Search now shows the approved four Popular Topics: Trending, Music, Gaming and Comedy. Its empty-state subtitle describes the supported discovery surfaces without promising an unverified catalog size.
- Me's Library tab now reads **Liked videos**, and Me has a direct **Liked videos** quick action. It opens the existing account-scoped liked collection; no second store or API was introduced.
- Watch later, Watch History, Downloads, Find People, Account & privacy, Settings, Activity and Library remain reachable.
- The live audit was refreshed against all 10 branches. The original six-branch baseline and four later branches remain documented with exact refs, merge bases, commit divergence and compare-path counts. Historical branches remain untouched.
- The manifest's installed label is **Mobster** and both launcher icon variants use the Mobster icon. The inspected About, authentication, Search, Shorts and Player entry points use Mobster branding. Remaining Vidzap strings in the inspected files are internal compatibility names or legacy download-path lookup, not visible labels.

### Verification

Static source inspection confirmed the Search labels/copy and the Me Library tab/action. The Me action reuses the existing account-scoped `savedFlow` / `likedFlow`; no backend or downloader/player code was modified in this UI slice.

No Node/Functions tests, Python tests, Firestore emulator tests, Kotlin/Gradle compilation, APK build, emulator or physical-device test was run. The previous GitHub Actions attempts failed before exposing executable steps; the current commit has no status entries. This runtime has no local checkout, OpenCode Android GUI or ADB/device session. The final APK remains OpenCode-only.

**Completion state: incomplete.** The UI source is closer to the uploaded mockup, but automated validation, the fresh OpenCode APK and device regression remain mandatory. Do not mark the review-build acceptance gate complete without that evidence.


## Bottom navigation accessibility — 2026-11-29

**Canonical branch:** `feature/mobster-discovery-feed`  
**Navigation semantics commit:** `42049127fc0160ff02ecea5b3fa1f03c3092fac5`  
**Unused import cleanup:** `1100e8be287365c6de93791ec95161910836fee6`  
**Visual/accessibility contract:** `3acf68230b0d10d3d734be709859eaef5b6b4c28`  
**Live branch audit:** `e6a1a16fcd79ca79c5f6247595baab4837721f55`  
**Source/documentation head immediately before this tracker update:** `e6a1a16fcd79ca79c5f6247595baab4837721f55`

### Implemented

- The shared Mobster bottom bar now exposes each destination as a selectable tab with `Role.Tab` and selected-state semantics.
- The icon's duplicate content description was removed; the visible destination label is the single accessible name within the selectable target.
- The 52 dp minimum destination height remains above the 48 dp touch-target requirement.
- This shared component covers the primary navigation and the dedicated Search surface.
- The visual contract now records the tab-role and selected-state requirement.
- The Me Library now has a direct Liked videos action, and the Library tab uses the exact “Liked videos” label. Those changes are recorded in the previous tracker section and live audit.

### Verification

Static source inspection confirms the selectable semantics, role, selected value, and non-duplicated label. This does not prove TalkBack announcements, focus order, touch exploration, Voice Access or device behavior.

No automated suite, Kotlin/Gradle compile, APK, emulator or physical-device test ran. The latest commit has not produced any status entries. The Actions runner/job-start blocker remains unresolved; no test step is claimed. This runtime has no local checkout, OpenCode Android GUI or ADB/device session. The final APK remains OpenCode-only.

**Completion state: incomplete.** Navigation accessibility source is improved, but compile, screen-reader/device verification and the unified OpenCode review APK are still outstanding.


## Authenticated Firestore rules integration coverage — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Integration suite:** 72fbef721d47cf0710b02d49575a23f19cff0e5b  
**Host normalization fix:** 7083af0b0d7de84ac29c741a0de58c609dc6ed90  
**Functions lint registration:** a5993976c069821b61bc2a32c1b3583fbf02c872  
**Functions CI emulator step:** dcbdf4b362b6005e4d888ef5b8ad3ffdcc71a0f0  
**Live branch audit:** 115c43513dd3c66579a4ec03fad6fdba4433f8a3  
**Source/documentation head immediately before this tracker update:** 115c43513dd3c66579a4ec03fad6fdba4433f8a3

### Implemented

- Added a real Firebase Auth + Firestore emulator integration suite using the existing firebase-admin dependency; no npm package was added.
- It creates emulator-only accounts and seeds documents through the Admin SDK, then exercises the rules through authenticated and unauthenticated Firestore REST requests.
- Coverage includes private owner reads, cross-account/signed-out denial, client-write denial for account roots, backend-only contact credentials, owner preferences, public/discoverable profile rules, malformed public projections, server-owned posts, and account-deletion lock/retryable recovery.
- The suite is opt-in and skips during ordinary Node tests unless the emulator opt-in and both emulator host variables are present.
- Functions CI now installs Java 21, starts both Auth and Firestore emulators, and runs the integration suite instead of only echoing that rules compiled.

### Verification

The new test source, package lint registration and workflow command were inspected. **The emulator suite has not run.** The current Actions environment has repeatedly failed before exposing executable job steps, and no local checkout or emulator process is available in this runtime. No Node test, emulator test, Kotlin compile, APK, emulator-device or physical-device pass is claimed.

The final Android APK remains OpenCode-only. No Firebase production deployment, credentials, secrets, billing or production data were changed.

**Completion state: incomplete.** The security test path is now real and wired into CI, but it must execute successfully before its rules assertions count as validated evidence.


## Firestore emulator fixture schema correction — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Fixture correction commit:** e3c1a9caa884db252f410bb473b54aa8842f48f6  
**Updated live audit:** 7bc4e0b8b9b16f9208e628ff9808108c7c94079d  
**Source/documentation head immediately before this tracker update:** 7bc4e0b8b9b16f9208e628ff9808108c7c94079d

The hidden and malformed public-profile fixtures now use usernames within the Firestore rule's 3–20 character limit. This is important: the hidden-profile test now isolates discoverability=false, and the malformed-profile test now isolates the forbidden extra contactEmail field. They no longer rely on an unrelated username-length rejection.

The suite still has not been executed. This correction is static source review only; the Auth/Firestore emulator CI step must run before any rule behavior is considered verified. No build, APK or device test is claimed.

**Completion state: incomplete.** The test harness and CI wiring are implemented, but automated execution, Android compilation, OpenCode review APK and device acceptance remain outstanding.


## Emulator environment fail-closed guard — 2026-11-29

**Canonical branch:** feature/mobster-discovery-feed  
**Guard commit:** e0854b86b4a7a9d502cd539dccfc0e9fd25ec8be  
**Live audit:** c409ceb67b0a7756e7dc223e2c7e3e221d80c8a2  
**Source/documentation head immediately before this tracker update:** c409ceb67b0a7756e7dc223e2c7e3e221d80c8a2

The emulator integration test now skips only when the explicit emulator opt-in is absent. If CI opts in but either Auth or Firestore emulator host is missing, the test fails immediately. This closes a false-green path where a misconfigured emulator command could silently skip the security assertions.

The change is source-inspected only. No emulator or Node test ran, no CI status is available for the latest branch head, and no Android build/device test was performed. The Functions workflow is wired to run the emulator suite, but its execution remains unverified.

**Completion state: incomplete.** The integration test must execute in CI and pass before the Firestore rules can be considered behaviorally validated.


## Notification inbox account isolation and target routing — 2026-11-30

**Canonical branch:** `feature/mobster-discovery-feed`  
**Account-scoped inbox state:** `dbfd5a764ddd65b91eb1787deabd4b42919154bc`  
**Action/permission account guards:** `88b679b7f115d280b342159f95388f0f32ca881f`  
**Me target routing:** `d2e7100ed92b147f711e0d0b6f918c0d4c8a3f20`  
**Root Notifications handoff:** `cd4e1ba19b0dea9a5515da6001b574b1cddaf86e`  
**Post-handoff read state:** `7b0040009b2039a5122dc2296e8faa8265a30792`  
**Live branch audit:** `e08f4b7f907411dcee0eaf14d95a7bd9817b43e9`  
**Source/documentation head immediately before this tracker update:** `e08f4b7f907411dcee0eaf14d95a7bd9817b43e9`

### Implemented

- The Notifications inbox now treats Firebase anonymous sessions as signed out and resets its rows, cursor, preferences and pending UI state whenever the authenticated UID changes.
- Every first-page, pagination and preference operation is bound to the UID and account-generation token captured when it began. Late responses from a previous account cannot write into the current account's visible inbox.
- Mark-read, delete, pagination, notification-preference writes and the Android notification-permission result are guarded against account switches.
- Opening a notification from the dedicated bottom-navigation Notifications destination now routes through Me. Follow-related notifications open the actor profile; post-comment/post-like notifications open the recipient's own post through the existing account-authorized endpoint. The selected notification remains highlighted and is marked read under the captured UID.
- Signed-out users receive a direct sign-in action instead of an empty inbox that tries to load private notification data.
- No API route, Firestore schema, credentials, downloader, playback, Shorts, Pulse or media extraction behavior changed.

### Source verification

GitHub commit diffs were inspected for all five source commits. Static inspection confirms the account-generation guards, anonymous-session handling, notification target mapping and root-to-Me handoff. The live audit was refreshed against all 10 branch refs, including exact heads, merge bases, commit divergence and changed-path inventories.

### Validation and blockers

- No Kotlin/Gradle compile or Compose/UI test ran.
- No Node/Functions or Python suite ran.
- No GitHub combined status entries or PR-triggered workflow runs are reported for the current head. An empty status response is not a pass.
- No fresh APK, emulator or physical-device test was run. The final APK remains OpenCode-only; this runtime has no OpenCode Android GUI, local checkout or ADB/device session.
- No Firebase deployment, secret provisioning, billing change or production resource modification occurred.

**Completion state: incomplete.** The notification flow and account isolation are source-implemented but not compiler/runtime verified. Automated validation, OpenCode fresh APK build and device regression remain mandatory.

## PeerTube live verification for Pulse — 2026-11-30

**Canonical branch:** `feature/mobster-discovery-feed`  
**Exact source range:** `519657ed0064e01db28b8dce3aa98ae2c2ded72e..d12806ef63c022c1c0a4f7fe14362b3acc264fce` (13 commits; 8 changed paths)  
**Exact reconciliation/spec update:** `1577837f5482ccad25f40d14cd43fb84f933115c`  
**Known inspected implementation commits:** `73196518198f27cc1de21cf80ab87c9bc960e76b`, `6e78cf384ba2e54eeb9cccc69a91dbdf47df2925`, `c4a196fed0763f997b01e90733e55388dd088d11`, `fe4b152c700fd0e841425645720888469c727800`, `d12806ef63c022c1c0a4f7fe14362b3acc264fce`  
**Source/documentation head immediately before this tracker update:** `1577837f5482ccad25f40d14cd43fb84f933115c`

### Implemented

- Added and registered a PeerTube live-status adapter using the official public video-details endpoint. The adapter accepts only an instance-qualified native ID (`lowercase-host/uuid-or-shortUUID`) and exact hostnames in `PEERTUBE_LIVE_INSTANCE_ALLOWLIST`.
- Android derives the PeerTube native ID from an HTTPS `/videos/watch/{id}` URL and verifies that the URL ID equals the discovery result ID. Home and Search use the same canonical Pulse hash path; YouTube and other provider IDs are unchanged.
- The backend constructs the HTTPS API URL itself, sends no user token, disables redirects and fails closed for unlisted hosts, non-public video privacy, mismatched IDs, malformed/unknown states, HTTP errors and network failures.
- Official state mapping: `4` → upcoming; `5` → ended; `1` plus `isLive=true` and public privacy `1` → live; published non-live VOD → unavailable.
- Added `functions/peertube-live-status.test.js` and included both new files in the Functions syntax lint script. `docs/MOBSTER_PULSE_SPEC.md` records the native-ID format, exact allowlist configuration and production gate.
- No new backend route, credential, Firestore schema, deployment, billing change, downloader change or player extraction change.

### Targeted test evidence

- Eight Node regression cases passed (`8/8`) in a temporary local directory. The adapter and tests were manually staged from the fetched GitHub source, then checked with `node --check` and executed with `node --test`.
- Coverage: DNS-host validation, canonical lowercase host enforcement, URL/path injection rejection, no allowlist, exact-host allowlist, UUID and shortUUID, public GET request shape, no Authorization header, redirect rejection, live/upcoming/ended/VOD mapping, private/mismatched/unknown records, 403/404 and network failures.
- This is a targeted test of a temporary copy, not the repository's complete `npm test` run. The Functions project lint/test suite has not been run in the repository environment.
- The copied Android Pulse identity helper also compiled and passed eight targeted Kotlin checks using `kotlinc` with a temporary `android.net.Uri` stub. The checks cover non-PeerTube pass-through, canonical PeerTube host qualification, HTTPS/port/IP/user-info rejection, URL-ID mismatch rejection and stable provider hashing. This is helper-level validation only, not an Android Gradle build or validation of the complete Android source tree.

### Operational and build gates

- `PEERTUBE_LIVE_INSTANCE_ALLOWLIST` is not configured. Without it, PeerTube Pulse intentionally returns `unverifiable`; discovery and playback remain available. No PeerTube instance was queried or enabled in production.
- `YOUTUBE_DATA_API_KEY` remains a separate existing production prerequisite for YouTube Pulse.
- GitHub combined status is empty and the available commit-to-workflow lookup returns no workflow runs. No repository-wide Node tests, Python tests, Kotlin/Gradle build, Compose/UI tests, fresh APK, emulator or physical-device test has been completed.
- The final APK remains OpenCode-only. No production deployment, Firebase secret provisioning, billing enablement or production resource change occurred.

**Completion state: incomplete.** PeerTube Pulse source support and targeted adapter regression cases are in place, but the exact-host allowlist, full repository validation, OpenCode APK build and device regression remain open.