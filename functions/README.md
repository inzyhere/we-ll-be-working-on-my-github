# Mobster Firebase Functions

This directory contains the Mobster Firebase Functions v2 backend.

## API

`index.js` exports the versioned `mobsterApiV1` HTTP function. The handler in `api.js` verifies Firebase ID tokens for authenticated routes and delegates identity, profile, social, and consent-gated recommendation operations to focused modules.

Implemented route groups are documented in [the OpenAPI v1 contract](../docs/openapi-v1.yaml). The API includes health and principal verification, private account-profile synchronization, username reservation, public-profile reads/updates, validated profile-picture attachment/removal, social relationship operations, moderation reports, and opt-in recommendation-model synchronization.

Profile pictures are uploaded to the owner's `profilePictures/{uid}/` Storage path. Storage rules restrict writes to the owner, allow only JPEG/PNG/WebP up to 5 MB, and allow reads to the owner or discoverable profiles. The API verifies the uploaded object's path and metadata before attaching it to the public profile. The Firebase Storage bucket must be initialized in the project before this flow can be used.

## Authentication and identity

Android sign-in uses Google Credential Manager and Firebase Authentication. Mobster API requests send a Firebase ID token as a Bearer token. The server verifies the token and derives the UID from verified claims; clients must never submit a UID or role as authority.

Google sign-in for Mobster is separate from optional YouTube authorization. YouTube access tokens and provider cookies must never be sent to Mobster identity endpoints or stored in the private account profile.

## Administrator bootstrap

The callable `claimMobsterAdmin` grants the administrator custom claim only when the signed-in UID appears in the server-side `MOBSTER_BOOTSTRAP_ADMIN_UIDS` environment allowlist. The callable `revokeMobsterAdmin` is restricted to the same bootstrap allowlist, removes a target's admin claim, and revokes that account's refresh tokens. A bootstrap UID must first be removed from deployment configuration before its claim can be revoked. The Android client cannot choose or assign an admin role.

`getMobsterStaffMembership` returns only the signed-in user's current role, active state and explicit grants. It reads current administrator claims from Firebase Auth rather than trusting potentially stale token claims.

Administrators can use `setMobsterStaffMembership` and `removeMobsterStaffMembership` to manage manager/employee access. Staff membership documents and audit records are server-only. Every non-admin permission is an explicit namespaced grant (for example, `reports:read`); role names alone do not imply access. Protected backend operations must call the shared `requirePermission` policy with the verified caller UID and claims. Staff grants are never stored in client-editable profile documents.

Configure the bootstrap allowlist through trusted deployment configuration, never source control. Do not use an email address or client-provided profile field as the authorization source.

## Account deletion

`DELETE /v1/me/account` requires a recently reauthenticated Firebase identity (five-minute `auth_time` window). The server creates a private deletion-job lease that blocks other API, Firestore and Storage access while deleting the account's profile, username reservations, private Firestore tree, social edges, staff membership, profile pictures and recommendation snapshot, and retains moderation reports with account identifiers removed. Firebase Auth deletion occurs last. If a function process is interrupted, the signed token from the original recently authenticated request can retry while the server-side job is `in_progress`; a three-minute lease prevents concurrent cleanup. The Firebase Auth identity remains enabled until the final deletion step, so interrupted jobs can be resumed without locking the owner out. Ordinary failures release the lock and require fresh reauthentication for another attempt. The Storage rules use the documented Firestore cross-service rule functions to read the deletion marker; deploying those rules may prompt for the required Firestore-to-Storage IAM connection permission.

## Local verification

From this directory, with Node.js 22 installed:

```bash
npm ci
npm test
npm run lint
```

## Deployment

A trusted project maintainer must authenticate with Firebase and select the existing project before deployment. Deployment may require Cloud Functions billing configuration. A GitHub commit does not deploy backend code. Do not enable billing or deploy paid resources without explicit approval.

Never commit service-account keys, admin credentials, OAuth access tokens, or private provider cookies.


## Staff moderation API

