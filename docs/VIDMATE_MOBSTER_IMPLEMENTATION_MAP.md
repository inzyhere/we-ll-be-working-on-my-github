# VidMate-to-Mobster implementation map

This document turns the static findings in VIDMATE_REVERSE_ENGINEERING.md into an implementation sequence. It is a clean implementation plan, not a claim that VidMate's private backend or proprietary source has been recovered.

## What is reusable as an engineering pattern

| VidMate subsystem | Verified client-side pattern | Mobster direction |
|---|---|---|
| Home | Heterogeneous card response, card normalization, sorting and ad interleaving | Keep a typed feed-card layer; keep video metadata separate from resolved streams |
| Shorts | Paginated list, per-item detail/player metadata, cache, engagement calls | Fetch cards first; enrich only active/next items; keep provider cursor and engagement state separate |
| Player | Media3/ExoPlayer, persistent playback service, Cronet datasource, cookies/ranges | Mobster now has a shared Media3 Cronet datasource path, prefers Google Play services Cronet when available, and falls back to DefaultHttpDataSource |
| Extractor | UtProxyCenter + UtProvider host contract | Production Mobster extraction remains on the independent yt-dlp bridge. VidMate's UtProvider adapter is not integrated; its host-service closure is still incomplete |
| Downloads | Multi-part HTTP ranges, per-part validation/recovery, merge state | Port the observable state machine into Mobster's queue with explicit HTTP 200/no-range fallback |
| BitTorrent | Binder service contract, torrent models, tracker config; engine internals not isolated | Mobster now uses libtorrent4j with magnet ingestion, DHT/tracker discovery, sequential mode, pause/resume and per-torrent fast-resume persistence. Real peer-transfer/device validation remains required |

## Implementation order

### 1. Keep the Mobster feed provider boundary
- Discovery providers return normalized candidate metadata: provider, canonical page URL, title, thumbnail, creator, duration, publish time, and provider cursor.
- A candidate is not playable until a resolver returns a media source distinct from the original page URL.
- Keep source-specific authentication/cookies scoped to the provider and local device.
- Rank only on signals actually available. Do not fabricate views, likes, or personalization features absent from public search results.

### 2. Make Shorts a staged pipeline
1. Read the next page from each configured provider.
2. Merge/dedupe candidates and render cached metadata immediately.
3. Enrich player metadata for the visible item and one or two upcoming items only.
4. Start playback only after a valid media source has been resolved.
5. Send like/comment/watch events only through provider-supported APIs and confirm remote success before presenting a synced state.
6. Persist per-provider pagination cursors and cache expiry; isolate a failed provider so it cannot block the whole feed.

### 3. Preserve player/service separation
- The playback service owns the current media item, queue, audio focus, notification and MediaSession state.
- The Compose player owns controls and presentation.
- Use a DataSource.Factory abstraction so Cronet can be tested behind the existing default HTTP implementation.
- Cronet must preserve request headers, cookies, byte ranges, redirects, cancellation and Media3 error mapping. Do not switch the default transport until tests cover these cases.

### 4. Isolate extractor research
A VidMate-compatible extractor bridge would need, at minimum, implementations for context, HTTP requests, preferences/config, persistent storage, JS/WebView execution, sign/token data and message-broker callbacks. Start with one public test URL and one getVideoInfo(Detail) call in an isolated module. Do not merge it into production until it works on a real Android device, survives process recreation, and has a clear dependency/license inventory.

### 5. Port download semantics independently
- Model each HTTP part with requested byte range, expected length, file offset, current bytes and state.
- Validate 206 Partial Content and Content-Range; if a server returns 200 OK, discard parallel-range assumptions and restart as a single stream rather than corrupting the output.
- Recover missing/truncated part files and reconcile total size before merge.
- Keep audio/video/subtitle tracks as separate task artifacts until a verified mux step succeeds.
- For BitTorrent, select a real library and explicitly test magnet parsing, metadata fetch, tracker/DHT discovery, piece verification, selected-file priorities, pause/resume, storage permissions and process death.

## Exit criteria before calling the port complete
- Home and Shorts load more than one provider and keep loading when one provider fails.
- Every card has either a real thumbnail or a deliberate placeholder; no source webpage is passed to Media3 as a stream.
- Playback is verified for each claimed provider with public and authenticated test cases, with failures reported honestly.
- Playback state survives backgrounding and process recreation within Android's execution rules.
- Downloads survive network changes, app restarts and partial-file recovery; parallel range behavior is tested against servers with and without range support.
- BitTorrent tests verify actual peer transfer and piece hashes, not merely task creation.
- The final APK is built by CI, its artifact is checked, and the installed build is tested on a physical device.

