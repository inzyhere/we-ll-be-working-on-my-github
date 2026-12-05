const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");

const emulatorEnabled = process.env.MOBSTER_FIRESTORE_RULES_EMULATOR === "1";
const authHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
const firestoreHost = process.env.FIRESTORE_EMULATOR_HOST;
const projectId = process.env.GCLOUD_PROJECT || process.env.GCP_PROJECT || "demo-mobster-ci";

function host(value) {
  return String(value || "").replace(/^https?:\/\//i, "").replace(/\/$/, "");
}

test("Firestore emulator enforces Mobster account and public-profile boundaries", {
  skip: !emulatorEnabled
}, async (t) => {
  assert.ok(authHost, "FIREBASE_AUTH_EMULATOR_HOST must be set by Firebase emulators:exec");
  assert.ok(firestoreHost, "FIRESTORE_EMULATOR_HOST must be set by Firebase emulators:exec");
  const app = initializeApp({ projectId }, `mobster-firestore-rules-${process.pid}`);
  const adminDb = getFirestore(app);
  const authBase = `http://${host(authHost)}`;
  const firestoreBase = `http://${host(firestoreHost)}/v1/projects/${projectId}/databases/(default)/documents`;

  async function createTestUser(label) {
    const email = `${label}-${crypto.randomUUID()}@example.test`;
    const response = await fetch(
      `${authBase}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=fake-api-key`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          email,
          password: `MobsterRules-${crypto.randomUUID()}!9`,
          returnSecureToken: true
        })
      }
    );
    const body = await response.json().catch(() => ({}));
    assert.equal(response.status, 200, `Auth emulator sign-up failed: ${JSON.stringify(body)}`);
    assert.ok(body.localId, "Auth emulator must return a UID");
    assert.ok(body.idToken, "Auth emulator must return an ID token");
    return { uid: body.localId, idToken: body.idToken };
  }

  async function documentRequest(path, token, options = {}) {
    const headers = {};
    if (token) headers.Authorization = `Bearer ${token}`;
    if (options.body) headers["Content-Type"] = "application/json";
    return fetch(`${firestoreBase}/${path}`, {
      method: options.method || "GET",
      headers,
      body: options.body ? JSON.stringify(options.body) : undefined
    });
  }

  async function expectDenied(response, message) {
    const body = await response.text();
    assert.equal(response.status, 403, `${message}; expected permission-denied, received ${response.status}: ${body}`);
  }

  function publicProfile(username, visibility = "public", discoverable = true, extra = {}) {
    const now = new Date();
    return {
      username,
      usernameNormalized: username,
      displayName: "Mobster test profile",
      bio: "",
      visibility,
      discoverable,
      createdAt: now,
      updatedAt: now,
      lastUsernameChangeAt: now,
      ...extra
    };
  }

  try {
    const owner = await createTestUser("owner");
    const other = await createTestUser("other");
    const suffix = crypto.randomUUID().replace(/-/g, "");

    await adminDb.collection("users").doc(owner.uid).set({ username: "owner_test" });
    await adminDb.collection("users").doc(owner.uid).collection("private").doc("contact")
      .set({ email: "private@example.test" });
    await adminDb.collection("users").doc(owner.uid).collection("private").doc("preferences")
      .set({ theme: "dark" });

    await adminDb.collection("publicProfiles").doc(owner.uid)
      .set(publicProfile("owner_test"));
    await adminDb.collection("publicProfiles").doc(other.uid)
      .set(publicProfile("other_test", "private", false));
    await adminDb.collection("publicProfiles").doc(`hidden_${suffix}`)
      .set(publicProfile(`hidden_${suffix.slice(0, 8)}`, "public", false));
    await adminDb.collection("publicProfiles").doc(`malformed_${suffix}`)
      .set(publicProfile(`malformed_${suffix.slice(0, 8)}`, "public", true, {
        contactEmail: "must-not-be-public@example.test"
      }));
    await adminDb.collection("posts").doc(`private_post_${suffix}`)
      .set({ ownerUid: owner.uid, body: "server-owned" });

    await t.test("private account root is readable only by its owner", async () => {
      assert.equal((await documentRequest(`users/${owner.uid}`, owner.idToken)).status, 200);
      await expectDenied(
        await documentRequest(`users/${owner.uid}`, other.idToken),
        "another account must not read a user's private root"
      );
      await expectDenied(
        await documentRequest(`users/${owner.uid}`, null),
        "signed-out clients must not read a user's private root"
      );
    });

    await t.test("private account roots and contact credentials are not client-writable/readable", async () => {
      await expectDenied(
        await documentRequest(`users/${owner.uid}`, owner.idToken, {
          method: "PATCH",
          body: { fields: { username: { stringValue: "attacker" } } }
        }),
        "clients must not mutate the server-owned account root"
      );
      await expectDenied(
        await documentRequest(`users/${owner.uid}/private/contact`, owner.idToken),
        "contact credentials must remain backend-only"
      );
      assert.equal(
        (await documentRequest(`users/${owner.uid}/private/preferences`, owner.idToken)).status,
        200,
        "the owner may still read non-credential private preferences"
      );
    });

    await t.test("only explicitly public and discoverable safe profiles are readable without sign-in", async () => {
      assert.equal(
        (await documentRequest(`publicProfiles/${owner.uid}`, null)).status,
        200,
        "a safe public, discoverable profile should be readable"
      );
      await expectDenied(
        await documentRequest(`publicProfiles/${other.uid}`, null),
        "private profiles must not be readable by other viewers"
      );
      await expectDenied(
        await documentRequest(`publicProfiles/hidden_${suffix}`, null),
        "public profiles with discoverability disabled must not be readable"
      );
      await expectDenied(
        await documentRequest(`publicProfiles/malformed_${suffix}`, null),
        "public profile documents containing private extra fields must be rejected"
      );
    });

    await t.test("post documents remain server-owned", async () => {
      await expectDenied(
        await documentRequest(`posts/private_post_${suffix}`, owner.idToken),
        "clients must not read raw server-owned post documents"
      );
    });

    await t.test("account deletion locks private reads but permits an explicit retryable state", async () => {
      const deletion = adminDb.collection("accountDeletionJobs").doc(owner.uid);
      await deletion.set({ status: "deleting", recoveryFailed: false });
      await expectDenied(
        await documentRequest(`users/${owner.uid}`, owner.idToken),
        "private account reads must stop while deletion is active"
      );

      await deletion.set({ status: "retryable", recoveryFailed: false });
      assert.equal(
        (await documentRequest(`users/${owner.uid}`, owner.idToken)).status,
        200,
        "an explicitly retryable deletion may restore account access"
      );

      await deletion.set({ status: "retryable", recoveryFailed: true });
      await expectDenied(
        await documentRequest(`users/${owner.uid}`, owner.idToken),
        "failed deletion recovery must keep private data locked"
      );
    });
  } finally {
    await deleteApp(app);
  }
});
