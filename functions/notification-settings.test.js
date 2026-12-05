const test = require("node:test");
const assert = require("node:assert/strict");
const {
  registerDevice, unregisterDevice, getNotificationPreferences,
  updateNotificationPreferences, deviceIdForToken, DEFAULT_PREFERENCES
} = require("./notification-settings");

function fakeDb(seed = {}) {
  const rows = new Map(Object.entries(seed));
  const ref = (collection, id) => ({ collection, id, key: collection + "/" + id });
  return {
    rows,
    collection(name) {
      return {
        doc(id) {
          const document = ref(name, id);
          document.get = async () => {
            const value = rows.get(document.key);
            return { exists: value !== undefined, data: () => value };
          };
          return document;
        }
      };
    },
    async runTransaction(callback) {
      const writes = [];
      const tx = {
        async get(document) {
          const value = rows.get(document.key);
          return { exists: value !== undefined, data: () => value };
        },
        set(document, value, options) { writes.push(["set", document.key, value, options]); },
        delete(document) { writes.push(["delete", document.key]); }
      };
      const result = await callback(tx);
      for (const [kind,key,value,options] of writes) {
        if (kind === "delete") rows.delete(key);
        else rows.set(key, options?.merge ? { ...rows.get(key), ...value } : value);
      }
      return result;
    }
  };
}

test("device registration hashes tokens, validates platform and transfers token ownership safely", async () => {
  const db = fakeDb();
  const token = "fcm:" + "x".repeat(160);
  const first = await registerDevice({ db, uid: "alice", token, platform: "android" });
  const id = deviceIdForToken(token);
  assert.equal(first.deviceId, id);
  assert.equal(db.rows.get("pushDevices/" + id).uid, "alice");
  assert.equal(db.rows.get("pushDevices/" + id).token, token);
  await registerDevice({ db, uid: "bob", token, platform: "ios" });
  assert.equal(db.rows.size, 1);
  assert.equal(db.rows.get("pushDevices/" + id).uid, "bob");
  assert.equal(db.rows.get("pushDevices/" + id).platform, "ios");
  await assert.rejects(registerDevice({ db, uid: "bob", token: "short", platform: "ios" }),
    error => error.code === "invalid_device_token");
  await assert.rejects(registerDevice({ db, uid: "bob", token, platform: "desktop" }),
    error => error.code === "invalid_device_platform");
});

test("device removal is restricted to the owning account", async () => {
  const token = "fcm:" + "y".repeat(160);
  const id = deviceIdForToken(token);
  const db = fakeDb({ ["pushDevices/" + id]: { uid: "alice", token, platform: "android" } });
  await assert.rejects(unregisterDevice({ db, uid: "bob", deviceId: id }),
    error => error.code === "device_not_found");
  assert.deepEqual(await unregisterDevice({ db, uid: "alice", deviceId: id }), { deviceId: id, deleted: true });
  assert.equal(db.rows.has("pushDevices/" + id), false);
});

test("notification preferences have safe defaults and accept only explicit boolean fields", async () => {
  const db = fakeDb();
  assert.deepEqual(await getNotificationPreferences({ db, uid: "alice" }), DEFAULT_PREFERENCES);
  const updated = await updateNotificationPreferences({
    db, uid: "alice", patch: { pushEnabled: false, postLike: false }
  });
  assert.equal(updated.pushEnabled, false);
  assert.equal(updated.postLike, false);
  assert.equal(updated.postComment, true);
  assert.deepEqual(await getNotificationPreferences({ db, uid: "alice" }), updated);
  await assert.rejects(updateNotificationPreferences({ db, uid: "alice", patch: { admin: true } }),
    error => error.code === "invalid_notification_preferences");
  await assert.rejects(updateNotificationPreferences({ db, uid: "alice", patch: { postLike: "false" } }),
    error => error.code === "invalid_notification_preferences");
});
