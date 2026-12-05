const test = require("node:test");
const assert = require("node:assert/strict");
const { normalizeUsername, IdentityError, claimUsername, USERNAME_CHANGE_COOLDOWN_MS } = require("./identity");

function fakeDb(initial = {}) {
  const documents = new Map(Object.entries(initial));
  const ref = (collection, id) => ({ path: collection + "/" + id });
  const db = {
    documents,
    collection(name) {
      return { doc(id) {
        const documentRef = ref(name, id);
        return {
          ...documentRef,
          async get() {
            const value = documents.get(documentRef.path);
            return { exists: value !== undefined, data: () => value };
          }
        };
      } };
    },
    async runTransaction(callback) {
      const writes = [];
      const transaction = {
        async get(documentRef) {
          const value = documents.get(documentRef.path);
          return { exists: value !== undefined, data: () => value };
        },
        create(documentRef, value) { writes.push({ type: "create", path: documentRef.path, value }); },
        set(documentRef, value, options = {}) { writes.push({ type: "set", path: documentRef.path, value, options }); },
        update(documentRef, value) { writes.push({ type: "update", path: documentRef.path, value }); },
        delete(documentRef) { writes.push({ type: "delete", path: documentRef.path }); }
      };
      const result = await callback(transaction);
      for (const write of writes) {
        if (write.type === "delete") documents.delete(write.path);
        else if (write.type === "update") documents.set(write.path, { ...documents.get(write.path), ...write.value });
        else if (write.type === "set" && write.options && write.options.merge) documents.set(write.path, { ...documents.get(write.path), ...write.value });
        else if (write.type === "create" && documents.has(write.path)) {
          throw new Error("already exists");
        } else documents.set(write.path, write.value);
      }
      return result;
    }
  };
  return db;
}

test("profile picture accepts only an existing bounded image owned by the caller", async () => {
  const { setProfilePicture } = require("./identity");
  const db = fakeDb({
    "publicProfiles/user-1": {
      username: "alice_1", usernameNormalized: "alice_1", displayName: "Alice", bio: "",
      visibility: "private", discoverable: false, photoPath: "", createdAt: "created", updatedAt: "updated",
      lastUsernameChangeAt: "last"
    }
  });
  const objectPath = "profilePictures/user-1/1234567890abcdef.webp";
  const bucket = { file: (path) => ({
    getMetadata: async () => {
      assert.equal(path, objectPath);
      return [{ contentType: "image/webp", size: "12" }];
    },
    download: async () => [Buffer.from("RIFF0000WEBP")]
  }) };
  const result = await setProfilePicture({ db, bucket, uid: "user-1", objectPath });
  assert.deepEqual(result, { photoPath: objectPath });
  assert.equal(db.documents.get("publicProfiles/user-1").photoPath, objectPath);
});

test("replacing a profile picture removes only the previous object in the owner's folder", async () => {
  const { setProfilePicture } = require("./identity");
  const oldPath = "profilePictures/user-1/oldprofileimage123.jpg";
  const newPath = "profilePictures/user-1/newprofileimage123.webp";
  const db = fakeDb({
    "publicProfiles/user-1": { username: "alice_1", photoPath: oldPath }
  });
  const deleted = [];
  const bucket = {
    file: path => ({
      getMetadata: async () => [{ contentType: "image/webp", size: "12" }],
      download: async () => [Buffer.from("RIFF0000WEBP")],
      delete: async options => {
        assert.deepEqual(options, { ignoreNotFound: true });
        deleted.push(path);
      }
    })
  };
  const result = await setProfilePicture({ db, bucket, uid: "user-1", objectPath: newPath });
  assert.deepEqual(result, { photoPath: newPath });
  assert.deepEqual(deleted, [oldPath]);
  assert.equal(db.documents.get("publicProfiles/user-1").photoPath, newPath);
});

