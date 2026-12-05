# Verified contact email and username authentication

Status: implementation in progress on `feature/mobster-account-auth-cloud-data`

## Decision

Mobster must keep the public username/password experience while adding a real, verified contact email to each account. The contact email is private account data; it is never copied to `publicProfiles`, username reservations, logs, analytics, or client-readable lookup responses.

Do **not** implement a callable that returns a user's contact email from a username. That would turn username discovery into an email-harvesting endpoint. Do not use the synthetic `@auth.mobster.app` alias as a deliverable address or as proof of email ownership.

## Authentication boundary

Firebase Phone Auth remains the canonical account identity and UID. Google sign-in remains an optional linked provider. A verified contact email is a separate account-security attribute and is required for Firebase SMS MFA eligibility.

The legacy username/password implementation uses Firebase Email/Password with a deterministic synthetic email alias. Firebase has only one primary email per Firebase user, so the migration replaces that alias with the verified contact email while preserving the UID and password provider. The server resolves the username only after verifying the supplied password; returning the verified email after that proof is not a username-enumeration endpoint. Android then calls Firebase `signInWithEmailAndPassword`, so Firebase itself enforces MFA.

Therefore, username/password must be migrated to a server-mediated credential exchange before removing the alias:
1. A user who is already authenticated with the canonical phone or Google identity adds a contact email.
2. Firebase sends an email verification message. The client must refresh the Firebase user and confirm `emailVerified == true`; a client-supplied boolean or unverified token claim is never accepted.
3. The backend binds the verified email to the authenticated UID after verifying the Firebase ID token and enforcing uniqueness transactionally. The email is stored only in a private UID-scoped document.
4. Username/password login is verified server-side against a dedicated password credential record. Only after the password is correct does the API return the account's verified Firebase email to that same client; Android immediately passes it to Firebase's native Email/Password sign-in. There is no username-only email lookup, and incorrect credentials never reveal the email. Native Firebase sign-in preserves the normal MFA challenge and resolver.
5. Password credential records use a modern password KDF with per-account salt and parameters stored alongside the hash; comparisons are constant-time. Add IP/account-based throttling, generic failure responses, abuse monitoring, and lockout/backoff. Never log passwords, hashes, tokens, or email addresses.
6. Existing alias-based accounts remain usable until the user completes email verification. Verification replaces Firebase Auth's synthetic alias with the real address; from that point, username login requires the server credential to be enrolled. If the app is closed between verification and enrollment, the user must return through phone OTP or Google sign-in and finish migration in Account & Settings. Never bulk-copy or attempt to recover Firebase password hashes. The migration preserves the same UID and social graph.
7. Password reset continues to require the existing verified phone challenge. After phone verification, the backend password verifier is rotated for migrated accounts; legacy accounts continue to update their existing Firebase password. A contact email does not silently become a password-reset authority.
8. Account deletion removes the private email binding, normalized lookup reservation, password credential record, account-linked rate-limit state and verification workflow data. Username changes update the credential's username index in the same Firestore transaction as the username reservation and public profile, without changing the UID.

## Data model and privacy

- `users/{uid}/private/contact`: private contact email, normalized lookup key, verification timestamp, and schema version. Reads/writes are backend-only. The legacy `users/{uid}.email` root field is deliberately blanked during profile sync.
- `usernameReservations/{normalizedUsername}`: existing UID reservation remains backend-only.
- `usernameLoginCredentials/{uid}`: password KDF metadata and hash; backend-only. Never readable by clients.
- `usernameLoginIndex/{normalizedUsername}`: normalized username-to-UID index; backend-only. No email is stored in this index.
- `contactEmailReservations/{hmacSha256(normalizedEmail)}`: UID reservation; backend-only. Store an HMAC-SHA-256 digest instead of the raw address in the reservation document.
- `usernameLoginRateLimits/{key}`: backend-only, bounded and expiring throttling state. Account and account/IP buckets carry the UID for deletion cleanup; IP-only buckets store only a digest. A scheduled function removes expired records daily. Do not store raw IP addresses.

Do not place contact email, password material, or email lookup values in public profile documents, Firestore client-readable collections, analytics events, crash messages, or UI diagnostics. A successful authenticated account settings screen may display the signed-in user's own email, with a clear verified/unverified state.

## Android frontend scope

The account experience must be implemented in the existing Mobster visual system, not as a new dashboard or generic web form:

- Registration/setup: collect contact email alongside display name, username and password; explain that the email is private and must be verified. Keep phone OTP as the account identity step.
- Verification: show a pending state, resend action with cooldown, refresh/check status, change-email action, and clear failure/retry states. Do not mark the email verified merely because a send operation succeeded.
- Account settings / Me: show the masked contact email and verification state; allow changing it only after recent authentication and verify the replacement before swapping the binding.
- Username/password login: keep the username field and password field. Send credentials over TLS to the Mobster API exchange endpoint; after password verification, use the returned verified email with Firebase's native `signInWithEmailAndPassword`. Do not show or prefill the email in the login UI. Legacy accounts without a server credential continue through the old Firebase alias flow until they migrate.
- Google and phone OTP: retain existing flows and link them to the same UID. Handle provider collisions without automatic account merging.
- MFA: expose enrollment only when Firebase reports a genuinely verified email and the account has a recent-authenticated session. Username/password resolution never issues custom tokens. Firebase's native Email/Password sign-in handles the second-factor challenge and Android uses the existing `FirebaseAuthMultiFactorException` resolver.
- Recovery: preserve phone OTP recovery. Never imply that contact-email verification alone resets a password.

All fields, buttons, resend controls, loading indicators, validation, error states, keyboard behavior, TalkBack labels, narrow-screen layouts, and light/dark appearances must be functional. Preserve Palette 01 and the existing navigation and spacing tokens.

## Rollout and migration

1. Implement private contact-email binding, uniqueness reservations, verified-token checks, and server-only Firestore rules. (Implemented; automated tests added, not yet run.)
2. Implement Android registration, verification-pending, contact-email settings, existing-account migration, username login, and password recovery synchronization. (Implemented in the current branch; not yet build-verified.)
3. Implement scrypt-based server credential enrollment and password-proof email resolution, account/IP throttling, and username-index updates inside the username-claim transaction. (Implemented; automated tests added, not yet run.)
4. Keep legacy alias sign-in for accounts that have not migrated. Migrate only after explicit verified-email ownership and credential enrollment. Never infer ownership from legacy profile fields.
5. Keep username/password sign-in on Firebase's native Email/Password flow so MFA remains enforced by Firebase.
6. Set the Firebase Functions secret `MOBSTER_CONTACT_EMAIL_HMAC_KEY` to a random value of at least 32 characters before deployment. Do not rotate it without migrating existing email reservation keys. Deploy the API and daily throttle-cleanup scheduler, then validate account-deletion cleanup, email change collisions, provider linking, and process-death recovery.
7. Only after implementation is complete, run backend tests, Firebase emulator tests, Android unit/UI tests, lint, and a full debug build. Test real OTP/email delivery and MFA on controlled physical devices before production rollout.

## Current branch caveat

The branch now contains the backend service, API routes, Firestore restrictions, account cleanup, Android registration/settings/login integration, and automated test cases. These changes are committed but have not yet been run through the test suite or Android build. Firebase secret configuration, API/scheduler deployment, and real email/OTP delivery have not been verified. Username/password sign-in uses Firebase's native MFA challenge after the backend proves the username/password pair. This path is implemented in code but remains unverified until emulator and device tests pass.
