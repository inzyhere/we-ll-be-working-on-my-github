# VidMate 6.0302 static reverse-engineering notes

**Status:** APK verified; host APK decompiled; embedded Shadow plugin recovered. Apktool produced the plugin's complete Smali/resources; JADX generated Java for most classes but reported 267 decompilation errors. Feature analysis is ongoing; the first two Mobster parity improvements are implemented on the feature branch and awaiting Android build verification.

## Binary identity

- Candidate file: `vidmate_v6.0302_20260911110128_encrypt.apk`
- Android package from decoded manifest: `com.video.fun.app`
- Host application class: `com.nemo.vidmate.MyApplication`
- Plugin version in bundled config: `60302`
- APK size: `35,305,241` bytes
- APK SHA-256 (verified on runner): `4fe910de0ad764db6ef78a2dbba2ecebf2a60073c32a97228c4ebf9302d41ed2`

## Verified host/plugin architecture

This is not a monolithic APK. The host embeds Tencent Shadow as a dynamic plugin host. The manifest declares proxy activities for the plugin's main, search, browser, detail, share-webview, and player screens. The host delegates these activities to the plugin runtime.

Relevant host code recovered by JADX:

- `com.nemo.vidmate.update.b` — main-process plugin initialization workflow.
- `com.tencent.shadow.core.manager.installplugin.PluginConfig` — parses plugin config, part keys, file name, hash and version.
- `com.tencent.shadow.core.manager.installplugin.UnpackManager` — plugin unpack/install support.
- `com.tencent.shadow.core.manager.installplugin.encrypt.DecryptManager` — selects decryptor by configured encryption type.
- `S1.e` — registers the VidMate decryptor and coordinates use of the bundled plugin.
- `I1.a` — implementation of the host-registered `xor` decryptor.
- `com.nemo.vidmate.update.b.f(...)` — copies the configured embedded asset to a temporary APK, decrypts it, installs the plugin and updates the plugin config.

The host's plugin manager uses the `vidmate` part key and Tencent Shadow's plugin class loader. The plugin runtime can load its classes and components without declaring all of them as normal host application components.

## Embedded plugin recovery

The host's `assets/config.json` identifies the plugin:

```json
{
  "plugins": [{
    "partKey": ["vidmate", "remote", "core"],
    "pluginVersion": "60302",
    "apkName": "4672692053",
    "hash": "597C1F34C580CB607F79A957A42DCF60",
    "abi": "arm-v78a",
    "encryptType": "xor",
    "encryptParams": "1207"
  }]
}
```

The host decryptor applies a repeating single-byte XOR key derived from the integer `encryptParams`. Its low byte is `1207 & 0xff = 0xB7`.

Applying that transformation to `assets/4672692053` produces a valid APK/ZIP:

- ZIP integrity test: passed (all 4,930 entries checked).
- Decrypted payload MD5: `597C1F34C580CB607F79A957A42DCF60`, matching the MD5 recorded in VidMate's own config.
- Decrypted payload SHA-256: `24f6f998e6d987634f92ffc878744946d6cef6d4f46788c7b01298c1bc2f5534`.
- Primary DEX files: `classes.dex`, `classes2.dex`, `classes3.dex`, `classes4.dex`, `classes5.dex`.
- Additional DEX in plugin assets: `assets/ht_resource/app_dex_10000020.dex`.
- Native libraries include `libvidmatecodec.so`, `libapkpatch.so`, `libun7z.so`, `libmmkv.so` and other vendor/runtime libraries.

This confirms that the large encrypted host asset is the actual feature plugin, not random data or a plain media cache.

## Browser and extraction architecture (verified in plugin code)

### Built-in browser and media handoff

The plugin's browser is a WebView-based browser (com.nemo.vidmate.browser.PageBrowserJS) with cooperating capture paths:

- A DownloadListener receives browser downloads, examines MIME type and filename/extension, and forwards eligible direct downloads to VidMate's download manager.
- The WebView client listens to navigation and page lifecycle events.
- On completed pages it injects a JavaScript check named vid_mate_check(); the browser bridge can set whether a page has a downloadable item and run page-specific injected scripts.
- shouldInterceptRequest has URL-string and WebResourceRequest variants. Requests can be handed through a content-interception layer before falling back to WebView's normal request handling.
- The browser carries page context into extraction/download, including the referring page URL and WebView user-agent. Extracted VideoItem records are augmented with source/page metadata before presentation or queueing.
- Browser downloads and embedded media extraction are separate routes: normal attachment/file downloads use DownloadListener; embedded/streaming media uses page-specific JavaScript and the get-video client.

This is an app-owned WebView with VidMate-controlled scripts and interceptors, not unrestricted capture of every browser's traffic.

### Format discovery and playlist selection

- VideoGetInfoClient builds a list of VideoItem variants from the current extractor result model.
- It preserves source metadata such as referrer, origin page, extractor context and user-agent on each item.
- The UI can select one or multiple format entries. Selected entries are added to the download manager, and existing paused/failed tasks can be resumed rather than silently duplicated.
- PlayListGetInfoClient is a dedicated multi-item path. It resolves each playlist entry against available item/format models and can return multiple downloadable items.
- The browser can also submit an ordinary direct media URL to the same task manager without a site-specific playlist result.

### Extractor service boundary

The feature APK contains a separate extractor service implementation under com.heflash.feature.extractor:

- ServiceClientImpl delegates named service calls into the extractor service context.
- The API layer exposes host services for HTTP requests/responses, data-source calls, stream-format lookup, configuration, network/environment data and logging/events.
- HostDataSourceService is wired back to VidMate's native IUtInterface.requestData bridge. At least part of the extractor stack uses an app-controlled service/data backend; it is not just a self-contained list of hard-coded site extractors.
- The bridge's named request surface includes search, video/shorts lists, playback initialization/player information, related/next video, playlist detail and trending/explore data.
- A separate DexClassLoader path checks for ServiceClientImpl, indicating support for an additional dynamically loaded extractor/player component. The full remote module behaviour remains unverified.

The extractor package is heavily obfuscated. JADX's Java output is partially incomplete, so opaque method bodies and call graphs require Smali cross-checking.

## Download manager and media processing (verified)

VidMate has a task manager and service boundary rather than handing every selected format directly to one foreground request:

- DownloadService is a bound/foreground service. Main and remote processes use separate manager implementations and callback delivery.
- com.nemo.vidmate.download.service.aaaa is the central coordinator. It persists unfinished and completed task lists in separate stores (vl and vlDone) and reconstructs task state on startup.
- Task states include pending, downloading, paused, failure, done and wait-for-Wi-Fi. The manager exposes add/list/pause/resume/pause-all/resume-all/delete/retry/rename operations.
- Normal active-task concurrency defaults to two. A remote setting is clamped to one through six.
- Direct-file downloads use multiple byte-range parts when the server supports stable range requests. The model tracks per-part progress, downloaded bytes, expected size, resume offsets and validators. Unsupported ranges or inconsistent file sizes can reset the task rather than append incompatible bytes.
- Failed downloads have an automatic retry path with refresh identifiers and bounded retry behaviour; Wi-Fi-only mode can pause tasks.
- VideoTask models separate video/audio paths, audio/video sizes, subtitle paths, merge state, SABR method and M3U8 state.
- CombinTask uses VidMate's native VidmateCodec library for audio/video muxing, M3U8 merging and audio conversion (including M4A/video-to-MP3 operations).
- The APK also contains a BitTorrent implementation, which is a separate feature and not required for Mobster's mainstream media extraction.

## Player architecture (verified at a high level)

- NewPlayerActivity hosts online/local player UI and can open completed downloads or URL/stream routes.
- A separate MainPlayer Android service owns a persistent player/session lifecycle and is bound through a local binder.
- The player tree includes ExoPlayer-derived code, local media playlists and YouTube/SABR-specific data-source implementations.
- Download-time M4V/M4A combination and media playback are separate code paths; VidmateCodec is not necessarily used to decode every playback stream.
- Some YouTube paths use custom SABR handling. This is not a generic extraction mechanism for all websites.

## Mobster comparison (based on current feature branch)