## Current evidence boundary
Static APK analysis has identified VidMate's client models, service operation names, host dependencies and several call paths. It has not recovered the server-side recommendation algorithm, proven that VidMate endpoints remain live, recovered the complete torrent engine, or validated a transplanted component at runtime. The Mobster work should proceed through compatible interfaces and independently implemented behaviour unless and until a component's reuse rights, dependency closure and runtime operation are all verified.

## Cronet implementation status

Mobster now declares `androidx.media3:media3-datasource-cronet:1.6.1` and `com.google.android.gms:play-services-cronet:18.1.1`. `MediaPlaybackCache` creates one shared Cronet engine using `CronetUtil.buildCronetEngine(context, null, true)`, preferring the Google Play services provider, and retains `DefaultHttpDataSource` as a fallback when the provider is missing or datasource construction fails. The cache remains shared and bounded. This is source-level integration; CI compilation and runtime provider selection still need confirmation on a physical device without assuming every Android distribution has Google Play services.

## BitTorrent fast-resume implementation status

Mobster now saves each torrent's libtorrent fast-resume data through `TorrentHandle.saveResumeData()` and `SaveResumeDataAlert`, serializes it with `AddTorrentParams.writeResumeDataBuf()`, and restores it through `libtorrent.read_resume_data_ex()` plus `SessionHandle.asyncAddTorrent()`. Session/DHT state is stored separately; it is not confused with per-torrent verified piece state. Pause and sequential-download preferences are persisted separately. Shutdown requests resume data and waits briefly for the async alerts before stopping the session. If a resume file is absent or invalid, Mobster re-adds the magnet so libtorrent can check existing files instead of trusting invalid resume metadata.

The service is started from the visible Downloads screen and handles Android's `dataSync` foreground-service timeout by saving state and stopping. On Android 14+, Mobster now schedules a `JobScheduler` user-initiated data transfer job from the visible Add magnet / Resume action. It displays a job notification and lets Android manage long-running transfers without using the `dataSync` foreground-service six-hour budget. On Android 13 and older, the foreground-service path remains. UIDT jobs can still be stopped by system health/quota rules; the service saves fast-resume state and offers a visible Resume action.

## What cannot be recovered from the APK alone

- VidMate's private server-side recommendation weights/model and production data are not embedded in the client package. Mobster's on-device ranker is an independent, explainable recommender using local watch/search/reaction signals and available YouTube library interests; it is not a copy of VidMate's algorithm.
- The complete Tencent Shadow runtime and host-service dependencies are not a self-contained Android library. A production transplant would require the full licensed runtime and host implementation, not just the obfuscated plugin archive. Mobster currently avoids loading VidMate's plugin and uses its independent yt-dlp extractor.
- A static APK cannot prove that private API endpoints are currently live or reveal server credentials, user-specific feed payloads, or server-side code.

## Remaining acceptance tests

- Build the current branch and inspect the APK artifact after the fast-resume and Cronet changes.
- Run a real public magnet transfer, pause/resume it, kill the process, relaunch, and verify that already-completed pieces are retained after fast-resume restoration.
- Verify Cronet provider selection on a Google Play-enabled device and HTTP fallback on a device without a suitable provider.
- Run public and legitimately authenticated test URLs for each provider Mobster claims to support; browser cookies are now passed to the active extraction request and encrypted with Android Keystore when a queued transfer needs them. Record provider-by-provider outcomes rather than generalizing from one success.
- Test Android 15+ dataSync timeout, verify resume data was written, and restart the transfer from a foreground user action.
- Run the extractor integration against yt-dlp independently of VidMate; do not label the VidMate UtProvider port complete until its complete host interface is implemented and exercised on-device.


## Authenticated browser extraction and cookie handling

The browser's WebView cookie jar is now passed to the active extractor request through the existing request-header bridge. For downloads that must resume later, cookie material is stored in a separate AES-GCM encrypted file using a non-exportable Android Keystore key. WorkManager input data and plain-text request-header JSON contain no cookies. The worker decrypts cookies only when starting a transfer and removes encrypted cookie material on successful or terminal completion. If the Keystore key is unavailable or decryption fails, extraction falls back without cookies rather than exposing secrets.

## Recommendation ranking hardening

The local recommender consumes only observed signals: watched duration/completion, search queries, likes, dislikes, skips, saves, creator/topic affinity and the optional YouTube library profile. It reranks for platform diversity and handles malformed public metrics defensively. This is Mobster's own baseline, not VidMate's private model. Tests cover cross-platform YouTube interest signals, blocked URLs, positive history and malformed metadata.
