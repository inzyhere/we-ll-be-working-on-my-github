# VidMate 6.0302 reverse-engineering notes

## Verified input and plugin recovery

- APK package: `com.video.fun.app`
- Version: `6.0302` (version code `60302`)
- Original APK SHA-256: `a08ebbd2a2a8188ffd2b9232665cbda6ff26311e719c2408319ec5219053815b`
- Main APK is a Tencent Shadow host with one primary `classes.dex`.
- `assets/config.json` describes a plugin payload in `assets/4672692053`, version `60302`, components `vidmate/remote/core`, XOR parameter `1207`.
- XOR byte `0xB7` decodes the payload to a valid ZIP. The decoded archive MD5 matches the config-declared hash.
- Decoded plugin contains five DEX files plus:
  - `assets/ht_resource/ds_10593001.jar`
  - `assets/ht_resource/app_dex_10000020.dex`

## Host architecture

The host application uses Tencent Shadow:
- Host Application: `com.nemo.vidmate.MyApplication`
- Host activity: `com.nemo.vidmate.host.MainActivity`
- Plugin manager created through Shadow `ManagerFactoryImpl` / `PluginManagerImpl`.
- Plugin application: `com.nemo.vidmate.common.VidmateApplication`.
- Plugin components use Shadow runtime proxy activities/services and separate processes (`:remote`, `:core`, `:internel`).

This is not an ordinary Android library. A direct integration needs a compatible Shadow host/runtime or a deliberate port of the plugin's host dependencies.

## Player

Identified components:
- `com.nemo.vidmate.media.player.activity.NewPlayerActivity`
- `com.nemo.vidmate.media.player.online.OnlinePlayerActivity`
- `com.nemo.vidmate.vplayer.watch.service.MainPlayer`
- `com.nemo.vidmate.vplayer.watch.analytics.PlayAnalyticsCollector`
- `com.nemo.vidmate.vplayer.core.datasource.old.DuplicationCronetDataSource`
- `com.nemo.vidmate.media.player.preload.parser.*`

The online player is a custom orchestration/UI layer around AndroidX Media3 ExoPlayer, with a dedicated playback service, analytics, track/player state and custom data-source/preload code.

## Player transport and service-control details

The static invocation map shows the player transport is more than an ExoPlayer wrapper:

- VidMate registers a custom Media3 module named `media3.datasource.cronet`.
- `DuplicationCronetDataSource` is constructed with a Chromium `CronetEngine`, executor, timeout/buffer parameters, request properties and additional host configuration.
- Its request builder copies request properties into Cronet headers, applies HTTP method and byte-range headers, and has explicit cookie attachment/parsing helpers.
- It waits for asynchronous Cronet connection/read callbacks using a Media3 `ConditionVariable`, and maps response status/IO failures into Media3 datasource exceptions.
- The online player binds a dedicated `MainPlayer` service and an `ExpandableSurfaceView`; UI mode and resize mode are managed separately from the ExoPlayer service.

The service action strings include:
- `com.nemo.vidmate.vplayer.MainPlayer.CLOSE`
- `ACTION_PLAY_NEXT` / `ACTION_PLAY_PREVIOUS`
- `ACTION_FAST_FORWARD` / `ACTION_FAST_REWIND`
- `PLAY_PAUSE`
- `REPEAT`
- `ACTION_SHUFFLE`
- `ACTION_RECREATE_NOTIFICATION`
- `NOTIFY_DELETED`

This is strong evidence for a persistent playback service that owns playback state while the activity owns the player UI. Mobster already has a Media3 `MediaSessionService`; the closest compatible port is to preserve that service/UI separation and evaluate Cronet as an optional upstream datasource with a default HTTP fallback, rather than importing the entire VidMate activity stack.

## Shorts

Identified module:
- `com.nemo.shorts.impl.entrance.ShortsActivity`
- `com.nemo.shorts.impl.entrance.aaa` (main fragment)
- `com.nemo.shorts.impl.entrance.aaaa` (ViewModel)
- `com.nemo.shorts.impl.layoutManager.ViewPagerLayoutManager`
- `com.nemo.shorts.impl.player.PlayerControllerExtensionsKt`

