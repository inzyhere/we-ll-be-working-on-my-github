# Mobster Android visual system

This is the implementation contract for the approved Mobster Android mockup. It supersedes older dashboard-style and floating-glass navigation guidance. The uploaded dark/light showcase is the visual reference; both appearance modes must represent the same product and navigation model.

## Product direction

Mobster is a consumer social and media app. The interface should make discovery, watching, relationships and community feel like one coherent product—not a downloader dashboard with social screens bolted on.

Use the mockup's restrained, content-first visual language:
- Mobster red is the primary action/accent colour.
- Dark mode uses charcoal surfaces, not pure-black panels everywhere.
- Light mode uses a soft neutral canvas and white content surfaces.
- Use compact, clear hierarchy, rounded content cards and predictable Android controls.
- Keep the Home feed and media surfaces visually quiet. Avoid decorative gradients, excessive blur, heavy shadows, oversized cards and motion that competes with playback.
- Use sans-serif typography throughout the Android experience.
- User-visible product branding is **Mobster**. Legacy internal Kotlin names or preference keys may remain temporarily, but they must not leak into visible labels, prompts, download destinations or new UI copy.

## Locked foundation

Tokens live in `MobsterDesignSystem.kt` and `VidzapTheme.kt`.

| Token | Value | Use |
|---|---:|---|
| Spacing | 4 / 8 / 12 / 16 / 20 / 24 / 32 dp | Consistent rhythm |
| Control corner | 10 dp | Search fields and compact controls |
| Card corner | 12 dp | Feed and media cards |
| Panel corner | 14 dp | Grouped profile/settings surfaces |
| Sheet corner | 22 dp | Bottom sheets and modal surfaces |
| Minimum touch target | 48 dp | Interactive controls |

Palette:
- Light canvas: `#F7F7F8`; light content surfaces: `#FFFFFF`.
- Dark canvas: `#121212`; dark surface: `#1C1C1E`; raised surface: `#242428`.
- Primary red remains restrained; reserve it for selected navigation, primary actions, important states and clear emphasis.

Keep System, Light and Dark appearance choices and persist the user's selection. A fresh install follows Android system appearance. Users can return to System at any time; an explicit Light or Dark choice takes precedence over later device-theme changes. Every Mobster activity—including Search, browser/analyzer, authentication, Shorts and both player surfaces—must resolve the same preference. Older saved light/dark preferences must migrate without changing the user's current appearance.

## Primary navigation

The bottom navigation has exactly five destinations:

1. Home
2. Shorts
3. Search
4. Notifications
5. Me

Use a compact, flat, full-width navigation bar with a subtle top divider. The selected icon and label use the Mobster accent. Do not use a floating glass pill, large selected bubble, drop shadow or translucent card treatment.

Downloads and Settings remain accessible through Me; they are not removed to make the five-item navigation fit. Watch History remains reachable from Me. Back navigation must unwind nested Me destinations first, return from non-Home destinations to Home, and background the task when Back is pressed on Home.

Shorts is immersive and hides the primary bottom navigation while active. Search is a dedicated screen and uses the same five-item bottom navigation with Search selected.

## Screen contract

### Home feed

- Use a compact Mobster header and clear Watch / Discover / Connect entry points. Watch remains the feed; Discover opens Search; Connect opens the existing Community & posts surface.
- Keep category selection compact: For You, Trending, Music and Live where the corresponding feed filters are available.
- Load useful discovery content independently of the search box. A fresh Home feed must not require the user to type a query.
- Present video results as inset, rounded content cards with useful thumbnails, titles, creator identity, source and duration where available.
- Preserve source aspect ratio when validated; use 16:9 as a fallback. Do not force every source into a square or crop away important content.
- Keep Play and Download actions easy to reach. Download opens the existing quality/options sheet over Home; it must not discard the feed or silently choose a format.
- Preserve pagination, cache-first rendering, refresh, source attribution, creator actions and the existing discovery/ranking behavior.
- Do not expose raw provider counts, internal source diagnostics or backend details in the consumer feed.

### Search — empty state

- Opening Search with no query shows the empty search surface; it must not automatically run `popular videos`.
- Show the search field, the four Popular Topics chips (Trending, Music, Gaming and Comedy), recent searches when available, a centered search icon and the prompt “Search anything you love”. Keep discovery copy factual; do not promise an indexed content scale the service cannot guarantee.
- Keep suggestions optional. A suggestion/network failure must never block manual search.
- Ordinary website addresses and profile/page URLs continue to open the in-app browser; recognized media/playlist URLs continue to use the existing analyzer.

### Search results

Keep the five result tabs: All, Videos, Music, Shorts and Live. Preserve pagination, recent-search privacy controls, creator metadata, playback and download handoff.

The Live tab represents streams verified as **currently live**. Upcoming and ended broadcasts must not be presented as current live streams. If provider status cannot be verified, fail closed for Live/Pulse eligibility and explain unavailable playback without implying that the stream is live.

### Video player

