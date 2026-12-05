# Mobster

**Mobster** is a media discovery and social platform with an Android client, built around a shared backend/API intended to support Android, web and iOS. Its current Android app combines public-media discovery, playback and downloads (Kotlin, Jetpack Compose, Python and yt-dlp) with the evolving Mobster community layer: profiles, follows, text/audio posts, notifications and moderation. URL-based extraction, Android share/clipboard entry points, an optional Firefox for Android WebExtension bridge, and opt-in accessibility/media-session signals support the downloader experience.

> **Project status:** Active development. This is a debug/test build, not a production release. Detection and downloads are not universal; support depends on what Android exposes, the source website, yt-dlp, and the media's access requirements.

## Architecture roadmap

- Future advertising and creator-platform capabilities are intentionally deferred. Their separation boundaries and privacy/financial design constraints are recorded in [`docs/MOBSTER_PLATFORM_EXTENSIBILITY.md`](docs/MOBSTER_PLATFORM_EXTENSIBILITY.md); no ads, billing or creator monetization are currently implemented.

## Features

- **Home discovery:** public/indexed video discovery with cross-platform source labels, cached-feed fallback, and pagination.
- **Cross-platform search:** local discovery searches YouTube, Facebook, Instagram, TikTok, Vimeo, Dailymotion, Reddit, X, Rumble and Twitch public/indexed video results; the All tab can also include SoundCloud. Signed-in users can receive supplemental results from the authenticated, quota-bounded YouTube Data API adapter. Local discovery remains available when the backend adapter is unavailable.
- **Search defaults and browser routing:** opening Search with no query shows the approved Mobster empty state, Popular Topics and recent searches; it does not automatically run `popular videos`. Home discovery loads independently of the search field. Results retain All, Videos, Music, Shorts and Live tabs. The Live tab includes only streams verified as currently live; upcoming and ended streams are not labelled live. Ordinary website addresses and profile/pages open in Mobster's built-in browser; recognized video/playlist URLs open the analyzer; plain keywords such as `instagram` stay in cross-platform discovery search.
- **Home playback and downloads:** direct Play action plus an in-place download-options sheet, so choosing a format does not take the user away from the feed.
- **URL extraction:** Analyze supported page or media URLs with the bundled yt-dlp engine.
- **Format selection:** Inspect available formats before starting a download.
- **Large playlists:** Inspect public playlist entries in pages of up to 30 and keep selection across pages. Download selected videos as separate durable tasks, or choose **Download complete playlist as one MP4** to fetch items in order, resume interrupted work, normalize to a common quality (up to 1080p), and combine them into one file. Single-file playlists are capped at 1,000 videos and fail closed rather than publishing an incomplete output.
- **Firefox Android extension:** The companion WebExtension observes active HTML video playback and eligible media-resource URLs in the current tab. The user explicitly taps the extension to send the page/stream candidate to Mobster for analysis.
- **Background downloads:** Queue supported downloads through AndroidX WorkManager.
- **Scheduled downloads:** Start immediately, use the quick 1-hour/6-hour presets, or select an exact local date and time. The same scheduler is exposed from the feed/player download sheet, the URL analyzer, playlist batches, and Shorts. Android may defer execution for battery or network constraints; the selected time is not an exact-alarm guarantee.
- **Download queue controls:** Review queued/running/completed/failed work, pause, resume, retry, cancel individual or all jobs, and see stored schedule and progress metadata across Activity/app restarts.
- **Resumable multi-connection downloads:** For direct media servers that support stable byte ranges and validators, Mobster downloads in 2–4 parallel ranges, retries interrupted segments, persists partial chunks, and assembles the completed file. Unsupported range servers fall back to yt-dlp's normal transfer path.
- **Adaptive streams and format conversion:** yt-dlp handles supported HLS/DASH/fragmented sources; separate audio/video tracks can be downloaded concurrently and merged with FFmpeg. Audio-only output can be converted to MP3, M4A, FLAC, WAV, or OGG where the source and FFmpeg codecs allow it.
- **Wi-Fi-only downloads:** Optionally hold queued downloads until Android reports an active Wi-Fi transport (metered Wi-Fi is accepted; mobile data is not). Changing the preference refreshes eligible WorkManager requests and pending Android 14+ torrent-job network requirements.
- **BitTorrent:** Add magnet links or `.torrent` files, monitor peer/seed connections and transfer progress, pause/resume tasks, and optionally download sequentially for media preview.
- **Media detection (best effort):** Accessibility-based observation plus an optional Android media-session listener. The latter can receive a media URI only when the source app publishes one in its playback metadata. A floating download bubble is shown only after Mobster identifies usable formats.
- **Clipboard and sharing:** Detect copied links and accept media or links explicitly shared to Mobster through Android.
- **Shared-file import:** Import a local media file when another app explicitly shares an accessible Android `content://` URI.
- **Media processing:** FFmpegKit is included for supported media-processing operations.
- **Storage:** Save completed downloads to Android's Downloads area.