test("profile picture rejects foreign paths, missing objects, unsafe MIME types and oversized files", async () => {
  const { setProfilePicture } = require("./identity");
  const db = fakeDb({ "publicProfiles/user-1": { username: "alice_1" } });
  const bucket = { file: () => ({ getMetadata: async () => [{ contentType: "image/svg+xml", size: "99999999" }] }) };
  await assert.rejects(setProfilePicture({ db, bucket, uid: "user-1", objectPath: "profilePictures/user-2/1234567890abcdef.png" }),
    (error) => error.code === "invalid_profile_picture");
  await assert.rejects(setProfilePicture({ db, bucket, uid: "user-1", objectPath: "profilePictures/user-1/1234567890abcdef.svg" }),
    (error) => error.code === "invalid_profile_picture");
  await assert.rejects(setProfilePicture({ db, bucket, uid: "user-1", objectPath: "profilePictures/user-1/1234567890abcdef.png" }),
    (error) => error.code === "invalid_profile_picture");
});

test("profile picture rejects a spoofed MIME type when file bytes are not a real image", async () => {
  const { setProfilePicture } = require("./identity");
  const db = fakeDb({ "publicProfiles/user-1": { username: "alice_1", photoPath: "" } });
  const bucket = {
    file: () => ({
      getMetadata: async () => [{ contentType: "image/png", size: "12" }],
      download: async () => [Buffer.from("notapngbytes")]
    })
  };
  await assert.rejects(
    setProfilePicture({
      db, bucket, uid: "user-1",
      objectPath: "profilePictures/user-1/1234567890abcdef.png"
    }),
    error => error.code === "invalid_profile_picture"
  );
  assert.equal(db.documents.get("publicProfiles/user-1").photoPath, "");
});

test("profile picture can be removed and its owned storage object cleaned up", async () => {
  const { setProfilePicture } = require("./identity");
  const oldPath = "profilePictures/user-1/oldprofileimage123.jpg";
  const db = fakeDb({ "publicProfiles/user-1": { username: "alice_1", photoPath: oldPath } });
  const deleted = [];
  const bucket = { file: path => ({
    delete: async options => {
      assert.deepEqual(options, { ignoreNotFound: true });
      deleted.push(path);
    }
  }) };
  const result = await setProfilePicture({ db, bucket, uid: "user-1", objectPath: null });
  assert.deepEqual(result, { photoPath: "" });
  assert.equal(db.documents.get("publicProfiles/user-1").photoPath, "");
  assert.deepEqual(deleted, [oldPath]);
});

test("private account sync strips legacy email and unknown root fields", async () => {
  const { syncPrivateAccountProfile } = require("./identity");
  const db = fakeDb({
    "users/user-1": {
      uid: "user-1", displayName: "Old Name", email: "unverified@example.invalid",
      photoUrl: "https://accounts.example.invalid/old.png", role: "admin",
      createdAt: "original-created-at", unexpected: "must be removed"
    }
  });
  await syncPrivateAccountProfile({
    db, uid: "user-1",
    claims: {
      uid: "user-1", name: " New Name ", email: "unverified@example.invalid",
      email_verified: false, picture: "javascript:alert(1)"
    }
  });
  const profile = db.documents.get("users/user-1");
  assert.equal(profile.displayName, "New Name");
  assert.equal(profile.email, "");
  assert.equal(profile.photoUrl, "https://accounts.example.invalid/old.png");
  assert.equal(profile.createdAt, "original-created-at");
  assert.equal(profile.role, undefined);
  assert.equal(profile.unexpected, undefined);
  assert.deepEqual(Object.keys(profile).sort(), [
    "uid", "displayName", "email", "photoUrl", "schemaVersion", "createdAt", "updatedAt"
  ].sort());
});

test("private account sync never duplicates contact email in the root account profile", async () => {
  const { syncPrivateAccountProfile } = require("./identity");
  const db = fakeDb({});
  await syncPrivateAccountProfile({
    db, uid: "user-2",
    claims: { uid: "user-2", email: "verified@example.invalid", email_verified: true }
  });
  assert.equal(db.documents.get("users/user-2").email, "");
});

test("username normalization is case-insensitive and accepts an optional @ prefix", () => {
  assert.equal(normalizeUsername("@Inzy_2026"), "inzy_2026");
});

test("username validation rejects short, malformed, and reserved names", () => {
  for (const value of ["ab", "a-b", "_alice", "alice_", "admin", "support", ""]) {
    assert.throws(() => normalizeUsername(value), IdentityError);
  }
});

test("username validation rejects non-string input", () => {
  assert.throws(() => normalizeUsername(123), (error) => error.code === "invalid_username");
});

