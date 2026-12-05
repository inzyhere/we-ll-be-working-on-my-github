# Mobster

**Mobster** is an Android media downloader built with Kotlin, Jetpack Compose, Python, and yt-dlp. It combines URL-based extraction, Android share/clipboard entry points, an optional Firefox for Android WebExtension bridge, and opt-in accessibility/media-session signals for supported cross-app cases.

> **Project status:** Active development. This is a debug/test build, not a production release. Detection and downloads are not universal; support depends on what Android exposes, the source website, yt-dlp, and the media's access requirements.

## Features

- **URL extraction:** Analyze supported page or media URLs with the bundled yt-dlp engine.
- **Format selection:** Inspect available formats before starting a download.
- **Firefox Android extension:** The companion WebExtension observes active HTML video playback and eligible media-resource URLs in the current tab. The user explicitly taps the extension to send the page/stream candidate to Mobster for analysis.
- **Background downloads:** Queue supported downloads through AndroidX WorkManager.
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

## Build a test APK

GitHub Actions builds a debug APK on pushes and pull requests targeting `main`, and can also be started manually.

1. Open the repository's **Actions** tab.
2. Select **Build Android APK**.
3. Choose **Run workflow** if you want to start a build manually.
4. Wait for the run to finish successfully.
5. Open the run and download the **`Mobster-arm64-debug`** APK artifact and **`Mobster-Firefox-Bridge`** extension artifact.
6. Extract the APK artifact ZIP and install `app-debug.apk` on a compatible ARM64 Android device. The XPI is a companion extension package for Firefox testing; it is not yet AMO-signed for ordinary public installation.

The APK is **debug-signed** and intended for testing. It is not a production/Play Store release and does not yet use a dedicated persistent release signing key. Artifacts are retained by GitHub Actions for 14 days. A failed workflow does not produce a usable APK.

Latest build status: [Build Android APK workflow](https://github.com/inzyhere/UniversalVideoExtractor/actions/workflows/android.yml).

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
