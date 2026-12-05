# Mobster Firebase deployment

The production deployment is intentionally manual. A push to the feature branch must never deploy backend code or security rules automatically.

## Required GitHub configuration

Configure these in the repository's **Settings → Secrets and variables → Actions**:

- Repository variable `FIREBASE_PROJECT_ID`: the exact Firebase project ID for the intended Mobster environment.
- Repository secret `FIREBASE_SERVICE_ACCOUNT`: JSON for a dedicated Google service account.

The service account should have only the permissions needed to deploy Cloud Functions, Firestore rules/indexes, and Cloud Storage rules. Do not use a personal Google account key or commit credentials to the repository.

The Firebase project must have the required billing plan, APIs, Functions runtime support, and deployed prerequisites enabled. Review the Firebase CLI plan before approving a production deployment.

## Deployment procedure

1. Confirm the configured project ID is the intended environment.
2. Confirm the selected source branch has passing backend tests and Android validation.
3. Open **Actions → Deploy Mobster Firebase backend → Run workflow**. The workflow entry point is installed on the default `main` branch so GitHub can dispatch it.
4. Set `source_ref` to the tested source branch (currently `feature/mobster-discovery-feed`).
5. Confirm the workflow's “Record exact source revision” step prints the intended commit SHA.
6. Explicitly enable `confirm_production_deploy` only after reviewing the target project and exact source revision.
7. Review the workflow result and Firebase deployment output.

The workflow checks out the selected branch or commit, records the resolved SHA, re-installs dependencies, runs syntax checks and backend tests, authenticates using the repository secret, then deploys Functions, Firestore rules/indexes, and Storage rules. The source-ref value is passed to the checkout action rather than interpolated into a shell command.

## Current rollout gate

Do not deploy Pulse to production until all of the following are verified:

- Pulse lifecycle, privacy, expiry and abuse/rate-limit tests pass.
- Firestore rules and composite indexes deploy successfully.
- The backend validates that a stream identifier belongs to a currently live, eligible stream; a client-provided ID alone is not proof of liveness.
- Android debug APK builds and the Pulse overlay is tested on a physical device.
- A small controlled audience test confirms that Pulse does not interfere with playback and that aggregate fan-out remains stable.

The workflow is a deployment mechanism, not evidence that the current code is production-ready. A successful deployment should be followed by a smoke test against the deployed project.
