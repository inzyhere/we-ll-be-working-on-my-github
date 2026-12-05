# Repository Reconciliation Audit

Audit date: 2026-11-24; live-ref refresh: 2026-11-25
Repository: `inzyhere/UniversalVideoExtractor`
Primary working branch: `feature/mobster-discovery-feed`
Audit scope: all six repository branches, documentation inventories, branch divergence, open PR state, workflow history, and key Mobster product specifications.

## Executive finding

The repository contains a substantial Mobster backend and Android feature foundation, but the project is not yet a coherent, validated Mobster product. Work is split across divergent branches; the active branch's completion tracker has stale historical checkpoints; product proposals are mixed with implementation records; and the Home full-length feed redesign now has partial layout, aspect-ratio and player-overlay implementation, but its complete acceptance remains unverified. The workflow-history findings below belong to the original 2026-11-24 inspection window.

No branches were merged, deleted, reset, or rewritten during this audit. No workflow was dispatched. No tests, builds, emulator checks, APK builds, or deployments were run.

## Branch inventory at audit

| Branch | Head | Tracked files | `docs/` files | Interpretation |
|---|---|---:|---:|---|
| `feature/mobster-discovery-feed` | `039afc9599b0cfe0beb77354e003cebf38dd0930` | 161 | 25 | Primary Mobster integration branch |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,649 | 26 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,569 | 1 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,569 | 4 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,649 | 21 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,429 | 2 |

Counts are recursive Git tree blob counts at the audit checkpoint. The active branch count corrects the older tracker inventory of 158 files / head `79f09e83`.

## Branch and PR state

- The active branch is not merged into `main`.
- PR #4, “Mobster: discovery, playback and native UI refinements”, remains open and draft, targets `main`, and GitHub reports `mergeable: false`.
- PR #4's own description says Android CI and a real-device 5G download test remain required.
- The branch comparison showed large divergence. Do not merge whole historical branches by name or file count. Reconcile by commit ancestry and file-level changes, then selectively cherry-pick or port only changes that are proven absent and still correct.
- No destructive branch operation is approved by this audit.

## Documentation findings

### Active branch documentation set

The active branch has 25 files under `docs/`. It includes product vision, architecture, OpenAPI, privacy/security, visual system, Home feed proposal, Pulse specification, and the completion tracker.

### Drift and ambiguity

1. The completion tracker inventory is stale: it records active head `79f09e83...` and 158 files, while the audit head is `039afc95...` and 161 files.
2. The Home full-length feed UX document is a proposal, not implementation evidence. It explicitly says not to change the Home feed until the interaction model and acceptance criteria are reviewed. This is a direct explanation for the old Home experience persisting.
3. The visual-system document defines a design contract; it does not prove every screen has been migrated.
4. Historical APK workflow documentation remains in the tracker but is marked as superseded by the local Termux build. The historical section should remain clearly labelled, not mistaken for the current path.
5. The tracker contains implementation claims alongside explicit “not yet verified” and “not deployed” boundaries. These statuses must remain separate.

## Workflow history

GitHub reported 5,477 workflow runs in the repository at the time of inspection.

For the two most recent pages inspected (200 runs total):
- Newest page: 91 failures, 9 cancellations, 0 successes.
- Previous page: 95 failures, 5 cancellations, 0 successes.

The newest inspected run was `45254622381`, run number 4951, for workflow “Validate Mobster and optionally build Android APK”, associated with commit `a936b684...`. It failed in about four seconds. Its job record had runner ID 0 and no execution steps, so the available evidence does not establish a compiler/test failure. The run is also older than the current active branch head.

Interpretation: the inspected recent history contains no successful validation evidence, but the run records do not identify a reliable common root cause. Do not claim that all 5,477 runs failed; only the two inspected 100-run pages had the counts above.

Current workflow design removes automatic push triggers from the main Android and Functions validation workflows. Pull-request/manual validation remains separate. The local Termux APK script is the current review APK path because Actions artifact storage is exhausted. No new workflow was dispatched during this audit.

## Product implementation reality

| Area | Source evidence | Remaining evidence gap |
|---|---|---|
| Authentication | Firebase Auth, Google Credential Manager, identity API | End-to-end account/session and device validation |
| Profiles/social | Profile APIs, username discovery, follow/block/report, audio/text posts | Full product UX and cross-client parity |
| Home feed | Discovery/source resolution, caching and player integration | Full approved Home redesign and screen-level acceptance |
| Shorts | Discovery and playback components | Device regression and reliability validation |
| Live | Live discovery and playback identity | Official status adapters beyond YouTube |
| Pulse | Backend moments, privacy threshold, Android overlay and provider verification | YouTube secret provisioning, device validation and scalable aggregate fan-out |
| Downloads | Queueing, WorkManager, resumable transfer and torrent work | Full device/network regression and review of historical branch fixes |
| Web/iOS | Shared API and architecture | Clients are not present |
| Staff tools | Backend permission/API groundwork | Dedicated admin/manager/employee panels are not present |

Pulse's own specification describes an initial implementation slice, not a production-ready service. The current aggregate model still writes shared aggregate documents per participation change and is explicitly marked as a scale blocker. Only YouTube has an official live verification adapter; unsupported providers fail closed.

## Reconciliation work order

1. **Correct the source of truth:** update the completion tracker inventory and establish a canonical status vocabulary: approved, proposal, implemented-source, test-passing, device-verified, deployed.
2. **Branch archaeology:** compare unique commits and paths from the playback, recovery, browser-search and research branches against the active branch. Build a candidate change ledger; do not merge until each candidate is reviewed for overlap, obsolescence and regressions.
3. **Product contract:** turn the Home feed proposal and visual system into explicit acceptance criteria, retaining locked Palette 01 and both appearances. Do not invent a replacement design.
4. **Android integration audit:** inspect actual root navigation and each screen against the product contract; identify old Vidzap screens, missing Mobster integrations, duplicate flows and dead paths.
5. **Feature integration:** prioritize Home feed, authentication/session lifecycle, profiles/social, Live/Pulse, notifications, downloads/playback and the required discovery tabs. Preserve existing working downloader/player functionality.
6. **Validation:** only after implementation is integrated, run backend tests, static Python checks, Android compilation and device tests in stages. Keep production deployment separate and require explicit approval.
7. **Review APK:** generate the local Termux APK only when the app reflects the integrated Mobster experience and the corrected ARM64 AAPT2 build path has been confirmed.

## Explicit completion criteria

This reconciliation is not complete until:
- all six branches have a commit/path-level disposition (integrated, intentionally retained, or rejected with reason);
- documentation inventory and statuses match the actual source;
- the Android navigation/screens meet approved product acceptance criteria;
- critical feature flows have automated and device validation evidence;
- the active branch has a reproducible successful Android review build;
- the completion tracker records exact commits and evidence;
- no production deployment or destructive branch operation occurs without approval.

## Evidence and limits

This is a GitHub source/history audit. It is not a local checkout, compiler run, emulator session, production configuration inspection, or penetration test. GitHub API snapshots and branch heads can change after this audit. Recheck refs before any cherry-pick, PR update, merge, or release action.


## Branch archaeology: unique-path disposition (2026-11-24)

Recursive tree comparison against the active branch found only five paths present on historical branches but absent from `feature/mobster-discovery-feed`:

| Historical branch | Unique path | Disposition |
|---|---|---|
| `fix/playback-shorts-stability` | `CreatorSubscriptions.kt` | Do not port as-is: this is device-local SharedPreferences follow state, while the active Mobster social graph is server-authoritative. Porting would create a second, unsynchronized follow system. |
| `fix/playback-shorts-stability` | `ShortsPlayerActivity.kt` | Do not port as-is: active branch has `ShortsSearchPlayerActivity.kt` and the current Shorts navigation/player path. A second Activity is likely duplicate routing; inspect call sites/history only if a missing entry path is later proven. |
| `fix/playback-shorts-stability` and `recovery/f8bc40a-playlist-playback` | `scripts/build-apk.sh` | Retain historically, do not port: it is a Codespaces/Linux build script, runs Python tests and Gradle, writes local.properties, and is not the current Android ARM64 Termux path. Current path is `scripts/build-android-termux.sh`. |
| `research/vidmate-apk-analysis` | `.github/workflows/vidmate-analysis.yml` | Keep isolated on the research branch: it is an APK decompilation/analysis workflow, not application runtime code or required Mobster CI. |

The `mobster/browser-search-v1` tree has no paths absent from the active branch. The `recovery/f8bc40a-playlist-playback` branch's only unique path is the historical Linux APK build script. This is a unique-path disposition, not yet a complete commit-by-commit review of every divergent historical commit or same-path content change.

## Branch archaeology: same-path differences

GitHub branch comparisons report substantial divergence and large changed-file sets because the branches do not share a simple linear history. The active branch contains most of the later Mobster additions, while older branches contain earlier variants of many same-path files. Do not cherry-pick entire branches or treat the comparison's ahead/behind count as a count of missing product features. Remaining work is to inspect candidate commits and same-path patches for any bug fix that was not superseded by the active implementation.


## Implementation updates after initial audit

The Home feed proposal has been approved and its first layout slice is implemented on the active branch. The Home list now uses full-width media, tighter spacing and a 16:9 fallback; permanent creator/source/action rows were removed and replaced with media overlays and overflow metadata/actions. YouTube OAuth-backed video rating and channel subscription were retained in the overflow menu. Live Home cards suppress like/dislike/save actions so Pulse remains the only live audience expression. Relevant commits: `c4c1704cbb910290f63694c9ed83cd3f17543675`, `fef0443f401ffde98481ea4bd0fbffefd1132309`, `2e7d04665adca285609c940d7583ceecee3db94c`, `e5157a1ddc8a893349fb1ad896026d5fc991c5ca`.


## Review-build continuity and product preservation

The Home feed refactor retains the existing YouTube OAuth-backed like/rating and channel subscribe/unsubscribe actions in the overflow menu. Non-YouTube cards no longer present the old device-local SharedPreferences follow toggle as a Mobster server relationship. Existing playback routing, player instances, Pulse provider identity, download action, share action, source/license links, and creator-channel links remain wired in the updated card source. This is static source inspection only; compile and device behavior remain unverified.

The Home player overlay now has source-level auto-hide/reveal state: it stays visible while paused, is revealed by player interaction, and hides after about three seconds of active playback. This is not yet compiler/device verified. Commits: `a48bf3d0d78c600015c97e5b97f7da0e4a192fb0`, `8b3b55b270634f8c5f8a09210df454ea14ec006c`.

The Home-feed source checkpoint at `76300e1d618371987b31a16a2749d3b593bf3535` passed static source-presence checks for the main interaction requirements, including automatic `popular videos` search and the dedicated Live search tab. The video-details dialog now exposes full title, creator, platform, source and license. No Kotlin compiler or device verification has been run.


## Sampled same-path history reconciliation (2026-11-24)