test("first username claim creates a private profile and a server-owned reservation", async () => {
  const db = fakeDb({
    "users/user-1": {
      uid: "user-1",
      displayName: "Alice",
      email: "private@example.invalid",
      photoUrl: "https://private.example/avatar"
    }
  });
  const result = await claimUsername({ db, uid: "user-1", requestedUsername: "Alice_1" });
  const profile = db.documents.get("publicProfiles/user-1");
  assert.deepEqual(result, { username: "alice_1", visibility: "private", discoverable: false });
  assert.equal(db.documents.get("usernameReservations/alice_1").uid, "user-1");
  assert.equal(profile.displayName, "");
  assert.equal(profile.visibility, "private");
  assert.equal(profile.discoverable, false);
  assert.equal(profile.email, undefined);
  assert.equal(profile.photoUrl, undefined);
});

test("a username reserved by another account cannot be claimed", async () => {
  const db = fakeDb({
    "users/user-1": { uid: "user-1", displayName: "Alice" },
    "usernameReservations/alice_1": { uid: "user-2" }
  });
  await assert.rejects(
    claimUsername({ db, uid: "user-1", requestedUsername: "alice_1" }),
    (error) => error.code === "username_taken"
  );
  assert.equal(db.documents.has("publicProfiles/user-1"), false);
});

test("idempotent username claim preserves discoverability for a private profile", async () => {
  const db = fakeDb({
    "users/user-1": { uid: "user-1", displayName: "Alice" },
    "publicProfiles/user-1": {
      username: "alice_1", displayName: "Alice", bio: "",
      visibility: "private", discoverable: true
    },
    "usernameReservations/alice_1": { uid: "user-1" }
  });
  const result = await claimUsername({ db, uid: "user-1", requestedUsername: "alice_1" });
  assert.equal(result.visibility, "private");
  assert.equal(result.discoverable, true);
  assert.equal(db.documents.get("publicProfiles/user-1").discoverable, true);
});

test("username changes release the previous reservation after the cooldown", async () => {
  const now = Date.now();
  const db = fakeDb({
    "users/user-1": { uid: "user-1", displayName: "Alice" },
    "publicProfiles/user-1": {
      username: "alice_old",
      displayName: "Alice",
      visibility: "private",
      discoverable: false,
      lastUsernameChangeAt: { toMillis: () => now - USERNAME_CHANGE_COOLDOWN_MS - 1000 }
    },
    "usernameReservations/alice_old": { uid: "user-1" }
  });
  const result = await claimUsername({ db, uid: "user-1", requestedUsername: "alice_new", now: () => now });
  assert.equal(result.username, "alice_new");
  assert.equal(db.documents.has("usernameReservations/alice_old"), false);
  assert.equal(db.documents.get("usernameReservations/alice_new").uid, "user-1");
});

test("username changes are rate-limited for 30 days", async () => {
  const now = Date.now();
  const db = fakeDb({
    "users/user-1": { uid: "user-1", displayName: "Alice" },
    "publicProfiles/user-1": {
      username: "alice_old",
      lastUsernameChangeAt: { toMillis: () => now - 1000 }
    },
    "usernameReservations/alice_old": { uid: "user-1" }
  });
  await assert.rejects(
    claimUsername({ db, uid: "user-1", requestedUsername: "alice_new", now: () => now }),
    (error) => error.code === "username_change_cooldown"
  );
});
test("initial username claim starts the 30-day change cooldown", async () => {
  const now = Date.now();
  const db = fakeDb({
    "users/user-1": { uid: "user-1", displayName: "Alice" }
  });
  await claimUsername({ db, uid: "user-1", requestedUsername: "alice_old", now: () => now });
  const claimedProfile = db.documents.get("publicProfiles/user-1");
  assert.ok(claimedProfile.lastUsernameChangeAt);
  // Simulate Firestore returning the committed server timestamp on the next read.
  claimedProfile.lastUsernameChangeAt = { toMillis: () => now };
  await assert.rejects(
    claimUsername({ db, uid: "user-1", requestedUsername: "alice_new", now: () => now + 1000 }),
    (error) => error.code === "username_change_cooldown"
  );
});


