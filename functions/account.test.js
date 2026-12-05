const test = require("node:test");
const assert = require("node:assert/strict");
const { deleteMobsterAccount } = require("./account");

function fakeDb(seed = {}) {
  const docs = new Map(Object.entries(seed));
  const makeRef = path => ({
    path,
    async delete() { docs.delete(path); },
    async get() {
      const value = docs.get(path);
      return { exists: value !== undefined, data: () => value };
    },
    async set(value, options = {}) {
      docs.set(path, options.merge ? { ...(docs.get(path) || {}), ...value } : value);
    }
  });
  return {
    docs,
    collection(name) {
      return {
        doc(id) { return makeRef(name + "/" + id); },
        where(field, operator, value) {
          assert.equal(operator, "==");
          return {
            limit(max) {
              return {
                async get() {
                  const rows = [...docs.entries()]
                    .filter(([path, data]) => path.startsWith(name + "/") && data[field] === value)
                    .slice(0, max)
                    .map(([path, data]) => ({ ref: makeRef(path), data: () => data }));
                  return { docs: rows, size: rows.length, empty: rows.length === 0 };
                }
              };
            }
          };
        }
      };
    },
    async runTransaction(callback) {
      const writes = [];
      const transaction = {
        async get(ref) {
          const value = docs.get(ref.path);
          return { exists: value !== undefined, data: () => value };
        },
        set(ref, value, options) { writes.push(["set", ref.path, value, options]); },
        update(ref, value) { writes.push(["update", ref.path, value]); },
        delete(ref) { writes.push(["delete", ref.path]); }
      };
      const result = await callback(transaction);
      for (const [operation, path, value, options] of writes) {
        if (operation === "delete") docs.delete(path);
        else if (operation === "update") {
          const current = docs.get(path);
          if (!current) throw new Error("missing document " + path);
          Object.assign(current, value);
        } else {
          docs.set(path, options?.merge ? { ...(docs.get(path) || {}), ...value } : value);
        }
      }
      return result;
    },
    batch() {
      const operations = [];
      return {
        delete(ref) { operations.push(["delete", ref.path]); },
        update(ref, patch) { operations.push(["update", ref.path, patch]); },
        async commit() {
          for (const [operation, path, patch] of operations) {
            if (operation === "delete") docs.delete(path);
            else {
              const current = docs.get(path);
              if (!current) throw new Error("missing document " + path);
              for (const [key, value] of Object.entries(patch)) {
                if ((key === "reporterUid" && patch.reporterAccountDeleted === true) ||
                    (key === "reportedUid" && patch.reportedAccountDeleted === true) ||
                    (["actorUid", "actorUsername", "actorDisplayName", "preview"].includes(key) && patch.actorAccountDeleted === true) ||
                    (key === "targetUid" && patch.targetAccountDeleted === true)) {
                  delete current[key];
                } else current[key] = value;
              }
            }
          }
        }
      };
    },
    async recursiveDelete(ref) {
      for (const path of [...docs.keys()]) {
        if (path === ref.path || path.startsWith(ref.path + "/")) docs.delete(path);
      }
    }
  };
}