## Platform detection: what to expect

Mobster has several separate input paths. They should not be confused with unrestricted access to other apps:

| Source | Current approach | Important limitation |
|---|---|---|
| Firefox for Android with Mobster Media Bridge | WebExtension observes an active HTML video and eligible Resource Timing URLs; the user taps the add-on to hand off the URL | Requires installing the companion add-on; browser cookies are not exported; DRM streams are not downloaded |
| Chrome for Android | Chrome **Share → Mobster**, or Android **Open with Mobster** for a web link | Explicit user handoff; Chrome mobile does not support extensions or expose its hidden request list |
| YouTube, Instagram, Facebook, TikTok, X, Reddit and other supported platforms | **Share → Mobster** sends the public page URL to the bundled yt-dlp extractor | Public/reachable links only; each media item can still fail because of privacy, login, rate limits, DRM or site changes |
| WhatsApp, Snapchat, Telegram and other apps sharing local media | **Share → Mobster** imports the shared video/audio/image URI | Only the file the source app explicitly shares; no private chats, statuses or storage access |
| Other external browsers | Android Share/Open with handoff; Firefox can additionally use the Mobster extension | Accessibility can read only URLs/text exposed in the visible accessibility tree; it cannot inspect private DOM or hidden requests |
| Clipboard | Analyze a copied URL | Requires a usable URL; copying does not grant access to app-private media |

### Firefox Android extension

The companion add-on is in `browser-extension/firefox`. It uses Firefox WebExtension APIs to observe active HTML video playback and eligible media URLs exposed by the page's Resource Timing API. It does not inspect Firefox's private network stack, export cookies, or start a download automatically. The user explicitly taps **Analyze in Mobster** to send the page and optional media URL through the `mobster://capture` handoff.

The CI workflow packages an XPI for validation and distribution testing. It is not yet Mozilla-AMO signed or published. Before a public release, the extension must pass Firefox for Android device testing and Mozilla Add-ons review/signing. Chrome for Android does not support browser extensions, so this add-on does not work in Chrome mobile.

### Chrome and social-app sharing

On Chrome for Android, open the page and use **⋮ → Share → Mobster**. The same Share target is available to other Android apps that publish their public post/video link through the system Sharesheet. Mobster opens its dedicated analyzer; it does not read Chrome's hidden network traffic or silently watch tabs.

For local media, use the source app's **Share → Mobster** action on the actual file. The receiving app imports only the URI granted by Android. App-private content that is not shared as a URL or file remains inaccessible.

### Accessibility service

For background observation of visible content in other apps, Android requires the user to enable Mobster's Accessibility Service in system settings. Mobster now shows an in-app disclosure and requires affirmative consent before enabling the service. Android may also require the user to allow restricted settings for a sideloaded app on newer Android versions.

The service can read only information that the source app exposes through Android's accessibility framework. The optional notification listener can read the URI in a media session only when the source app publishes it. Neither service provides access to hidden HTTPS requests, private app databases, private player state, or decrypted network traffic.

### Platform extractors

Mobster delegates supported public URLs to yt-dlp. The bundled extractor includes platform-specific extractors for services such as YouTube, Instagram, Facebook, TikTok, X/Twitter, Reddit, Twitch, Vimeo, Snapchat Spotlight, and others. This is extractor availability, **not a promise that every link on those platforms will work**. Login requirements, region restrictions, rate limits, site changes, and individual media settings can prevent extraction.

The implementation notes and current platform capability table are in [docs/platform-extraction.md](docs/platform-extraction.md).


## Discovery feed and Shorts (experimental)