test("profile edits accept explicit discoverability independently of account privacy", async () => {
  const { updatePublicProfile } = require("./identity");
  const db = fakeDb({
    "publicProfiles/user-1": {
      username: "alice_1", displayName: "", bio: "", visibility: "private", discoverable: false,
      email: "must-not-leak@example.invalid"
    }
  });
  const result = await updatePublicProfile({
    db, uid: "user-1",
    patch: { displayName: " Alice ", bio: " Hello ", visibility: "private", discoverable: true }
  });
  assert.deepEqual(result, {
    username: "alice_1", displayName: "Alice", bio: "Hello", photoPath: "", visibility: "private", discoverable: true
  });
  assert.equal(db.documents.get("publicProfiles/user-1").email, undefined);
  assert.deepEqual(Object.keys(db.documents.get("publicProfiles/user-1")).sort(), [
    "bio", "createdAt", "discoverable", "displayName", "lastUsernameChangeAt", "photoPath",
    "updatedAt", "username", "usernameNormalized", "visibility"
  ].sort());
});

test("current profile read preserves discoverability independently of profile visibility", async () => {
  const { getCurrentPublicProfile } = require("./identity");
  const db = fakeDb({
    "publicProfiles/user-1": {
      username: "alice_1", displayName: "Alice", bio: "", visibility: "private", discoverable: true
    }
  });
  const profile = await getCurrentPublicProfile({ db, uid: "user-1" });
  assert.equal(profile.visibility, "private");
  assert.equal(profile.discoverable, true);
});

test("profile edits reject contact data, unknown fields, and oversized values", async () => {
  const { updatePublicProfile } = require("./identity");
  const db = fakeDb({ "publicProfiles/user-1": { username: "alice_1", visibility: "private", discoverable: false } });
  await assert.rejects(updatePublicProfile({ db, uid: "user-1", patch: { email: "x@example.invalid" } }),
    (error) => error.code === "invalid_profile");
  await assert.rejects(updatePublicProfile({ db, uid: "user-1", patch: { displayName: "x".repeat(41) } }),
    (error) => error.code === "invalid_display_name");
  await assert.rejects(updatePublicProfile({ db, uid: "user-1", patch: { bio: "x".repeat(161) } }),
    (error) => error.code === "invalid_bio");
});

test("username lookup exposes limited previews for discoverable private profiles", async () => {
  const { getPublicProfileByUsername } = require("./identity");
  const db = fakeDb({
    "usernameReservations/alice_1": { uid: "user-1" },
    "publicProfiles/user-1": {
      username: "alice_1", displayName: "Alice", bio: "Creator", visibility: "public", discoverable: true,
      email: "private@example.invalid", phone: "+10000000000", uid: "user-1"
    }
  });
  const result = await getPublicProfileByUsername({ db, requestedUsername: "@ALICE_1" });
  assert.deepEqual(result, { username: "alice_1", displayName: "Alice", visibility: "public", bio: "Creator", photoPath: "", relationship: "none" });
  assert.equal(JSON.stringify(result).includes("private@example.invalid"), false);
  db.documents.get("publicProfiles/user-1").visibility = "private";
  const privatePreview = await getPublicProfileByUsername({ db, requestedUsername: "alice_1" });
  assert.equal(privatePreview.username, "alice_1");
  assert.equal(privatePreview.displayName, "Alice");
  assert.equal(privatePreview.bio, "");
  assert.equal(privatePreview.visibility, "private");
  db.documents.get("publicProfiles/user-1").discoverable = false;
  await assert.rejects(getPublicProfileByUsername({ db, requestedUsername: "alice_1" }),
    (error) => error.code === "profile_not_found");
});


test("authenticated public profile lookup hides either side of a block", async () => {
  const { getPublicProfileByUsername } = require("./identity");
  const db = fakeDb({
    "usernameReservations/alice_1": { uid: "alice" },
    "publicProfiles/alice": { username: "alice_1", displayName: "Alice", bio: "Creator", visibility: "public", discoverable: true },
    "blockEdges/bob__alice": { blockerUid: "bob", blockedUid: "alice" }
  });
  await assert.rejects(
    getPublicProfileByUsername({ db, requestedUsername: "alice_1", viewerUid: "bob" }),
    (error) => error.code === "profile_not_found"
  );
  const visible = await getPublicProfileByUsername({ db, requestedUsername: "alice_1" });
  assert.equal(visible.username, "alice_1");
});

