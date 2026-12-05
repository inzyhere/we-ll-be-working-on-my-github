# Enable Firebase Phone Authentication for Mobster

The Android application is configured against Firebase project `mobster-cac5b` and package `com.inzyhere.universalvideoextractor`.

The app uses Firebase Phone Authentication directly through `PhoneAuthProvider.verifyPhoneNumber`. The Firebase error `ERROR_OPERATION_NOT_ALLOWED` means the Phone sign-in provider is disabled for the Firebase project (or the request is being routed to a project where it is disabled). This is a project-side setting; changing Android code or rebuilding the APK cannot enable it.

## Required Firebase Console change

A Firebase project owner/editor must:

1. Open [Firebase Console](https://console.firebase.google.com/).
2. Select project **mobster-cac5b**.
3. Open **Authentication** → **Sign-in method** (or **Sign-in providers**).
4. Select **Phone**.
5. Enable the Phone provider and save.
6. Open **Authentication** → **Settings** → **SMS region policy** and ensure India is allowed if signup is being tested with an Indian number. Prefer an explicit allowed-region policy over allowing every region.
7. In **Project settings** → **Your apps** → Android app, verify package name `com.inzyhere.universalvideoextractor` and register the SHA-1 and SHA-256 fingerprints for the signing certificate used by the installed APK (debug and release certificates differ).
8. Retry phone signup. If settings were just changed, allow a short propagation period.

For development, use Firebase fictional/test phone numbers where appropriate so repeated manual tests do not consume real SMS quota. Never commit real phone numbers, OTPs, service-account keys, or signing secrets.

## What the Android code does

The app calls Firebase Phone Auth and reports provider-disabled errors with a specific explanation. It does not attempt to bypass Firebase's provider configuration or silently fall back to another identity provider.

## Verification

After the project owner enables Phone:

- Build and install a fresh APK signed with the registered certificate.
- Test OTP delivery to a real permitted number or a configured Firebase test number.
- Verify OTP completion creates/authenticates the Firebase user.
- Verify the subsequent Mobster profile setup and account API calls complete.

A successful Android build alone does not prove the Firebase provider is enabled or SMS delivery works.