test("account deletion removes private data, identity, social edges and profile media", async () => {
  const uid = "deleted-user";
  const db = fakeDb({
    ["users/" + uid]: { uid },
    ["users/" + uid + "/history/event-1"]: { url: "https://example.invalid/video" },
    ["users/" + uid + "/savedVideos/video-1"]: { title: "Private save" },
    ["publicProfiles/" + uid]: { username: "gone_user" },
    "posts/other-post": { authorUid: "other", status: "published", commentCount: 2 },
    "posts/owned-post": { authorUid: uid, status: "published", commentCount: 1 },
    ["usernameReservations/gone_user"]: { uid },
    ["usernameLoginCredentials/" + uid]: { uid, username: "gone_user", salt: "salt", passwordHash: "hash" },
    "usernameLoginIndex/gone_user": { uid },
    "contactEmailReservations/email-digest": { uid },
    "usernameLoginRateLimits/account-digest": { uid, count: 2, expiresAt: new Date(Date.now() + 60000) },
    ["recommendationModels/" + uid]: { enabled: true },
    "creatorMedia/creator-video-1": { ownerUid: uid, objectPath: "creatorMedia/" + uid + "/creator-video-1/source" },
    ["staffMemberships/" + uid]: { uid, role: "manager", status: "active", permissions: ["reports:read"] },
    "staffMembershipAudit/acted": { actorUid: uid, targetUid: "other", action: "staff_membership_assigned" },
    "staffMembershipAudit/targeted": { actorUid: "other", targetUid: uid, action: "staff_membership_removed" },
    "followEdges/a": { followerUid: uid, followedUid: "other" },
    "followEdges/b": { followerUid: "other", followedUid: uid },
    "followRequests/a": { requesterUid: uid, targetUid: "other" },
    "followRequests/b": { requesterUid: "other", targetUid: uid },
    "blockEdges/a": { blockerUid: uid, blockedUid: "other" },
    "blockEdges/b": { blockerUid: "other", blockedUid: uid },
    "postLikes/by-author": { postId: "post-1", authorUid: uid, actorUid: "other" },
    "postLikes/by-actor": { postId: "post-2", authorUid: "other", actorUid: uid },
    "notifications/owned": { recipientUid: uid, actorUid: "other", type: "new_follower" },
    "pushDevices/device-1": { uid, token: "fcm-token" },
    ["notificationPreferences/" + uid]: { pushEnabled: false },
    "notifications/by-actor": { recipientUid: "other", actorUid: uid, actorUsername: "deleted_user", actorDisplayName: "Deleted User", type: "post_like", preview: "Private comment preview" },
    "postComments/by-author": { postId: "other-post", authorUid: uid, postAuthorUid: "other", status: "published" },
    "postComments/by-post-author": { postId: "owned-post", authorUid: "other", postAuthorUid: uid, status: "published" },
    "userReports/owned": { reporterUid: uid, reportedUid: "other", reason: "spam" },
    "userReports/about": { reporterUid: "other", reportedUid: uid, reason: "harassment" }
  });
  let deletedAuthUid = null;
  const deletedStoragePrefixes = [];
  const authStates = [];
  const result = await deleteMobsterAccount({
    db,
    bucket: { async deleteFiles({ prefix }) { deletedStoragePrefixes.push(prefix); } },
    auth: {
      async updateUser(value, patch) { authStates.push([value, patch.disabled]); },
      async deleteUser(value) { deletedAuthUid = value; }
    },
    uid
  });

  assert.deepEqual(result, { deleted: true });
  assert.equal(deletedAuthUid, uid);
  assert.deepEqual(deletedStoragePrefixes.sort(), [
    "creatorMedia/deleted-user/", "profilePictures/deleted-user/", "userPosts/deleted-user/"
  ].sort());
  assert.equal(db.docs.has("accountDeletionJobs/" + uid), false);
  assert.deepEqual(authStates, []);
  for (const path of [
    "users/" + uid, "users/" + uid + "/history/event-1",
    "users/" + uid + "/savedVideos/video-1", "publicProfiles/" + uid,
    "creatorMedia/creator-video-1", "usernameReservations/gone_user", "usernameLoginCredentials/" + uid, "usernameLoginIndex/gone_user", "contactEmailReservations/email-digest", "usernameLoginRateLimits/account-digest", "recommendationModels/" + uid, "staffMemberships/" + uid,
    "followEdges/a", "followEdges/b", "followRequests/a", "followRequests/b",
    "blockEdges/a", "blockEdges/b", "postLikes/by-author", "postLikes/by-actor", "notifications/owned", "pushDevices/device-1", "notificationPreferences/" + uid,
    "postComments/by-author", "postComments/by-post-author", "posts/owned-post"
  ]) assert.equal(db.docs.has(path), false, path);
  assert.equal(db.docs.get("posts/other-post").commentCount, 1);
  assert.equal(db.docs.get("userReports/owned").reporterAccountDeleted, true);
  assert.equal("reporterUid" in db.docs.get("userReports/owned"), false);
  assert.equal(db.docs.get("userReports/about").reportedAccountDeleted, true);
  assert.equal("reportedUid" in db.docs.get("userReports/about"), false);
  assert.equal(db.docs.get("staffMembershipAudit/acted").actorAccountDeleted, true);
  assert.equal("actorUid" in db.docs.get("staffMembershipAudit/acted"), false);
  assert.equal(db.docs.get("staffMembershipAudit/targeted").targetAccountDeleted, true);
  assert.equal(db.docs.get("notifications/by-actor").actorAccountDeleted, true);
  assert.equal("actorUid" in db.docs.get("notifications/by-actor"), false);
  assert.equal("actorUsername" in db.docs.get("notifications/by-actor"), false);
  assert.equal("actorDisplayName" in db.docs.get("notifications/by-actor"), false);
  assert.equal("preview" in db.docs.get("notifications/by-actor"), false);
  assert.equal("targetUid" in db.docs.get("staffMembershipAudit/targeted"), false);
});