test("authenticated profile lookup reports existing follow and pending-request state", async () => {
  const { getPublicProfileByUsername } = require("./identity");
  const db = fakeDb({
    "usernameReservations/alice_1": { uid: "alice" },
    "publicProfiles/alice": { username: "alice_1", displayName: "Alice", bio: "", visibility: "private", discoverable: true },
    "followRequests/alice__bob": { requesterUid: "bob", targetUid: "alice" }
  });
  const pending = await getPublicProfileByUsername({ db, requestedUsername: "alice_1", viewerUid: "bob" });
  assert.equal(pending.relationship, "requested");
  db.documents.set("followEdges/bob__alice", { followerUid: "bob", followedUid: "alice" });
  const following = await getPublicProfileByUsername({ db, requestedUsername: "alice_1", viewerUid: "bob" });
  assert.equal(following.relationship, "following");
});


test("public profile lookup hides accounts while deletion is in progress", async () => {
  const { getPublicProfileByUsername } = require("./identity");
  const db = fakeDb({
    "usernameReservations/alice_1": { uid: "alice" },
    "publicProfiles/alice": {
      username: "alice_1", displayName: "Alice", bio: "Creator",
      visibility: "public", discoverable: true
    },
    "accountDeletionJobs/alice": {
      status: "in_progress", leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    getPublicProfileByUsername({ db, requestedUsername: "alice_1" }),
    error => error.code === "profile_not_found"
  );
});


test("identity and profile mutations cannot race an active account deletion", async () => {
  const deleting = { status: "in_progress", leaseUntil: new Date(Date.now() + 60_000) };
  const usernameDb = fakeDb({
    "users/user-1": { uid: "user-1" },
    "accountDeletionJobs/user-1": deleting
  });
  await assert.rejects(
    claimUsername({ db: usernameDb, uid: "user-1", requestedUsername: "alice_1" }),
    error => error.code === "account_deletion_in_progress"
  );

  const profileDb = fakeDb({
    "publicProfiles/user-1": { username: "alice_1", visibility: "private", discoverable: false },
    "accountDeletionJobs/user-1": deleting
  });
  await assert.rejects(
    require("./identity").updatePublicProfile({
      db: profileDb, uid: "user-1", patch: { displayName: "Alice" }
    }),
    error => error.code === "account_deletion_in_progress"
  );
  await assert.rejects(
    require("./identity").setProfilePicture({
      db: profileDb, bucket: null, uid: "user-1", objectPath: null
    }),
    error => error.code === "account_deletion_in_progress"
  );

  const syncDb = fakeDb({
    "accountDeletionJobs/user-1": deleting
  });
  await assert.rejects(
    require("./identity").syncPrivateAccountProfile({
      db: syncDb, uid: "user-1", claims: { uid: "user-1" }
    }),
    error => error.code === "account_deletion_in_progress"
  );
});


test("username rename atomically moves the server-only password login index", async () => {
  const now = Date.now();
  const db = fakeDb({
    "users/user-rename": { uid: "user-rename" },
    "publicProfiles/user-rename": {
      username: "alice_1", usernameNormalized: "alice_1", displayName: "Alice", bio: "",
      visibility: "private", discoverable: false, photoPath: "",
      createdAt: new Date(now - 1000000),
      updatedAt: new Date(now - 1000000),
      lastUsernameChangeAt: new Date(now - USERNAME_CHANGE_COOLDOWN_MS - 1000)
    },
    "usernameReservations/alice_1": { uid: "user-rename" },
    "usernameLoginCredentials/user-rename": {
      username: "alice_1", salt: "salt", passwordHash: "hash", algorithm: "scrypt"
    },
    "usernameLoginIndex/alice_1": { uid: "user-rename" }
  });
  const result = await claimUsername({
    db, uid: "user-rename", requestedUsername: "alice_2", now: () => now
  });
  assert.equal(result.username, "alice_2");
  assert.equal(db.documents.has("usernameLoginIndex/alice_1"), false);
  assert.equal(db.documents.get("usernameLoginIndex/alice_2").uid, "user-rename");
  assert.equal(db.documents.get("usernameLoginCredentials/user-rename").username, "alice_2");
  assert.equal(db.documents.get("usernameLoginCredentials/user-rename").passwordHash, "hash");
});