The Shorts screen uses a vertical pager with `PagerSnapHelper`, coroutines, an `LruCache`, paginated state and per-video detail loading. The data model includes stream URL, thumbnail, title, channel, view count, publish time, likes/comments and watch-time/engagement metadata.

Service operations found in the extractor API include `shorts.list`, `shorts.detailInfo`, `shorts.playerInfo`, `shorts.reelWatch`, and comment endpoints.

## Home feed and recommendation

The feed is server-driven and card-based:
- `HomeTabs`: last update time and dynamic tab list.
- `CardListResponse`: ad data, banners and feed data.
- `FeedResponse`: video/movie/picture/moment payloads.
- `RecoVideos`: card list and `hasMore`.
- `VideoDataList`: video list and `hasMore`.
- `FeedData`: source, content type, category, language, author/channel and engagement counters.
- `VideoData`: URL, title, thumbnail, dimensions, duration, live state and itag metadata.

Verified feed source constants:
- `FEED_SOURCE_VMATE = "vmate"`
- `FEED_SOURCE_WLL = "wll"`
- `FEED_SOURCE_YOUTUBE = "youtube"`

The APK exposes the feed schema and client rendering/pagination signals, not the complete server-side recommendation ranking algorithm.

## Home/feed endpoint strings discovered

The plugin DEX string tables contain these feed/search route templates:

- `/api/entry/reco/home`
- `/api/entry/reco/videos`
- `/api/entry/reco/detail`
- `/api/entry/reco/similar_by_page`
- `/api/entry/reco/gaming`
- `/api/entry/reco/music`
- `/api/entry/reco/news`
- `/api/entry/reco/picture`
- `/api/entry/reco/sports`
- `/api/entry/reco/picture_pin`
- `/api/entry/action/{action}`
- `/api/search/all`
- `/hometab`
- `/app/recommends`

Other discovered route strings include `/api/timedtext`, `/ytbvideo/detail`, and `/ytbvideo/playlist`.

These are route strings embedded in the client DEX. Static string presence alone does not establish request parameters, authentication, server availability, response ranking policy, or whether each route is still live. A runtime request trace is needed to associate each route with its exact caller and payload. The route family strongly supports a server-driven recommendation architecture: the client asks for home/recommendation/video data and renders the returned cards; the actual ranking model remains server-side unless further evidence shows otherwise.

## Extractor engine

`ds_10593001.jar` contains a large obfuscated extractor DEX. Its strings and call graph expose YouTube-specific components and operations:
- `MVideoDetailPlayerGetWatchOperation`
- `PVideoDetailPlayerParser`
- `PVideoPlayerPbjParser`
- `RVideoDetailPlayerParser`
- `ClientNextPlayerProcessor`
- `PlayerRequestHelper`
- `PotHelper`
- `HlsManifestUrlHelper`
- YouTube `player`, `next`, `browse`, `search` and Shorts reel-watch requests.
- Signature/n-token and PoToken-related processing; HLS/DASH, SABR and captions.

The separate `app_dex_10000020.dex` contains `com.heflash.feature.extractor.api` service wrappers, including `ServiceClientImpl`, with operations such as:
- `video.init_playback`, `video.init_playback.shorts`
- `video.playerInfo`, `video.nextInfo`, `video.relatedVideo`, `video.get_watch`
- `shorts.list`, `shorts.detailInfo`, `shorts.playerInfo`, `shorts.reelWatch`
- `explore.trending`, `search.list`, `playlist.detailInfo`

The JAR exposes `com.nemo.vidmate.dex.ut.UtProxyCenter.setup(UtProvider)`. Its `getAnalyzer(provider)` returns `UtParser`, with `getVideoInfo(Detail)` and `callJsService(serviceName, JsonElement)`.

