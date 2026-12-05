# Home full-length video feed UX proposal

Status: approved for implementation on 2026-11-24. The user authorized implementation of this proposal. The first Android layout slice is committed; overlay auto-hide/reveal behavior and device validation remain in progress.

## Later approved mockup direction — 2026-11-25

The user subsequently asked to restore Mobster's Android UI to the uploaded dark/light UI showcase while preserving the rest of the application. That later, explicit visual direction supersedes this proposal's full-width-card and permanently-hidden-creator-metadata recommendations wherever they conflict.

For the current Android layout, `docs/MOBSTER_VISUAL_SYSTEM.md` is authoritative: Home uses the mockup's inset rounded feed cards and visible creator/video metadata; the primary navigation is a compact flat five-destination bar; Search opens to its blank mockup state. Do not reintroduce full-bleed cards or remove creator/follow context solely to satisfy this older proposal.

Keep compatible behavior from this proposal where it does not conflict with the mockup: source aspect-ratio preservation, a lightweight transparent player overlay, reliable overlay reveal/hide, correct playback lifecycle, and preservation of all like/dislike/save/share/download actions. This note changes the visual priority; it does not authorize replacing the player, downloader, discovery engine or account/social behavior.

## Scope

This proposal applies only to full-length videos in the Home video feed. It does not redesign Shorts, search results, profile pages, external browser playback, or live streams. The only live-stream interaction change separately approved is Pulse; this Home feed proposal does not add live-stream controls.

## Source audit: current Home card

The current implementation is in `VideoDiscoverySection.kt`:

- The Home `LazyColumn` applies 16 dp horizontal content padding to every item, including video cards.
- It uses 16 dp vertical spacing between all feed items.
- Each feed card is a rounded `Surface` with a 16:10 player/thumbnail.
- Below the player, the card permanently renders a title, source/license metadata when present, creator avatar, creator username, follow/subscribe button, and a separate action row.
- The action row includes like, download, share and overflow; dislike and save are inside overflow.
- The playing state still renders a separate "Playing in Home · platform" row and Close action below the player.
- Player and thumbnail width are already `fillMaxWidth()`, but the list's horizontal padding and the stacked metadata/action rows reduce the visible player area. The card's vertical content is not part of the player, so it consumes screen space before the next video.

## Recommended layout

### 1. Make the video the primary surface

- Give full-length video items the full available content width (remove the list-wide horizontal inset from video items; retain sensible insets for the Mobster header, category chips, messages and non-video rows).
- Remove unnecessary outer card padding and large card-to-card gaps. Keep a small, consistent vertical separation.
- Use a clean, low-chrome container. Avoid nested rounded cards around a player that already has its own visual frame.
- Preserve the source video's aspect ratio where metadata is reliable. Use 16:9 as a fallback for ordinary landscape video, not a forced crop. Never stretch or crop important video content merely to fill a rectangle.
- Keep Shorts unchanged.

### 2. Remove permanent creator metadata from the video card

Remove the always-visible creator avatar, creator username, follow/subscribe row, and permanent source/license row from this Home full-length card. This is a feed-layout decision, not deletion of creator identity or follow functionality elsewhere in Mobster.

Keep the video title, but move it into the player overlay. Show at most two lines in the compact overlay; expose full title, source/license attribution and other metadata from a details/overflow action. Do not discard attribution or license information.

### 3. Transient player overlay

When the viewer taps the playing video, reveal a lightweight overlay over the video:

- Top: compact title (two lines maximum) and a close/minimize or overflow affordance only if needed.
- Centre: play/pause and optional seek feedback; avoid a permanently visible giant play button while playing.
- Bottom: playback progress/time controls, then a compact action strip for built-in Mobster like, dislike, save, share and download. Keep the primary actions easy to reach and large enough to tap.
- Use a subtle top/bottom scrim or gradient behind text/icons for contrast; no opaque full-width panel.
- Show a small loading/buffering indicator only when relevant.
- Keep full-screen, quality and subtitle controls in the overflow/player settings rather than crowding the default overlay.

Recommended initial hide timeout: 3 seconds after the last interaction. A tap reveals the overlay; subsequent interactions reset the timer. Fade it out rather than abruptly removing it.

### 4. Overlay visibility rules

- While playback is running, hide the overlay after the timeout.
- While paused, keep controls visible so the user can resume.
- While the user is scrubbing, interacting with a menu, using accessibility focus, or handling a modal control, do not hide the relevant UI.
- Buffering should show a restrained loading state; it should not cause controls to flicker.
- A tap on a control must not also trigger the background tap handler.
- Provide accessible labels and touch targets; respect reduced-motion preferences and system accessibility services.
- If a video ends or playback fails, show the relevant next-step/retry state rather than hiding it behind the timer.

## Implementation approach

Use the existing Media3 playback path and existing Home player ownership. Media3 `PlayerView` already exposes controller auto-show, hide-on-touch and a configurable hide timeout; its Compose player API also supports controls that remain hidden until explicitly shown. Prefer a small Compose overlay state machine around the existing player rather than adding another player, playback service, or parallel timer system.

