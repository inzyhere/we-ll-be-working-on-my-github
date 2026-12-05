const test = require("node:test");
const assert = require("node:assert/strict");
const { deliverNotificationPush, pushCopy } = require("./push-delivery");

function fakeDb(notification, preferences = {}, devices = [], deletionJobs = {}) {
  const rows = new Map(devices.map((device, index) => ["pushDevices/device-" + index, device]));
  rows.set("notifications/nid", notification);
  Object.entries(deletionJobs).forEach(([uid, job]) => rows.set("accountDeletionJobs/" + uid, job));
  const notificationRef = {
    id: "nid",
    async update(patch) { rows.set("notifications/nid", { ...rows.get("notifications/nid"), ...patch }); }
  };
  return {
    rows,
    collection(name) {
      if (name === "notifications") return { doc: () => notificationRef };
      if (name === "accountDeletionJobs") return { doc: uid => ({ key: "accountDeletionJobs/" + uid }) };
      if (name === "notificationPreferences") return { doc: () => ({ get: async () => ({
        exists: Object.keys(preferences).length > 0, data: () => preferences
      }) }) };
      if (name === "pushDevices") return {
        where(field, op, uid) {
          assert.equal(field, "uid"); assert.equal(op, "==");
          return { limit() { return this; }, async get() {
            return { docs: [...rows.entries()]
              .filter(([key, row]) => key.startsWith("pushDevices/") && row.uid === uid)
              .map(([key, data]) => ({ ref: { key }, data: () => data })) };
          } };
        }
      };
      throw new Error("Unexpected collection " + name);
    },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref.key?.startsWith("accountDeletionJobs/")) {
            const value = rows.get(ref.key); return { exists: !!value, data: () => value };
          }
          const value = rows.get("notifications/nid"); return { exists: !!value, data: () => value };
        },
        update(ref, patch) { rows.set("notifications/nid", { ...rows.get("notifications/nid"), ...patch }); }
      });
    },
    batch() {
      const deletes = [];
      return {
        delete(ref) { deletes.push(ref.key); },
        async commit() { deletes.forEach(key => rows.delete(key)); }
      };
    }
  };
}

test("push delivery sends localized event copy and removes invalid device tokens", async () => {
  const db = fakeDb(
    { recipientUid: "alice", actorDisplayName: "Bob", type: "post_comment", preview: "Nice work", entityId: "post-1" },
    {},
    [{ uid: "alice", token: "valid-token" }, { uid: "alice", token: "invalid-token" }]
  );
  let payload;
  const messaging = { async sendEachForMulticast(value) {
    payload = value;
    return { successCount: 1, failureCount: 1, responses: [
      { success: true }, { success: false, error: { code: "messaging/registration-token-not-registered" } }
    ] };
  } };
  const result = await deliverNotificationPush({ db, messaging, notificationId: "nid", notification: db.rows.get("notifications/nid") });
  assert.deepEqual(result, { status: "sent", successCount: 1, failureCount: 1 });
  assert.equal(payload.notification.title, "New comment");
  assert.equal(payload.notification.body, "Bob commented on your post.");
  assert.equal(payload.notification.body.includes("Nice work"), false);
  assert.equal(payload.data.entityId, "post-1");
  assert.equal(db.rows.get("notifications/nid").pushStatus, "sent");
  assert.equal(db.rows.has("pushDevices/device-1"), false);
});

test("push delivery respects global and per-event preferences", async () => {
  const notification = { recipientUid: "alice", type: "post_like" };
  const db = fakeDb(notification, { pushEnabled: false }, [{ uid: "alice", token: "valid-token" }]);
  let sent = false;
  const result = await deliverNotificationPush({
    db, messaging: { async sendEachForMulticast() { sent = true; } },
    notificationId: "nid", notification
  });
  assert.deepEqual(result, { status: "skipped", reason: "disabled_by_user" });
  assert.equal(sent, false);
  assert.equal(db.rows.get("notifications/nid").pushStatus, "skipped");
});

test("push delivery skips users without registered devices and does not resend completed events", async () => {
  const notification = { recipientUid: "alice", type: "new_follower" };
  const db = fakeDb(notification);
  let calls = 0;
  const messaging = { async sendEachForMulticast() { calls++; return { successCount: 1, failureCount: 0, responses: [{ success: true }] }; } };
  const skipped = await deliverNotificationPush({ db, messaging, notificationId: "nid", notification });
  assert.deepEqual(skipped, { status: "skipped", reason: "no_registered_devices" });
  assert.equal(calls, 0);
  const repeated = await deliverNotificationPush({ db, messaging, notificationId: "nid", notification });
  assert.deepEqual(repeated, { status: "skipped", reason: "already_processed" });
  assert.equal(calls, 0);
});

test("push copy has a safe generic fallback", () => {
  assert.deepEqual(pushCopy({ type: "unknown" }), {
    title: "Mobster notification", body: "You have a new notification."
  });
});

test("push delivery uses the current anonymized notification instead of a stale trigger snapshot", async () => {
  const current = {
    recipientUid: "alice",
    type: "post_like",
    actorAccountDeleted: true,
    entityId: "post-1"
  };
  const staleTriggerSnapshot = {
    recipientUid: "alice",
    type: "post_like",
    actorDisplayName: "Deleted User",
    actorUsername: "deleted_user",
    entityId: "post-1"
  };
  const db = fakeDb(current, {}, [{ uid: "alice", token: "valid-token" }]);
  let payload;
  const result = await deliverNotificationPush({
    db,
    messaging: {
      async sendEachForMulticast(value) {
        payload = value;
        return { successCount: 1, failureCount: 0, responses: [{ success: true }] };
      }
    },
    notificationId: "nid",
    notification: staleTriggerSnapshot
  });
  assert.equal(result.status, "sent");
  assert.equal(payload.notification.body, "Someone liked your post.");
  assert.equal(payload.notification.body.includes("Deleted User"), false);
});

test("push delivery suppresses actor identity while account deletion is still running", async () => {
  const notification = {
    recipientUid: "alice",
    actorUid: "actor-1",
    actorDisplayName: "Private Actor",
    actorUsername: "private_actor",
    type: "post_like"
  };
  const db = fakeDb(
    notification,
    {},
    [{ uid: "alice", token: "valid-token" }],
    { "actor-1": { status: "in_progress", leaseUntil: new Date(Date.now() + 60_000) } }
  );
  let payload;
  await deliverNotificationPush({
    db,
    messaging: {
      async sendEachForMulticast(value) {
        payload = value;
        return { successCount: 1, failureCount: 0, responses: [{ success: true }] };
      }
    },
    notificationId: "nid",
    notification
  });
  assert.equal(payload.notification.body, "Someone liked your post.");
  assert.equal(payload.notification.body.includes("Private Actor"), false);
});
