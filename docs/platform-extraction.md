# Mobster platform extraction strategy

Last reviewed: 2026-11-19

## Design

Mobster separates these input paths:

1. **Source detection** — identify the foreground app and a visible/shared media-page URL.
2. **Platform extraction and source locator** — pass the URL to the bundled yt-dlp engine. Mobster enumerates yt-dlp's actual extractor registry once per process, matches the URL against dedicated extractor classes (excluding the generic fallback), and returns the primary match, other matches, and total extractor-entry count to the Analyze UI. yt-dlp then resolves the page and returns available media formats. The inventory count is a count of extractor classes, not a verified count of unique websites or working URLs. Mobster records a platform profile for diagnostics.
3. **Media-session URI capture** — read the current media URI only when another app voluntarily publishes it through Android's playback-session metadata and the user enables notification access.
4. **User-shared file import** — when another app explicitly shares a local media `content://` URI, copy it into Mobster's private cache and publish it to Downloads using WorkManager.

The platform registry does not inspect another app's private player state, app database, cookies, or decrypted network traffic. Media-session capture reads only the `METADATA_KEY_MEDIA_URI` field that the source app chooses to publish; it is not a private-player inspection API.

## Platform capability tiers

| Platform | How Mobster receives the source | What Mobster attempts |
|---|---|---|
| **Chrome for Android** | Chrome menu → Share → Mobster; Android may also offer Open with Mobster for a web link | Receives the shared page URL and analyzes it with the bundled extractor. Chrome Android does not support browser extensions, so this is an explicit handoff, not automatic tab/network inspection |
| Other Android browsers | Share → Mobster or Open with Mobster | Same shared-link route; accessibility can additionally read only URLs actually exposed in the visible UI |
| Firefox for Android | Optional Mobster Media Bridge WebExtension | Can observe eligible HTML video/resource timing in the page and hand the candidate to Mobster after a user tap |
| YouTube / Shorts | YouTube Share → Mobster | Bundled yt-dlp YouTube extractor attempts the public shared URL |
| Instagram Reels / posts | Instagram Share → Mobster | Bundled Instagram extractor attempts public/reachable links; private, login-gated or ephemeral content may fail |
| Facebook videos / Reels | Facebook Share → Mobster | Bundled Facebook extractor attempts the shared URL; availability varies by link and access state |
| TikTok | TikTok Share → Mobster | Bundled TikTok extractor attempts the shared URL, including supported short-link redirects |
| X / Twitter | X Share → Mobster | Bundled X/Twitter extractor attempts the post URL |
| Reddit | Reddit Share → Mobster | Bundled Reddit extractor attempts the post URL |
| PeerTube | Share a public video URL → Mobster | Native HTTPS instance API adapter resolves public HLS playlists or progressive files; private/restricted videos are not bypassed |
| Twitch, Vimeo, Dailymotion | App/site Share → Mobster | Bundled platform extractor attempts supported video/VOD URLs |
| Pinterest, Bilibili, Bluesky, VK, Rumble, Kick, SoundCloud | App/site Share → Mobster | Bundled platform extractor attempts supported public URLs |
| Snapchat Spotlight | Share a public Spotlight link → Mobster | Extractor attempts supported public Spotlight URLs; not all Stories/Discover content |
| Snapchat / WhatsApp / Telegram local media | Share the actual video/audio file → Mobster | Imports the shared file; does not browse the app's private storage |
| WhatsApp links | Share the link → Mobster | Resolves the original destination URL and tries that destination's extractor |
| Other websites | Share/Open with Mobster | yt-dlp generic extractor is tried as a best-effort fallback |

The Android share-target accepts `text/plain`, `text/html` and `text/uri-list` inputs. The dedicated analyzer also accepts normal HTTP(S) `ACTION_VIEW` links. A listed or dynamically matched extractor is not a guarantee that every URL works: sites change, and access can depend on region, login, rate limits, media privacy, and the particular item. The source locator reports the bundled registry's extractor-entry count, not a claim that Mobster has verified 1,000+ unique sites. The upstream supported-sites list explicitly warns that listed extractors can break; each platform needs real URL smoke tests.