The feature branch adds two discovery surfaces:

- **Home feed:** loads public, indexable discovery independently of the search field, restores cached content first, interleaves and de-duplicates candidates across configured providers, and supports regional/topic discovery, refresh and cursor/page-based loading as the list approaches its end. It presents a single mixed feed rather than exposing provider diagnostics.
- **Shorts:** a vertical, mixed-source feed that filters for short-form URLs and videos up to three minutes where duration is known. It has its own pagination and an optional auto-advance setting.
- **Shorts downloads:** open the shared quality/format and schedule sheet from a Short, rather than silently selecting the first available format.
- **Loading states:** Home and Shorts show skeleton placeholders while the first batch is loading; later pages show an in-feed loading indicator.
- **One-tap playback:** Home, Search and Shorts use the shared Mobster resolution, source-cache and playback lifecycle. The Home surface can play in-feed where supported; dedicated player handoff remains available for search and other routes. Playback remains source-dependent; a search result is not proof that its stream is playable.
- **Inline download options:** tap a feed card's Download icon to open the quality/format selector as a bottom sheet over Home. Mobster analyzes the page in place, lets the user choose an available format, queues the download with WorkManager, and dismisses the sheet after queueing. The Home feed stays underneath; the feed download action no longer navigates to the separate analyzer Activity.
- **Back behavior:** Back from a non-Home tab returns to Home. Back while already on Home backgrounds the task instead of finishing the main Activity.
- **Local preference signals:** the app records feed impressions, swipe-away events, search terms, playback starts, native-player watch duration/completion, replay actions, likes, dislikes, saves, and "Not interested" actions. Creator and topic affinity are derived when those fields are available.
- **On-device ranking:** a small deterministic ranking baseline uses title-token matches, available creator/topic affinity, explicit feedback, novelty, freshness when supplied, and platform diversity. It is not a trained recommendation model and is not equivalent to YouTube, Instagram, or TikTok's ranking systems.

### Recommendation data and privacy

Device preferences, download state, playback caches and bounded ranker/model caches remain local. Signed-in account-owned saves, likes/dislikes, watch history, non-YouTube creator follows and bounded feed/search/playback learning events use private UID-scoped Firestore collections. Anonymous browsing signals remain in session memory. Aggregate recommendation-model synchronization is a separate explicit opt-in and does not upload raw event logs. Local UI state is a cache, not the authority for another account. Clearing or switching accounts must not expose the previous account's private data.

Signals are best-effort, not complete analytics: watch duration and completion are measured for Mobster's native Media3 player; the embedded YouTube player does not expose equivalent reliable duration/completion callbacks to this implementation. Swipe-away is inferred from feed visibility/page changes, so it should not be interpreted as proof that a user disliked a video.

Discovery results depend on public search indexing and extractor availability. They are not direct access to each platform's personalized in-app feed, and search results may be repetitive, unavailable, region-dependent, or unsuitable for short-form playback.

## Known limitations and security boundaries

- **No universal media detection:** Android app sandboxing prevents one app from freely inspecting another app's internal state.
- **No universal private URL extraction:** Android does not expose another app's private player URL to an ordinary third-party app. Per-UID traffic counters can correlate activity but do not reveal full HTTPS URLs or media payloads. Media-session metadata helps only when the source app publishes a URI.
- **No TLS interception:** Mobster does not currently install a certificate or perform man-in-the-middle interception. PCAPdroid is a possible opt-in companion for traffic diagnostics, but its TLS inspection is limited by certificate trust, certificate pinning, app-specific protocols and unsupported QUIC traffic.
- **No DRM circumvention:** DRM-protected, encrypted, private, paywalled, or otherwise access-controlled media is not decrypted or downloaded.
- **No cross-app cookie theft:** Cookies and login sessions from Chrome, YouTube, Instagram, or other apps are not copied into Mobster. Signing in within Mobster's own browser is separate and site-dependent.
- **No private-folder scraping:** Mobster cannot read another app's private WhatsApp, Snapchat, Instagram, or other app storage. Use Android's Share action when the source app exposes a file.
- **Blob and segmented streams:** Some web players use `blob:` URLs, Media Source Extensions, HLS/DASH manifests, or short-lived segment requests. These may not be usable as a standalone yt-dlp input.
- **Format and merge support varies:** Some sources provide separate audio/video streams. Successful selection, download, and merging depend on the available formats and the current implementation.
- **Background work is OS-managed:** Android may defer or stop background work under battery and system restrictions. A queued task is not the same as a completed download.
- **Architecture:** Current APK builds target ARM64-v8a only.