Keep the overlay state local to the active feed item and key it by video URL so recycled cards cannot inherit another video's visibility/timer state. Cancel/reset pending hide work when the active item changes or leaves composition. Preserve the existing YouTube embedded-player restrictions and existing native player ownership/fullscreen transition behaviour.

## Pulse: separate live-stream scope

Pulse is the only approved built-in live-stream audience-reaction feature. No separate live like/dislike buttons or additional reaction systems are included. Before coding Pulse, test and agree:
- What viewers can express (a deliberately small, clear vocabulary; positive, neutral/curious and negative feedback without threatening or harassing gestures).
- Whether each viewer has one current Pulse state that can be changed/cleared.
- How the aggregate is displayed, including minimum participation thresholds and clear sample-size context.
- Rate limits, bot/brigading resistance and safeguards against coordinated harassment.
- Creator controls to enable, pause or hide Pulse; creators must not see an identity list of negative reactors.
- Data retention and separation from moderation reports, ranking, monetization and recommendation scoring.

Pulse should be an aggregate feedback signal, not a public roster of viewers or a claim that a small self-selected sample represents the entire audience. No Pulse implementation is included in this Home-feed UX proposal.

## Test plan before implementation approval

### Visual/layout
- Compare current and proposed cards on narrow phones, large phones and tablets.
- Verify player width reaches the intended content bounds without clipping system insets.
- Verify 16:9 landscape, 4:3, portrait and unknown-aspect sources preserve content without stretching.
- Verify long titles, missing thumbnails, missing creator metadata and source/license metadata.
- Confirm Shorts and all non-Home surfaces are unchanged.

### Overlay interaction
- Tap to show; verify auto-hide near the agreed timeout.
- Tap repeatedly; verify timeout resets.
- Pause; verify controls remain visible. Resume; verify timer restarts.
- Scrub and use menus; verify controls do not disappear mid-interaction.
- Scroll to another card, switch active playback, open fullscreen, return from fullscreen and leave Home; verify no stale overlay, timer or player ownership.
- Test touch target sizes, TalkBack focus, external keyboard/media controls and reduced motion.

### Playback/performance/regression
- Confirm overlay changes do not recreate the player or interrupt audio/video.
- Confirm no extra player/service is allocated.
- Measure frame drops, memory, first-frame latency and scroll jank against the current feed.
- Verify like/dislike/save/share/download still work and retain existing local/platform-specific semantics.
- Run Android compilation and automated tests, then verify on physical devices before calling the change complete.

## Proposed acceptance criteria

- Full-length video uses the full intended Home content width.
- No permanent creator avatar, username, follow button, source row or separate action row consumes vertical space below the player.
- Title and primary actions are available on demand in the overlay.
- Overlay hides after approximately 3 seconds of idle playback, returns on tap, and remains visible when paused or actively used.
- Player instance and playback continuity are preserved across overlay visibility changes.
- Shorts and live-stream UI are not unintentionally changed.
- No build/device verification is claimed until it has actually passed.


## Implementation progress (2026-11-24)

First Android implementation slice committed on `feature/mobster-discovery-feed`:
- Full-length Home media items now use the full available feed width; the Mobster header and category chips retain their own horizontal insets.
- Home feed vertical rhythm is tighter and the full-length media fallback is 16:9.
- Creator avatar/name/follow row, permanent source/license row, and separate below-player action row were removed from this Home card.
- Video title and platform label are placed over the media surface; source/license attribution remains accessible from the overflow menu.
- Like/dislike/save actions are suppressed for live items; Pulse remains the only live audience expression feature. Download and share remain utility actions.
- The active-player title is now shown in a compact transient top overlay with like, download, overflow and close controls; share remains available in overflow. The existing three-second idle hide/reveal state is retained, and thumbnail actions remain available through overflow.
- Commits: `c4c1704cbb910290f63694c9ed83cd3f17543675`, `fef0443f401ffde98481ea4bd0fbffefd1132309`.

**Still in progress:** overlay auto-hide/reveal and interaction state, accessibility review, responsive/device review, and Android compilation. Source-aspect-ratio preservation is now implemented in the section below, but remains unverified.


## Source aspect-ratio preservation (2026-11-24)

- Public discovery metadata now carries provider-supplied video width and height through the Python feed result, Android search-result handoff and account-scoped Home feed cache.
- Home player and thumbnail containers use a validated source aspect ratio when dimensions are available (accepted ratio range 0.45:1 through 2.4:1); missing, invalid or implausible dimensions retain the 16:9 fallback.
- Home thumbnails now use fit rather than crop, so portrait, square and non-16:9 previews are not forcibly cropped into a landscape card.
- Wikimedia Commons and PeerTube discovery adapters also preserve dimensions when their public metadata provides them.
- Added a Python regression test that verifies provider width/height survive the discovery search payload (`tests/test_feed_engine.py`; commits `907f514f78dc0a227f82e6cc42952055275d1897`, `be4ea3692f4503e97402dcf26eef97f511b94f61`). The test has not been run.
- Status: source-only implementation. Automated checks, Android compilation and physical-device layout/playback verification remain pending.