Reviewed high-signal recent commits from the historical playback/recovery/browser/research branches against the active source:

- Shorts canonical deduplication and short-form candidate filtering are present in active `ShortsFeedScreen.kt`.
- YouTube authenticated like/dislike/unlike rating synchronization is present in active Shorts actions.
- Pause-aware Shorts/player control state is present in the active player implementation.
- YouTube subscription actions use an explicit desired subscribed state in the current UI path; active Home overflow preserves the existing subscribe/unsubscribe API path.
- Home feed engagement carries stable item positions and thumbnails in the current feed source.
- Browser activity and share-payload routing exist in the active manifest/source.
- Native playback source headers and retry/recovery logic exist in the active player/resolver source.

These sampled fixes are present in active source; the historical commits themselves were not cherry-picked. This does not replace exhaustive same-path patch review for every divergent commit. The historical branch's old APK script and duplicate Shorts activity remain intentionally unported.

## Android primary-screen source inventory

- **Home:** Mobster discovery feed; first full-width media-first implementation slice is now present, with overlay auto-hide/reveal and video details. Not compiled/device-verified.
- **Search:** default query is `popular videos`; tabs include All, Videos, Music, Shorts and Live.
- **Shorts:** dedicated immersive feed/player with deduplication and YouTube rating sync in source.
- **Downloads:** WorkManager and torrent transfers; header now uses the shared Mobster editorial page heading (commit `2c2aab773a85489594cdea1a3902e7a6d634509f`).
- **Settings:** shared Mobster page heading and grouped preferences.
- **Me:** profile picture/display-name editing, account sign-in, social relationships, posts, following feed and notification settings/inbox.
- **Browser/player:** built-in browser media detection and shared native/embedded playback path.

This is a source inventory, not a claim that every flow is fully integrated or verified. Dedicated web/iOS and staff-panel clients remain absent from the active branch.

## Pull request and current-checkpoint status

At the current reconciliation checkpoint, PR #4 reports 2,840 commits, 143 changed files, +47,915/−696 lines, remains open and draft, and GitHub reports it as not mergeable. The current active branch head `11403f73d3fcfc6ceb9685f127e40d641e3b9877` has no combined status checks reported. This supports keeping the PR draft and not merging until a safe integration strategy and actual validation evidence exist.

Documentation audit also found and corrected a misleading OAuth constant name: `PLAYLIST_WRITE_SCOPE` represented `youtube.force-ssl`, which is used for subscription and video-rating writes, not only playlists. The constant is now `YOUTUBE_WRITE_SCOPE` and the platform engagement document distinguishes the read-only scope from the write-capable scope.


## Documentation set classification

The active branch's 26-document set is now classified as follows:

| Document group | Files | Authority / status |
|---|---|---|
| Product requirements and locked boundaries | `MOBSTER_PRODUCT_VISION.md`, `MOBSTER_VISUAL_SYSTEM.md`, `MOBSTER_PULSE_SPEC.md`, `MOBSTER_PLATFORM_EXTENSIBILITY.md`, `MOBSTER_PLATFORM_ENGAGEMENT.md` | Product and interaction constraints; use as normative requirements |
| Architecture and privacy | `adr/0001-platform-independent-modular-backend.md`, `platform-architecture.md`, `backend-architecture.md`, `privacy-security-baseline.md` | Architecture/security contracts; source implementation and deployment must be verified separately |
| Media/playback implementation specifications | `MOBSTER_EXTRACTION_ENGINE.md`, `MOBSTER_INSTANT_PLAYBACK_ENGINE.md`, `MOBSTER_FAST_PLAYBACK_AND_EXTRACTION_ROADMAP.md`, `MOBSTER_UNIVERSAL_MEDIA_PLATFORM.md`, `platform-extraction.md`, `MOBSTER_HOME_VIDEO_FEED_UX_PROPOSAL.md` | Implementation direction plus explicit incomplete/verification boundaries; Home proposal is now approved/in progress |
| API and operations | `openapi-v1.yaml`, `MOBSTER_FIREBASE_DEPLOYMENT.md` | API contract and manual deployment procedure; neither proves production deployment |
| VidMate research | `VIDMATE_REVERSE_ENGINEERING.md`, `vidmate-reverse-engineering.md`, `VIDMATE_MOBSTER_IMPLEMENTATION_MAP.md`, `VIDMATE_MOBSTER_INTEGRATION_PLAN.md`, `VIDMATE_RECOMMENDATION_RECONSTRUCTION.md` | Static research and independent implementation guidance; not authorization to transplant proprietary code or endpoints |
| Progress and audit | `MOBSTER_COMPLETION_TRACKER.md`, `REPOSITORY_RECONCILIATION_AUDIT.md` | Living implementation/evidence ledger; keep exact SHAs and test/device/deploy status current |
| Extractor plugin contract | `MOBSTER_EXTRACTOR_PLUGINS.md` | Optional plugin architecture and security contract |

The main documentation ambiguity identified in this pass was the missing explicit current-status/validation section in `MOBSTER_INSTANT_PLAYBACK_ENGINE.md`; it has now been added. Other core documents consistently distinguish source implementation from measured, built, device-verified, and deployed status. Research documents remain historical reference material and should not be treated as current product requirements.

Profile-screen integration was extended: the Me header now displays the authenticated username when available, and profile metadata/photo responses are guarded against Firebase account changes. Commit: `e848b6acb49453c6fb71ce1eddac134c1bda704e`. This remains source-only until compiled and device-tested.

Authentication/profile UX received a small integration improvement: signed-out users now have a visible “Sign in to Mobster” quick action in Me, leading to the existing Google/Firebase account section. The profile header displays the public username when available and guards account-switch responses. Commits: `e848b6acb49453c6fb71ce1eddac134c1bda704e`, `a32b5efb387cb78dd2f6805e60d1113353cf075e`.


## Six-branch reconciliation refresh — 2026-11-24

This refresh supersedes the earlier branch-head snapshot above. The inventory was taken at active-branch head `6c48410a3b70b673a44a7a077698ce93ba24d087`, immediately before this audit-ledger commit.

### Branch heads, trees and divergence

| Branch | Head | Tracked files | Docs | Commits only on this historical branch vs active | Commits only on active vs historical | Changed paths | Paths unique to branch |
|---|---|---:|---:|---:|---:|---:|---:|
| `feature/mobster-discovery-feed` | `6c48410a3b70b673a44a7a077698ce93ba24d087` | 163 | 26 | 0 | 0 | 0 | 0 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 | 8 | 78 | 2,093 | 26 | 3 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 | 1 | 1 | 3,013 | 1 | 0 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 | 1 | 8 | 3,013 | 4 | 0 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 | 8 | 29 | 2,093 | 21 | 1 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 | 2 | 6 | 2,873 | 2 | 1 |

Counts come from each exact recursive Git tree and GitHub's `active...historical` compare. “Commits only on historical” is not a count of missing product features. The recovery branch head is exactly the 29th commit in the 78-commit playback/Shorts history; those 29 commits are a prefix of `fix/playback-shorts-stability`, not another independent implementation line.