Download only content you own or have permission to save, and follow the source platform's terms and applicable laws. Google Play prohibits apps that encourage or induce copyright infringement; marketing the app as a way to download other people's copyrighted platform content can make store approval unlikely without appropriate rights.

## Compatibility

| Item | Current configuration |
|---|---|
| Platform | Android |
| Minimum Android version | Android 10 (API 29) |
| Target SDK | 36 |
| App version | 0.6.0 (version code 7) |
| ABI | ARM64-v8a |
| Python runtime | Python 3.11 via Chaquopy |
| Extractor | yt-dlp 2026.10.26 |

## Unified Android review APK and acceptance

The final review APK is built **through the OpenCode Android GUI** from the single reconciled `feature/mobster-discovery-feed` branch. Do not use Termux Gradle/TUI workflows or GitHub Actions to build the final APK.

Before the build:
1. Inspect all repository branches and commit/path differences.
2. Integrate reviewed, non-duplicated playback, download, authentication, profile/social, discovery, Shorts, Live/Pulse and notification changes into this branch. Do not blindly merge historical branches.
3. Resolve source conflicts and the Chaquopy/Python 3.11 toolchain blocker without discarding working downloader/player behavior.
4. Run the staged Python, Firebase Functions, Android compile, manifest/package/signature and available emulator/device checks from the OpenCode workspace. Record exact commands, results and SHAs in `docs/MOBSTER_COMPLETION_TRACKER.md`.
5. Keep physical-device-only checks unverified until an actual device run confirms them.

Then use OpenCode to build one fresh APK from this unified source tree, inspect its package/signature, install and exercise the acceptance checklist, and copy the verified APK to Android Downloads. The APK must contain the reviewed upgrades in the same source tree; separate branch commits do not automatically appear in the build.

Termux may host the OpenCode server for the Android GUI, but it is not the APK build environment. Do not claim a build or device pass without tool/device evidence. Do not enable billing or deploy production Firebase resources without explicit owner approval.
## Technology

- Kotlin
- Jetpack Compose and Material 3
- AndroidX WorkManager
- Kotlin Coroutines
- Chaquopy with Python 3.11
- yt-dlp
- FFmpegKit maintained distribution
- Firefox for Android WebExtensions (companion add-on)
- GitHub Actions

## Third-party notices

Third-party license and notice files are maintained under `app/src/main/assets/licenses/`, including notices for FFmpegKit and QuickJS. Review those notices and the applicable upstream licenses before redistributing builds.

## Reporting a bug

A useful report includes:

- Site or app name and the public page URL (remove private tokens and query parameters first).
- Mobster app version and Android version.
- Whether the issue happened in Firefox with the Mobster extension, another external app, clipboard detection, or Android Share.
- The exact action taken and the error text or screenshot.
- Whether the Accessibility Service is enabled, if the issue concerns external-app detection.

Never share passwords, session cookies, authorization headers, private media URLs, or account credentials in an issue.

## Development

The Android app is built with Gradle. The CI workflow is at [`.github/workflows/android.yml`](.github/workflows/android.yml). The platform extraction design is documented in [`docs/platform-extraction.md`](docs/platform-extraction.md).


## Playback and download controls

- **Resolved media player:** Mobster uses Media3/ExoPlayer with an in-app control layer for seeking, playback speed, direct mute/unmute and captions actions, fullscreen, available video/audio track selection, audio-only mode, picture-in-picture, and touch gestures for seeking, brightness, and volume. The video page shows the title and creator/platform identity when supplied by the source. Available controls depend on the source's exposed tracks and stream format.
- **YouTube playback:** YouTube URLs are routed to YouTube's official embedded IFrame player rather than relying on yt-dlp stream extraction for playback. Mobster's playback/pause and speed controls stay synchronized with the embedded player's state, alongside a Mobster fullscreen action and an **Open in YouTube** fallback; captions and mute remain available through YouTube's controls.
- **Wi-Fi-only enforcement:** The setting checks for a validated Wi-Fi transport, not merely an unmetered connection. It checks available network transports so a VPN over Wi-Fi does not falsely look like cellular-only service. A queued download waits/retries without validated Wi-Fi. Toggling the setting refreshes eligible queued downloads and pending Android 14+ torrent-job constraints; Android still controls background execution timing.
- **Torrent transfers:** The Downloads screen exposes magnet and torrent-file entry, sequential mode, peer/seed counts, progress, pause/resume, and task removal. Removing a task does not automatically delete its downloaded data.

