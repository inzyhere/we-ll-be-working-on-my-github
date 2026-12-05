const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const rules = fs.readFileSync(path.join(__dirname, "..", "storage.rules"), "utf8");

test("profile picture storage is scoped to the authenticated owner's UID path", () => {
  assert.match(rules, /match \/profilePictures\/\{uid\}\/\{fileName\}/);
  assert.match(rules, /request\.auth\.uid == uid/);
  assert.match(rules, /allow create, update: if !accountDeletionInProgress\(uid\) && signedInAs\(uid\)/);
  assert.match(rules, /allow delete: if !accountDeletionInProgress\(uid\) && signedInAs\(uid\)/);
});

test("profile picture storage enforces size and raster MIME restrictions", () => {
  assert.match(rules, /request\.resource\.size > 0/);
  assert.match(rules, /request\.resource\.size <= 5 \* 1024 \* 1024/);
  assert.match(rules, /image\/\(jpeg\|png\|webp\)/);
});

test("profile pictures respect public/private visibility, follow edges and blocks", () => {
  assert.match(rules, /profileIsVisibleToViewer\(uid\)/);
  assert.match(rules, /signedInAs\(uid\) \|\| profileIsVisibleToViewer\(uid\)/);
  assert.match(rules, /data\.visibility == 'public'/);
  assert.match(rules, /followEdges\/\$\(request\.auth\.uid\)__\$\(uid\)/);
  assert.match(rules, /blockEdges\/\$\(request\.auth\.uid\)__\$\(uid\)/);
  assert.match(rules, /blockEdges\/\$\(uid\)__\$\(request\.auth\.uid\)/);
});


test("profile-picture access is blocked while account deletion is in progress", () => {
  assert.match(rules, /function accountDeletionInProgress\(uid\)/);
  assert.match(rules, /allow read: if !accountDeletionInProgress\(uid\)/);
  assert.match(rules, /allow create, update: if !accountDeletionInProgress\(uid\)/);
  assert.match(rules, /allow delete: if !accountDeletionInProgress\(uid\)/);
});

test("profile storage remains locked when sign-in recovery fails", () => {
  assert.match(rules, /data\.recoveryFailed == true/);
  assert.match(rules, /data\.status != 'retryable'/);
});


test("user post storage permits only bounded audio at a UID and post-specific path", () => {
  assert.match(rules, /match \/userPosts\/\{uid\}\/\{postId\}\/media/);
  assert.match(rules, /request\.resource\.size <= 25 \* 1024 \* 1024/);
  assert.match(rules, /request\.resource\.contentType in \[/);
  assert.match(rules, /request\.resource\.metadata\.ownerUid == uid/);
  assert.match(rules, /request\.resource\.metadata\.postId == postId/);
  assert.match(rules, /allow update: if false/);
  assert.match(rules, /allow read: if false/);
});

test("post audio storage rejects image and video MIME types", () => {
  const audioRule = rules.match(/match \/userPosts\/\{uid\}\/\{postId\}\/media \{[\s\S]*?\n    \}/)[0];
  assert.doesNotMatch(audioRule, /image\//);
  assert.doesNotMatch(audioRule, /video\//);
  assert.match(audioRule, /'audio\/mpeg'/);
  assert.match(audioRule, /'audio\/x-m4a'/);
  assert.match(audioRule, /'audio\/opus'/);
  assert.match(audioRule, /'audio\/ogg'/);
  assert.doesNotMatch(audioRule, /'audio\/webm'/);
});

test("post audio objects cannot be fetched directly from Storage", () => {
  const audioRule = rules.match(/match \/userPosts\/\{uid\}\/\{postId\}\/media \{[\s\S]*?\n    \}/)[0];
  assert.match(audioRule, /allow read: if false/);
  assert.doesNotMatch(audioRule, /postIsReadable/);
});


test("creator video storage is bound to a server-created owner record", () => {
  const mediaRule = rules.match(/match \/creatorMedia[\s\S]*?match \/profilePictures/);
  assert.ok(mediaRule);
  assert.match(mediaRule[0], /signedInAs\(uid\)/);
  assert.match(mediaRule[0], /request\.resource\.metadata\.ownerUid == uid/);
  assert.match(mediaRule[0], /request\.resource\.metadata\.mediaId == mediaId/);
  assert.match(mediaRule[0], /creatorMedia\/\$\(mediaId\)/);
  assert.match(mediaRule[0], /request\.resource\.size <= 2 \* 1024 \* 1024 \* 1024/);
  assert.match(mediaRule[0], /contentType\.matches\('video\/\.\*'\)/);
  assert.match(mediaRule[0], /allow read: if false/);
  assert.match(mediaRule[0], /allow update: if false/);
});

test("creator video Storage access is blocked during account deletion", () => {
  const mediaRule = rules.match(/match \/creatorMedia[\s\S]*?match \/profilePictures/)[0];
  assert.match(mediaRule, /allow create: if !accountDeletionInProgress\(uid\)/);
  assert.match(mediaRule, /allow delete: if !accountDeletionInProgress\(uid\)/);
});
