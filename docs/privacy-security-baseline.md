# Mobster privacy and security baseline

Status: engineering requirements; implementation must be verified feature by feature.

## Product rule

Mobster must protect user privacy by default and minimize the data it collects. Convenience must not depend on exposing personal contact information.

A Mobster username is the shareable identity. Email addresses, phone numbers, authentication credentials, provider tokens, and private account identifiers are never public profile fields.

## Data classification

### Private account data
Stored under `users/{uid}` and readable only by the authenticated owner:
- Firebase UID and account metadata
- Email address and private account photo URL
- Private preferences and privacy controls
- Saved videos, likes/dislikes, watch history, search history, non-YouTube creator follows, and bounded feed/search/playback engagement events. These account features sync to the authenticated UID-scoped Firestore collections and are readable only by that owner.

Never copy private account fields into public profile documents or public API responses.

### Public profile data
Stored separately under `publicProfiles/{uid}`. The initial trusted username-claim operation creates this document with:
- Unique username and normalized username lookup key
- Blank display name until the user explicitly chooses a public display name
- Empty biography until explicitly chosen; an optional owner-scoped profile-picture object path is exposed only through the profile projection, with actual image access governed by Storage rules
- `visibility: private` and `discoverable: false` by default

Future profile-editing APIs may publish only explicit allowlisted fields. Email, phone, Firebase authentication tokens, provider tokens, private watch history, and private engagement signals are never public fields.

Public profile visibility is enforced by Firestore rules and trusted backend operations, not merely hidden in the Android UI. Username uniqueness/reservation uses a trusted Firestore transaction. Clients cannot claim, read, or overwrite reservation records or directly write public profile documents. Authenticated prefix discovery returns only opted-in profiles, excludes either-direction blocks and active account deletions, and includes the caller's own relationship state without exposing contact details.

## Contact and discovery rules

- No contact-book upload or phone/email-based friend discovery by default.
- Users may share their username themselves.
- Username search must respect discoverability and blocking settings.
- A username is not consent to reveal contact details or permit unsolicited contact.
- Do not expose personal contact information in profiles, search results, comments, feeds, notifications, analytics, logs, or error messages.
- Any future messaging feature must include user controls such as message permissions, blocking, and reporting.

## Encryption requirements

### In transit
- Use HTTPS/TLS for all network communication.
- Never disable certificate validation in production.
- Do not put secrets or access tokens in URLs.

### At rest
- Firebase-managed encryption at rest is a baseline, not end-to-end encryption.
- Use Android Keystore-backed cryptographic keys for sensitive local app data where application-level encryption is warranted.
- Use authenticated encryption (for example AES-GCM) with a unique nonce per encryption operation.
- Never hardcode keys, commit keys, store keys beside ciphertext, or log plaintext secrets.
- Define key rotation, backup, device migration, and recovery behavior before encrypting data that users expect to recover across devices.
- Avoid encrypting public fields or low-sensitivity data in ways that break legitimate search and access controls.

### End-to-end encryption
- Private messages, if introduced, should use a reviewed E2EE protocol and audited libraries.
- The server should store ciphertext and only the minimum routing metadata required.
- Do not invent a home-grown messaging cryptographic protocol.
- Do not claim E2EE until key exchange, multi-device behavior, recovery, attachment handling, and security testing are implemented.

## Authorization and backend rules

- Default deny: every new Firestore collection needs an explicit access policy.
- Enforce ownership, field allowlists, field types, size limits, and immutable fields in security rules or trusted server code.
- Clients must never assign roles, moderation status, admin claims, or privileged counters.
- Use trusted server-side atomic operations for globally unique usernames, follow-request transitions, moderation, and other privileged mutations.
- Keep public profile data physically/logically separate from private account documents.
- Keep media extraction and playback independent of Firebase availability.

## Recommendation model sync

Account interaction history and recommendation-model synchronization are separate data paths. After sign-in, Mobster stores the latest 500 watch-history entries and the latest 1,000 bounded feed/search/playback engagement events in private owner-only subcollections under `users/{uid}`; search history is derived from those private events. Anonymous browsing signals remain in session memory only. Firestore rules enforce owner access, field allowlists, size/type limits, and account-deletion locks. Account deletion removes the private account tree and its subcollections.