Actual host-side provider implementations were found:
- `Laasx/a`: `UtProvider`
- `LaawM/aa`: `UtRequest`, backed by VidMate `NetworkManagerHotfix`
- `LaawJ/aaaf`: `Presist`
- `Laasx/aa`: `UtSetting`
- `Laasx/aaa`: `UtEnvHost`
- `LaawJ/aaad`: `UtWebViewProxy`

The provider also requires preferences, HTTP-client, sign-info and message-broker services. This is the clearest extraction-engine integration seam, but it is coupled to VidMate's host context, HTTP manager, config, storage and JS/WebView runtime.

## Additional embedded service route and host clues

The DEX string tables also contain the following legacy/service route and host strings:

- `http://xapi.apk.vidmate.net/dns_list` — DNS-list bootstrap URL.
- `/api/entry/reco/home`, `/api/entry/reco/videos`, `/api/entry/reco/detail` — recommendation/feed route family.
- `/api/search/all` — unified search route.
- `/hometab` — home tab configuration route.
- `/api/timedtext` — timed-text/subtitle route.
- `/ytbvideo/detail` and `/ytbvideo/playlist` — YouTube detail/playlist route strings.
- `http://127.0.0.1:9003?type=decrypt&path=` — local helper/decryption service string found in the DEX; its live role is not established by static strings alone.
- Legacy share domains include `sharevideo1.com`, `sharevideo2.com`, `sharevideo3.com`, `sharemovie1.com`, `sharemusic1.com`, and `sharetv1.com`.

Some of these may be historical or environment-specific. They are evidence of embedded client routing, not proof that the remote hosts still resolve or accept requests. Do not build Mobster against them without verifying DNS, TLS, request shape, authentication and current server responses.

## Reproducibility checks

The analysis artifacts were re-hashed after extraction:

| Artifact | Bytes | SHA-256 |
|---|---:|---|
| Original APK | 35,305,241 | `a08ebbd2a2a8188ffd2b9232665cbda6ff26311e719c2408319ec5219053815b` |
| Decoded plugin ZIP | 35,098,639 | `24f6f998e6d987634f92ffc878744946d6cef6d4f46788c7b01298c1bc2f5534` |
| Extractor JAR | 957,886 | `c21292dabcd2ca17decaee3c6497fefadda6a3f9802ba2e0e7b9dd1a112c8ed1` |
| Extractor API DEX | 1,170,064 | `31e37a2def4a2d53edc591752c7df69ca541a1f812ffe72c54490c4d5f72b00c` |

Both original APK and decoded plugin ZIP passed ZIP integrity checks.

## Download engine

Identified components:
- `com.nemo.vidmate.download.VideoTask`
- `com.nemo.vidmate.download.service.DownloadService`
- `com.nemo.vidmate.download.service.MTVideoTask`
- `com.nemo.vidmate.download.service.aaaa` (coordinator)
- `com.nemo.vidmate.download.service.aaab` (part worker/manager)
- `com.nemo.vidmate.browser.getvideo.VideoGetInfoClient`

`MTVideoTask` splits downloads into multiple `MTDownloadPart` ranges, tracks part progress and validates/resets incomplete parts. It explicitly handles servers returning only HTTP 200 instead of byte-range 206, invalid offsets, missing files and size mismatches. `VideoTask` tracks separate audio/video/subtitle files, merge state, SABR mode, VM3U8 mode, speed and progress.

A torrent service contract exposes add/start/stop/list/state and connection/speed configuration operations. The complete underlying torrent implementation was not isolated in this static pass.

## Native codec

`libvidmatecodec.so` is an FFmpeg 6.0.1 build with `--enable-gpl`, `libx264` and `--disable-network`, exposing JNI `runFFmpeg` / `stopFFmpeg`. It is a local conversion/mux component, not the network streaming player. It requires a separate licensing decision; Mobster already has its own FFmpeg integration.

## Additional verified client contracts

### Home feed model fields

