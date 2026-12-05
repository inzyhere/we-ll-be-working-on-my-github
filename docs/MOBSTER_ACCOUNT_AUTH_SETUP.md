# Mobster account authentication setup

This branch introduces Firebase-backed phone authentication, username/password credentials, Google sign-in, SMS password recovery, and Firebase phone multi-factor enrollment/challenges.

## Firebase Console requirements

Configure the existing Firebase project used by google-services.json:

1. Authentication → Sign-in method:
   - Enable Phone.
   - Enable Email/Password. Mobster uses a deterministic, non-deliverable Firebase email alias derived from the normalized username for the password credential. It is not the user's contact email.
   - Keep Google enabled for optional Google sign-in.
2. Authentication → Settings → SMS region policy:
   - Allow the countries in which Mobster will send OTPs. Configure India (+91) deliberately and monitor SMS abuse/cost.
3. Authentication → Settings → Multi-factor authentication:
   - Enable SMS as a second factor if the Firebase project and region support it. Firebase also requires users to have a verified email address; the synthetic Mobster username alias cannot be used for this.
   - Confirm the project's billing/identity requirements and SMS quota before production rollout.
   - Define a verified support recovery process before enabling MFA for production users: Firebase SMS MFA does not provide Mobster-managed backup codes in this implementation.
4. Android app verification:
   - Register the production signing certificate fingerprints required by Firebase Phone Auth / Play Integrity.
   - Test OTP delivery on a real device. Firebase test phone numbers may be used only for controlled development/testing.
5. Google: keep the existing Web OAuth client ID and Android OAuth configuration valid.
6. Deploy the existing Mobster Cloud Functions and Firestore rules after reviewing the branch changes.

## Account model

- Phone OTP creates/signs in the canonical Firebase UID.
- Username/password is linked to that same UID using a SHA-256-derived internal Firebase email alias (<digest>@auth.mobster.app). This alias is not a deliverable email and must never be displayed as a contact address.
- Forgot-password uses a fresh phone OTP sign-in, then updates the password on that authenticated account.
- Google is an optional linked provider. Google-created accounts are required to verify a phone before completing username/password setup.
- Firebase SMS MFA is an optional additional factor, but Firebase requires a verified email address before enrollment. The internal `<digest>@auth.mobster.app` username/password alias is non-deliverable and does not satisfy this requirement. The UI therefore blocks enrollment unless Firebase reports a genuinely verified non-alias email. A verified-email enrollment path must be completed before claiming SMS MFA is available to every account. When enrolled, Firebase challenges username/password, Google, or phone-based sign-in/recovery as required. Enrollment uses a separate phone number from the account's primary phone sign-in credential.
- YouTube OAuth remains a separate optional connection; it is not Mobster authentication.
- If a phone number or Google credential is already attached to a different Firebase UID, Firebase rejects linking it to the current account. Automatic account merging is not implemented; users must sign in to the existing account rather than silently combining identities.

## Data ownership

- users/{uid}/savedVideos/{videoId} stores saved videos.
- users/{uid}/likedVideos/{videoId} stores liked videos.
- users/{uid}/dislikedVideos/{videoId} stores disliked videos.
- users/{uid}/videoFeedback/{videoId} stores per-surface satisfaction feedback.
- users/{uid}/creatorFollows/{creatorId} stores Mobster follows for non-YouTube creators; YouTube subscriptions remain owned by the connected YouTube account and YouTube API.
- users/{uid}/engagementEvents/{eventId} stores a bounded private stream of feed/search/playback learning signals for the account. The latest 1,000 events are retained; anonymous browsing signals stay in session memory only. Search history is derived from these records and can be removed from the account.
- users/{uid}/history/{videoId} stores the latest watch-history entry per video; the account retains at most 500 entries.
- Firestore rules restrict these collections to the authenticated UID and block access while account deletion is active. Write rules also enforce per-collection field allowlists, URL/metadata size bounds, valid reaction values, and required timestamps. The download-suggestion worker reads the same cloud event stream directly so background recommendations do not depend on a retired local event log.
- Existing UID-scoped local saved/liked/history records, recommendation events, and non-YouTube creator-follow keys are migrated with deterministic document IDs. Legacy keys are removed only after all cloud batches succeed.
- Unattributed pre-account global/anonymous search, watch-history, creator-follow, profile-cache, YouTube-recommendation and engagement-event stores are cleared rather than assigned to the first account. Account-scoped legacy records are migrated only into their matching UID.
- Theme, downloads, playback caches, ranker weights/training cache, and device-only settings remain local. Raw feed/search/playback interaction events are private account data and are stored in Firestore after sign-in; anonymous browsing events are session-memory-only. Saved videos, likes/dislikes and watch history require a Mobster account; the activity screen offers sign-in rather than presenting missing anonymous data as a synced empty account.

## Important production checks

- Verify OTP delivery, resend throttling, account recovery, provider linking, MFA enrollment/challenge, account deletion reauthentication with and without MFA, account switching, and sign-out on physical devices.
- Verify the Firestore rules are deployed before enabling the new cloud interaction screens.
- Review SMS abuse protections and Firebase quotas.
- The username-derived email alias is an internal Firebase credential identifier. Do not add email-verification or email-reset links for this alias; recovery is phone-based.
- If the product later supports changing usernames, update the linked Firebase alias atomically as part of that flow. Do not change the public username alone.