Cross-device recommendation-model synchronization remains a separate, explicit account-level opt-in. The API stores only bounded champion weights for non-identifying aggregate features (such as query/history overlap, freshness, novelty and duration bucket) plus aggregate training/evaluation metrics in the server-only `recommendationModels/{uid}` collection. Lexical feature keys derived from titles, creators, platforms or individual interests remain on-device and are stripped before model upload; imported aggregate weights are merged without replacing each device's private lexical weights. Firestore client reads and writes for this model collection are denied. Model keys and values are schema-validated and size-bounded. Disabling model sync removes the cloud model and leaves a model-free revocation tombstone so other devices honor the opt-out. Offline revocations are retried on a later connected app session.

## Data minimization and user control

- Do not upload contacts.
- Explain during account creation that saved items, watch history, search history and feed activity are stored privately in the user account and sync across devices.
- Keep aggregate recommendation-model upload separately opt-in; do not treat account sign-in as consent to model training beyond the disclosed account interaction features.
- Collect only fields required for a defined feature.
- Define retention and deletion behavior for every new data domain.
- Provide understandable privacy controls and avoid opt-in choices hidden in unrelated screens.
- Avoid placing personal data in analytics, crash reports, debug logs, or notifications unless strictly necessary.

## Public profile editing milestone

The current API supports authenticated updates to display name, biography, visibility, and discoverability. Only those fields are accepted; email, phone, account photo URL, UID, role, and arbitrary fields are rejected. Private visibility always disables discoverability. Exact public-profile lookup returns only its documented public projection and returns the same not-found response for private, undiscoverable, and unknown usernames. Authenticated prefix discovery is a separate opt-in path: it returns username, display name, visibility and the caller's relationship state, but never returns Firebase UIDs, profile Storage paths, contact details or private account fields.

Profile-picture upload and removal are implemented through an authenticated, owner-scoped Storage flow. The server validates the object path, metadata, extension and file signature; uploads are limited to JPEG/PNG/WebP and 5 MB. Storage reads are governed by profile visibility, approved follow edges and either-direction block checks. Never reuse the private account photo URL or accept arbitrary image URLs. This is separate from posts: user posts remain text, in-app voice recordings, and uploaded audio only; image/video post attachments are not permitted.

## Implementation sequence

1. Audit existing local storage, Firestore documents, logs, and sync paths for sensitive data.
2. Add privacy settings and a separate public profile model with strict rules. (Public profile edit and username lookup API now implemented; verify with emulator rules and integration tests.)
3. Implement username reservation/search through a trusted atomic operation; username reservation and exact discoverable lookup are implemented. Do not expose email/phone lookup.
4. Add social graph and creator features with private-account, follow-request, block, and report semantics.
5. Add opt-in cloud sync for sensitive personal activity.
6. Add application-level local encryption after inventorying data and defining migration/recovery behavior.
7. Implement E2EE only as a separately reviewed messaging project.

## Verification gate

A feature is not privacy-complete merely because the UI hides a field. Verify Firestore rules with emulator tests, inspect API payloads and logs, test cross-account access, test private-profile discovery, and test data deletion/retention. Do not claim encryption or privacy guarantees that have not been tested.


## Social graph and safety milestone

The versioned API supports trusted follow/unfollow, private-account follow requests, block/unblock, and profile reports. Public profiles are followed directly; discoverable private profiles expose only a minimal profile projection and create pending requests that only the target account can accept or decline. Discoverability is an independent opt-in setting and defaults off, including for private accounts. Blocking removes follow edges and pending requests in both directions, and a block in either direction prevents new follow interactions.

The follow-request inbox returns only username and display name. Authenticated public-profile reads also return the same not-found response when either account has blocked the other; anonymous reads cannot be associated with a block relationship. Reports are stored in a server-only moderation collection with reporter and target principal IDs, a fixed reason category, bounded optional details, status, and server timestamp. Firestore rules explicitly deny client access to follow edges, follow requests, block edges, and reports. All mutations require a verified bearer token and derive the actor UID from that token.

The current API includes a bounded following list, notification inbox/preferences/device registration, server-triggered FCM delivery, staff report review and post moderation, plus an account-deletion cascade. Own-profile post responses now include post, follower and following counts for the profile header; a paginated follower-list API and a separately documented report-retention policy are not currently established. These capabilities remain subject to full integration, security-rule and device verification.