| Capability | VidMate 6.0302 evidence | Mobster current implementation |
|---|---|---|
| In-app browser | App-owned WebView, page scripts/bridge, request interception, download listener, referrer/user-agent context | WebView detection now carries an allowlisted User-Agent, Referer, Origin, Accept and Accept-Language context into analyzer, player and queued downloads; cookies/auth are explicitly excluded |
| Extractor | Separate service-client/data-source boundary and extractor runtime, partly dynamically loaded and backed by native app services | Bundled yt-dlp Python bridge; site support depends on yt-dlp and public access |
| Format UI | Multiple variants and multi-selection; separate playlist client | Single-video quality picker remains; playlist items are analyzed individually and each receives its own default quality ID |
| Playlist | Dedicated playlist extraction/selection path | Common YouTube list, /playlist, SoundCloud /sets and /albums URLs are inspected; up to 30 flat entries are selectable, then each selected item is analyzed before queueing |
| Queue | Persistent task state, explicit manager API, retry/Wi-Fi handling, concurrent tasks | WorkManager jobs with foreground notifications, pause/resume and retry; playlist selection enqueues separate jobs; safe request-context files now survive pause/resume |
| Segmentation | Parallel range-part model with resume offsets and validators | Three-part byte-range fallback only for ordinary direct files; yt-dlp handles other formats/fragments |
| Audio/video | Separate audio/video task files and native merge/conversion operations | yt-dlp combined/separate format selection and FFmpegKit stream-copy merge |
| Subtitles | Subtitle file/path/state represented in download task | Native player exposes VTT, SRT, TTML and ASS/SSA tracks when the extractor provides public subtitle URLs; persistent subtitle sidecar downloads are still missing |
| Playback | Separate online/local player flows, persistent player service and YouTube/SABR paths | Media3 player with yt-dlp-resolved streams; YouTube iframe player fallback; no verified device parity |

This comparison is source-code architecture analysis, not a claim that every VidMate feature was exercised at runtime. The browser-context handoff uses a deliberately limited header allowlist. Session cookies are handled separately through encrypted local storage; authorization and proxy credentials are not forwarded. Playlist selection is implemented for common URL patterns, but remains a bounded best-effort flow: it is not a replica of VidMate's dedicated extractor service or remote playlist backend, and individual items can still fail independently. The download options sheet now supports selecting multiple extracted formats and queues each as an independent WorkManager job, preserving a separate job directory and request context for each selected format. WorkManager progress and terminal results now retain the allowlisted request-context file reference; the Downloads screen and notification actions use one shared work identity, and manual retry/resume preserves the original Referer/User-Agent context. Terminal failures retain that context for a user retry, while successful completion and cancellation clean it up. Playlist queueing now honors the user's configured default quality (including audio-only and target-resolution selection) instead of always choosing the extractor's best default. The native player also maps ASS/SSA subtitle tracks into Media3 and labels tracks using extractor-provided language/name metadata; subtitle URLs are accepted over HTTP or HTTPS. These remain incremental interoperability improvements: Mobster still does not provide per-playlist-item manual multi-format selection or a full replica of VidMate's native task manager. Remaining large gaps include VidMate's separate extractor/service backend, true multi-format selection across all playlist items, SABR-specific playback, native codec parity, and exhaustive device-tested platform support.



## Mobster implementation changes informed by this analysis

The Mobster feature branch now includes these changes (CI verification is running for the newest commits; device-level validation remains outstanding):

1. **Browser request context** — BrowserActivity captures an allowlist of User-Agent, Referer, Origin, Accept, Accept-Language and Cookie for app-owned WebView requests. Cookies are separated from ordinary headers and encrypted at rest with an Android Keystore AES-GCM key before being attached to a queued download; Authorization, proxy credentials and arbitrary headers are excluded.
2. **Safe propagation** — The filtered JSON context is carried into SearchActivity, yt-dlp analysis, feed/player resolution and DownloadOptionsSheet. The same context is persisted beside the WorkManager job and supplied to the background downloader.
3. **Credential handling** — Cookies may be forwarded only from Mobster's own WebView for the corresponding media request; queued cookies are encrypted at rest and decrypted inside the worker. Authorization, proxy credentials and arbitrary headers are excluded. Ordinary header values are allowlisted and sanitized.
4. **Pause/resume correctness** — The worker no longer deletes the persisted request-context file when it returns a paused state. Resume can therefore retry the same protected-by-origin public media URL with its original non-sensitive request context.
5. **Playlist selection** — A bounded flat extractor returns at most 30 playlist entries for common playlist/album URL patterns. The user can select/deselect items; Mobster analyzes each selected item concurrently (maximum three at once), applies the configured default quality where available, and enqueues separate WorkManager jobs. Failed entries remain selected so they can be retried.