## Watch history and native playback

- Watch History provides search, chronological day grouping, per-item removal and clear-all controls. Signed-in history is account-scoped and syncs through the private UID-owned data path; local state is a cache and anonymous activity remains session-local.
- The native Media3 player is used when the source extractor exposes a single stream containing both audio and video. Adaptive-only sources that expose separate tracks without a directly playable combined stream may not play in this implementation.
- YouTube stream extraction is best-effort and may stop working when YouTube changes its delivery/player implementation. It does not bypass DRM, sign-in restrictions, or other access controls. Users should only access or download content they are authorized to use.


## YouTube account connection and playlist management

The **Me** screen has a separate, optional YouTube authorization flow. It requests `youtube.readonly` for account data and `youtube.force-ssl` for the playlist mutations, only after the user chooses to connect YouTube. Those are the scopes accepted by the YouTube playlist insert/delete endpoints; Mobster avoids the broader `youtube` account-management scope. The official YouTube Data API integration reads the signed-in channel profile/statistics, paginated playlists and subscriptions, and liked videos through the channel's API-provided likes playlist. It also supports creating private playlists, opening playlists to browse their videos, adding a video by YouTube URL/ID, removing a playlist item, and deleting a playlist. Playlist mutations affect the user's actual YouTube account and require the broader management permission. This connection is separate from Firebase sign-in; the Mobster Google account does not automatically grant YouTube access.

The OAuth access token is held in app memory for the active session and is not persisted by Mobster. Disconnect revokes the requested YouTube permission. Mobster does not store the user's Google password or a client secret.

Before testing, the project owner must enable **YouTube Data API v3** in the Google Cloud project and configure an Android OAuth client for package `com.inzyhere.universalvideoextractor` with the correct app-signing SHA-1 fingerprint. Complete the OAuth consent-screen branding and provide the required privacy-policy and terms URLs. Google may require OAuth verification before the app can be distributed broadly. The requested YouTube scopes are sensitive; clearly disclose their purpose and request them only after the user intentionally connects YouTube.

The API does **not** expose a supported way to read or write a user's actual YouTube watch history, search history, playback progress, or Watch Later list. Mobster's own history and search events remain Mobster data; they are not represented as YouTube account history. Google Takeout can be considered separately for a user-initiated historical import, but it is not live synchronization. See the [YouTube authorization guide](https://developers.google.com/youtube/data/guides/authentication), [playlist API guide](https://developers.google.com/youtube/v3/guides/implementation/playlists), and [Android authorization guide](https://developer.android.com/identity/authorization).

## Firebase account, privacy and backend boundary

Mobster authentication supports phone OTP, verified-contact-email setup for username/password credentials, phone-based recovery, optional Google sign-in/linking and SMS MFA where Firebase's verified-contact prerequisites are met. The optional YouTube connection is a separate provider authorization; a Mobster sign-in does not silently connect a YouTube account.

Private account data is UID-scoped. Public profiles are separate, opt-in and discoverable only according to explicit privacy settings. Email, phone, authentication credentials, provider tokens, private history and raw engagement data must never appear in public profiles or public API responses. The backend verifies Firebase ID tokens and derives the principal from the verified token; clients cannot choose their own UID or assign staff privileges.

Administrator bootstrap uses a server-side UID allowlist stored outside source control. Do not hard-code an email address, password, service-account key or administrator identity in the APK, README or public repository. Staff memberships and permissions are server-controlled and auditable.

The Functions, Firestore and Storage source is not proof of deployment. No production deployment or billing activation is authorized by a source commit. A repository owner must explicitly approve any production deployment or paid-resource change. See [the platform architecture](docs/platform-architecture.md), [backend architecture](docs/backend-architecture.md) and [privacy/security baseline](docs/privacy-security-baseline.md).