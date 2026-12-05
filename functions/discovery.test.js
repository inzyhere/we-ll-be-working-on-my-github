const test = require("node:test");
const assert = require("node:assert/strict");
const { searchDiscoverableUsers, normalizeQuery } = require("./discovery");

function fakeDb(profiles, blocked = new Set(), deleting = new Set(), following = new Set(), requested = new Set()) {
  const docs = profiles.map(([id, data]) => ({ id, data: () => data }));
  const ref = (collection, id) => ({ collection, id });
  return {
    collection(name) {
      return {
        doc(id) {
          const found = profiles.find(([key]) => key === id);
          return {
            collection: name, id,
            async get() { return { exists: !!found, id, data: () => found && found[1] }; }
          };
        },
        where(field, op, value) {
          assert.equal(name, "publicProfiles"); assert.equal(field, "discoverable");
          assert.equal(op, "=="); assert.equal(value, true);
          const query = {
            orderBy(fieldName) { assert.equal(fieldName, "usernameNormalized"); return this; },
            startAt(prefix) { this.prefix = prefix; return this; },
            endAt(end) { this.end = end; return this; },
            startAfter(cursor) { this.cursor = cursor.id; return this; },
            limit(n) { this.max = n; return this; },
            async get() {
              const matches = docs.filter(doc => doc.data().discoverable === true &&
                doc.data().usernameNormalized >= this.prefix && doc.data().usernameNormalized <= this.end)
                .sort((a,b) => a.data().usernameNormalized.localeCompare(b.data().usernameNormalized));
              const offset = this.cursor ? matches.findIndex(doc => doc.id === this.cursor) + 1 : 0;
              return { docs: matches.slice(offset, offset + this.max) };
            }
          };
          return query;
        }
      };
    },
    async getAll(...refs) {
      return refs.map(item => {
        const exists = item.collection === "blockEdges"
          ? blocked.has(item.id)
          : item.collection === "accountDeletionJobs"
            ? deleting.has(item.id)
            : item.collection === "followEdges"
              ? following.has(item.id)
              : requested.has(item.id);
        return { exists, data: () => ({ status: "in_progress" }) };
      });
    }
  };
}

test("user discovery returns only discoverable prefix matches with safe profile fields", async () => {
  const db = fakeDb([
    ["alice_1", { username: "alice_1", usernameNormalized: "alice_1", displayName: "Alice", visibility: "public", discoverable: true, photoPath: "profilePictures/alice_1/a.webp", email: "private@example.com" }],
    ["alice_2", { username: "alice_2", usernameNormalized: "alice_2", displayName: "Al", visibility: "private", discoverable: true }],
    ["bob_1", { username: "bob_1", usernameNormalized: "bob_1", visibility: "public", discoverable: true }],
    ["hidden", { username: "alice_hidden", usernameNormalized: "alice_hidden", visibility: "public", discoverable: false }]
  ]);
  const result = await searchDiscoverableUsers({ db, uid: "viewer", query: "Ali" });
  assert.equal(result.users.length, 2);
  assert.equal(result.users[0].username, "alice_1");
  assert.equal(result.users[1].visibility, "private");
  assert.equal(result.users[0].relationship, "none");
  assert.equal("email" in result.users[0], false);
  assert.equal("uid" in result.users[0], false);
  assert.equal("photoPath" in result.users[0], false);
});

test("user discovery excludes either-direction blocks and accounts being deleted", async () => {
  const db = fakeDb([
    ["alice_1", { username: "alice_1", usernameNormalized: "alice_1", discoverable: true }],
    ["alice_2", { username: "alice_2", usernameNormalized: "alice_2", discoverable: true }],
    ["alice_3", { username: "alice_3", usernameNormalized: "alice_3", discoverable: true }]
  ], new Set(["viewer__alice_1", "alice_2__viewer"]), new Set(["alice_3"]));
  const result = await searchDiscoverableUsers({ db, uid: "viewer", query: "alice" });
  assert.deepEqual(result.users, []);
});


test("user discovery returns the caller's existing follow and request states without exposing account IDs", async () => {
  const db = fakeDb([
    ["alice_1", { username: "alice_1", usernameNormalized: "alice_1", discoverable: true, visibility: "public" }],
    ["alice_2", { username: "alice_2", usernameNormalized: "alice_2", discoverable: true, visibility: "private" }],
    ["alice_3", { username: "alice_3", usernameNormalized: "alice_3", discoverable: true, visibility: "public" }]
  ], new Set(), new Set(), new Set(["viewer__alice_1"]), new Set(["alice_2__viewer"]));
  const result = await searchDiscoverableUsers({ db, uid: "viewer", query: "alice" });
  assert.deepEqual(result.users.map(user => [user.username, user.relationship]), [
    ["alice_1", "following"],
    ["alice_2", "requested"],
    ["alice_3", "none"]
  ]);
  for (const user of result.users) {
    assert.equal("uid" in user, false);
    assert.equal("photoPath" in user, false);
  }
});

test("user discovery validates query, limit and cursor", async () => {
  assert.equal(normalizeQuery("  ALI  "), "ali");
  const db = fakeDb([]);
  await assert.rejects(searchDiscoverableUsers({ db, uid: "viewer", query: "x" }),
    error => error.code === "invalid_discovery_query");
  await assert.rejects(searchDiscoverableUsers({ db, uid: "viewer", query: "alice", limit: 31 }),
    error => error.code === "invalid_limit");
  await assert.rejects(searchDiscoverableUsers({ db, uid: "viewer", query: "alice", cursor: "../bad" }),
    error => error.code === "invalid_cursor");
  await assert.rejects(searchDiscoverableUsers({ db, uid: "viewer", query: "alice", cursor: "bob_1" }),
    error => error.code === "invalid_cursor");
});