## Firefox for Android browser extension

The companion add-on lives in `browser-extension/firefox`. It uses a Manifest V2 WebExtension because Mozilla's Android WebExtensions implementation has a different API/support profile from desktop Firefox. It observes actual HTML video playback and selected media URLs exposed through the page's Resource Timing API. When playback is active, it displays a small in-page Mobster action; tapping it opens the Android handoff. The toolbar popup remains available as a fallback. On detection it stores the candidate locally in extension storage. It does not send cookies or credentials to Mobster and never starts a download automatically. The user taps the extension action and then **Analyze in Mobster** to hand off the page URL and optional media URL using the `mobster://capture` deep link.

The XPI produced by CI is an unsigned testing artifact, not an AMO-published release. A public Firefox distribution requires testing on Firefox for Android and Mozilla Add-ons signing/review. Chrome for Android does not support extensions; other Android browsers must be tested individually before being called supported.

A media URL exposed by page resource timing may be a short-lived request URL, an incomplete segment, or a manifest that requires browser-specific headers. yt-dlp still has to validate the handoff. DRM-protected media remains unsupported.

## Android media-session source

Mobster can optionally be granted Android Notification Access and observe media-style notifications. When a notification carries a MediaSession token, Mobster reads the session's playback state and `MediaMetadata.METADATA_KEY_MEDIA_URI`. A URI is submitted to the existing candidate pipeline only while the session reports PLAYING, BUFFERING or CONNECTING. The extractor must still validate that URI and return downloadable formats before the floating action is shown.

This path can discover a URI only when the source app intentionally publishes one. Media sessions often publish title, artist and artwork but omit a raw stream URI. A published URI may also be a page URL rather than a final media stream. Therefore this is an additional signal, not a universal cross-app URL API. Mobster does not copy notification text, cookies or other notification contents.

## Chromium and browser sources

Known Chromium-family Android package profiles include Chrome, Samsung Internet, Brave, Edge, Opera, Opera GX, Vivaldi, Kiwi, Yandex, Cromite, Chromium, Bromite, Ecosia, DuckDuckGo, UC Browser, Cốc Cốc, Phoenix, Via, Aloha, ABP Browser, Lemur, Mises, Soul, 1DM Browser, Fulguris and Iron.

Firefox packages are recognized separately as non-Chromium browsers.

For external browsers, Mobster can use the Accessibility Service to read URLs/text actually exposed in the visible accessibility tree. It cannot inject JavaScript into another browser's private tabs or inspect its internal DOM. The DOM/resource scan is not available inside other browsers. The Firefox extension is the separate supported browser integration described above.

The package list is an explicit allowlist for source attribution and per-UID traffic monitoring. Unknown browsers may still surface visible URLs through accessibility. Package-name heuristics can recognize additional browser builds, but this is best-effort rather than a guarantee for every browser fork.

## Android sharing path

### Chrome for Android

Chrome's mobile app has no extension API for Mobster to inject into. The supported Chrome workflow is:

1. Open the page in Chrome.
2. Tap **⋮ → Share**.
3. Choose **Mobster** (use the Android Sharesheet's More list if it is not in the first row).
4. Mobster opens its dedicated analyzer and checks the shared page URL for available formats.

The same Android Sharesheet handoff works when another app shares a public post/video URL. Android may also expose **Open with Mobster** for an HTTP(S) link. These handoffs are user-initiated; Mobster does not silently observe Chrome tabs, read Chrome cookies, or inspect Chrome's hidden request list.

### Famous apps and shared files

For YouTube, Instagram, Facebook, TikTok, X, Reddit, Pinterest, Twitch and similar apps, choose **Share → Mobster** on the post/video. Mobster passes the shared public URL to the corresponding bundled extractor and only offers a download when the extractor returns usable formats. The link being recognized is not proof that its media is downloadable.

For WhatsApp, Snapchat, Telegram and other apps that share a local video/audio/image through Android's standard share sheet:

- The user chooses **Share → Mobster** on the actual media file.
- Mobster consumes the granted URI permission while its Activity is open.
- Mobster copies the file into its own cache on an IO dispatcher.
- A WorkManager task publishes it under `Downloads/Mobster`.

This does not grant Mobster access to the sender app's private folders, chats, Stories, or status directories. If an app does not expose a shareable file URI or public URL, Mobster cannot extract that private media.

## Authentication and protected media

- Cookies from Chrome, Instagram, YouTube or other apps are not copied into Mobster.
- Mobster does not import cookies, user-agent state, or authorization headers from Firefox, Chrome, Instagram, YouTube, or other external apps.
- The current extractor screen analyzes URLs supplied by the user or handed off from Firefox. Session-gated sites may still reject extraction because the browser's authenticated session is not transferred.
- DRM-protected media is not decrypted or downloaded.
- HTTPS traffic counters are correlation signals, not URL extractors.
- Android's `VpnService` can capture routed packets only after the user approves a VPN connection. It does not automatically decrypt HTTPS.
- PCAPdroid has a third-party control API and UDP packet-export mode, but it must be installed separately and the user must consent to capture. Its own documentation notes that many apps reject TLS inspection, QUIC decryption is unsupported, and root helps with many trust-store cases.
- No certificate interception or app-private data scraping is currently implemented in Mobster. DRM circumvention is out of scope.

## Maintenance strategy

- Keep the stable yt-dlp release pinned for reproducible production builds.
- Recheck the official supported-sites list and release notes before changing the pin.
- Add public, permission-safe smoke-test URLs for each platform to CI where the source permits stable fixtures.
- Record the actual yt-dlp `extractor_key`, platform profile, and classified error state in diagnostics.
- Promote an extractor from generic fallback to native only after an exact URL test succeeds on the bundled Android build.

## Research references

- yt-dlp supported sites: https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md
- yt-dlp release channel guidance: https://github.com/yt-dlp/yt-dlp#update
- Firefox for Android WebExtensions: https://extensionworkshop.allizom.org/documentation/develop/developing-extensions-for-firefox-for-android/
- Mozilla WebExtension manifest reference: https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/manifest.json
- Chrome Android extension availability: https://support.google.com/chrome_webstore/answer/1698338
- Android MediaSessionManager: https://developer.android.com/reference/android/media/session/MediaSessionManager
- Android MediaMetadata media URI: https://developer.android.com/reference/android/media/MediaMetadata#METADATA_KEY_MEDIA_URI
- PCAPdroid app integration API: https://github.com/emanuele-f/PCAPdroid/blob/master/docs/app_api.md
- PCAPdroid TLS decryption limitations: https://emanuele-f.github.io/PCAPdroid/tls_decryption.html


## Android 16 / Google Play release checks

The app target SDK is set to API 36 for new-app and update submission requirements effective 31 August 2026. This is a target-level migration, not proof of Play compliance. Long-running downloads still need device tests under Android 16 job quotas; the current queue uses WorkManager long-running workers and should be evaluated against user-initiated data transfer jobs for user-started downloads.

Sources:
- Google Play target API requirements: https://support.google.com/googleplay/android-developer/answer/11926878
- WorkManager long-running workers and Android 16 quotas: https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running


## Store-policy review

Google Play prohibits apps that infringe copyright or encourage/induce users to download copyrighted works without authorization. Before store submission, keep the user-facing positioning focused on media the user owns or is authorized to save, remove marketing examples that imply unauthorized platform downloads, and obtain legal review for each source integration. A disclaimer alone does not override the policy.

Source: https://support.google.com/googleplay/android-developer/answer/18265346


## Native PeerTube adapter

For public PeerTube video pages using the standard `/videos/watch/{id}` route, Mobster calls the same instance's documented public `/api/v1/videos/{id}` endpoint over HTTPS. It prefers a public HLS playlist and otherwise selects an exposed progressive file. It does not send credentials, import browser sessions, or attempt private-video access. Instances that disable public metadata, use non-standard routes, or expose no compatible public stream fall back only where the response indicates the source is not a private/access-denied resource.
