# Mobster backend architecture

## Architecture direction

Mobster is one platform with multiple clients, not a collection of independently implemented apps. The platform-independent target, modular boundaries, authorization model, API conventions, and migration sequence are defined in [platform-architecture.md](platform-architecture.md). The accepted decision is recorded in [adr/0001-platform-independent-modular-backend.md](adr/0001-platform-independent-modular-backend.md).

The platform architecture is the target; it must not be confused with already shipped functionality. In particular, the current Android direct-Firestore profile flow is transitional. Future web, iOS, and staff clients must consume Mobster-owned versioned APIs rather than access production collections directly.

## Current implementation: backend v1 foundation

Firebase project: mobster-cac5b.

The Android app uses Firebase Authentication for Mobster identity and Cloud Firestore for a private account profile. Google sign-in for Mobster is deliberately separate from optional YouTube OAuth. A YouTube access token must never be written to Firestore or sent to Mobster backend functions.

### Account and profile

- Firebase Auth UID is the stable initial account subject, to be hidden behind a Mobster identity abstraction at the server boundary.
- Private profile document: users/{uid}.
- Current profile fields: uid, displayName, email, photoUrl, schemaVersion, createdAt, updatedAt.
- Profile writes use merge semantics and preserve the original creation timestamp.
- Firestore rules allow a user to read only their own private account document. Root account-profile writes are server-only through the authenticated Mobster API; clients cannot assign roles or admin claims.
- `POST /v1/me/username` reserves a normalized 3–20 character handle through a trusted transaction. Handles are case-insensitive, reserved names are blocked, and changes are limited to once per 30 days. The server creates a separate `publicProfiles/{uid}` document; it starts private and undiscoverable, with no email, phone, private avatar URL, or copied private display name.
- Clients cannot write public profile documents or read/write username reservation records. Public-profile reads by other users require explicit discoverability. Profile-picture uploads use owner-scoped Firebase Storage paths, strict image MIME/size rules, and a server-validated object-path attachment API; arbitrary image URLs are rejected.
- Local app data remains on-device unless a feature explicitly syncs it. Signing in does not silently upload watch history or raw engagement events.
- Staff access is separate from public/private user profiles. `staffMemberships/{uid}` stores an explicit manager/employee role, bounded namespaced permissions, active status and update attribution. `staffMembershipAudit` records assignment/removal events. Both collections are server-only; clients cannot read or write them.
- The bootstrap UID allowlist is the only path to administrator custom claims. Administrators can assign or remove manager/employee memberships through protected callables. Staff roles do not imply broad permissions: every non-admin action must be checked against an explicit permission grant through the shared authorization module.

### Creator media and upload pipeline

- Creator video uploads use the existing Firebase Auth identity and the authenticated `/v1/me/creator-media` API; no second account system is introduced.
- Upload metadata is stored server-side in `creatorMedia/{mediaId}`. Clients cannot read or write these documents directly.
- Video bytes use owner-scoped `creatorMedia/{uid}/{mediaId}/source` Storage objects. Storage rules require a matching server-created record, owner UID, media ID, video MIME type and bounded size.
- The API verifies the completed Storage object's trusted metadata against the original declaration. Client-provided MIME and size values are never accepted as proof of upload integrity.
- Rights declaration, safety verdict, moderation decision and processing completion are independent gates. The publication policy is fail-closed: a creator video remains pending until upload is verified, processing is ready, rights are cleared, safety is clean and moderation is approved.
- The current implementation creates and verifies uploads and reports processing state. A production malware scanner, video transcoder/metadata worker, automated moderation provider, and publication event consumer are not yet deployed. A rights attestation is a creator declaration, not independent proof of ownership or a licence.
- Creator videos are a distinct media domain. The existing social post contract remains text, voice and uploaded audio; this migration does not silently enable video attachments on social posts.

## Privacy and encryption baseline

The binding privacy, data-classification, encryption, and verification requirements are documented in [privacy-security-baseline.md](privacy-security-baseline.md). Treat that document as the source of truth when adding collections or sync paths. In particular, public profiles must be separate from users/{uid}, contact details must never be public, username reservation must be trusted and atomic, and E2EE must not be claimed before implementation and testing.

## Target data domains

These are intended domains, not a declaration that the collections or APIs already exist:

- publicProfiles/{uid}: explicitly public creator-facing profile fields.
- users/{uid}/preferences/{documentId}: private settings and personalization controls.
- users/{uid}/savedVideos/{videoId}: user-owned saved items.
- users/{uid}/history/{eventId}: user-owned history, subject to retention and sync controls.
- users/{uid}/engagementEvents/{eventId}: consented, append-only feed feedback for recommendation learning.
- channels/{channelId}, follows/{edgeId}, posts/{postId}, comments/{commentId}: Mobster-owned social graph and creator content.
- `staffMemberships/{uid}` and `staffMembershipAudit/{auditId}`: implemented server-authoritative staff access records; never client-writable role fields on user profiles.

## Runtime and service boundaries

1. Android/iOS/web/staff clients: presentation, platform capabilities, local cache and bounded sync.
2. Mobster API: token verification, validation, authorization, rate limits, stable response contracts and audit context.
3. Identity and access modules: principal identity, scoped memberships and permission evaluation.
4. Domain modules: profiles, social, creator, discovery, administration and workforce.
5. Infrastructure adapters: Firebase initially, with storage and provider-specific types kept outside domain logic.
6. Media engine: separate provider adapters and playback infrastructure; no Firebase dependency in the critical playback path.

Start as a modular monolith. Do not create a microservices fleet until independent scaling, fault isolation, ownership, or deployment cadence makes that trade-off worthwhile.

## Deployment notes

- google-services.json is already present for the Android package.
- Enable Google as a sign-in provider in Firebase Authentication before testing sign-in.
- Deploy firestore.rules and storage.rules to the existing Firebase project before production use. Profile-picture uploads also require an initialized Firebase Storage bucket.
- Cloud Functions deployment may require the Firebase project to use the Blaze billing plan. Do not enable billing or deploy paid resources without an explicit owner decision.
- Never commit service-account keys, admin credentials, OAuth access tokens, or private provider cookies.
