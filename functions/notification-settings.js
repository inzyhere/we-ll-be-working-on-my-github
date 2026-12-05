const { createHash } = require("node:crypto");
const { FieldValue } = require("firebase-admin/firestore");
const { IdentityError } = require("./identity");
const fail = (code, message) => new IdentityError(code, message);
const DEVICE_ID = /^[a-f0-9]{64}$/;
const PLATFORMS = new Set(["android", "ios", "web"]);
const PREFERENCE_KEYS = new Set([
  "pushEnabled", "newFollower", "followRequest", "followAccepted", "postComment", "postLike"
]);
const DEFAULT_PREFERENCES = Object.freeze({
  pushEnabled: true, newFollower: true, followRequest: true,
  followAccepted: true, postComment: true, postLike: true
});

function deviceIdForToken(token) {
  return createHash("sha256").update(token).digest("hex");
}

async function assertAccountActive(tx, db, uid) {
  const deletion = await tx.get(db.collection("accountDeletionJobs").doc(uid));
  if (deletion.exists && (deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true)) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
}

async function registerDevice({ db, uid, token, platform }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof token !== "string" || token.length < 100 || token.length > 4096 || /\s/.test(token)) {
    throw fail("invalid_device_token", "A valid push token is required.");
  }
  if (!PLATFORMS.has(platform)) throw fail("invalid_device_platform", "Choose android, ios or web.");
  const id = deviceIdForToken(token);
  const ref = db.collection("pushDevices").doc(id);
  return db.runTransaction(async tx => {
    await assertAccountActive(tx, db, uid);
    const existing = await tx.get(ref);
    tx.set(ref, {
      uid, token, platform,
      createdAt: existing.exists ? existing.data().createdAt || FieldValue.serverTimestamp() : FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
      lastSeenAt: FieldValue.serverTimestamp()
    }, { merge: true });
    return { deviceId: id, registered: true };
  });
}

async function unregisterDevice({ db, uid, deviceId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof deviceId !== "string" || !DEVICE_ID.test(deviceId)) {
    throw fail("device_not_found", "Device registration not found.");
  }
  const ref = db.collection("pushDevices").doc(deviceId);
  return db.runTransaction(async tx => {
    await assertAccountActive(tx, db, uid);
    const device = await tx.get(ref);
    if (!device.exists || device.data().uid !== uid) throw fail("device_not_found", "Device registration not found.");
    tx.delete(ref);
    return { deviceId, deleted: true };
  });
}

async function getNotificationPreferences({ db, uid }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  const deletion = await db.collection("accountDeletionJobs").doc(uid).get();
  if (deletion.exists && (deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true)) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  const snapshot = await db.collection("notificationPreferences").doc(uid).get();
  const stored = snapshot.exists ? snapshot.data() : {};
  return Object.fromEntries(Object.entries(DEFAULT_PREFERENCES).map(([key, fallback]) => [
    key, typeof stored[key] === "boolean" ? stored[key] : fallback
  ]));
}

async function updateNotificationPreferences({ db, uid, patch }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (!patch || typeof patch !== "object" || Array.isArray(patch) ||
      Object.keys(patch).length === 0 ||
      Object.keys(patch).some(key => !PREFERENCE_KEYS.has(key) || typeof patch[key] !== "boolean")) {
    throw fail("invalid_notification_preferences", "Provide one or more supported boolean notification preferences only.");
  }
  const ref = db.collection("notificationPreferences").doc(uid);
  return db.runTransaction(async tx => {
    await assertAccountActive(tx, db, uid);
    const existing = await tx.get(ref);
    const current = existing.exists ? existing.data() : {};
    const next = Object.fromEntries(Object.entries(DEFAULT_PREFERENCES).map(([key, fallback]) => [
      key, typeof current[key] === "boolean" ? current[key] : fallback
    ]));
    Object.assign(next, patch);
    tx.set(ref, { ...next, updatedAt: FieldValue.serverTimestamp() }, { merge: true });
    return next;
  });
}

module.exports = {
  registerDevice, unregisterDevice, getNotificationPreferences,
  updateNotificationPreferences, deviceIdForToken, DEFAULT_PREFERENCES
};