`FeedData` exposes:
- `abTag`, `cf`, `cate1`, `ctype`, `lang`
- author and channel/channel ID
- id, source, source tag, publish time
- view, like, dislike, comment, share, download, play-use and report counters
- liked state

`VideoData` exposes:
- URL, title, image and large image
- duration, width, height, live state/tag
- itag list
- first-video/showed/showed-WSA flags

`RecoVideos` and `VideoDataList` each expose a `hasMore` pagination flag. `HomeTabs` is dynamically populated and carries tab metadata (URL, image, animation, order, status, tags and extra data). This is enough to model the client-facing feed contract, but not to infer the private ranker.

### Extractor operation registry

The secondary extractor API DEX contains these named operation strings:
- `video.init_playback`
- `video.init_playback.shorts`
- `video.playerInfo`
- `video.nextInfo`
- `video.relatedVideo`
- `video.get_watch`
- `shorts.list`
- `shorts.detailInfo`
- `shorts.playerInfo`
- `shorts.reelWatch`
- `explore.trending`
- `explore.trendingTab`
- `search.list`
- `playlist.detailInfo`

These are client-side operation identifiers. They do not establish public API availability, authentication requirements, endpoint URLs, or that Mobster can call them directly.

### Download state model

`MTVideoTask` maintains a collection of `MTDownloadPart` ranges and progress. Its validation paths account for HTTP servers that ignore byte ranges and return HTTP 200, invalid/missing offsets, missing part files and size mismatches. `VideoTask` tracks audio/video/subtitle paths and sizes, merge state, speed/progress and special SABR/VM3U8 modes. This suggests the first downloader port should be a state-machine port, not a wholesale service transplant.

### Native library interpretation

`libvidmatecodec.so` is identified as an FFmpeg 6.0.1 JNI library with local `runFFmpeg` / `stopFFmpeg` entry points and network support disabled. It should not be confused with the online player or extractor. Mobster already has an FFmpeg dependency, so the native library is not the first integration target.

## Integration decision

The most promising first prototype is the `UtProxyCenter` bridge: load the plugin/JAR in an isolated classloader, implement or host the required provider services, then prove one `UtParser.getVideoInfo(Detail(url))` call on-device. Only after that works should we attempt the full Shadow plugin runtime for VidMate's player/Shorts activities.

The APK's static analysis does not recover the remote feed-ranking backend. No Mobster app source has been changed in this investigation; no runtime extraction, packet capture, Android build or device test has yet been completed. Do not treat this document as proof that VidMate engines are already integrated.


## Deeper Shorts service call-chain findings (static DEX evidence)

The secondary API DEX contains an obfuscated service wrapper whose runtime/service label is the readable string `ShortsYtbDataService` (class `LaaGl/a`). Its methods construct request JSON and pass it through a shared `requestData(JsonObject)` method, which delegates to the common service client. The operation name is a client-side dispatch key, not a public REST URL.

The recovered request/response clues include:

- The Shorts list coroutine contains the operation string `shorts.list`.
- The same method family contains the paging keys `initPage` and `nextPage`, plus response keys `code`, `data`, `msg`, and `receivedDataAtMillis`.
- A Shorts list call accepts multiple string/boolean/list arguments before dispatch; the DEX evidence shows request construction and parsing, but not enough readable symbols to assign every argument a safe semantic name.
- A separate detail coroutine dispatches `shorts.detailInfo`; it reads `params`, parses `code`, `data`, and `msg`, and builds a typed result object.
- Another detail-oriented operation is labelled `shorts.htmlInfo` and reads a `videoId` field.
- Like/dislike calls dispatch `shorts.likeVideo` and `shorts.dislikeVideo` respectively. Comment actions include `shorts.addComment`, `shorts.addCommentReply`, `shorts.updateComment`, and `shorts.updateCommentReply`.
- The API registry also contains `shorts.playerInfo` and `shorts.reelWatch`; the latter is separately present in the extractor API DEX and is not the same thing as a generic public feed URL.

