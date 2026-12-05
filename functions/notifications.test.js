const test = require("node:test");
const assert = require("node:assert/strict");
const { listNotifications, markNotificationRead, deleteNotification } = require("./notifications");

function notificationDb(seed = {}) {
  const rows = new Map(Object.entries(seed));
  const ref = id => ({
    id,
    async get() { const value = rows.get(id); return { id, exists: !!value, data: () => value }; }
  });
  return {
    rows,
    collection(name) {
      if (name === "accountDeletionJobs") return { doc: id => ref("deletion:" + id) };
      if (name !== "notifications") throw new Error("Unexpected collection " + name);
      return {
        doc: id => ref(id),
        where(field, op, value) {
          assert.equal(field, "recipientUid"); assert.equal(op, "==");
          const query = {
            orderBy(fieldName, direction) { assert.equal(fieldName, "createdAt"); assert.equal(direction, "desc"); return this; },
            startAfter(cursor) { this.cursor = cursor.id; return this; },
            limit(n) { this.max = n; return this; },
            async get() {
              const docs = [...rows.entries()].filter(([id, row]) =>
                !id.startsWith("deletion:") && row.recipientUid === value)
                .sort((a,b) => new Date(b[1].createdAt) - new Date(a[1].createdAt));
              const offset = this.cursor ? docs.findIndex(([id]) => id === this.cursor) + 1 : 0;
              return { docs: docs.slice(offset, offset + this.max).map(([id,data]) => ({ id, data: () => data })) };
            }
          };
          return query;
        }
      };
    },
    async runTransaction(callback) {
      const writes = [];
      const tx = {
        async get(documentRef) {
          const value = rows.get(documentRef.id);
          return { exists: !!value, data: () => value };
        },
        update(documentRef, value) { writes.push(["update", documentRef.id, value]); },
        delete(documentRef) { writes.push(["delete", documentRef.id]); }
      };
      const result = await callback(tx);
      for (const [kind,id,value] of writes) {
        if (kind === "delete") rows.delete(id);
        else rows.set(id, { ...rows.get(id), ...value });
      }
      return result;
    }
  };
}

test("notification inbox is recipient-scoped, projected and paginated", async () => {
  const db = notificationDb({
    notification_000001: { recipientUid: "alice", actorUid: "bob", type: "post_comment", preview: "Hello", createdAt: "2026-01-02T00:00:00Z" },
    notification_000002: { recipientUid: "alice", actorUid: "carol", type: "post_like", createdAt: "2026-01-01T00:00:00Z", secret: "never returned" },
    notification_000003: { recipientUid: "other", actorUid: "mallory", type: "follow", createdAt: "2026-01-03T00:00:00Z" }
  });
  const page = await listNotifications({ db, uid: "alice", limit: 1 });
  assert.equal(page.items.length, 1);
  assert.equal(page.items[0].id, "notification_000001");
  assert.equal(page.nextCursor, "notification_000001");
  assert.equal(page.unreadCountInPage, 1);
  assert.equal("secret" in page.items[0], false);
  const next = await listNotifications({ db, uid: "alice", cursor: "notification_000001", limit: 1 });
  assert.equal(next.items[0].id, "notification_000002");
});

test("notification read and delete operations enforce ownership", async () => {
  const db = notificationDb({
    notification_000001: { recipientUid: "alice", type: "follow", createdAt: new Date() },
    notification_000002: { recipientUid: "bob", type: "follow", createdAt: new Date() }
  });
  assert.deepEqual(await markNotificationRead({ db, uid: "alice", notificationId: "notification_000001", read: true }), { id: "notification_000001", read: true });
  assert.ok(db.rows.get("notification_000001").readAt);
  assert.deepEqual(await markNotificationRead({ db, uid: "alice", notificationId: "notification_000001", read: false }), { id: "notification_000001", read: false });
  assert.equal(db.rows.get("notification_000001").readAt, null);
  await assert.rejects(markNotificationRead({ db, uid: "alice", notificationId: "notification_000002", read: false }),
    error => error.code === "notification_not_found");
  assert.deepEqual(await deleteNotification({ db, uid: "alice", notificationId: "notification_000001" }), { id: "notification_000001", deleted: true });
  assert.equal(db.rows.has("notification_000001"), false);
});

test("notification inbox rejects invalid pagination and deletion-locked accounts", async () => {
  const db = notificationDb({ "deletion:alice": { status: "in_progress" } });
  await assert.rejects(listNotifications({ db, uid: "alice", limit: 51 }), error => error.code === "invalid_limit");
  await assert.rejects(listNotifications({ db, uid: "alice" }), error => error.code === "account_deletion_in_progress");
});


test("notification deletion rejects accounts whose retryable deletion recovery has failed", async () => {
  const db = notificationDb({
    "deletion:alice": { status: "retryable", recoveryFailed: true },
    notification_000001: { recipientUid: "alice", type: "follow", createdAt: new Date() }
  });
  await assert.rejects(deleteNotification({ db, uid: "alice", notificationId: "notification_000001" }),
    error => error.code === "account_deletion_in_progress");
  assert.equal(db.rows.has("notification_000001"), true);
});

test("notification deletion remains available after a genuinely retryable deletion job", async () => {
  const db = notificationDb({
    "deletion:alice": { status: "retryable", recoveryFailed: false },
    notification_000001: { recipientUid: "alice", type: "follow", createdAt: new Date() }
  });
  assert.deepEqual(await deleteNotification({ db, uid: "alice", notificationId: "notification_000001" }),
    { id: "notification_000001", deleted: true });
});