test("account deletion does not delete the Firebase identity when storage cleanup fails", async () => {
  let authDeleted = false;
  const authStates = [];
  const db = fakeDb({ "users/deleted-user": { uid: "deleted-user" } });
  await assert.rejects(
    deleteMobsterAccount({
      db,
      bucket: { async deleteFiles() { throw new Error("storage unavailable"); } },
      auth: {
        async updateUser(value, patch) { authStates.push([value, patch.disabled]); },
        async deleteUser() { authDeleted = true; }
      },
      uid: "deleted-user"
    }),
    /storage unavailable/
  );
  assert.equal(authDeleted, false);
  assert.deepEqual(authStates, []);
  assert.equal(db.docs.has("users/deleted-user"), true);
  assert.equal(db.docs.get("accountDeletionJobs/deleted-user").status, "retryable");
});

test("account deletion rejects missing identity", async () => {
  await assert.rejects(
    deleteMobsterAccount({ db: fakeDb(), auth: { async updateUser() {}, async deleteUser() {} }, uid: "" }),
    error => error.code === "unauthenticated"
  );
});


test("account deletion keeps Firebase sign-in available when cleanup fails", async () => {
  let authDeleted = false;
  const db = fakeDb();
  await assert.rejects(
    deleteMobsterAccount({
      db,
      bucket: { async deleteFiles() { throw new Error("storage unavailable"); } },
      auth: {
        async deleteUser() { authDeleted = true; }
      },
      uid: "deleted-user"
    }),
    /storage unavailable/
  );
  assert.equal(authDeleted, false);
  assert.equal(db.docs.get("accountDeletionJobs/deleted-user").status, "retryable");
  assert.equal(db.docs.get("accountDeletionJobs/deleted-user").recoveryFailed, false);
});

test("account deletion refuses concurrent work while a valid lease is active", async () => {
  let authTouched = false;
  const db = fakeDb({
    "accountDeletionJobs/deleted-user": {
      status: "in_progress",
      attempt: 1,
      leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    deleteMobsterAccount({
      db,
      bucket: { async deleteFiles() {} },
      auth: {
        async updateUser() { authTouched = true; },
        async deleteUser() { authTouched = true; }
      },
      uid: "deleted-user"
    }),
    error => error.code === "account_deletion_in_progress"
  );
  assert.equal(authTouched, false);
});

test("account deletion can reclaim an expired job lease after a process interruption", async () => {
  let authDeleted = false;
  const uid = "interrupted-user";
  const db = fakeDb({
    ["accountDeletionJobs/" + uid]: {
      status: "in_progress",
      attempt: 1,
      leaseUntil: new Date(Date.now() - 1_000)
    }
  });
  await deleteMobsterAccount({
    db,
    bucket: { async deleteFiles() {} },
    auth: {
      async updateUser() {},
      async deleteUser() { authDeleted = true; }
    },
    uid
  });
  assert.equal(authDeleted, true);
  assert.equal(db.docs.has("accountDeletionJobs/" + uid), false);
});


test("account deletion retry succeeds when Firebase Auth identity was already deleted", async () => {
  const uid = "auth-already-deleted";
  const db = fakeDb({
    ["accountDeletionJobs/" + uid]: {
      status: "in_progress",
      attempt: 1,
      leaseUntil: new Date(Date.now() - 1_000)
    }
  });
  const result = await deleteMobsterAccount({
    db,
    bucket: { async deleteFiles() {} },
    auth: {
      async deleteUser() {
        const error = new Error("user not found");
        error.code = "auth/user-not-found";
        throw error;
      }
    },
    uid
  });
  assert.deepEqual(result, { deleted: true });
  assert.equal(db.docs.has("accountDeletionJobs/" + uid), false);
});