Exact commit/path comparisons:
- [Active vs playback/Shorts stability](https://github.com/inzyhere/UniversalVideoExtractor/compare/6c48410a3b70b673a44a7a077698ce93ba24d087...bf049a5c32b3f52259ab696f90e3f4b6b8dde805) — 78 historical commits, 26 changed paths.
- [Active vs main](https://github.com/inzyhere/UniversalVideoExtractor/compare/6c48410a3b70b673a44a7a077698ce93ba24d087...b7241d1e0caded26442caf4c60f2dae78d034686) — one historical commit, one changed path.
- [Active vs browser/search experiment](https://github.com/inzyhere/UniversalVideoExtractor/compare/6c48410a3b70b673a44a7a077698ce93ba24d087...22e39d7d3853c9a65ddc67383a23a43f2ff0868a) — eight historical commits, four changed paths.
- [Active vs playlist/playback recovery](https://github.com/inzyhere/UniversalVideoExtractor/compare/6c48410a3b70b673a44a7a077698ce93ba24d087...16252b78d6ae833ade1b1a61cd94b477ad8a0255) — 29 historical commits, 21 changed paths.
- [Active vs VidMate research](https://github.com/inzyhere/UniversalVideoExtractor/compare/6c48410a3b70b673a44a7a077698ce93ba24d087...59084da5a9b98f8f3ada0abc667d33c7affba146) — six historical commits, two changed paths.

### Changed-path inventory

- **`fix/playback-shorts-stability` (26):** `.github/workflows/android.yml`; `app/src/main/AndroidManifest.xml`; `app/src/main/java/com/inzyhere/universalvideoextractor/CreatorSubscriptions.kt`; `DiscoverySearchActivity.kt`; `DownloadOptionsSheet.kt`; `DownloadRecommendationWorker.kt`; `DownloadTaskManager.kt`; `DownloadWorker.kt`; `FeedEngagement.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MobsterDesignSystem.kt`; `MobsterPlaybackService.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `ShortsPlayerActivity.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `VidzapTheme.kt`; `YouTubeAccountClient.kt`; `app/src/main/python/feed_bridge.py`; `app/src/main/python/ytdlp_bridge.py`; `docs/MOBSTER_VISUAL_SYSTEM.md`; `scripts/build-apk.sh`; `tests/test_feed_engine.py`.
- **`main` (1):** `.github/workflows/firebase-deploy.yml`.
- **`mobster/browser-search-v1` (4):** `app/src/main/AndroidManifest.xml`; `app/src/main/java/com/inzyhere/universalvideoextractor/BrowserActivity.kt`; `HomeDashboard.kt`; `MainActivity.kt`.
- **`recovery/f8bc40a-playlist-playback` (21):** `.github/workflows/android.yml`; `app/src/main/AndroidManifest.xml`; `DiscoverySearchActivity.kt`; `DownloadOptionsSheet.kt`; `DownloadTaskManager.kt`; `DownloadWorker.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MobsterDesignSystem.kt`; `MobsterPlaybackService.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `VidzapTheme.kt`; `app/src/main/python/feed_bridge.py`; `app/src/main/python/ytdlp_bridge.py`; `docs/MOBSTER_VISUAL_SYSTEM.md`; `scripts/build-apk.sh`; `tests/test_feed_engine.py`.
- **`research/vidmate-apk-analysis` (2):** `.github/workflows/vidmate-analysis.yml`; `docs/vidmate-reverse-engineering.md`.

### Unique-path decisions and selective ports

| Branch-only path | Decision |
|---|---|
| `CreatorSubscriptions.kt` on playback/Shorts branch | Rejected: it creates device-local follow state, duplicating and desynchronizing Mobster's server-authoritative relationship graph. |
| `ShortsPlayerActivity.kt` on playback/Shorts branch | Rejected: active source already has `ShortsSearchPlayerActivity.kt` and its current routing; adding a second immersive player activity would duplicate ownership. |
| `scripts/build-apk.sh` on playback/Shorts and recovery branches | Retained historically, not ported: old Codespaces/Linux script is superseded by `scripts/build-android-termux.sh`. |
| `.github/workflows/vidmate-analysis.yml` on research branch | Kept isolated: reverse-engineering workflow is not app runtime code or required Mobster CI. |
| No unique paths on main/browser branches | Same-path content was reviewed separately; see below. |

The 78-commit playback/Shorts history covers feed and player fixes, the earlier warm palette/navigation experiment, download-thumbnail propagation, Shorts gesture/caption/player work, YouTube OAuth rating/subscription changes, discovery pagination, build diagnostics and follow-up compile fixes. The 29-commit recovery line is its prefix. High-signal source areas were checked against the active implementation. No historical branch was merged, reset, deleted or force-updated.

The browser/search branch's earlier `HomeDashboard.kt` is a 280-line standalone dashboard that routes its search field into the browser. Active `HomeDashboard.kt` is a 29-line shell around `VideoDiscoverySection`, and Home search opens the dedicated `DiscoverySearchActivity`; the built-in browser remains separately available. The older browser file is 299 lines versus 346 lines in the active implementation, which includes the current media-detection/player/download handoff. The older search-to-browser routing was intentionally not ported because it would replace the approved discovery/search experience.

The research branch's `docs/vidmate-reverse-engineering.md` is 155 lines; the active copy is 345 lines and includes the later browser-context, playlist, download, player, torrent and limitation analysis. No documentation content from the shorter branch was needed. Its APK-analysis workflow remains isolated.

The one useful main-branch change was selectively ported. Commit `6c48410a3b70b673a44a7a077698ce93ba24d087` adds an explicit `source_ref` input to the already guarded manual Firebase deployment workflow and records the resolved commit SHA before deployment. The historical workflow's direct interpolation of the free-form input into a shell command was not copied; the active workflow passes it through an environment variable and quotes it. `confirm_production_deploy` remains required, the workflow remains manual, and no deployment was run.

The Home feed's approved full-length media direction was preserved. The historical commit that mixed short-form discovery into Home was not ported; Shorts remains a separate destination. The old local-only creator-follow experiment was likewise not ported.

### Current Mobster implementation slices from this refresh

- `32a1a97782a76163c57472dee0ab7fb2d053f5c9` — provider width/height now flow from discovery adapters through Android search handoff and account-scoped Home cache; Home player/thumbnail containers use a validated source ratio and a 16:9 fallback; thumbnails use fit rather than crop.
- `6c48410a3b70b673a44a7a077698ce93ba24d087` — manual Firebase workflow can select a tested branch/commit and records the exact resolved SHA; deployment doc aligned.

### Pull request and validation snapshot

Immediately after the two implementation commits and before this audit-ledger commit, PR #4 was open and draft against `main`, with head `6c48410a3b70b673a44a7a077698ce93ba24d087`, 3,013 commits, 144 changed files, +49,454/−713 lines, and GitHub reported `mergeable=false`. Keep it draft; do not merge until the branch is coherent and actual validation evidence exists.

No tests, builds, emulator checks, APK build or device validation were run for these slices. The source edits received static inspection only. The Mobster implementation is not ready for the final staged validation sequence: remaining work includes the rest of the approved Android acceptance review, exhaustive high-risk same-path review, provider/liveness reliability, Pulse aggregation scale and operational/security readiness. No Firebase project, billing, production credentials or deployment were changed by this work.



## Live branch and path refresh — 2026-11-25

This section supersedes the original branch-head and active-tree counts above. It was rebuilt from live GitHub branch refs and recursive Git trees; historical branch refs were read only.

### Current six-branch inventory

| Branch | Current head | Tracked blobs | `docs/` blobs |
|---|---|---:|---:|
| `feature/mobster-discovery-feed` | `548d0da4be58e53b50c2a78d17b70a914a488ec1` | 163 | 26 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 | 8 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 | 1 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 | 1 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 | 8 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 | 2 |

### Commit divergence from each branch's merge base

The counts below are GitHub compare metadata relative to each branch's merge base. They are not counts of commits that can be blindly cherry-picked onto the active branch.

| Historical branch | Merge base | Commits on historical side | Active-side commits after merge base | Changed paths in historical comparison |
|---|---|---:|---:|---:|
| `fix/playback-shorts-stability` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,098 | 26 |
| `main` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,018 | 1 |
| `mobster/browser-search-v1` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,018 | 4 |
| `recovery/f8bc40a-playlist-playback` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,098 | 21 |
| `research/vidmate-apk-analysis` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 2,878 | 2 |

The recovery branch's 29-commit history is the prefix of the 78-commit playback/Shorts history, not an independent implementation stream.

### Exact path-set differences against the active tree

| Historical branch | Paths only in historical tree | Paths only in active tree |
|---|---:|---:|
| `fix/playback-shorts-stability` | 3 | 81 |
| `main` | 0 | 126 |
| `mobster/browser-search-v1` | 0 | 126 |
| `recovery/f8bc40a-playlist-playback` | 1 | 81 |
| `research/vidmate-apk-analysis` | 1 | 116 |

Historical-only path review:
- `CreatorSubscriptions.kt`: not ported. It stores device-local creator follows and would duplicate/desynchronize the server-authoritative Mobster relationship graph.
- `ShortsPlayerActivity.kt`: not ported. It is an older single-item handoff whose constructor arguments do not match the active `ShortsFeedScreen` API. The active branch uses `ShortsSearchPlayerActivity` with an ordered list and initial index; a second activity would duplicate the player route.
- `scripts/build-apk.sh`: not ported. It is the old Codespaces/Linux build script. The active branch contains `scripts/build-android-termux.sh`, which remains the documented local review-build path.
- `.github/workflows/vidmate-analysis.yml`: remains isolated to the research branch; it is not runtime code or required Mobster CI.

Same-path changes were compared through the GitHub compare endpoint and reviewed against active equivalents. The browser/search branch's old Home-to-browser routing is not compatible with the active discovery-first Home and dedicated search activity. The playback/recovery line contains substantial overlapping changes in player, Shorts, discovery, download, workflow, and Python extraction files; those were not copied wholesale. The main workflow source-selection change was already selectively ported in commit `6c48410a3b70b673a44a7a077698ce93ba24d087`, with the free-form ref passed through a quoted environment variable rather than shell interpolation.

### Latest Home implementation slice and repository state

- `f1d67eec9aef16bfd6c8e0d7931cb78080992f69`: active Home playback now shows the current video title in a compact transient top overlay, with like (non-live only), download, overflow and close controls. Share remains available inside overflow. The existing three-second visibility state is reused; playback ownership and service lifecycle are unchanged.
- `b990cbcd743db3b8b5c182b1b778b25b7832ab04`: Home UX proposal corrected to describe the actual top overlay rather than an earlier bottom-overlay description.
- `548d0da4be58e53b50c2a78d17b70a914a488ec1`: completion tracker updated with the exact implementation/documentation SHAs and the staged-validation gate.
- Active branch head at the tree snapshot immediately before the audit-document commit: `548d0da4be58e53b50c2a78d17b70a914a488ec1`; recursive tree: 163 tracked blobs, 26 docs. The audit and subsequent tracker documentation commits advance the branch without changing that tree inventory.
- PR #4 remains open and draft, targets `main`, points at the current active head, and GitHub reports `mergeable=false`.

No historical branch was merged, deleted, reset, force-updated or rewritten. No tests, builds, emulator checks, APK creation, device checks, billing enablement or production deployment were run. The current implementation remains below the staged-validation readiness gate.


## Live repository reconciliation refresh — 2026-11-28

This section supersedes the earlier nine-branch inventory and the earlier statement that the single-file playlist mode was absent from the active worker. The audit was performed against the exact refs below. The comparison base for commit-graph counts is the active branch snapshot `4723c9fc564f9f8bcf8cdf18a851053d614abd0b`; blob counts are recursive Git-tree blob counts.

The repository currently exposes **10 live branches**, not six: the original six-branch baseline plus the account/cloud, single-file-playlist, integration and UI-recovery branches. All 10 branch refs, recursive trees and compare endpoints were read.

| Branch | Exact head | Blobs | Docs | Commits ahead of merge base | Active commits beyond merge base | Compare paths |
|---|---|---:|---:|---:|---:|---:|
| `feature/mobster-discovery-feed` | `4723c9fc564f9f8bcf8cdf18a851053d614abd0b` | 178 | 33 | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 196 | 21 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,649 | 22 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 | 8 | 78 | 2,544 | 26 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 118 | 12 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 | 1 | 1 | 3,464 | 1 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 | 1 | 8 | 3,464 | 4 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 | 8 | 29 | 2,544 | 21 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 529 | 4 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 | 2 | 6 | 3,324 | 2 |

Ahead/behind values are commit-graph counts from each branch's merge base. They are not counts of missing features and are not merge recommendations.

### Path and tree reconciliation

| Branch | Paths only in that branch | Shared paths with different blob content | Reconciliation decision |
|---|---|---:|---|
| Account/cloud | `ic_vidzap.xml` | 29 | Retain active source. No missing account/API/rules path was found; `MobsterApi.kt`, Functions API/router, identity/social/Pulse/notification modules and Firestore rules are already present on the active line. |
| Single-file playlist | `ic_vidzap.xml`, `scripts/build-apk.sh` | 43 | Runtime feature is already implemented on active; do not import the older build script or copy the branch. |
| Playback/Shorts stability | `CreatorSubscriptions.kt`, `ShortsPlayerActivity.kt`, `ic_vidzap.xml`, `scripts/build-apk.sh` | 43 | Retain the newer active playback/feed/player lifecycle. Do not add the device-local follow store or duplicate Shorts activity. |
| Integration | `ic_vidzap.xml` | 10 | No wholesale merge. At the pre-recovery checkpoint, integration head `27b80ca` and active head `2b014703` had identical 178-blob trees; the current active branch adds the reviewed Mobster source/branding work. |
| Main | `ic_vidzap.xml` | — | Keep the active deployment workflow; it requires a manual confirmation input that defaults to false. No deployment is authorized. |
| Browser/search | `ic_vidzap.xml` | — | Retain discovery-first Home and dedicated Search; the older Home-to-browser routing is superseded. |
| Playlist recovery | `ic_vidzap.xml`, `scripts/build-apk.sh` | 43 | This 29-commit line is a strict prefix of the playback/Shorts branch; no separate port. |
| UI recovery | `ic_vidzap.xml` | 51 | Retain active Home/Shorts/player code. The recovery branch is stale relative to the active feed and account work. |
| VidMate research | `.github/workflows/vidmate-analysis.yml`, `ic_vidzap.xml` | 28 | Keep analysis material isolated from the Mobster runtime. No proprietary source or assets are imported. |

The active branch replaces the old launcher resource with `app/src/main/res/drawable/ic_mobster.xml`; this is why historical branches still contain `ic_vidzap.xml`. No other historical-only path is being treated as a missing Mobster feature.

### Reviewed implementation decisions

- **Account/auth/cloud:** the active branch already contains the account and security foundation. The account branch has no unique runtime module beyond its old launcher icon. Its older discovery/playback variants are not copied over the newer active versions. No account or social backend was deployed.
- **Single-file playlist:** the active branch already supports both playlist modes. `SearchBrowserActivities.kt` exposes selected-item downloads and **Download complete playlist as one MP4**. `DownloadTaskManager.kt` persists playlist mode across work restarts. `DownloadWorker.kt` calls `ytdlp_bridge.download_playlist`, validates that the returned item count is complete, normalizes parts and publishes `Complete_Playlist.mp4` only after successful concatenation. The Python `ytdlp_bridge.py` enforces the 1,000-item cap. `ytdlp_bridge.py` writes a resumable ordered manifest. Existing Python tests cover pause/resume, direct-media playlist entries and fail-closed incomplete playlists; they have not been executed in this run. `BrowserActivity.kt` exposes the playlist handoff. README now documents both modes. The old `scripts/build-apk.sh` remains excluded.
- **Playback/Shorts stability:** the historical `CreatorSubscriptions.kt` is device-local and would split creator identity from Mobster's current account-scoped follow state. `ShortsPlayerActivity.kt` is a duplicate/older route. Neither is copied. The active source retains the newer Shorts coordinator, player service, resolver, network/cache controls and current feed lifecycle.
- **UI recovery:** the active branch already has the approved Mobster visual structure: charcoal/light neutral themes, solid surfaces, flat Home/Shorts/Search/Notifications/Me navigation, inset feed cards, blank Search with Popular Topics, Activity/Library profile entry points and the existing notifications/community/download/settings routes. The recovery branch's older feed/player code is not copied. The privacy-preserving discovery-lane logic is present in active `feed_bridge.py`: only positive, whitelisted coarse topic categories are sent in provider search lanes; personal watch titles, searches and creator identities remain local. The existing Python tests assert that those private values are not present in provider queries.
- **Player creator actions:** this source slice adds a player-level Follow/Subscribe control. Home, Search and Shorts now pass the provider's channel ID and URL into the player. YouTube uses the existing official YouTube subscription client; other supported creators use the existing account-scoped Mobster follow state. No new token storage or backend endpoint was introduced.
- **Pulse/live:** Pulse remains the only native Mobster live-stream audience-expression system. A separate native live-chat/reaction surface is intentionally excluded by the product decision; it must not be implemented as a mockup-only control. Server-side live verification remains fail-closed for providers without an official adapter.
- **Main/deployment:** the active Firebase deploy workflow requires `confirm_production_deploy=true`; its default is false. No production deploy, billing change or secret provisioning was performed.
- **Research:** VidMate reverse-engineering documents and the analysis workflow remain research-only. They do not provide Mobster runtime code or permission to copy proprietary source/assets.

### Active-branch implementation slice — 2026-11-28

The active branch received these reviewed commits after `2b014703a419dbb2c1aff616de79c1afd65c0aed`:

- `f8929901162038ea0e5169db9f3d803fcfc6f1ba`: About Mobster now describes the relationship-first platform and reads the installed version from PackageManager rather than displaying a stale hard-coded version.
- `5eb887fd766d15b24b69aa23700d60ff79aa5479`: legacy MediaStore fallback paths and merged-file suffix now use Mobster naming.
- `6ef331e94fd8ad00a0176ff21e913f748f29cdd1` and `48a1177e1dc7fc1737a4eb702ef40bf4181d190c`: corrected theme/surface comments to describe the active sans-serif and solid-surface system.
- `db7b6da4e7951ee971ca2f4bd427a1149a76023e`, `e4c9cf33b2bee348e7f9422a8d9d7212e9b8e74d`, `ebd04127ca95d9f9ba0514c10646a1d9c8d15f98`: added the Mobster launcher resource, switched the manifest and removed the old Vidzap-named icon resource.
- `95eb9dc88b7bbf670aecefc688d89ab8419624f3`, `612d9e22ee3b244a92b729ee92c6343ee9c53ac8`, `88df482b316c53a044dd4d03b7fb8432d3ee4a66`, `54cfa1fd4114fe1a7cf08d1fe56eafc61e43d046`: added player-level creator Follow/Subscribe and passed creator identity from Home, Search and Shorts.
- `4723c9fc564f9f8bcf8cdf18a851053d614abd0b`: README now documents separate-file and single-file playlist download modes.

The `vidzap_settings` SharedPreferences namespace and legacy job-directory recognition remain for backward compatibility. `VidzapTheme`, `VidzapApplication` and `VidzapScreens.kt` are internal source identifiers only; they do not render old Vidzap branding. Renaming those identifiers is a separate refactor, not required for the Mobster UI pass. The user-facing app label, launcher resource, About copy and download fallbacks use Mobster.

### Validation status and hard blockers

- Android workflow run `46134474940` for commit `54cfa1fd4114fe1a7cf08d1fe56eafc61e43d046` failed before any job step. Job `140946597187` has an empty runner name and zero steps.
- The latest available Functions CI run `46048552021` for `2b014703a419dbb2c1aff616de79c1afd65c0aed` also failed before any job step. Job `140673825826` has an empty runner name and zero steps.
- These results do **not** establish a Kotlin, Node or Python source failure. They also do not establish a pass. No test command or Android compilation step ran, and no usable job log was returned.
- The Android validation workflow is configured to run Node 22 lint/tests, Java 17, Python 3.11, Gradle 9.7.1 Kotlin compilation, Python unit tests and extension syntax checks. The Android project config currently pins AGP 9.4.0, Kotlin Compose plugin 2.4.10, Chaquopy 17.2.0, Python 3.11 and compileSdk 37. The Termux build script explicitly requires a Python 3.11 executable, Android SDK Platform 37 and native Termux AAPT2. There is no Gradle wrapper in the repository; the CI workflow provisions Gradle and the local script uses system Gradle. These prerequisites still need a successful OpenCode/Termux build run; they have not been verified here.
- The final review APK remains an OpenCode-only build. This run has no OpenCode Android GUI, attached Android device/ADB session or user's local Downloads filesystem, so no APK, emulator/device check, install or playback/download regression is claimed.
- Pulse's current single-moment aggregate write path is still documented as an initial functional slice with a write hotspot, not a large-audience production architecture. The required sharded/coalesced, privacy-filtered materialization is not complete. Non-YouTube live providers remain fail-closed until an official verifier adapter exists. No production deployment or billing change is authorized or performed.

No historical branch was merged, deleted, reset, force-updated or rewritten. Only `feature/mobster-discovery-feed` received changes. The branch remains below review-build acceptance: generic video comments and a player Up Next/autoplay queue still lack an approved data/lifecycle contract, and automated/device/build validation has not run. Do not add fake comments, queue rows, live chat, audience counts or monetization controls to make the screens look complete.

## Live ref refresh after nested-navigation correction — 2026-11-28

This refresh was performed against the live GitHub refs after the Android navigation correction. The active branch head at the time of this comparison was `96166be3edd020056a655f20b9fe1b3dd97ff390`. The active tree remains 178 tracked blobs / 33 documentation files; this slice changes an existing Kotlin file and adds no paths.

The repository exposes **10 live branches**. The original six-branch baseline is still present, and four additional working/recovery branches also remain. The user asked for six-branch reconciliation; the audit covers all 10 rather than silently omitting the later branches.

| Branch | Exact head | Tree blobs / docs | Branch-only commits from merge base | Active-only commits from merge base | Compare changed paths |
|---|---|---:|---:|---:|---:|
| `feature/mobster-discovery-feed` | `96166be3edd020056a655f20b9fe1b3dd97ff390` | 178 / 33 | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | 178 / 33 | 64 | 97 | 43 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | 83 / 8 | 39 | 2,549 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 / 8 | 78 | 2,549 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | 178 / 33 | 46 | 18 | 18 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 / 1 | 1 | 3,469 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 / 1 | 8 | 3,469 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 / 8 | 29 | 2,549 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | 163 / 26 | 24 | 429 | 67 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 / 2 | 6 | 3,329 | 160 |

The “compare changed paths” column counts paths with content changes relative to the relevant merge base; it is **not** a count of missing files or missing features. The exact merge bases and unique-path dispositions remain in the preceding live-refresh section. No branch was merged, deleted, reset, force-updated or rewritten.

### Current same-path review: integration branch

The current integration head was compared against the active source on the principal UI files. The sampled differences support retaining the active implementation:

- `MeScreen.kt` is byte-identical at both refs (`59e8d75ab66ea8abff0d34cd9bfec66ffdea63d8`).
- The integration `MainActivity.kt` retains legacy `Vidzap` download-folder defaults; active `MainActivity.kt` uses Mobster paths.
- Integration `ShortsFeedScreen.kt` and `VideoDiscoverySection.kt` do not pass the provider channel ID/URL to the player. The active versions do.
- Integration `VideoPlayerActivity.kt` lacks the active creator Follow/Subscribe flow and is shorter by 124 source lines.
- Integration `VidzapScreens.kt` still describes a lightweight video downloader and hard-codes version 0.5.1; active About Mobster describes the social/discovery platform and reads the installed version from PackageManager.

These are same-path alternatives, not missing code to merge. The active source remains authoritative. This sample does not claim that every changed line in all 18 integration compare paths was independently reviewed.

### Active Android navigation correction

- `96166be3edd020056a655f20b9fe1b3dd97ff390` — keep the persistent Mobster bottom bar's selected root destination aligned with the route that opened Watch History or Downloads. History now keeps Home or Me selected according to its return origin; Downloads does the same. Back behavior and download/history work routing are unchanged.
- This is a presentation/navigation correction only. It does not alter download scheduling, WorkManager state, player lifecycle, API calls or backend behavior.

### Validation snapshot for this source commit

- `get_commit_combined_status` returned an empty status list for `96166be3edd020056a655f20b9fe1b3dd97ff390`.
- The available commit-to-workflow lookup returned no pull-request workflow runs for that commit.
- No Node, Python, Firestore emulator, Kotlin/Gradle, APK, emulator or physical-device test was executed in this run. The GitHub tool surface available here exposes workflow status/run inspection and rerun actions, but no workflow-dispatch action; this runtime also has no OpenCode Android GUI, local checkout, ADB session or attached device.
- The known Android/Functions workflow failures in the preceding checkpoint had no runner allocation or executable steps. They are infrastructure-start failures, not passing tests and not source diagnostics.
- No production deployment, Firebase secret provisioning, billing enablement or release build was performed.

The implementation remains **incomplete and unverified**. The review-build gate is still blocked on a usable validation/build environment and the user's OpenCode-only fresh APK workflow. Generic video comments and player Up Next/autoplay remain intentionally unimplemented until a real shared data and lifecycle contract exists; no fake controls were added.

## Home Watch / Discover / Connect navigation slice — 2026-11-28

**Active source head before this audit update:** `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1`.

The approved Home mockup's top-level **Watch · Discover · Connect** entry row is now present in active `VideoDiscoverySection.kt`:

- **Watch** is the active Home feed and retains the existing For You / Trending / Music / Live category filters.
- **Discover** opens the existing blank Mobster Search activity. Its local discovery, authenticated global-provider supplement, search history and All / Videos / Music / Shorts / Live filters are unchanged.
- **Connect** opens the existing `MobsterSocialSection` through `MeScreen(startInCommunity = true)`. It reuses existing account identity, profile, post, audio and comment behavior; it does not create a second social graph or duplicate post store.
- The Connect route returns to Home through its own Back control or Android Back, and keeps Home selected in the persistent bottom navigation.
- Commits: `6620968ecbe3c5f85a4667f0b35bb377a4414b39` (`VideoDiscoverySection.kt`), `25f716d5bbb7a41f5c34a05acad136a80004ea1b` (`HomeDashboard.kt`), `dc334cc6f4a8800bbfd81bb0d018ed4cacd14bf1` (`MeScreen.kt`), `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1` (`MainActivity.kt`).

This slice changes four existing Kotlin files and creates no new path. The active tree remains 178 tracked blobs / 33 documentation files.

### Current branch graph refresh

The following values are current at active head `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1`. “Branch-only” and “active-only” are unique commits beyond the shared merge base. “Changed paths” are compare-endpoint paths with differing content, not missing-file counts.

| Branch | Exact head | Branch-only commits | Active-only commits | Compare changed paths |
|---|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1` | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | 64 | 103 | 43 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | 39 | 2,555 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 78 | 2,555 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | 46 | 24 | 18 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 1 | 3,475 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 8 | 3,475 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 29 | 2,555 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | 24 | 435 | 67 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 6 | 3,335 | 160 |

No branch merge, deletion, reset, force-update or rewrite was performed. The earlier unique-path and same-path decisions remain unchanged: active auth/social/backend modules are retained; playlist mode is already integrated; historical local-follow and duplicate Shorts Activity implementations remain excluded; the Linux build script remains excluded; the old browser/search routing is superseded; VidMate research remains isolated; and the Firebase deployment workflow remains gated and undispatched.

### Validation boundary for this UI slice

- Static source-presence checks passed for the three Home labels, Search callback, Community callback, HomeDashboard wiring, MeScreen initial community state, dedicated exit callback, MainActivity route and Home-selected bottom navigation.
- These checks are source inspection only, **not** Kotlin compilation or runtime validation.
- Combined commit status for `bea85dd3a9a323e3e0c032ed525ae1b8a09e3cf1` is empty; the available pull-request workflow lookup returned no runs.
- No automated tests, Gradle build, APK, emulator or physical-device test was run. No OpenCode GUI, local checkout or ADB/device session is available in this runtime.
- No production deployment, Firebase configuration, billing enablement or workflow dispatch was performed.

The Mobster Home navigation now covers the mockup's three top-level destinations without duplicating existing feature systems. The branch remains below review-build acceptance until automated and OpenCode/device validation succeeds.

## Settings, account/privacy and help navigation slice — 2026-11-28

**Active source head before this audit update:** `f94aa4678a0f770e4b4cf0076c7a44f8bd64ff04`.  
**Visual-contract update:** `c4b2fd83b5e8faa1f251acabf05ba56908f049cb`.

### Implemented

- `bbdd05696341785d4c73fcf31b10e7a08e743b21` — `MeScreen` can open its existing authenticated Account & settings panel as a dedicated nested destination and return to Settings.
- `ed962d18595bc9eceeae441e51dadfc2eb1aa85e` — Settings now exposes a real Account & privacy entry, Appearance, Notifications, Playback & Data, Downloads & Storage, Accessibility & Automatic Detection, and Help & Support / About Mobster.
- `3015b43e23333dce630d3ac3d9dc1c5dcb9491f7` — MainActivity routes Settings into the existing account/security surface, hides the primary bottom bar on nested Settings/account routes, and tracks the correct About return destination.
- `f94aa4678a0f770e4b4cf0076c7a44f8bd64ff04` — About uses a context-neutral Back label because it can now be opened from Me, Settings or Account & privacy.
- `c4b2fd83b5e8faa1f251acabf05ba56908f049cb` — the visual system contract now describes the actual Watch/Discover/Connect actions and the functional Settings groups.

Account & privacy reuses the existing authenticated `MobsterAccountSection`, contact-email and username credentials, two-factor, social/privacy, notification and YouTube connection controls. It does not create another account store, credential path or authorization system. Help & Support currently links to About Mobster and project information; no pretend support form or unimplemented preference was added.

Nested navigation is now explicit: Me → Settings → Account & privacy → Settings → Me. About returns to the surface that opened it. No playback, downloader, extraction, player or backend code was changed.

### Current branch graph at this checkpoint

The active branch head before this audit update was `c4b2fd83b5e8faa1f251acabf05ba56908f049cb`. The tree remains 178 tracked blobs / 33 documentation files.

| Branch | Exact head | Branch-only commits | Active-only commits | Compare changed paths |
|---|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `c4b2fd83b5e8faa1f251acabf05ba56908f049cb` | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | 64 | 110 | 43 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | 39 | 2,562 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 78 | 2,562 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | 46 | 31 | 19 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 1 | 3,482 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 8 | 3,482 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 29 | 2,562 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | 24 | 442 | 67 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 6 | 3,342 | 160 |

The branch-only commit counts and branch heads are unchanged. Compare changed-path counts are relative to each merge base and do not represent missing files. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Static inspection and validation boundary

- Static source checks passed for the direct Account & privacy route, Settings group labels, About route return state, generic About Back label and matching visual-contract descriptions.
- Combined commit status was empty and the available workflow lookup returned no runs for source commits `3015b43e23333dce630d3ac3d9dc1c5dcb9491f7`, `f94aa4678a0f770e4b4cf0076c7a44f8bd64ff04` and visual-contract commit `c4b2fd83b5e8faa1f251acabf05ba56908f049cb`.
- No Kotlin/Gradle compilation, automated suite, APK, emulator or physical-device test ran. Static source checks are not runtime verification. The current tool runtime still has no workflow-dispatch action, local checkout, OpenCode GUI or ADB/device session.
- No production deployment, Firebase secret provisioning or billing enablement occurred.

This closes the Settings navigation wiring in source, not the review-build acceptance gate. Real account switching, permission flows, Back behavior, accessibility, light/dark rendering and Settings persistence still require automated and device verification.

## Account/privacy destination label correction — 2026-11-28

**Active source head before this audit update:** `e1382cd75ecab633e15b682a7d7d8a91f52928af`.

- `e1382cd75ecab633e15b682a7d7d8a91f52928af` makes the nested Me header read **Account & privacy** when reached from Settings, while preserving **Account & settings** for the existing Me entry point. This avoids showing a different destination name from the Settings row.
- The change is label-only; it does not change account state, credentials, permissions, API behavior or data ownership.

### Latest live branch comparison

The current active ref is `e1382cd75ecab633e15b682a7d7d8a91f52928af`. Tree size remains 178 tracked blobs / 33 documentation files. The current merge-base comparisons are:

| Branch | Exact head | Branch-only commits | Active-only commits | Compare changed paths |
|---|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `e1382cd75ecab633e15b682a7d7d8a91f52928af` | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | 64 | 113 | 43 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | 39 | 2,565 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 78 | 2,565 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | 46 | 34 | 19 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 1 | 3,485 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 8 | 3,485 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 29 | 2,565 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | 24 | 445 | 67 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 6 | 3,345 | 160 |

Branch-only commit counts and branch heads are unchanged. Compare path counts are merge-base differences, not counts of missing files. No historical branch was modified.

Combined status for `e1382cd75ecab633e15b682a7d7d8a91f52928af` returned no status entries, and the available commit-to-workflow lookup returned no runs. No Kotlin/Gradle, automated, APK or device test was run. This is source evidence only; review-build acceptance remains open.


## Live reconciliation refresh — 2026-11-28 (active head `46f89895537d7a7daeb25a518df7a4e8033cc22c`)

The repository currently exposes **10 branches**, not six. The audit keeps the original six-branch baseline and also includes the four later account/cloud, playlist, integration and UI-recovery branches. All branch heads, recursive tree sizes, merge bases, commit divergence and compare-path lists below were read from live GitHub refs at this checkpoint.

| Branch | Exact head | Tree blobs / docs | Merge base with active | Branch-only commits | Active-only commits | Compare paths |
|---|---|---:|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `46f89895537d7a7daeb25a518df7a4e8033cc22c` | 178 / 33 | — | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | 178 / 33 | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 119 | 21 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | 83 / 8 | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,571 | 22 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | 85 / 8 | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,571 | 26 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | 178 / 33 | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 40 | 12 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | 37 / 1 | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,491 | 1 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | 37 / 1 | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,491 | 4 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | 83 / 8 | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,571 | 21 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | 163 / 26 | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 451 | 4 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | 48 / 2 | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,351 | 2 |

“Branch-only” and “active-only” are commit counts relative to each merge base. “Compare paths” are the files changed from that merge base to the branch head; they are not missing-file counts. Tree blob counts include all tracked files; docs counts are recursive `docs/` blobs. The active branch contains 178 tracked blobs and 33 documentation files at this head.

### Reviewed branch dispositions

- **Account/cloud branch:** No missing account, identity, social, notification, Pulse or global-discovery runtime module was found. The active and account branch versions of `MobsterApi.kt`, `MediaPlaybackCache.kt`, `MobsterInstantPlaybackEngine.kt`, `MobsterPlaybackService.kt`, `PlaybackStreamResolver.kt`, `ShortsPlaybackCoordinator.kt`, `firestore.rules`, `functions/api.js` and `functions/api.test.js` are byte-identical at the inspected refs. Active `MobsterExtractionEngine.kt` adds a canonical playback response/header contract. Active `global-discovery.js` uses a trimmed, fail-closed API-key reader and rejects missing configuration before consuming provider budget; the branch version lacks that guard. The account branch's Search implementation also predates the current blank-state/navigation and anonymous-session handling. No port was needed.
- **Playlist single-video branch:** The approved separate-file and ordered single-MP4 modes are already represented in active Search/browser entry points, persisted task metadata, the worker, Python bridge and offline tests. The branch's old build script is not imported; the final APK remains OpenCode-only. No downloader behavior was replaced with the older branch copy.
- **Playback/Shorts stability branch:** Its 29-commit recovery branch is a prefix of this 78-commit line. The branch-only device-local `CreatorSubscriptions.kt` and duplicate `ShortsPlayerActivity.kt` are not imported because active Mobster uses the server-authoritative follow graph and current session-based Shorts lifecycle. Active Shorts rejects unknown-duration generic videos instead of treating missing duration as proof that an item is a Short. Active player, preload, playback-service and account-bound engagement implementations are retained.
- **Integration branch:** Its 12 compare paths were reviewed against active source. Active Search and Shorts pass channel IDs/URLs into the player; active Home has Watch / Discover / Connect; active Me supports nested Community and Account & privacy entry/return; active player has creator Follow/Subscribe; active Settings/About uses Mobster platform copy and the installed package version. The integration branch lacks these newer contracts and retains legacy Vidzap download destinations and downloader-only About copy. No integration files were ported.
- **UI recovery branch:** Its four changed paths are older alternatives to the active Home/player/Shorts and feed-privacy code. Active source retains the newer provider-channel, playback lifecycle and privacy-preserving topic-lane behavior. No port was needed.
- **Browser/search branch:** The early browser experiment is superseded by active BrowserActivity and discovery-first Home/Search routing. No port was needed.
- **Main branch:** Its only branch-side addition is the guarded Firebase deployment workflow. It remains a historical comparison and was not copied or dispatched.
- **VidMate research branch:** Its two branch-side additions are research documentation and a research workflow. No proprietary assets or source were copied into runtime code.
- **Recovery playlist branch:** It is the 29-commit prefix of the playback/Shorts line; its candidate changes were reviewed with that line and no separate port was required.

No branch was merged, deleted, reset, force-updated or rewritten. Only the active branch was changed.

### Current Android source slice

- `bb84377658fea10c3852b170b2d4503ca918a722` updates `MainActivity.kt` so a fresh install follows Android system light/dark appearance until the user explicitly selects a theme. Existing stored choices continue to take precedence; the legacy preference namespace is preserved for existing installs.
- `dcfb94833e226baa4309d8d2d99ab1af4fb1bad7` changes the Pulse expression picker to show four candidate feelings by default and reveal the remaining provisional choices only after “More feelings”. Joining, changing and leaving a moment continue to use the same server API; no second reaction system was added.
- `03f14edd46a77daa689884dad6707f2725a0a1e3` records the system-appearance default in the visual contract.
- `46f89895537d7a7daeb25a518df7a4e8033cc22c` records the compact Pulse picker in the Pulse specification.

Static source inspection confirms the theme fallback and persisted-choice precedence, plus the four-choice default, explicit expansion, and leave action. These checks do not establish compilation or runtime behavior.

### Validation and deployment boundary

No automated suite, Kotlin/Gradle compile, APK, emulator or physical-device test was executed in this slice. The final APK remains OpenCode-only; this runtime has no OpenCode Android GUI, local checkout, ADB session or attached device. No Firebase deployment, secret provisioning, billing enablement or production resource change was performed. Completion remains **incomplete** until automated validation, OpenCode fresh APK build and device regression have real evidence.

## Live ref refresh — 2026-11-29 (active head 6198e459229da683721373ba8004594f7d22399c)

This refresh uses the current GitHub refs, not the earlier 2026-11-28 checkpoint. The repository still exposes **10 branches**: the original six-branch baseline plus account/cloud, playlist, integration and UI-recovery branches. The active branch contains 178 tracked blobs and 33 docs/ files; this source slice modified existing files only.

| Branch | Exact head | Tree blobs / docs | Merge base with active | Branch-only commits | Active-only commits | Branch-side compare paths |
|---|---|---:|---|---:|---:|---:|
| feature/mobster-discovery-feed | 6198e459229da683721373ba8004594f7d22399c | 178 / 33 | — | — | — | — |
| feature/mobster-account-auth-cloud-data | e55da2b65ea4f2f9ef60627c6c55a28c2aef7305 | 178 / 33 | 0399a0623a607b8b7a4847d7e0997b0403961575 | 64 | 147 | 21 |
| feature/playlist-single-video-download | 939791d71ceea7fbae482df67de3df4e0b609ae0 | 83 / 8 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 39 | 2,599 | 22 |
| fix/playback-shorts-stability | bf049a5c32b3f52259ab696f90e3f4b6b8dde805 | 85 / 8 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 78 | 2,599 | 26 |
| integration/mobster-nov27 | 27b80ca7142ee19d0abb15c37529e0106678dba2 | 178 / 33 | e20b4bfb1ee737a3e4c204036e374e26c0ef8d00 | 46 | 68 | 12 |
| main | b7241d1e0caded26442caf4c60f2dae78d034686 | 37 / 1 | 2542e376c61c8b2c80d794d64fc3e13e9cbcb472 | 1 | 3,519 | 1 |
| mobster/browser-search-v1 | 22e39d7d3853c9a65ddc67383a23a43f2ff0868a | 37 / 1 | 2542e376c61c8b2c80d794d64fc3e13e9cbcb472 | 8 | 3,519 | 4 |
| recovery/f8bc40a-playlist-playback | 16252b78d6ae833ade1b1a61cd94b477ad8a0255 | 83 / 8 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 29 | 2,599 | 21 |
| recovery/mobster-ui-mockup | 2f2e470ddb74fb38198ca60aafcb58266660a51d | 163 / 26 | 4f53eb8b00e15399d53c3b7befc21ea46700323b | 24 | 479 | 4 |
| research/vidmate-apk-analysis | 59084da5a9b98f8f3ada0abc667d33c7affba146 | 48 / 2 | da3fd02f2f3b671beb917ffe0a571247e8a64667 | 6 | 3,379 | 2 |

Branch-only and active-only counts are ancestry counts from each merge base. Branch-side compare paths are the changed paths on the historical branch side of that merge base; they are not counts of missing product features. All nine historical branch heads are unchanged from the preceding live refresh. The active branch has advanced by 28 commits since the 46f89895537d7a7daeb25a518df7a4e8033cc22c checkpoint.

### Reviewed source delta since the prior tracker checkpoint

- 4ba237b9f5dcb427f902a722f3708dd07ea8f165 updates app/src/main/java/com/inzyhere/universalvideoextractor/MeScreen.kt to show server-provided Posts, Followers and Following counts. The counts are fetched through the existing authenticated profile-post API with expectedUid; the UI applies the result only if the Firebase session still belongs to the same UID. This does not infer counts from local saved/liked lists or expose relationship edges.
- dcdfdf8c0a44106c53b43911c9c0b0a61ce99cd1c aligns docs/MOBSTER_VISUAL_SYSTEM.md with those profile counts and keeps Library, Watch History, Downloads, Find People and Settings reachable. Downloads remains an explicit signed-in Me quick action after replacing the old Saved/Liked/Downloads stat row with social profile counts.
- 022ebb99e95ce14aa8061ce8ae272648d154f2a5 updates the profile-count refresh effect to run again when the nested Settings, Community or own-profile destination opens or closes. This lets counts reflect posts and relationship changes made in those destinations after the user returns to the Me root; account-UID guards remain in place.
- Player feature commits: 95eb9dc88b7bbf670aecefc688d89ab8419624f3 adds creator Follow/YouTube Subscribe; 612d9e22ee3b244a92b729ee92c6343ee9c53ac8, 88df482b316c53a044dd4d03b7fb8432d3ee4a66 and 54cfa1fd4114fe1a7cf08d1fe56eafc61e43d046 pass creator identity from Home, Search and Shorts; d77eda5fa9dac907ac192e85b8a2ef2bdf0b7da7 adds the bounded queue and opt-in autoplay; 259cda199f4aba369a3a0cf326e40fc6b9258a4f and 7b8f5d32552017b99e3755ddba155379f8ee0fc6 pass only the loaded Home and Search context. The queue is not a new provider-discovery request and remains source-unverified until playback regression.
- 86a5d6d73f48456ae9e395f824c3cc5b2a200386 clarifies that generic video comments require an approved provider-authorized data source; no fake comments or scraping are allowed. 6198e459229da683721373ba8004594f7d22399c reconciles the completion tracker with the current queue and comments state.
- Player Up Next remains limited to the already-loaded Home/Search queue. The persistent autoplay preference defaults to off and is changed only by the viewer. No new provider search is triggered by the player. The player queue and completion callback were inspected in source; this is not a playback device test.

No historical branch was merged, deleted, reset, force-updated or rewritten. No backend schema, auth credential, downloader worker, media resolver, playback service or Pulse provider-verification behavior was changed in this slice.

### Validation and operational boundary

The Me/Profile source and API response contract were inspected. No Kotlin compilation, Android test, Node/Python suite, Firestore emulator test, APK build, emulator or physical-device test was run. This runtime has GitHub repository access but no local checkout, OpenCode Android GUI or ADB/device session; the local network cannot resolve GitHub for a checkout. The final APK remains OpenCode-only. No workflow dispatch, Firebase deployment, secret provisioning, billing enablement or production resource change was performed.

**Completion state: incomplete.** Profile counts are implemented in source, but compilation, automated suites, the OpenCode fresh APK build and device regression remain unverified.


## Live ref refresh — 2026-11-29 (active head `3ea8fb9ed02f2b715c870bfa72cbb4e9cfc785c3`)

The current repository exposes **10 branches**: the original six-branch baseline plus the later account/cloud, playlist, integration and UI-recovery branches. All ten refs were fetched by branch name and compared against the active Mobster branch. The active tree remains 178 tracked blobs / 33 documentation files; the changes since the previous live checkpoint modified existing paths only.

| Branch | Exact head | Merge base with active | Branch-only commits | Active-only commits | Combined compare paths |
|---|---|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `3ea8fb9ed02f2b715c870bfa72cbb4e9cfc785c3` | — | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 154 | 48 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,606 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,606 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 75 | 25 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,526 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,526 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,606 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 486 | 71 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,386 | 160 |

Branch-only and active-only values are commit counts relative to each merge base. Combined compare paths are the paths reported by the live branch-to-active comparison; they are not counts of missing files. Historical branch heads and their reviewed dispositions are unchanged from the preceding live refresh. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Search mockup alignment — 2026-11-29

- `40888cc96030fc920669468332daeba569387de1` updates the Search empty state to use the four mockup topics: Trending, Music, Gaming and Comedy.
- The same change replaces “Discover millions of videos across the web” with “Explore videos, music, creators and live streams”. The previous wording implied a catalog scale that the current provider architecture does not guarantee.
- Search still opens blank, shows the existing search prompt and recent searches, and retains the existing manual search, suggestion, results-tab and provider behavior. This is a UI/copy change only; no query engine, API, playback or download behavior was changed.
- `3ea8fb9ed02f2b715c870bfa72cbb4e9cfc785c3` updates the visual-system contract to lock the same four topics and prohibit unsupported discovery-scale claims.

### Verification boundary

The updated Search source and visual contract were inspected after the commits. This is static source evidence only. No Kotlin/Gradle compile, automated suite, APK, emulator or physical-device test was run. The final review APK remains OpenCode-only; no local OpenCode GUI or ADB/device session is available in this runtime. No production deployment, secret provisioning or billing change occurred. Completion remains **incomplete**.


## Me library access and Mobster branding follow-up — 2026-11-29 (active head `3562e73d6787334bd1c6539154aae6c5def918a6`)

The active branch was re-compared against all nine historical branches after the latest Me-screen change. Historical refs and merge bases remain unchanged. The active tree remains 178 tracked blobs / 33 documentation files; only existing paths were modified.

| Historical branch | Exact head | Merge base | Branch-only commits | Active-only commits | Combined compare paths |
|---|---|---|---:|---:|---:|
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 158 | 48 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,610 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,610 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 79 | 25 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,530 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,530 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,610 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 490 | 71 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,390 | 160 |

The counts are merge-base ancestry counts and combined compare-path counts, not missing-feature counts. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Me / Library mockup alignment

- `88229e29fec2268e6d912c1d9abf8892afc4db3a` renames the Library's “Liked” filter to **Liked videos**, matching the approved screen terminology.
- `3562e73d6787334bd1c6539154aae6c5def918a6` adds a direct **Liked videos** quick action on Me. It opens the same existing account-scoped Library and selects the existing liked collection; it does not add a new data store, API or sync path.
- Watch later, Watch History, Downloads, Find People, Account & privacy, Settings, Activity and Library remain reachable. No account, social, playback or download logic was changed.

### User-visible branding inspection

The Android manifest declares the installed app label as `Mobster` and uses `@drawable/ic_mobster` for both launcher icon variants. The inspected About screen is titled “About Mobster”; the authentication, Search, Shorts and Player entry points use the shared Mobster theme. Remaining “Vidzap” occurrences in the inspected source are internal compatibility identifiers (application/theme/Python helper names, the legacy preferences namespace) or the legacy MediaStore path lookup that keeps older downloads discoverable. They are not visible screen labels. This was a targeted primary-screen inspection, not a whole-repository string audit.

### Verification boundary

The Library tab label and direct Me action were statically inspected in source. They reuse the existing `savedFlow` / `likedFlow` and current signed-in account state. No automated suite, Kotlin/Gradle compile, APK, emulator or physical-device test ran. No production deployment, secret provisioning or billing change occurred. Completion remains **incomplete**.


## Bottom-navigation accessibility follow-up — 2026-11-29 (active head `3acf68230b0d10d3d734be709859eaef5b6b4c28`)

The active branch was re-compared against all nine historical branches. Historical branch heads and merge bases remain unchanged. The active tree remains 178 tracked blobs / 33 documentation files; this slice modified existing Kotlin and documentation paths only.

| Historical branch | Exact head | Merge base | Branch-only commits | Active-only commits | Combined compare paths |
|---|---|---|---:|---:|---:|
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 163 | 48 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,615 | 140 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,615 | 140 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 84 | 25 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,535 | 160 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,535 | 160 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,615 | 140 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 495 | 71 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,395 | 160 |

These are ancestry and compare-path metrics, not missing-feature counts. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Shared navigation accessibility

- `42049127fc0160ff02ecea5b3fa1f03c3092fac5` changes each bottom destination from a generic click target to a selectable tab with its selected state and `Role.Tab` semantics.
- The icon no longer repeats the same content description as the visible text label. The selectable parent exposes the destination as one labelled, selected tab.
- `1100e8be287365c6de93791ec95161910836fee6` removes the unused import after that change.
- `3acf68230b0d10d3d734be709859eaef5b6b4c28` records the accessibility contract. The shared component is used by the main navigation and the dedicated Search surface.

This is source-level accessibility improvement only. TalkBack/Voice Access behavior, touch exploration, focus order, selected-state announcements and navigation on a device remain unverified. No Kotlin/Gradle compile or automated test was run.


## Firestore emulator security-test integration — 2026-11-29 (active head  dcbdf4b362b6005e4d888ef5b8ad3ffdcc71a0f0)

The active branch was compared against all nine historical branches after adding the emulator integration test. The active tree now contains **179 tracked blobs / 33 documentation files** (one new test file; no new documentation paths).

| Historical branch | Exact head | Merge base | Branch-only commits | Active-only commits | Combined compare paths |
|---|---|---|---:|---:|---:|
| feature/mobster-account-auth-cloud-data | e55da2b65ea4f2f9ef60627c6c55a28c2aef7305 | 0399a0623a607b8b7a4847d7e0997b0403961575 | 64 | 169 | 49 |
| feature/playlist-single-video-download | 939791d71ceea7fbae482df67de3df4e0b609ae0 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 39 | 2,621 | 141 |
| fix/playback-shorts-stability | bf049a5c32b3f52259ab696f90e3f4b6b8dde805 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 78 | 2,621 | 141 |
| integration/mobster-nov27 | 27b80ca7142ee19d0abb15c37529e0106678dba2 | e20b4bfb1ee737a3e4c204036e374e26c0ef8d00 | 46 | 90 | 27 |
| main | b7241d1e0caded26442caf4c60f2dae78d034686 | 2542e376c61c8b2c80d794d64fc3e13e9cbcb472 | 1 | 3,541 | 161 |
| mobster/browser-search-v1 | 22e39d7d3853c9a65ddc67383a23a43f2ff0868a | 2542e376c61c8b2c80d794d64fc3e13e9cbcb472 | 8 | 3,541 | 161 |
| recovery/f8bc40a-playlist-playback | 16252b78d6ae833ade1b1a61cd94b477ad8a0255 | f8bc40a346daab090fcaafa7a3bceb46d3ffabf4 | 29 | 2,621 | 141 |
| recovery/mobster-ui-mockup | 2f2e470ddb74fb38198ca60aafcb58266660a51d | 4f53eb8b00e15399d53c3b7befc21ea46700323b | 24 | 501 | 72 |
| research/vidmate-apk-analysis | 59084da5a9b98f8f3ada0abc667d33c7affba146 | da3fd02f2f3b671beb917ffe0a571247e8a64667 | 6 | 3,401 | 161 |

Historical branch heads and merge bases are unchanged. The branch-only and active-only values are ancestry counts; compare paths are combined path differences, not missing-feature counts. No historical branch was merged, deleted, reset, force-updated or rewritten.

### Authenticated Firestore emulator tests

The previous functions/firestore-rules.test.js file checked rule text with regular expressions. That was useful as a static guard but did not exercise Firestore's rule evaluator. The active branch now adds a separate integration suite:

- 72fbef721d47cf0710b02d49575a23f19cff0e5b adds functions/firestore-rules.integration.test.js, using the existing Firebase Admin dependency and the Firebase Auth + Firestore emulators. No new npm dependency is required.
- 7083af0b0d7de84ac29c741a0de58c609dc6ed90 corrects emulator-host normalization.
- a5993976c069821b61bc2a32c1b3583fbf02c872 adds the integration test to the Functions syntax-check command. The test is skipped during ordinary npm test unless the emulator opt-in and both emulator host variables are present.
- dcbdf4b362b6005e4d888ef5b8ad3ffdcc71a0f0 updates Functions CI to install Java 21, start Auth and Firestore emulators, and run the integration test instead of merely echoing that rules compiled.

The suite exercises owner-only private account reads, cross-account and signed-out denial, client-write denial on the account root, backend-only contact credentials, allowed owner preferences, public/discoverable profile reads, private/hidden/malformed public-profile denial, server-owned post denial, and account-deletion lock/retryable recovery behavior.

This is an added validation path, not a passing test result. No emulator was started in this runtime and the suite has not run. The previous GitHub Actions jobs failed before exposing executable steps; the updated workflow must run successfully before this suite can be treated as evidence. No backend deployment, secrets, billing or production data were touched.


### Firestore test-fixture correction — 2026-11-29

**Active source head:** e3c1a9caa884db252f410bb473b54aa8842f48f6

The emulator fixtures for the hidden and malformed public profiles now use usernames within the same 3–20 character bounds enforced by safePublicProfile. This ensures the hidden-profile test isolates discoverability=false and the malformed-profile test isolates the forbidden extra contactEmail field, rather than both tests passing for an unrelated overlong username.

The active branch was re-compared against all nine historical refs after this correction. Branch heads, merge bases, branch-only commit counts and combined compare-path counts are unchanged from the immediately preceding emulator-integration audit. Active-only commit counts increased by one: account/cloud 172; playlist 2,624; playback/Shorts 2,624; integration 93; main 3,544; browser/search 3,544; playlist recovery 2,624; UI recovery 504; VidMate research 3,404. The active tree remains 179 tracked blobs / 33 docs files.

This is a test-fixture source correction only. No emulator test or other automated suite has run yet.


### Emulator environment guard — 2026-11-29

**Active source head:** e0854b86b4a7a9d502cd539dccfc0e9fd25ec8be

The Firestore integration suite now skips only when its explicit opt-in flag is absent. When CI opts in, missing FIREBASE_AUTH_EMULATOR_HOST or FIRESTORE_EMULATOR_HOST is an assertion failure rather than a silent skip. This prevents an incorrectly configured emulator command from appearing green without exercising the rules.

The active branch was re-compared against all nine historical refs. Merge bases, branch-only counts and combined compare-path counts are unchanged; active-only counts increased by one from the previous fixture-correction snapshot: account/cloud 175; playlist 2,627; playback/Shorts 2,627; integration 96; main 3,547; browser/search 3,547; playlist recovery 2,627; UI recovery 507; VidMate research 3,407. The active tree remains 179 tracked blobs / 33 documentation files.

The new guard is source-inspected only. The emulator suite has not run.

## Live reconciliation refresh — 2026-11-30 (active head `d12806ef63c022c1c0a4f7fe14362b3acc264fce`)

The live branch search was paged to completion and returned **10 branches total**. The original six-branch baseline remains present; four later account/cloud, playlist, integration and UI-recovery branches are also included. This refresh compares every historical ref to the exact active head above. The active tree now contains **180 tracked blobs / 33 `docs/` files** after adding the PeerTube verifier and its regression suite.

| Branch | Exact head | Merge base with active | Branch-only commits | Active-only commits | Changed paths |
|---|---|---|---:|---:|---:|
| `feature/mobster-discovery-feed` | `d12806ef63c022c1c0a4f7fe14362b3acc264fce` | — | — | — | — |
| `feature/mobster-account-auth-cloud-data` | `e55da2b65ea4f2f9ef60627c6c55a28c2aef7305` | `0399a0623a607b8b7a4847d7e0997b0403961575` | 64 | 182 | 21 |
| `feature/playlist-single-video-download` | `939791d71ceea7fbae482df67de3df4e0b609ae0` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 39 | 2,634 | 22 |
| `fix/playback-shorts-stability` | `bf049a5c32b3f52259ab696f90e3f4b6b8dde805` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 78 | 2,634 | 26 |
| `integration/mobster-nov27` | `27b80ca7142ee19d0abb15c37529e0106678dba2` | `e20b4bfb1ee737a3e4c204036e374e26c0ef8d00` | 46 | 103 | 12 |
| `main` | `b7241d1e0caded26442caf4c60f2dae78d034686` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 1 | 3,554 | 1 |
| `mobster/browser-search-v1` | `22e39d7d3853c9a65ddc67383a23a43f2ff0868a` | `2542e376c61c8b2c80d794d64fc3e13e9cbcb472` | 8 | 3,554 | 4 |
| `recovery/f8bc40a-playlist-playback` | `16252b78d6ae833ade1b1a61cd94b477ad8a0255` | `f8bc40a346daab090fcaafa7a3bceb46d3ffabf4` | 29 | 2,634 | 21 |
| `recovery/mobster-ui-mockup` | `2f2e470ddb74fb38198ca60aafcb58266660a51d` | `4f53eb8b00e15399d53c3b7befc21ea46700323b` | 24 | 514 | 4 |
| `research/vidmate-apk-analysis` | `59084da5a9b98f8f3ada0abc667d33c7affba146` | `da3fd02f2f3b671beb917ffe0a571247e8a64667` | 6 | 3,414 | 2 |

Branch-only and active-only counts are commit-graph counts from each merge base, not a list of independently portable commits. Changed paths below are the exact files on the historical branch side of each merge-base comparison; they are not missing-file counts. Previously reviewed unique-path decisions remain unchanged: no local-only creator-follow store, duplicate Shorts Activity, old Linux APK script, VidMate analysis workflow, or old browser-first Home implementation was imported.

### Current changed-path inventory

- **Account/cloud (21):** `.github/workflows/android.yml`; `.github/workflows/functions.yml`; `app/src/main/java/com/inzyhere/universalvideoextractor/DiscoverySearchActivity.kt`; `MediaPlaybackCache.kt`; `MobsterApi.kt`; `MobsterExtractionEngine.kt`; `MobsterInstantPlaybackEngine.kt`; `MobsterPlaybackService.kt`; `PlaybackStreamResolver.kt`; `ShortsFeedScreen.kt`; `ShortsPlaybackCoordinator.kt`; `VideoPlayerActivity.kt`; `docs/MOBSTER_GLOBAL_DISCOVERY_IMPLEMENTATION.md`; `docs/MOBSTER_PLAYBACK_DIAGNOSTICS.md`; `firestore.rules`; `functions/api.js`; `functions/api.test.js`; `functions/global-discovery.js`; `functions/global-discovery.test.js`; `functions/index.js`; `functions/package.json`.
- **Single-file playlist (22):** `.github/workflows/android.yml`; `app/src/main/AndroidManifest.xml`; `BrowserActivity.kt`; `DiscoverySearchActivity.kt`; `DownloadOptionsSheet.kt`; `DownloadTaskManager.kt`; `DownloadWorker.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MobsterDesignSystem.kt`; `MobsterPlaybackService.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `VidzapTheme.kt`; `app/src/main/python/feed_bridge.py`; `app/src/main/python/ytdlp_bridge.py`; `docs/MOBSTER_VISUAL_SYSTEM.md`; `scripts/build-apk.sh`; `tests/test_feed_engine.py`.
- **Playback/Shorts stability (26):** `.github/workflows/android.yml`; `app/src/main/AndroidManifest.xml`; `CreatorSubscriptions.kt`; `DiscoverySearchActivity.kt`; `DownloadOptionsSheet.kt`; `DownloadRecommendationWorker.kt`; `DownloadTaskManager.kt`; `DownloadWorker.kt`; `FeedEngagement.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MobsterDesignSystem.kt`; `MobsterPlaybackService.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `ShortsPlayerActivity.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `VidzapTheme.kt`; `YouTubeAccountClient.kt`; `app/src/main/python/feed_bridge.py`; `app/src/main/python/ytdlp_bridge.py`; `docs/MOBSTER_VISUAL_SYSTEM.md`; `scripts/build-apk.sh`; `tests/test_feed_engine.py`.
- **Integration (12):** `.github/workflows/android.yml`; `.github/workflows/functions.yml`; `DiscoverySearchActivity.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MeScreen.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `docs/MOBSTER_COMPLETION_TRACKER.md`.
- **Main (1):** `.github/workflows/firebase-deploy.yml`.
- **Browser/search (4):** `app/src/main/AndroidManifest.xml`; `BrowserActivity.kt`; `HomeDashboard.kt`; `MainActivity.kt`.
- **Playlist recovery (21):** `.github/workflows/android.yml`; `app/src/main/AndroidManifest.xml`; `DiscoverySearchActivity.kt`; `DownloadOptionsSheet.kt`; `DownloadTaskManager.kt`; `DownloadWorker.kt`; `HomeDashboard.kt`; `MainActivity.kt`; `MobsterDesignSystem.kt`; `MobsterPlaybackService.kt`; `SearchBrowserActivities.kt`; `ShortsFeedScreen.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `VidzapScreens.kt`; `VidzapTheme.kt`; `app/src/main/python/feed_bridge.py`; `app/src/main/python/ytdlp_bridge.py`; `docs/MOBSTER_VISUAL_SYSTEM.md`; `scripts/build-apk.sh`; `tests/test_feed_engine.py`.
- **UI recovery (4):** `ShortsFeedScreen.kt`; `VideoDiscoverySection.kt`; `VideoPlayerActivity.kt`; `app/src/main/python/feed_bridge.py`.
- **VidMate research (2):** `.github/workflows/vidmate-analysis.yml`; `docs/vidmate-reverse-engineering.md`.

### Current implementation slice — notification account isolation and target routing

Source commits on `feature/mobster-discovery-feed`:

- `dbfd5a764ddd65b91eb1787deabd4b42919154bc` — notification inbox state now resets when the authenticated UID changes. Each fetch carries an account-generation token so late responses from a previous account cannot repopulate the new account's inbox. Anonymous Firebase users are treated as signed out for notification access.
- `88b679b7f115d280b342159f95388f0f32ca881f` — notification read/delete/pagination and preference writes are guarded by the captured UID and generation. The Android notification-permission result is tied to the UID that initiated it, and account changes clear pending permission/preference state.
- `d2e7100ed92b147f711e0d0b6f918c0d4c8a3f20` — Me routes follow-related notifications to the actor's profile and post-comment/post-like notifications to the recipient's own post. The selected notification ID remains available for the nested inbox highlight after the one-shot parent payload is cleared.
- `cd4e1ba19b0dea9a5515da6001b574b1cddaf86e` — the dedicated bottom-navigation Notifications route now hands the selected notification into Me rather than leaving the root inbox's open callback inert.
- `7b0040009b2039a5122dc2296e8faa8265a30792` — the Me handoff marks the selected notification read with the captured account UID; failure is logged only while that same account remains active.

The change uses the existing notification API, notification entity fields, Me profile lookup and own-post fetch. It does not add a backend route, schema, client-trusted authorization rule, second notification store, or new account credential. It does not modify downloader, extraction, player, Shorts, Pulse verification or media-cache code.

### Static source review and validation boundary

GitHub commit diffs were inspected for all five source commits. Static inspection confirms the UID/generation guards, anonymous-user gate, notification target mapping, parent-to-Me handoff and post-handoff read update. This is source review only: no Kotlin compiler, Compose test, Node/Python suite, APK, emulator or physical-device run occurred. The active commit has no combined status entries, and the available commit-to-workflow lookup returned no workflow runs. Do not treat the empty status response as a pass.

No historical branch was merged, deleted, reset, force-updated or rewritten. No production resource, Firebase secret, billing setting or deployment was changed. The final Android review APK remains OpenCode-only.

**Completion state: incomplete.** Notification navigation/account isolation is implemented in source but not compiler/runtime verified. The full review-build acceptance gate remains open.

### Additional implementation slice — official PeerTube live verification for Pulse

Source changes after the notification slice are the exact commit range `519657ed0064e01db28b8dce3aa98ae2c2ded72e..d12806ef63c022c1c0a4f7fe14362b3acc264fce` (**13 commits, 8 changed paths**). The range diff is limited to:

- `app/src/main/java/com/inzyhere/universalvideoextractor/DiscoverySearchActivity.kt`
- `app/src/main/java/com/inzyhere/universalvideoextractor/MobsterApi.kt`
- `app/src/main/java/com/inzyhere/universalvideoextractor/VideoDiscoverySection.kt`
- `docs/MOBSTER_PULSE_SPEC.md`
- `functions/index.js`
- `functions/package.json`
- `functions/peertube-live-status.js` (new)
- `functions/peertube-live-status.test.js` (new)

The exact inspected end-of-range commits include `73196518198f27cc1de21cf80ab87c9bc960e76b` (canonical lowercase-host enforcement), `6e78cf384ba2e54eeb9cccc69a91dbdf47df2925` (canonical-host regression case), `c4a196fed0763f997b01e90733e55388dd088d11` (Android identity contract comment), `fe4b152c700fd0e841425645720888469c727800` (Pulse spec), and `d12806ef63c022c1c0a4f7fe14362b3acc264fce` (shortUUID/exact-allowlist test). The commit range is the exact SHA evidence for the complete slice; intermediate commit SHAs are not enumerated here.

The native ID format is `<lowercase-host>/<uuid-or-shortUUID>`. Android derives it from an HTTPS `/videos/watch/{id}` page URL and requires the page ID to equal the discovery result ID. The backend validates the exact host against a comma-separated allowlist, constructs the HTTPS API URL itself, sends no user credentials, disables redirects and fails closed for non-public videos, unknown state, malformed data, unlisted hosts and provider/network errors. State `4` is upcoming, state `5` is ended, and state `1` plus `isLive=true` and public privacy `1` is live. Other providers are unchanged.

`PEERTUBE_LIVE_INSTANCE_ALLOWLIST` is not configured by this source-only change. With no exact allowlist, PeerTube Pulse remains `unverifiable`; PeerTube discovery/playback is not disabled. No deployment or production configuration was performed.

### Targeted test evidence

Eight Node tests passed (`8/8`) in a temporary local test directory using a manually staged copy of the fetched adapter and regression cases. The cases cover hostname parsing, canonical host enforcement, URL/path injection rejection, missing/exact allowlists, public GET request shape, no Authorization header, redirect rejection, UUID and shortUUID matching, live/upcoming/ended/VOD mapping, private/mismatched records, HTTP errors and network failure. This was not `npm test` in the repository and does not establish that the checked-in files or the full Functions suite compile/run in the project environment.

The copied Android Pulse identity helper also compiled and passed eight targeted Kotlin checks using `kotlinc` with a temporary `android.net.Uri` stub. Those checks cover non-PeerTube pass-through, canonical PeerTube host qualification, HTTPS/port/IP/user-info rejection, URL-ID mismatch rejection and stable provider hashing. This is a helper-level compile only; it is not an Android Gradle build and does not validate Compose, Android resources, manifest merging, Chaquopy or the complete app source.

GitHub combined status for the active source head remains empty and the available commit-to-workflow lookup returned no workflow runs. No repository-wide Node/Python suite, Kotlin/Gradle app build, Android unit/UI test, APK build or device test was performed. The OpenCode-only APK acceptance gate remains open.