- Keep the video as the primary surface, with transparent, legible controls over the media rather than an opaque decorative control panel.
- Preserve title, creator/channel, source identity, description, engagement actions and related/Up Next content. Show generic comments only when an approved provider-authorized source is available; do not synthesize or scrape comments.
- Show Up Next only from an already-loaded feed/search queue; do not silently issue a new provider search for the current title. Autoplay is an explicit, persistent user choice and is off by default.
- Keep controls reachable and accessible without covering captions or essential content.
- Preserve the existing Media3/native player, official YouTube embedded-player route, playback service/session, seeking, speed, tracks/captions, fullscreen, picture-in-picture, resume and download options.
- Do not replace or fork the playback engine for a visual-only change.

### Shorts

- Use immersive, edge-to-edge vertical video.
- Keep creator identity, audio/source information and the action rail readable and reachable.
- Keep the active video dominant; controls and metadata must not obstruct the subject.
- Reuse the shared playback resolver/service and bounded adaptive preload policy. One active player owns playback; cancel stale work and release resources on lifecycle changes.
- Preserve like/dislike/save/not-interested behavior, captions, download scheduling and feed progression.

### Live and Pulse

- Show a clear Live state and viewer context only when supplied by the source.
- Pulse is the sole native Mobster live-audience expression system. It is an on-stream, shared, ephemeral moment that viewers can join and add a different expressive nuance to.
- Pulse must be grounded in verified live status and real voluntary participation. Never synthesize viewers, participation or activity.
- Do not add a separate Mobster live like/dislike rail, generic emoji reaction bar, applause counter, audience leaderboard or chat-replacement mechanism.
- Do not let Pulse obscure video, captions or controls. Respect reduced motion, accessibility, rate limits and provider-verification failure.
- Do not offer Pulse on VOD, upcoming, ended or unverifiable streams.

### Download quality and Downloads

- Download from Home, Search, Shorts and Player through the shared options/quality sheet.
- Preserve format inspection, explicit quality selection, audio-only output where supported, scheduling, Wi-Fi-only policy, WorkManager recovery, pause/resume/retry/cancel, range-resume, torrent controls and completed-file opening.
- The Downloads screen must make queue state, progress and recovery actions clear, with All / Downloading / Completed filters.
- A UI change must not alter downloader behavior, storage ownership, queue persistence or file cleanup semantics.

### Clipboard prompt

When a valid copied link is detected, show a small, dismissible Mobster prompt with a clear Analyze/Download action. It must not cover the main feed or repeatedly reappear after dismissal for the same unchanged clipboard value.

### Me / Profile

- Show the user's avatar, display name and Mobster username.
- Keep profile identity, activity and library easy to understand.
- Show Posts, Followers and Following counts from the authenticated profile response; do not infer counts from a local cache or expose private relationship data.
- Keep Activity and Library as clear entry points. Provide Watch History, Watch Later/saved videos, Liked Videos, Downloads, Find People and Account & Settings without burying common actions.
- Own-profile editing, privacy/discoverability, profile picture, posts and follower/following data must use the existing authenticated account boundary.
- Keep account-specific data isolated when users sign out or switch accounts.

### Create Post and Community

- The composer supports text, in-app voice recording and audio attachment.
- Community surfaces support text and audio posts, with the existing comments, likes, reporting, ownership and moderation rules.
- Do not add image/video post attachments unless that product boundary is explicitly changed.

### Notifications

- Provide a dedicated inbox destination with read/unread state, delete, pagination and correct deep-link routing.
- Push preferences remain accessible from Account & Settings.
- Notification actions must remain bound to the account that received them.

### Settings

Use compact native preference rows grouped by clear headings:
- Account & Privacy (opens the existing authenticated account, profile, credential, security and social controls)
- Appearance
- Playback & Data
- Downloads & Storage
- Notifications
- Accessibility & Automatic Detection
- Help & Support (About Mobster and project information)

Only expose controls that have a real backing action or permission flow. Explain permissions and background behavior plainly. Avoid turning every preference into a separate decorative card.

## Surface and component rules

- Prefer solid `surface` / `surfaceVariant` surfaces for content.
- Use selective subtle grouping on profile/social panels only where it improves hierarchy.
- Do not apply a blanket glass effect to Home, Search, Downloads, posts or media.
- The bottom navigation is flat and full-width; it is not a floating glass card.
- Use red for meaningful selection and primary actions, not as a permanent decorative glow.
- Preserve source aspect ratios and use fit/crop intentionally.
- Do not introduce decorative animation into the player, feed scrolling or download progress.

## Accessibility and motion

- Interactive controls meet or exceed 48 dp touch targets.
- Primary navigation items expose a tab role and selected state to accessibility services; the visible destination label is announced once rather than duplicated by the icon.
- Icon-only actions have meaningful content descriptions.
- Maintain contrast in both appearance modes.
- Respect system font scaling; avoid fixed-height text containers that clip.
- Support keyboard visibility and Android Back behavior.
- Respect reduced-motion settings and never use flashing/strobing effects in Pulse.
- Playback, scrolling and responsiveness take priority over decorative transitions.

## Review checklist

Before calling a screen complete, review its loading, empty, error, modal and fullscreen states in both light and dark modes. Check narrow phones, large text, keyboard visibility, gesture navigation, screen-reader labels, account switching and real playback.

A source commit is not a successful build or device test. Do not mark any acceptance item verified without the corresponding automated or physical-device evidence.