These are independently implemented interoperability improvements, not copied VidMate code. CI success will prove compilation/package integrity only; on-device browser extraction, playback, pause/resume and playlist smoke tests are still required.

## Host capabilities visible from manifest

The host declares storage, network, notification, wake-lock, overlay, package-install and foreground-service related permissions. This is a component/permission inventory only; a manifest permission does not prove that a particular feature works or is used during every session.

## Toolchain and reproducibility

- JADX 1.5.7 (release archive SHA-256 checked)
- Apktool 3.0.3 (JAR SHA-256 checked)
- APK integrity verified before decompilation.
- GitHub Actions analysis run: [44631826715](https://github.com/inzyhere/UniversalVideoExtractor/actions/runs/44631826715)

## Next analysis tasks

1. Finish Smali cross-checks for obfuscated extractor and player call paths; JADX output has known decompilation errors.
2. Trace the plugin's browser-to-extractor request lifecycle, including page scripts, service calls and playlist/format response models.
3. Compare download-task persistence, retry, segmented range recovery, merge and subtitle flows against Mobster's WorkManager implementation.
4. Build a unified download queue/history surface with per-task progress, retry, pause/resume, cancellation and recovery after process death.
5. Expand format selection to playlist-wide per-item quality choices and improve size/container compatibility reporting.
6. Trace player session, subtitle and audio/video data-source paths; add independent equivalents where public formats permit.
7. Run focused Python/Kotlin tests and Android CI, then perform real-device smoke tests for browser capture, extraction, downloads, merge, pause/resume and playback.

This is interoperability-oriented analysis of application behaviour and architecture. It does not reproduce proprietary source in Mobster or attempt to decrypt DRM-protected streams.


## Focused source trace: service lifecycle, native media tasks, torrent and Shorts

This section records a second-pass inspection of the recovered plugin Java output. JADX names in this build are heavily obfuscated; where the source does not expose a behaviour, that uncertainty is called out rather than inferred.

### DownloadService lifecycle

Recovered class: `com.nemo.vidmate.download.service.DownloadService`.

- Extends `CompactShadowService`, not Android's plain `Service`. This is part of the Shadow plugin runtime integration.
- Creates a per-instance UUID and records bind/rebind lifecycle events.
- Reads `filesDir/download_process` to distinguish the `main` and `remote` process roles.
- In the `remote` process it instantiates a dedicated manager implementation; the bound Binder returned by `onBind` is that manager object.
- Foreground notification work is action-driven: `ACTION_START_FOREGROUND` carries downloading/completed counts; `ACTION_STOP_FOREGROUND` removes the foreground presentation.
- The `main` process returns service restart mode 2 (`START_NOT_STICKY`); the other process returns 1 (`START_STICKY`). This is a deliberate split, not one universal restart policy.
- Teardown notifies the remote manager, removes foreground state and calls plugin lifecycle hooks.

**Mobster implication:** keep the task coordinator independent from Android service lifetime. The service should be a thin lifecycle adapter; process restoration belongs to the durable task store and scheduler. Mobster's current torrent service/UIDT split already follows this separation in broad shape, but the native engine still needs device testing for stop/restart and process-kill recovery.

### Native conversion and merge task

Recovered class: `com.nemo.vidmate.download.service.CombinTask`.

- One task instance gets a UUID token. A synchronized section around a shared native-library path serializes work.
- It registers its listener by token before invoking the codec, then reports a result code/message and removes the listener entry.
- Operation selector values route to distinct native operations: M4A-to-MP3, video-to-MP3, M3U8 merge, generic FFmpeg execution, and M4V+M4A-to-MP4 combination.
- The M3U8 operation calls `VidmateCodec.getInstance().mergeM3U8(...)`; the other operations also call the same native codec facade.
- Stop invalidates the task token, calls the native codec's stop operation when work has started, and waits briefly for native cancellation to settle.
- The class exposes a callback for start/result and a configurable audio bitrate (default 128k).

**Important dependency boundary:** this Java task wrapper is not the codec. The actual muxing/merge/conversion implementation is in the native `libvidmatecodec.so` library and related runtime dependencies. Porting the wrapper without the compatible native binary/API would not reproduce the feature. Mobster's FFmpeg-based merge/conversion remains the clean independent implementation unless a licence explicitly covers the native library and its ABI/dependencies.

### BitTorrent evidence and limits

Recovered package: `com.nemo.vidmate.download.bt.core`.

- `Torrent` is a Parcelable task/model object, not the BitTorrent engine. It carries the associated VideoItem, ID, torrent descriptor path, download directory, selected file path/list, display name and state flags including sequential download, finished, paused and metadata-fetching.
- Equality/hash identity is based on the torrent ID; ordering is by display name.
- `TorrentMetaInfo` is a Parcelable metadata model constructed from a descriptor string and throws decode/I/O errors. It exposes file-list and metadata accessors; the companion `BencodeFileItem` models individual files.
- The recovered package also includes state parceling and typed errors for decode, link fetch, insufficient free space and file-already-exists cases.
- The recovered source package contains only these model/metadata/state classes and exceptions. The actual swarm/session engine implementation is not present in this recovered Java package; it may be native, delegated to another runtime/library, or represented in Smali/other modules. It would be inaccurate to claim that this source trace has revealed VidMate's complete torrent engine.

**Mobster implication:** libtorrent4j is already a concrete native engine, whereas the recovered VidMate Java here mainly documents the app-facing task model. Compare state semantics and file-selection UX; do not replace a functioning libtorrent session with guesses based on the Parcelable model.

### Persistent player service

Recovered class: `com.nemo.vidmate.vplayer.watch.service.MainPlayer`.

- Also extends `CompactShadowService` and is a bound service with a local Binder.
- The Binder holds a `WeakReference<MainPlayer>`, avoiding a strong Binder-to-service retention cycle.
- The service owns references to the player/queue-facing components, initializes them in `onCreate`, accepts play-queue/action intents in `onStartCommand`, and handles bind/unbind/rebind.
- Lifecycle hooks include task removal, low-memory and trim-memory callbacks, plus explicit stop/close behaviour.
- The service logs startup cost and queue-null cases; its startup path is not equivalent to merely creating an Activity-scoped player.

**Mobster implication:** retain one playback owner (Media3 service/session) and make Activities/Compose screens clients. Audit queue restoration, audio focus, media-button routing, task removal, memory pressure and service recreation rather than introducing a second competing player service.

### Shorts entry point (what the recovered class proves)

Recovered class: `com.nemo.shorts.impl.entrance.ShortsActivity`.

- It is a thin Activity entry point. It accepts a Parcelable `ShortsLaunchParams`, creates a Shorts fragment through a factory, and places it into a fragment container.
- It registers a back callback, subscribes to a suspend-ball/event-bus update, and forwards those events to the fragment.
- It saves/restores the launch parameters across Activity recreation and notifies the event-bus component on create/destroy.
- It calls an earn-cash/video-detail timing component on entry.
- This class does **not** reveal the recommendation algorithm, feed ranking, prefetch strategy, gesture implementation or media-player internals. Those live in the fragment and other Shorts modules and require separate call-graph tracing.

**Mobster implication:** this Activity alone is not evidence of a recommendation engine. Continue tracing the fragment, adapter/pager, data repository, player holder, paging/prefetch and event models before drawing conclusions about VidMate's Shorts feed. Mobster's own recommendation_engine.py and feed_bridge.py remain independently implemented and should be evaluated with latency, cache-hit, first-frame and swipe-through metrics.

### Second-pass confidence ledger

| Area | What is directly verified | What remains unverified |
|---|---|---|
| Download service | Bound service, process-role split, action-based foreground notification lifecycle | Full coordinator internals and all process IPC semantics |
| Codec pipeline | UUID task wrapper, operation dispatch, callback, cancellation; native codec dependency | Native ABI, codec internals, exact supported stream/container matrix |
| BitTorrent | Parcelable task state, bencode metadata model, file/error models | Actual swarm engine, trackers/DHT, peer policy, piece scheduling and resume implementation |
| Player | Bound persistent service, weak Binder reference, queue/action lifecycle hooks | Full player engine internals, buffering policy, SABR path and exact session integration |
| Shorts | Activity-to-fragment launch and lifecycle/event wiring | Feed data source, ranking, paging, prefetch, gestures and playback internals |



### Download coordinator and task model: deeper trace

The earlier high-level summary can now be made more specific from `com.nemo.vidmate.download.service.aaaa` and `VideoTask`:

- `aaaa` is a singleton-style coordinator (double-checked synchronized construction) with separate in-memory collections for active/in-progress and completed tasks. Its public/remote-facing methods expose list/index access and operations for retry, pause-all, resume-all, remove and task-state updates.
- The coordinator tracks a configurable active concurrency limit. It reads `@dtc`, accepts values 1–6, and falls back to 2 when unset/out of range.
- Pause-all transitions DOWNLOADING, PENDING, WAIT_WIFI and FAILURE tasks to PAUSE, stops/removes active worker instances, updates persistence and emits task callbacks.
- Resume-all iterates the in-progress task collection and routes each item back through the coordinator's resume path.
- A Wi-Fi policy gate sets tasks to WAIT_WIFI with a user-facing connecting message instead of starting network work. The worker is asked to stop and the task remains in the manager's in-progress collection.
- Failure recovery is not a blind infinite retry: one path checks a refresh identifier and caps it at five; another JavaScript/extractor refresh counter is also capped at five. A resume-mode setting can disable automatic retry.
- The manager exposes a task-state callback boundary and posts task snapshots through a Handler/message path. The bound service returns a manager Binder, while a callback Binder list is maintained separately.
- The recovered source has explicit torrent-state list plumbing, but the method in this coordinator currently returns an empty list. That is further evidence that the Java model package does not expose a complete torrent backend in this build.

The `VideoTask` model is substantially richer than a simple URL/progress record:

- It stores separate video and audio byte counts/paths, downloaded size, speed, last/current state, retry metadata, merge state, analysis state, and a multi-part progress structure.
- It stores subtitle and temporary subtitle paths, whether M3U8 can be played, whether a merge is required, and a distinct download-method flag for SABR.
- For split A/V downloads, progress and current URL/path switch to the audio leg during the combine phase; total size accounts for both legs.
- The parcel model includes a `DownloadingPartList` plus per-part state, making range-part progress part of task persistence/UI state rather than a transient network statistic.
- The task's update method copies all relevant transfer, format, split-stream, part-list, merge, analysis and state fields from a worker snapshot into the manager-owned task.

**Mobster parity gap to close:** a single WorkManager request per output file is serviceable, but it does not yet provide VidMate's full task-state model. The next independent improvement should be a durable domain-level download record that distinguishes resolving, queued, waiting-for-Wi-Fi, downloading, merging, retryable-failure, paused, completed and cancelled states; records per-segment progress/validators; and retains audio/video/subtitle child-artifact metadata. WorkManager should execute that state machine, not be the state machine itself.

## Focused trace: actual range downloader and browser request chain

This section is based on the recovered 6.0302 plugin's JADX Java output, with the critical request/response path cross-checked against the recovered Kotlin coroutine decompilation. JADX contains known control-flow/decompilation errors, so details below are limited to code paths visible in the model and request-worker code.

### VidMate range-download pipeline

The app-facing worker is not the DownloadService coordinator itself. The trace identifies a distinct coroutine process chain:

1. aavT.aaab is the per-download pipeline coordinator. It owns the MTVideoTask, builds an ordered list of processing stages, and starts them through a process/pipeline runner.
2. For the ordinary download path, it schedules a preparation stage (aavW.aaak), the download-resource stage (aavW.aaad), and follow-up stages for metadata/captions and post-processing. Separate paths are used when the item is already a playable M3U8 resource.
3. aavW.aaad (recovered Kotlin debug name: DownloadResProcess) constructs/updates VideoTask.DownloadingPartList, chooses concurrency and starts asynchronous work for each unfinished part.
4. aavW.aaaj is the per-part HTTP transfer worker. It builds a request context from VideoItem metadata, including resolved URL, referrer, user-agent, optional POST body, identity encoding, timeout values, check type and additional request headers.
5. The worker supplies a byte-range object when HTTP range is enabled and the part has a valid start/end window. It accepts HTTP 200 or 206; other statuses enter typed failure handling.
6. It reads response bytes in a loop, writes through a random-access file abstraction under a per-output lock, and updates the part's current position. The part model stores current position, start, end, optional per-part URL/path/type and last DownloadException.
7. The manager chooses range mode only when getEnableHttpRange() is enabled, expected aggregate size is positive, and the probe/model indicates range capability. A thread_count override is honored; otherwise it derives a default from network/device conditions and stores the chosen count on the VideoItem.
8. A special one-thread case may expand to the number of pre-existing parts when per-part URL/path/type metadata requires it. This is not simply a fixed number of HTTP connections.
9. Part failures are typed. Unknown-host, connect, socket-timeout and socket errors map to retryable network errors; 401/403 map to access failures; HTTP 416 resets cached video/audio size/length metadata; storage-full and generic file I/O errors have separate codes.
10. Retry policy is delegated to a retry-policy object and bounded by task-level retry counters/refresh identifiers. The code does not treat every failure as an infinite network retry.

The important distinction from Mobster's current direct-file implementation is that VidMate's range parts are first-class task objects. Their progress offsets and part-specific URLs/paths are persisted with the Parcelable task snapshot. Its pipeline also separates preparation, transfer, captions and merge stages. Mobster currently persists a JSON manifest plus part files for direct media, while yt-dlp owns fragment recovery for adaptive formats; it does not yet expose a single domain record that models all child artifacts and processing stages.

### Mobster range downloader audit

Current Mobster implementation was inspected in app/src/main/python/ytdlp_bridge.py and DownloadWorker.kt:

- Ordinary direct media uses a byte-zero probe and requires a valid 206 Content-Range: bytes 0-0/total before entering segmented mode.
- It forces Accept-Encoding: identity, scales concurrency between two and four workers based on file size, and persists URL/size/ETag/Last-Modified/part-count in an atomic JSON manifest.
- Each part resumes from its existing file length, sends a Range request and If-Range validator, checks 206, identity content encoding, numeric Content-Range, expected start/end bounds and remote total size, and retries interrupted requests up to four attempts.
- If the remote file identity/size changes or the server stops honouring range semantics, Mobster deletes the segmented fragments and falls back to yt-dlp's ordinary downloader instead of concatenating incompatible bytes.
- Assembly is written to a temporary file and only renamed to the final output after the final byte count equals the probed total.
- yt-dlp handles non-direct formats with continued downloads, five retries, five fragment retries, three file-access retries and three concurrent fragment downloads.
- The Kotlin worker preserves the job directory and encrypted browser-cookie file across WorkManager retry/pause, and only removes request context on terminal completion/cancellation/failure.

Verified gaps / follow-up work:

1. Mobster's range manifest records remote validators and part sizes, but its task UI still receives only aggregate progress. It does not persist an explicit per-part state/error/validator snapshot in the app's durable task model.
2. Range segments are not explicitly fsync'd at each checkpoint. A process kill can leave the last write buffered; the next run uses the actual file length and requests the remainder. A targeted process-kill test is needed before deciding whether forced fsync is worth the flash-write cost.
3. The downloader only resumes partial segments when a stable ETag or Last-Modified validator exists. Without either, it correctly discards partial bytes and restarts rather than risking mixed representations.
4. The range implementation has no dedicated automated HTTP fixture tests in the current test tree for ignored Range, mismatched Content-Range, changed ETag, truncated response, 416, process death and resume. Add these before changing transfer semantics.
5. The existing Kotlin retry ceiling is separate from the Python segment retry ceiling. Tests should verify the combined retry budget and ensure typed access/verification failures remain terminal rather than consuming the network retry budget.

No downloader implementation was changed in this trace-only commit. The current range path already has several important safety checks; a code change should follow focused fixture tests, not replace those checks with a speculative clone of an obfuscated implementation.

### Browser-to-extractor lifecycle (additional source trace)

The recovered PageBrowserJS WebViewClient confirms a layered lifecycle:

- The browser owns a WebView and a custom WebViewClient/WebChromeClient pair, plus a JavaScript prompt bridge. onJsPrompt forwards prompt messages to a bridge handler with the WebView, current page URL and prompt arguments.
- onPageStarted resets/updates navigation state, records the start timestamp and current page URL, resets page-specific extraction state, and notifies page observers.
- onPageFinished updates browser/page state, calls the page observer, runs page-finished processing, injects the browser's page-check JavaScript, and invokes multiple page/extraction lifecycle hooks.
- The browser has a separate JavaScript injection/evaluation path; a page-resume callback is invoked when the WebView resumes.
- Both legacy string and modern WebResourceRequest overloads of shouldInterceptRequest are implemented. The modern overload routes requests through a browser resource/interception service and can wrap HTML responses before returning them to WebView.
- shouldOverrideUrlLoading records main-frame navigation and gives a login/interception layer first refusal before normal WebView handling.
- The browser's onReceivedError path records network failures and informs page observers. Renderer-process death is explicitly handled by resetting/recreating the Shadow WebView rather than treating it as an ordinary page error.
- VideoGetInfoClient is a distinct extraction client; it is not itself the WebView. The browser/page bridge and the extraction client communicate through page/extractor models and the host service boundary documented above.

Mobster's current BrowserActivity has the right basic separation—WebView callbacks detect candidate media, then SearchActivity/VideoPlayerActivity receives a URL and a filtered request-context snapshot—but it is not a full equivalent of VidMate's JS prompt bridge or page-script lifecycle. Its current onPageFinished query only inspects DOM video elements, while shouldInterceptRequest detects likely media requests. This is a simpler, deliberately constrained implementation. Next safe improvements are lifecycle-scoped candidate deduplication, MIME/response validation, redirect-aware request context, and explicit renderer-process recovery. Do not forward arbitrary WebView headers or attempt to capture traffic outside Mobster's own WebView.

### Current Mobster recovery audit: torrent and playback

The current feature branch was re-read in MobsterTorrentEngine.kt, DownloadTaskManager.kt and MobsterPlaybackService.kt:

- Torrent tasks are persisted as info-hash + magnet/descriptor path, with paused and sequential ID sets. Descriptor files are copied into app-private storage.
- Fast-resume blobs are written from libtorrent's SAVE_RESUME_DATA alert, restored through read_resume_data_ex, and rejected/deleted if invalid. When no valid resume blob exists, the magnet or saved descriptor is re-added so libtorrent can recheck existing payload data.
- The ADD_TORRENT alert handler checks that the task still exists, disables AUTO_MANAGED, and explicitly reapplies the persisted paused/resumed state. This avoids a late metadata alert resurrecting a removed task or auto-managed queue state overriding user pause.
- Session state and resume blobs are checkpointed periodically and on explicit pause/shutdown paths. Android 14+ uses the user-initiated data-transfer job lifecycle; older versions use the foreground service.
- One caveat remains: the engine's restoreServiceIfNeeded deliberately leaves saved transfers visible for explicit user resume on Android 14+ when no UIDT job is active. This is a platform lifecycle choice, not proof of automatic background restart.
- Playback uses one Media3 ExoPlayer owned by MobsterPlaybackService, exposes a MediaSession, stores playback speed and a hashed-key position checkpoint, and checkpoints every three seconds/on state transitions/task removal.
- The player service persists position, not a complete durable playback request (resolved source, headers, queue and active item). The Activity currently resolves the source again and calls the service binder. Therefore the current implementation can recover position when the same item is reopened, but it does not independently reconstruct an interrupted media session after process death with no Activity/client.

Verified implementation priority: preserve the current torrent restore path; add tests for resume-alert timing, paused-task restoration, invalid resume blobs, missing descriptor recovery and process kill. For playback, introduce a non-secret playback descriptor/queue record and a secure request-context reference only if product requirements explicitly call for automatic process-death re-open. Do not persist signed media URLs or browser cookies in plaintext preferences.
