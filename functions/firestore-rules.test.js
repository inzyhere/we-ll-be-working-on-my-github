const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const rules = fs.readFileSync(path.join(__dirname, "..", "firestore.rules"), "utf8");

test("private account root documents are readable only by their owner and never client-writable", () => {
  const match = rules.match(/match \/users\/\{uid\} \{([\s\S]*?)\n    \}/);
  assert.ok(match, "users/{uid} rule block must exist");
  assert.match(match[1], /allow read: if signedInAs\(uid\)/);
  assert.match(match[1], /allow create, update, delete: if false/);
  assert.doesNotMatch(match[1], /allow (?:create|update|write): if signedInAs/);
});

test("public profiles and privileged identity collections remain server-owned", () => {
  assert.match(rules, /allow create, update, delete: if false/);
  assert.match(rules, /match \/usernameReservations\/\{username\} \{\s*allow read, write: if false;/);
  assert.match(rules, /match \/recommendationModels\/\{uid\} \{\s*allow read, write: if false;/);
});


test("direct public-profile document reads require both public visibility and discoverability", () => {
  const profileBlock = rules.match(/match \/publicProfiles\/\{uid\} \{([\s\S]*?)\n    \}/);
  assert.ok(profileBlock, "publicProfiles/{uid} rule block must exist");
  assert.match(profileBlock[1], /resource\.data\.visibility == 'public'/);
  assert.match(profileBlock[1], /resource\.data\.discoverable == true/);
  assert.match(profileBlock[1], /allow create, update, delete: if false/);
});


test("staff memberships and authorization audit records are never client-readable or writable", () => {
  assert.match(rules, /match \/staffMemberships\/\{uid\} \{\s*allow read, write: if false;/);
  assert.match(rules, /match \/staffMembershipAudit\/\{auditId\} \{\s*allow read, write: if false;/);
});


test("account deletion recovery markers are never client-readable or writable", () => {
  assert.match(rules, /match \/accountDeletionJobs\/\{uid\} \{\s*allow read, write: if false;/);
});


test("private user data access is blocked while account deletion is in progress", () => {
  assert.match(rules, /function accountDeletionInProgress\(uid\)/);
  assert.match(rules, /allow read: if signedInAs\(uid\) && !accountDeletionInProgress\(uid\)/);
  assert.match(rules, /safeVideoInteraction\(request\.resource\.data, 'savedAt'\)/);
  assert.match(rules, /safeVideoInteraction\(request\.resource\.data, 'watchedAt'\)/);
  assert.match(rules, /match \/private\/\{documentId\} \{\s*\/\/ Contact email and other security credentials are backend-only\.\s*allow read, write: if documentId != 'contact' && signedInAs\(uid\) && !accountDeletionInProgress\(uid\);/);
  assert.match(rules, /allow get, list: if !accountDeletionInProgress\(uid\)/);
});

test("private video interaction writes enforce per-collection field and type schemas", () => {
  assert.match(rules, /function safeVideoInteraction\(data, timestampField\)/);
  assert.match(rules, /safeVideoInteraction\(request\.resource\.data, 'likedAt'\)/);
  assert.match(rules, /safeVideoInteraction\(request\.resource\.data, 'dislikedAt'\)/);
  assert.match(rules, /function safeVideoFeedback\(data\)/);
  assert.match(rules, /safeVideoFeedback\(request\.resource\.data\)/);
});

test("recommendation event records are private to the owning account and blocked during deletion", () => {
  assert.match(rules, /match \/engagementEvents\/\{eventId\} \{[\s\S]*?allow read: if signedInAs\(uid\) && !accountDeletionInProgress\(uid\);[\s\S]*?safeEngagementEvent\(request\.resource\.data\)/);
});

test("creator follows are private to the owning account and blocked during account deletion", () => {
  assert.match(rules, /match \/creatorFollows\/\{creatorId\} \{[\s\S]*?allow read: if signedInAs\(uid\) && !accountDeletionInProgress\(uid\);[\s\S]*?safeCreatorFollow\(request\.resource\.data\)/);
});

test("private Firestore access remains locked when sign-in recovery fails", () => {
  assert.match(rules, /data\.recoveryFailed == true/);
  assert.match(rules, /data\.status != 'retryable'/);
});


test("post documents, reactions and moderation reports are server-owned", () => {
  assert.match(rules, /match \/posts\/\{postId\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/postLikes\/\{likeId\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/postComments\/\{commentId\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/postReports\/\{reportId\} \{ allow read, write: if false; \}/);
});


test("verified contact email and username credential collections are backend-only", () => {
  assert.match(rules, /match \/contactEmailReservations\/\{emailKey\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/usernameLoginIndex\/\{username\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/usernameLoginCredentials\/\{uid\} \{ allow read, write: if false; \}/);
  assert.match(rules, /match \/usernameLoginRateLimits\/\{key\} \{ allow read, write: if false; \}/);
  assert.match(rules, /documentId != 'contact'/);
});