This supports a concrete client-side architecture: Shorts feed retrieval is paginated through a service wrapper; each item can then trigger separate detail/player-info work; engagement and comment operations are separate service calls. The previously identified Android Shorts ViewModel uses coroutines and an LRU cache, which is consistent with this split. It does not establish that the service endpoints are public, currently reachable, or callable by Mobster without VidMate's service host, request signing, configuration and authentication.

### Home source configuration evidence

The class `YtbHomeDataSource` is a node-config model for `ytb_home/data_source`. It exposes independent data-source settings for `featured`, `gaming`, `music`, `news`, and `sports`, and compares each setting against the `mobile` source value. A companion `YtbHomeUiStyle` config exposes flags `featured_feed`, `gaming_feed`, and `music_feed`.

This is evidence that at least part of the YouTube-oriented Home experience is remotely/configuration-driven and can select between data-source modes per tab. It is not evidence that the complete general Home recommendation ranker runs on-device. The broader `/api/entry/reco/*` routes and feed response models still point to a server-driven general feed.

### What this changes for Mobster

1. Do not treat VidMate's Shorts as a single infinite list endpoint. Model it as **page fetch → item/detail enrichment → player resolution → engagement events**, with per-item cache and independent failure handling.
2. Keep list-page retrieval fast and render cached cards immediately; fetch expensive detail/player metadata only for the active and next likely items.
3. Preserve server paging state (`initPage`/`nextPage`) only if a compatible service is legitimately available. Mobster's own cross-platform discovery should use its own provider cursors otherwise.
4. Keep likes/comments as provider-specific capabilities. Do not display a successful like state merely because the UI was tapped; only persist remote success when the provider confirms it.
5. The VidMate operation names are not a stable integration contract. The `ShortsYtbDataService` wrapper depends on the shared service client and host context, so copying just its method names or DEX class will not make it work in Mobster.

**Confidence:** high for the literal service label, operation names, paging/response key strings and the observed requestData call path; medium for assigning those calls to the end-user Shorts flow without a runtime trace; low for any claim about current backend availability or private ranking logic.


## Home feed client-side transformation evidence

The invocation map identifies `CardListResponse.convert()` as a concrete client-side transformation stage. It:

- creates a new `CardData` collection;
- converts each `FeedResponse` into a generic `CardData` item;
- skips empty card types;
- sorts the resulting cards using a comparator;
- inserts ad cards at positions supplied by the ad payload (`VidmateAd.getPlace()`), rather than treating ads as ordinary video entries.

This establishes that the Home feed response is not simply rendered as a raw list of videos. The client normalizes heterogeneous response cards, sorts them, and interleaves ad placements before the UI consumes the list. The server still controls the supplied card content/order metadata and ad placement data; the static map does not expose the remote recommendation score formula.

The same DEX invocation map also shows a search/video card conversion path that reads `FeedData` identifiers and `VideoData` URL/title/image, then builds analyzer/download metadata with a referer, playability flag and player parameters. That is useful evidence that a feed card's displayed metadata and its playable/downloadable analyzer item are separate client objects. Mobster should likewise keep discovery-card metadata separate from the resolved Media3 stream, and should not equate a non-empty page URL with a playable media URL.

**Integration implication:** Mobster's feed pipeline should preserve a typed heterogeneous card model (video, image, shelf, banner/ad, etc.), run explicit card normalization/order rules, and only then create the visible feed list. Keep ad placement isolated from recommendation ranking and keep the resolved stream object separate from the original page URL.


## Torrent subsystem: recovered contract and boundary

The torrent portion is more than a placeholder UI, but the APK's statically recoverable code is concentrated around data models and a Binder service contract:

- `IDownloadInf` exposes `addTorrentTask`, `deleteTorrentTask`, `getTorrentList`, `pauseTorrentTask`, `resumeTorrentTask`, and `startTorrentEngine`.
- The app-side `DownloadClient` (`com.nemo.vidmate.download.a`) forwards pause/resume/start calls through the service proxy (`Laawa/aa`) and handles torrent-state callbacks.
- `Torrent` is a Parcelable model containing the originating `VideoItem`, torrent identifier/file/path information, selected file list, torrent name and state flags including sequential download, finished, paused and metadata-loading.
- `TorrentMetaInfo` contains torrent name, SHA-1 hash, comment, creator, total size, creation date, file count, piece length, piece count and file list.
- `BencodeFileItem` stores a file path, file index and size.
- `TorrentStateParcel` is a separate Parcelable state update carrying identifiers, state/status values, progress, byte counters, rates and related numeric state. Its exact obfuscated fields have not all been semantically decoded.
- The database includes a `tracker_item` table with tracker URLs, and config/model classes expose tracker/DHT configuration.

A scan of the decoded DEX and native libraries did not identify a recognizable libtorrent/jlibtorrent implementation or a dedicated `libtorrent.so`. That is **not** proof no torrent engine exists: it could be dynamically loaded, embedded under obfuscated names, or provided by another runtime component. The main APK does contain Binder service methods and tracker configuration, but the piece-selection, peer protocol, announce/DHT and socket implementation has not been recovered.

**Mobster decision:** treat VidMate's torrent support as a service contract and state-model reference, not as a reusable torrent engine yet. Mobster needs a real, properly licensed BitTorrent implementation (or a separately verified runtime component) before claiming parity. Do not implement a fake torrent engine by merely copying the Parcelable models or UI actions.


## Extractor host interface closure: exact adapter surface

The extracted interface map makes the UtProvider integration requirement more concrete. A compatible host would need to implement or supply the following interface groups:

- `UtProvider`: Android context; configuration center; environment provider; HTTP request provider; persistent storage; logging/recording; main host; language list; itag lookup; sign-info map; WebView proxy; JavaScript content and function execution; AES encode/decode helpers; extra-value lookup; message posting; and platform context.
- `UtRequest`: one request method accepting an `Ask` object and returning `AskResult`. `Ask` carries URL, request method, headers, request body and an `isHomeYtbPage` flag; `AskResult` carries status code, headers, success flag and response body.
- `Presist`: typed key/value storage for boolean, byte array, double, float, int, long, Parcelable and string values, plus import/clear/remove operations.
- `UtSetting` / `PltConfigService`: namespaced JSON configuration reads and change listeners/callbacks.
- `UtEnvHost`: JSON or string environment values and existence checks.
- `UtWebViewProxy`: WebView creation and pre-destroy/post-create lifecycle hooks.
- `UtParser`: synchronous `getVideoInfo(Detail)` returning `ParseResult`, asynchronous `callJsService(name, JsonElement)`, and asynchronous JS service manifest base-URL configuration.
- `TokenManager`: sign-function retrieval and token-validity marking; `IMessageBroker`: named message posting.

The key point is that the extractor's public parser method is small, but its host contract is not. The HTTP adapter must preserve method, headers, body, status, response headers and cancellation/error behaviour. The JS/WebView bridge and token/config services are first-class dependencies, not optional conveniences. A stub implementation that returns empty values may compile but will not prove that the extractor can resolve media.

A sensible proof-of-concept therefore needs a dependency inventory and a test matrix for: plain public URL, redirect, cookie-authenticated public-to-user URL, DASH/HLS, split audio/video, missing JS/sign function, timeout/cancellation and parser error. Only the first two or three should be attempted in the initial thin slice; do not attempt a full VidMate activity/plugin transplant before the parser bridge is demonstrated.


### Video-list response conversion

A separate `VideoDataList.convert()` path builds `CardData` items from each feed entry, copies the entry's content type and video title into the card wrapper, stores the original data object, and returns a `RecoVideos` object carrying both the converted list and the original `hasMore` flag. This is a distinct conversion from the broader `CardListResponse.convert()` path, which handles heterogeneous cards and ad insertion. The client therefore has at least two response shapes: a mixed home-card response and a video-only paginated response. The exact server ranking remains opaque, but the pagination contract is preserved through conversion.