The versioned HTTP API exposes `GET /v1/staff/reports?type=posts|users` for callers with the explicit `reports:read` permission. Results are paginated and projected to a bounded, minimal report shape. `PATCH /v1/staff/reports/{type}/{reportId}` requires `reports:resolve` and can mark an open report as `dismissed` or `actioned`; every transition is transactional and appends a server-only `moderationAudit` record. Marking a report `actioned` records that staff handled it separately; it does not itself delete content or suspend an account. Client access to report and audit collections remains denied by Firestore rules.

The staff console can also query `GET /v1/staff/members` with `staff:read` and `GET /v1/staff/audit` with the separate `staff_audit:read` permission. Both endpoints use bounded cursor pagination and return explicit projections rather than raw Firestore documents. Staff membership and audit collections remain inaccessible to client SDKs.

Current administrators can manage staff through the shared HTTP API: `POST /v1/admin/staff` assigns a manager or employee with an explicit permission list, and `DELETE /v1/admin/staff/{uid}` removes that membership. The service re-reads the actor from Firebase Auth, checks current administrator claims, checks account-deletion leases for both accounts, and writes server-only audit events. A client-supplied role or UID is never treated as authority.

Staff with `content:moderate` can hide or restore a community post through `PATCH /v1/staff/posts/{postId}`. The status transition and `moderationAudit` event are atomic. Existing public profile/feed/comment/audio readers require published post status, so a hidden post is no longer surfaced or playable through the Mobster API. Restoration is explicit and audited; report resolution remains a separate staff decision.

## Notification inbox

The authenticated API exposes `GET /v1/me/notifications` with a maximum page size of 50 and opaque document cursors, `PATCH /v1/me/notifications/{notificationId}` to set read/unread state, and `DELETE` to remove an owned notification. The inbox is recipient-scoped; callers cannot inspect or mutate another user's notification IDs. New follower, follow-request, accepted-follow, post-comment and post-like events create inbox entries in the same Firestore transaction as the underlying social action. Notification documents are server-only and indexed by recipient and creation time.

Push delivery preparation includes authenticated `POST /v1/me/devices` and owner-only `DELETE /v1/me/devices/{deviceId}`. Device IDs are SHA-256 hashes of push tokens; tokens and notification preferences are server-only. `GET/PATCH /v1/me/notification-preferences` returns safe defaults and accepts only explicit boolean settings. Account deletion removes all device registrations and preferences and anonymizes actor identity in retained notification inbox entries. FCM delivery triggers and platform-client token lifecycle integration are still pending.

A Firestore `notifications/{notificationId}` creation trigger sends FCM notifications to registered Android, iOS and web devices. Delivery respects global and per-event preferences, records delivery state/attempt counts, retries failed sends, and removes tokens FCM identifies as invalid or unregistered. The trigger uses a short processing lease to reduce duplicate sends from concurrent event deliveries. Push delivery is best-effort; Firebase credentials/platform configuration and real-device delivery still require integration verification.

## Account discovery

`GET /v1/discover/users?q={prefix}` searches discoverable accounts by username prefix. It requires an authenticated viewer, caps pages at 30, uses a composite index and cursor pagination, excludes the viewer, excludes accounts with an active deletion lease, and filters blocks in either direction. Only an explicit public profile projection is returned; private-but-discoverable profiles can be found, but their visibility remains marked `private` so clients can offer a follow request rather than treating them as public.

Audio social posts support optional, bounded `title` and `artist` metadata alongside the caption. Metadata is returned consistently from owner post lookups, profile post lists and the followed-user feed. Text posts cannot set audio title/artist fields; media attachments remain restricted to verified audio objects.

The followed-user feed and public profile post list accept an optional `type` filter (`text`, `voice`, or `audio`; omit or use `all` for mixed posts). Filtering is performed in Firestore with a matching composite index, and cursors are validated against the selected type to prevent cross-filter pagination confusion.

Uploaded audio posts require an explicit uploader declaration that the person owns the audio or has permission to share it on Mobster. The declaration and server timestamp are stored with the post for moderation context; this is not independent proof of copyright ownership or a substitute for a formal notice-and-takedown process. Post reports include a dedicated `copyright` reason so staff can triage rights complaints.
