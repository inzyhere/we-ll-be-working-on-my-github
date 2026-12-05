const test = require("node:test");
const assert = require("node:assert/strict");
const { createPost, listPosts, listFollowingPosts, createPostComment, listPostComments, deletePostComment, setPostLike, deletePost, encodeFeedCursor, decodeFeedCursor, postLikeId, postReportId, MAX_AUDIO_BYTES, hasAudioSignature, isAudioOnlyMp4Moov, hasAudioOnlyMp4Tracks, hasAudioOnlyOggOpus, isSingleStreamOggOpus, AUDIO_TYPES } = require("./posts");


test("staff post moderation hides and restores posts transactionally with an audit event", async () => {
  const { moderatePost } = require("./posts");
  const writes = [];
  let status = "published";
  const postRef = { id: "post_identifier_001" };
  const auditRef = { id: "audit_1" };
  const db = {
    collection(name) {
      if (name === "posts") return { doc: () => postRef };
      if (name === "accountDeletionJobs") return { doc: () => ({ id: "deletion", get: async () => ({ exists: false }) }) };
      if (name === "moderationAudit") return { doc: () => auditRef };
      throw new Error("Unexpected collection " + name);
    },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref === postRef) return { exists: true, data: () => ({ status, authorUid: "creator" }) };
          return { exists: false, data: () => ({}) };
        },
        update(ref, data) { writes.push({ type: "update", ref, data }); status = data.status; },
        create(ref, data) { writes.push({ type: "create", ref, data }); }
      });
    }
  };
  const hidden = await moderatePost({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: true } }) }, uid: "admin", claims: { admin: true }, postId: postRef.id, action: "hide", note: "Policy violation" });
  assert.deepEqual(hidden, { postId: postRef.id, status: "hidden" });
  const restored = await moderatePost({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: true } }) }, uid: "admin", claims: { admin: true }, postId: postRef.id, action: "restore" });
  assert.deepEqual(restored, { postId: postRef.id, status: "published" });
  assert.equal(writes.filter(write => write.type === "update").length, 2);
  assert.equal(writes.filter(write => write.type === "create").length, 2);
  assert.equal(writes[0].data.moderatedBy, "admin");
  assert.equal(writes[3].data.action, "post_restored");
});

test("staff post moderation rejects invalid transitions and ordinary users", async () => {
  const { moderatePost } = require("./posts");
  const db = { collection: () => ({ doc: () => ({ get: async () => ({ exists: false }) }) }) };
  await assert.rejects(
    moderatePost({ db, uid: "user", postId: "post_identifier_001", action: "hide" }),
    error => error.code === "permission_denied"
  );
});

test("post creation rejects unsupported image and video post types", async () => {
  for (const type of ["image", "video", "photo", "clip"]) {
    await assert.rejects(
      createPost({ db: null, bucket: null, uid: "user", type, postId: "post_identifier_001" }),
      error => error.code === "invalid_post_type"
    );
  }
});

test("text posts reject empty, oversized and media-attached payloads", async () => {
  await assert.rejects(
    createPost({ db: null, uid: "user", type: "text", text: "   ", postId: "post_identifier_001" }),
    error => error.code === "invalid_post_text"
  );
  await assert.rejects(
    createPost({ db: null, uid: "user", type: "text", text: "x".repeat(2001), postId: "post_identifier_001" }),
    error => error.code === "invalid_post_text"
  );
  await assert.rejects(
    createPost({ db: null, uid: "user", type: "text", text: "hello", postId: "post_identifier_001", mediaPath: "image.png" }),
    error => error.code === "invalid_post_media"
  );
});

test("audio posts require the exact owner and post-scoped Storage object path", async () => {
  await assert.rejects(
    createPost({
      db: null, bucket: null, uid: "user", type: "audio",
      postId: "post_identifier_001", mediaPath: "userPosts/other/post_identifier_001/media", rightsConfirmed: true
    }),
    error => error.code === "invalid_post_media"
  );
  assert.equal(MAX_AUDIO_BYTES, 25 * 1024 * 1024);
});

test("owner post confirmation lookup returns only the caller's published post", async () => {
  const { getMyPost } = require("./posts");
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "owner", status: "published", type: "audio",
      text: "caption", title: "Track title", artist: "Artist name", mediaPath: "userPosts/owner/post_identifier_001/media",
      mediaContentType: "audio/mp4", mediaSize: 1234
    }
  };
  const db = fakeLookupDb(rows);
  assert.deepEqual(await getMyPost({ db, uid: "owner", postId: "post_identifier_001" }), {
    postId: "post_identifier_001", type: "audio", text: "caption", title: "Track title", artist: "Artist name",
    mediaPath: "userPosts/owner/post_identifier_001/media",
    mediaContentType: "audio/mp4", mediaSize: 1234, status: "published"
  });
  await assert.rejects(
    getMyPost({ db, uid: "other", postId: "post_identifier_001" }),
    error => error.code === "post_not_found"
  );
  rows["posts/post_identifier_001"].status = "deleting";
  await assert.rejects(
    getMyPost({ db, uid: "owner", postId: "post_identifier_001" }),
    error => error.code === "post_not_found"
  );
  rows["posts/post_identifier_001"].status = "published";
  rows["accountDeletionJobs/owner"] = { status: "in_progress" };
  await assert.rejects(
    getMyPost({ db, uid: "owner", postId: "post_identifier_001" }),
    error => error.code === "account_deletion_in_progress"
  );
});

test("post listing and deletion require a verified actor and valid post identity", async () => {
  await assert.rejects(listPosts({ db: null, uid: "", requestedUsername: "creator_1" }),
    error => error.code === "unauthenticated");
  await assert.rejects(deletePost({ db: null, uid: "user", postId: "short" }),
    error => error.code === "invalid_post_id");
});


test("post reporting rejects invalid reasons and oversized details before database writes", async () => {
  const { reportPost } = require("./posts");
  await assert.rejects(
    reportPost({ db: null, uid: "reporter", postId: "post_identifier_001", reason: "invalid" }),
    error => error.code === "invalid_report_reason"
  );
  await assert.rejects(
    reportPost({ db: null, uid: "reporter", postId: "post_identifier_001", reason: "spam", details: "x".repeat(501) }),
    error => error.code === "invalid_report_details"
  );
  await assert.rejects(
    reportPost({ db: null, uid: "reporter", postId: "bad", reason: "spam" }),
    error => error.code === "post_not_found"
  );
});


test("post audio URL lookup rejects unauthenticated or malformed identities", async () => {
  const { getPostAudioUrl } = require("./posts");
  await assert.rejects(getPostAudioUrl({ db: null, bucket: null, uid: "", postId: "post_identifier_001" }),
    error => error.code === "unauthenticated");
  await assert.rejects(getPostAudioUrl({ db: null, bucket: null, uid: "viewer", postId: "bad" }),
    error => error.code === "post_not_found");
});


function fakeLookupDb(rows) {
  return {
    collection(name) {
      return {
        doc(id) {
          return {
            async get() {
              const value = rows[name + "/" + id];
              return { exists: value !== undefined, data: () => value };
            }
          };
        }
      };
    }
  };
}

test("public post audio URLs are signed only after server-side authorization", async () => {
  const { getPostAudioUrl } = require("./posts");
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "author", status: "published",
      mediaPath: "userPosts/author/post_identifier_001/media"
    },
    "publicProfiles/author": { username: "author_1", discoverable: true, visibility: "public" }
  };
  let signed = false;
  const bucket = {
    file(path) {
      assert.equal(path, "userPosts/author/post_identifier_001/media");
      return {
        getMetadata: async () => [{}],
        getSignedUrl: async options => {
          signed = true;
          assert.equal(options.action, "read");
          assert.equal(options.expires, 3_600_123);
          return ["https://signed.example/audio"];
        }
      };
    }
  };
  const result = await getPostAudioUrl({
    db: fakeLookupDb(rows), bucket, uid: "viewer",
    postId: "post_identifier_001", now: () => 123
  });
  assert.equal(signed, true);
  assert.deepEqual(result, { url: "https://signed.example/audio", expiresAt: 3_600_123 });
});

test("private post audio requires a follow edge and either-direction blocks deny access", async () => {
  const { getPostAudioUrl } = require("./posts");
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "author", status: "published",
      mediaPath: "userPosts/author/post_identifier_001/media"
    },
    "publicProfiles/author": { username: "author_1", discoverable: true, visibility: "private" }
  };
  const bucket = { file: () => ({ getMetadata: async () => [{}], getSignedUrl: async () => ["signed"] }) };
  await assert.rejects(
    getPostAudioUrl({ db: fakeLookupDb(rows), bucket, uid: "viewer", postId: "post_identifier_001" }),
    error => error.code === "post_not_found"
  );
  rows["followEdges/viewer__author"] = {};
  assert.equal((await getPostAudioUrl({
    db: fakeLookupDb(rows), bucket, uid: "viewer", postId: "post_identifier_001"
  })).url, "signed");
  rows["blockEdges/author__viewer"] = {};
  await assert.rejects(
    getPostAudioUrl({ db: fakeLookupDb(rows), bucket, uid: "viewer", postId: "post_identifier_001" }),
    error => error.code === "post_not_found"
  );
});

test("audio MIME declarations must match the uploaded file signature", () => {
  const cases = [
    ["audio/aac", Buffer.from([0xff, 0xf1, 0x50, 0x80])],
    ["audio/flac", Buffer.from("fLaC")],
    ["audio/mp4", Buffer.from([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70])],
    ["audio/x-m4a", Buffer.from([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70])],
    ["audio/mpeg", Buffer.from([0x49, 0x44, 0x33, 0x04])],
    ["audio/ogg", Buffer.from("OggS")],
    ["audio/opus", Buffer.from("OggS")],
    ["audio/wav", Buffer.from("RIFF0000WAVE")],
    ["audio/x-wav", Buffer.from("RIFF0000WAVE")]
  ];
  for (const [contentType, header] of cases) {
    assert.equal(hasAudioSignature(contentType, header), true, contentType);
  }
  assert.equal(hasAudioSignature("audio/mpeg", Buffer.from("not audio")), false);
  assert.equal(hasAudioSignature("audio/mp4", Buffer.from("OggS")), false);
  assert.equal(hasAudioSignature("image/png", Buffer.from([0x89, 0x50, 0x4e, 0x47])), false);
});

test("following feed rejects anonymous callers and returns an empty first page without follows", async () => {
  await assert.rejects(
    listFollowingPosts({ db: null, uid: "" }),
    error => error.code === "unauthenticated"
  );
  const db = {
    collection(name) {
      return {
        doc() {
          return { get: async () => ({ exists: false, data: () => undefined }) };
        },
        where(field, operator, value) {
          assert.equal(name, "followEdges");
          assert.equal(field, "followerUid");
          assert.equal(operator, "==");
          assert.equal(value, "viewer");
          return { limit: () => ({ get: async () => ({ docs: [] }) }) };
        }
      };
    }
  };
  assert.deepEqual(await listFollowingPosts({ db, uid: "viewer" }), {
    posts: [], nextCursor: null
  });
});

test("following feed excludes a creator blocked in either direction before reading posts", async () => {
  const db = {
    collection(name) {
      return {
        doc(id) {
          return {
            id,
            get: async () => ({ exists: false, data: () => undefined })
          };
        },
        where(field, operator, value) {
          assert.equal(name, "followEdges");
          assert.equal(field, "followerUid");
          assert.equal(operator, "==");
          assert.equal(value, "viewer");
          return {
            limit: () => ({
              get: async () => ({
                docs: [{ data: () => ({ followedUid: "author" }) }]
              })
            })
          };
        }
      };
    },
    getAll: async (...refs) => refs.map(ref => ({
      exists: ref.id === "author__viewer",
      data: () => ({})
    }))
  };
  assert.deepEqual(await listFollowingPosts({ db, uid: "viewer" }), {
    posts: [], nextCursor: null
  });
});

function fakeLikeDb(rows) {
  const key = ref => ref.collection + "/" + ref.id;
  const db = {
    collection(name) {
      return {
        doc(id) { return { collection: name, id }; }
      };
    },
    async runTransaction(callback) {
      const tx = {
        async get(ref) {
          const value = rows[key(ref)];
          return { exists: value !== undefined, data: () => value };
        },
        create(ref, value) {
          rows[key(ref)] = value;
        },
        update(ref, value) {
          rows[key(ref)] = { ...rows[key(ref)], ...value };
        },
        delete(ref) {
          delete rows[key(ref)];
        }
      };
      return callback(tx);
    }
  };
  return db;
}

test("post reports require current visibility and cannot target blocked private posts", async () => {
  const { reportPost } = require("./posts");
  const rows = {
    "posts/post_identifier_001": { authorUid: "author", status: "published" },
    "publicProfiles/author": { discoverable: true, visibility: "private" }
  };
  const key = ref => ref.collection + "/" + ref.id;
  const db = {
    collection(name) {
      return { doc(id) { return { collection: name, id }; } };
    },
    async runTransaction(callback) {
      const tx = {
        async get(ref) {
          const value = rows[key(ref)];
          return { exists: value !== undefined, data: () => value };
        },
        create(ref, value) { rows[key(ref)] = value; }
      };
      return callback(tx);
    }
  };
  await assert.rejects(
    reportPost({ db, uid: "viewer", postId: "post_identifier_001", reason: "spam" }),
    error => error.code === "post_not_found"
  );
  rows["followEdges/viewer__author"] = {};
  assert.deepEqual(await reportPost({
    db, uid: "viewer", postId: "post_identifier_001", reason: "spam"
  }), { status: "received" });
  assert.deepEqual(await reportPost({
    db, uid: "viewer", postId: "post_identifier_001", reason: "spam"
  }), { status: "already_received" });
  rows["blockEdges/author__viewer"] = {};
  await assert.rejects(
    reportPost({ db, uid: "viewer", postId: "post_identifier_001", reason: "spam" }),
    error => error.code === "post_not_found"
  );
});

test("comment listing does not reveal undisclosed private author identities", async () => {
  const createdAt = {
    seconds: 1_795_000_000, nanoseconds: 123,
    toDate: () => new Date(1_795_000_000_000),
    toMillis: () => 1_795_000_000_000
  };
  const rows = {
    "posts/post_identifier_001": { authorUid: "post_owner", status: "published" },
    "publicProfiles/post_owner": { username: "post_owner", discoverable: true, visibility: "public" },
    "publicProfiles/private_author": {
      username: "private_author", displayName: "Private Person",
      discoverable: true, visibility: "private"
    },
    "publicProfiles/public_author": {
      username: "public_author", displayName: "Public Person",
      discoverable: true, visibility: "public"
    }
  };
  const comments = [
    { id: "comment_identifier_001", data: {
      postId: "post_identifier_001", authorUid: "private_author",
      postAuthorUid: "post_owner", text: "private comment", status: "published", createdAt
    } },
    { id: "comment_identifier_002", data: {
      postId: "post_identifier_001", authorUid: "public_author",
      postAuthorUid: "post_owner", text: "public comment", status: "published", createdAt
    } }
  ];
  const db = {
    collection(name) {
      return {
        doc(id) {
          return {
            id, collection: name,
            async get() {
              const value = rows[name + "/" + id];
              return { exists: value !== undefined, data: () => value };
            }
          };
        },
        where(field, operator, value) {
          const filters = [[field, operator, value]];
          const query = {
            where(nextField, nextOperator, nextValue) {
              filters.push([nextField, nextOperator, nextValue]);
              return query;
            },
            orderBy() { return query; },
            limit() { return query; },
            async get() {
              const docs = name === "postComments"
                ? comments.filter(comment => filters.every(([key, op, expected]) =>
                    op === "==" && comment.data[key] === expected))
                  .map(comment => ({
                    id: comment.id, data: () => comment.data,
                    ref: { collection: name, id: comment.id }
                  }))
                : [];
              return { docs, empty: docs.length === 0, size: docs.length };
            }
          };
          return query;
        }
      };
    },
    async getAll(...refs) {
      return refs.map(ref => {
        const value = rows[ref.collection + "/" + ref.id];
        return { exists: value !== undefined, data: () => value };
      });
    }
  };
  const page = await listPostComments({ db, uid: "viewer", postId: "post_identifier_001" });
  assert.deepEqual(page.comments.map(comment => comment.authorDisplayName), [
    "Mobster", "Public Person"
  ]);
  assert.deepEqual(page.comments.map(comment => comment.authorUsername), [
    "", "public_author"
  ]);
  rows["followEdges/viewer__private_author"] = {};
  const followedPage = await listPostComments({ db, uid: "viewer", postId: "post_identifier_001" });
  assert.equal(followedPage.comments[0].authorDisplayName, "Private Person");
  assert.equal(followedPage.comments[0].authorUsername, "private_author");
});

test("post likes are idempotent and update the published post counter transactionally", async () => {
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "author", status: "published", likeCount: 0
    },
    "publicProfiles/author": { discoverable: true, visibility: "public" },
    "publicProfiles/viewer": { username: "viewer_name", displayName: "Viewer Name" }
  };
  const db = fakeLikeDb(rows);
  const first = await setPostLike({
    db, uid: "viewer", postId: "post_identifier_001", liked: true
  });
  assert.deepEqual(first, { postId: "post_identifier_001", liked: true, likeCount: 1 });
  assert.equal(rows["postLikes/" + postLikeId("post_identifier_001", "viewer")].actorUid, "viewer");
  const notification = Object.values(rows).find(row => row && row.type === "post_like");
  assert.equal(notification.recipientUid, "author");
  assert.equal(notification.actorUid, "viewer");
  assert.equal(notification.actorUsername, "viewer_name");
  assert.equal(notification.actorDisplayName, "Viewer Name");
  const repeated = await setPostLike({
    db, uid: "viewer", postId: "post_identifier_001", liked: true
  });
  assert.deepEqual(repeated, first);
  const removed = await setPostLike({
    db, uid: "viewer", postId: "post_identifier_001", liked: false
  });
  assert.deepEqual(removed, { postId: "post_identifier_001", liked: false, likeCount: 0 });
  assert.equal(rows["postLikes/" + postLikeId("post_identifier_001", "viewer")], undefined);
});

test("post likes respect private-profile follows and both-direction blocks", async () => {
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "author", status: "published", likeCount: 0
    },
    "publicProfiles/author": { discoverable: true, visibility: "private" },
    "blockEdges/author__viewer": {}
  };
  await assert.rejects(
    setPostLike({ db: fakeLikeDb(rows), uid: "viewer", postId: "post_identifier_001", liked: true }),
    error => error.code === "post_not_found"
  );
  delete rows["blockEdges/author__viewer"];
  await assert.rejects(
    setPostLike({ db: fakeLikeDb(rows), uid: "viewer", postId: "post_identifier_001", liked: true }),
    error => error.code === "post_not_found"
  );
  rows["followEdges/viewer__author"] = {};
  assert.equal((await setPostLike({
    db: fakeLikeDb(rows), uid: "viewer", postId: "post_identifier_001", liked: true
  })).liked, true);
});

test("following feed cursor round-trips exact Firestore timestamp precision", () => {
  const cursor = encodeFeedCursor({
    seconds: 1_795_000_000,
    nanoseconds: 987_654_321
  }, "post_identifier_001");
  assert.deepEqual(decodeFeedCursor(cursor), {
    s: 1_795_000_000,
    n: 987_654_321,
    id: "post_identifier_001"
  });
  assert.throws(
    () => decodeFeedCursor("not-a-valid-cursor"),
    error => error.code === "invalid_cursor"
  );
});

test("post report keys cannot collide on separator-containing identities", () => {
  assert.notEqual(
    postReportId("reporter__other", "post_identifier"),
    postReportId("reporter", "other__post_identifier")
  );
});

test("post reaction keys cannot collide on separator-containing identities", () => {
  assert.notEqual(
    postLikeId("post_identifier__other", "viewer"),
    postLikeId("post_identifier", "other__viewer")
  );
});

test("post deletion stays hidden and can be retried after reaction cleanup failure", async () => {
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "owner", status: "published", mediaPath: null
    },
    "postComments/comment_identifier_001": {
      postId: "post_identifier_001", authorUid: "viewer", postAuthorUid: "owner"
    }
  };
  let failCleanup = true;
  const db = {
    collection(name) {
      return {
        doc(id) {
          return {
            collection: name,
            id,
            delete: async () => { delete rows[name + "/" + id]; }
          };
        },
        where(field, operator, value) {
          assert.equal(field, "postId");
          assert.equal(operator, "==");
          assert.equal(value, "post_identifier_001");
          return {
            limit: () => ({
              get: async () => {
                if (name === "postLikes" && failCleanup) {
                  failCleanup = false;
                  throw new Error("temporary cleanup failure");
                }
                if (name === "postComments" && rows["postComments/comment_identifier_001"]) {
                  return {
                    empty: false, size: 1,
                    docs: [{ ref: { collection: name, id: "comment_identifier_001" } }]
                  };
                }
                return { empty: true, docs: [], size: 0 };
              }
            })
          };
        }
      };
    },
    batch() {
      const pending = [];
      return {
        delete(ref) { pending.push(ref); },
        async commit() {
          pending.forEach(ref => { delete rows[ref.collection + "/" + ref.id]; });
        }
      };
    },
    async runTransaction(callback) {
      const tx = {
        get: async ref => {
          const value = rows[ref.collection + "/" + ref.id];
          return { exists: value !== undefined, data: () => value };
        },
        update: (ref, patch) => {
          rows[ref.collection + "/" + ref.id] = {
            ...rows[ref.collection + "/" + ref.id], ...patch
          };
        }
      };
      return callback(tx);
    }
  };
  await assert.rejects(
    deletePost({ db, bucket: null, uid: "owner", postId: "post_identifier_001" }),
    /temporary cleanup failure/
  );
  assert.equal(rows["posts/post_identifier_001"].status, "deleting");
  const retried = await deletePost({
    db, bucket: null, uid: "owner", postId: "post_identifier_001"
  });
  assert.deepEqual(retried, { deleted: true, postId: "post_identifier_001" });
  assert.equal(rows["posts/post_identifier_001"], undefined);
  assert.equal(rows["postComments/comment_identifier_001"], undefined);
  rows["posts/post_identifier_001"] = { authorUid: "owner", status: "hidden", mediaPath: null };
  const removedHidden = await deletePost({ db, bucket: null, uid: "owner", postId: "post_identifier_001" });
  assert.deepEqual(removedHidden, { deleted: true, postId: "post_identifier_001" });
  assert.equal(rows["posts/post_identifier_001"], undefined);
});

test("MP4 post validation accepts audio-only tracks and rejects video or mixed tracks", () => {
  const box = (type, payload) => {
    const header = Buffer.alloc(8);
    header.writeUInt32BE(payload.length + 8, 0);
    header.write(type, 4, 4, "ascii");
    return Buffer.concat([header, payload]);
  };
  const track = handler => {
    const hdlrPayload = Buffer.concat([Buffer.alloc(8), Buffer.from(handler)]);
    return box("trak", box("mdia", box("hdlr", hdlrPayload)));
  };
  const moov = (...tracks) => box("moov", Buffer.concat(tracks));
  assert.equal(isAudioOnlyMp4Moov(moov(track("soun"))), true);
  assert.equal(isAudioOnlyMp4Moov(moov(track("vide"))), false);
  assert.equal(isAudioOnlyMp4Moov(moov(track("soun"), track("vide"))), false);
  const duplicateMedia = box("trak", Buffer.concat([
    box("mdia", box("hdlr", Buffer.concat([Buffer.alloc(8), Buffer.from("soun")]))),
    box("mdia", box("hdlr", Buffer.concat([Buffer.alloc(8), Buffer.from("vide")])) )
  ]));
  assert.equal(isAudioOnlyMp4Moov(moov(duplicateMedia)), false);
  assert.equal(AUDIO_TYPES.has("audio/ogg"), true);
  assert.equal(AUDIO_TYPES.has("audio/webm"), false);
});

test("uploaded MP4 range inspection verifies audio-only tracks in the actual object", async () => {
  const box = (type, payload) => {
    const header = Buffer.alloc(8);
    header.writeUInt32BE(payload.length + 8, 0);
    header.write(type, 4, 4, "ascii");
    return Buffer.concat([header, payload]);
  };
  const makeMoov = handler => box("moov", box("trak",
    box("mdia", box("hdlr", Buffer.concat([Buffer.alloc(8), Buffer.from(handler)])))));
  const ftyp = box("ftyp", Buffer.from("M4A 0000"));
  const mdat = box("mdat", Buffer.from([1, 2, 3, 4]));
  const inspect = async moov => {
    const bytes = Buffer.concat([ftyp, mdat, moov]);
    return hasAudioOnlyMp4Tracks({
      download: async ({ start, end }) => [bytes.subarray(start, end + 1)]
    }, bytes.length);
  };
  assert.equal(await inspect(makeMoov("soun")), true);
  assert.equal(await inspect(makeMoov("vide")), false);
});

test("Ogg Opus validation rejects Theora and multiplexed streams", async () => {
  const page = (serial, sequence, packet, flags = 0x06) => {
    const header = Buffer.alloc(28);
    header.write("OggS", 0, "ascii");
    header[4] = 0;
    header[5] = flags;
    header.writeUInt32LE(serial, 14);
    header.writeUInt32LE(sequence, 18);
    header[26] = 1;
    header[27] = packet.length;
    return Buffer.concat([header, packet]);
  };
  const opusHead = Buffer.alloc(19);
  Buffer.from("OpusHead").copy(opusHead);
  opusHead[8] = 1;
  opusHead[9] = 2;
  const valid = page(7, 0, opusHead);
  const theora = page(8, 0, Buffer.from("theora-video-codec"));
  const inspect = content => hasAudioOnlyOggOpus({
    download: async () => [content]
  }, content.length);

  assert.equal(isSingleStreamOggOpus(valid), true);
  assert.equal(await inspect(valid), true);
  assert.equal(isSingleStreamOggOpus(theora), false);
  assert.equal(await inspect(theora), false);
  assert.equal(isSingleStreamOggOpus(Buffer.concat([valid, page(9, 0, Buffer.from("theora"))])), false);
  assert.equal(isSingleStreamOggOpus(Buffer.concat([valid, page(7, 2, Buffer.from("bad"), 0x04)])), false);
});

test("post comments are authenticated, bounded, counted transactionally and deletable by author or post owner", async () => {
  await assert.rejects(
    createPostComment({ db: null, uid: "", postId: "post_identifier_001", text: "Hello" }),
    error => error.code === "unauthenticated"
  );
  const rows = {
    "posts/post_identifier_001": {
      authorUid: "author", status: "published", commentCount: 0
    },
    "publicProfiles/author": { discoverable: true, visibility: "public" },
    "publicProfiles/viewer": { discoverable: true, visibility: "public" }
  };
  const db = fakeLikeDb(rows);
  await assert.rejects(
    createPostComment({ db, uid: "viewer", postId: "post_identifier_001", text: "  " }),
    error => error.code === "invalid_comment"
  );
  await assert.rejects(
    createPostComment({ db, uid: "viewer", postId: "post_identifier_001", text: "x".repeat(1001) }),
    error => error.code === "invalid_comment"
  );
  const created = await createPostComment({
    db, uid: "viewer", postId: "post_identifier_001",
    commentId: "comment_identifier_001", text: "  First comment  "
  });
  assert.equal(created.text, "First comment");
  assert.equal(created.alreadyExisted, false);
  const retried = await createPostComment({
    db, uid: "viewer", postId: "post_identifier_001",
    commentId: "comment_identifier_001", text: "First comment"
  });
  assert.equal(retried.alreadyExisted, true);
  assert.equal(rows["posts/post_identifier_001"].commentCount, 1);
  assert.equal(rows["postComments/" + created.commentId].postAuthorUid, "author");
  assert.equal(rows["notifications/undefined"].recipientUid, "author");
  assert.equal(rows["notifications/undefined"].type, "post_comment");
  assert.equal(rows["notifications/undefined"].entityId, "post_identifier_001");
  await assert.rejects(
    deletePostComment({ db, uid: "stranger", postId: "post_identifier_001", commentId: created.commentId }),
    error => error.code === "comment_not_found"
  );
  assert.deepEqual(await deletePostComment({
    db, uid: "viewer", postId: "post_identifier_001", commentId: created.commentId
  }), { deleted: true, commentId: created.commentId });
  const second = await createPostComment({
    db, uid: "viewer", postId: "post_identifier_001", text: "Second comment"
  });
  assert.deepEqual(await deletePostComment({
    db, uid: "author", postId: "post_identifier_001", commentId: second.commentId
  }), { deleted: true, commentId: second.commentId });
  assert.equal(rows["posts/post_identifier_001"].commentCount, 0);
});

test("post comments enforce private-profile follow and both-direction block privacy", async () => {
  const rows = {
    "posts/post_identifier_001": { authorUid: "author", status: "published", commentCount: 0 },
    "publicProfiles/author": { discoverable: true, visibility: "private" },
    "blockEdges/author__viewer": {}
  };
  const db = fakeLikeDb(rows);
  await assert.rejects(
    createPostComment({ db, uid: "viewer", postId: "post_identifier_001", text: "Hello" }),
    error => error.code === "post_not_found"
  );
  delete rows["blockEdges/author__viewer"];
  await assert.rejects(
    createPostComment({ db, uid: "viewer", postId: "post_identifier_001", text: "Hello" }),
    error => error.code === "post_not_found"
  );
  rows["followEdges/viewer__author"] = {};
  assert.equal((await createPostComment({
    db, uid: "viewer", postId: "post_identifier_001", text: "Hello"
  })).status, "published");
});

test("post comments are chronologically paginated and author identity respects discoverability", async () => {
  const createdAt = {
    seconds: 1_795_000_000,
    nanoseconds: 123_456_789,
    toDate: () => new Date(1_795_000_000_123)
  };
  const commentId = "comment_identifier_001";
  const rows = {
    "posts/post_identifier_001": { authorUid: "post-owner", status: "published" },
    "publicProfiles/post-owner": { discoverable: true, visibility: "public" },
    "publicProfiles/commenter": { discoverable: true, visibility: "public", username: "commenter_1", displayName: "Commenter" },
    ["postComments/" + commentId]: {
      postId: "post_identifier_001", authorUid: "commenter",
      postAuthorUid: "post-owner", text: "Hello", status: "published", createdAt
    },
    "postComments/comment_identifier_002": {
      postId: "post_identifier_001", authorUid: "commenter",
      postAuthorUid: "post-owner", text: "Later", status: "published",
      createdAt: { seconds: createdAt.seconds + 1, nanoseconds: 0, toDate: () => new Date(1_795_000_001_000) }
    }
  };
  const refs = [];
  const db = {
    collection(name) {
      return {
        doc(id) {
          const ref = { collection: name, id };
          return { ...ref, async get() {
            const value = rows[name + "/" + id];
            return { exists: value !== undefined, data: () => value };
          } };
        },
        where(field, operator, value) {
          assert.equal(name, "postComments");
          assert.equal(field, "postId");
          assert.equal(operator, "==");
          assert.equal(value, "post_identifier_001");
          const query = {
            where(nextField, nextOperator, nextValue) {
              assert.equal(nextField, "status");
              assert.equal(nextOperator, "==");
              assert.equal(nextValue, "published");
              return query;
            },
            orderBy() { return query; },
            limit() { return query; },
            async get() {
              return { docs: ["comment_identifier_001", "comment_identifier_002"].map(id => ({
                id, data: () => rows["postComments/" + id]
              })) };
            }
          };
          return query;
        }
      };
    },
    async getAll(...documents) {
      return documents.map(ref => {
        const value = rows[ref.collection + "/" + ref.id];
        return { exists: value !== undefined, data: () => value };
      });
    }
  };
  const page = await listPostComments({ db, uid: "viewer", postId: "post_identifier_001", limit: 1 });
  assert.equal(page.comments.length, 1);
  assert.equal(page.comments[0].authorUsername, "commenter_1");
  assert.equal(page.comments[0].authorDisplayName, "Commenter");
  assert.equal(page.comments[0].canDelete, false);
  assert.deepEqual(decodeFeedCursor(page.nextCursor), {
    s: createdAt.seconds, n: createdAt.nanoseconds, id: commentId
  });
  rows["publicProfiles/commenter"].discoverable = false;
  const hidden = await listPostComments({ db, uid: "viewer", postId: "post_identifier_001" });
  assert.equal(hidden.comments[0].authorUsername, "");
  assert.equal(hidden.comments[0].authorDisplayName, "Mobster");
  rows["publicProfiles/commenter"].discoverable = true;
  rows["blockEdges/viewer__commenter"] = {};
  const blocked = await listPostComments({ db, uid: "viewer", postId: "post_identifier_001" });
  assert.equal(blocked.comments.length, 0);
});


test("audio post metadata is bounded and text posts cannot masquerade as audio", async () => {
  await assert.rejects(createPost({
    db: null, uid: "user", type: "audio", postId: "post_identifier_001"
  }), error => error.code === "invalid_audio_rights_declaration");
  await assert.rejects(createPost({
    db: null, uid: "user", type: "audio", postId: "post_identifier_001", rightsConfirmed: true,
    title: "x".repeat(121)
  }), error => error.code === "invalid_post_metadata");
  await assert.rejects(createPost({
    db: null, uid: "user", type: "audio", postId: "post_identifier_001",
    rightsConfirmed: true, artist: "x".repeat(81)
  }), error => error.code === "invalid_post_metadata");
  await assert.rejects(createPost({
    db: null, uid: "user", type: "text", postId: "post_identifier_001",
    text: "hello", title: "Track title"
  }), error => error.code === "invalid_post_metadata");
});


test("publishing an uploaded audio post stores verified media and optional attribution metadata", async () => {
  const writes = [];
  const db = {
    collection(name) {
      return { doc(id) { return { collection: name, id }; } };
    },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref.collection === "publicProfiles") return { exists: true, data: () => ({ username: "owner_1" }) };
          return { exists: false, data: () => undefined };
        },
        create(ref, data) { writes.push({ ref, data }); }
      });
    }
  };
  const bucket = {
    file(path) {
      assert.equal(path, "userPosts/owner/post_identifier_001/media");
      return {
        getMetadata: async () => [{
          size: "4096",
          contentType: "audio/mpeg",
          metadata: { ownerUid: "owner", postId: "post_identifier_001" }
        }],
        download: async () => [Buffer.from("ID3\u0004\u0000\u0000\u0000")]
      };
    }
  };
  const result = await createPost({
    db, bucket, uid: "owner", type: "audio", postId: "post_identifier_001",
    text: "My new track", title: "Night Drive", artist: "Example Artist", rightsConfirmed: true,
    mediaPath: "userPosts/owner/post_identifier_001/media"
  });
  assert.equal(result.title, "Night Drive");
  assert.equal(result.artist, "Example Artist");
  assert.equal(writes.length, 1);
  assert.equal(writes[0].ref.collection, "posts");
  assert.equal(writes[0].data.mediaContentType, "audio/mpeg");
  assert.equal(writes[0].data.mediaSize, 4096);
  assert.equal(writes[0].data.title, "Night Drive");
  assert.equal(writes[0].data.artist, "Example Artist");
  assert.equal(writes[0].data.rightsConfirmed, true);
  assert.ok(writes[0].data.rightsConfirmedAt);
  assert.equal(writes[0].data.status, "published");
});

test("post listing rejects unsupported type filters", async () => {
  await assert.rejects(
    listPosts({ db: null, uid: "viewer", requestedUsername: "creator_1", type: "image" }),
    error => error.code === "invalid_post_filter"
  );
  await assert.rejects(
    listFollowingPosts({ db: null, uid: "viewer", type: "video" }),
    error => error.code === "invalid_post_filter"
  );
});


test("profile audio filter is applied in Firestore before pagination", async () => {
  const filters = [];
  const query = {
    where(field, operator, value) { filters.push([field, operator, value]); return this; },
    orderBy(field) { filters.push(["orderBy", field]); return this; },
    limit(value) { filters.push(["limit", value]); return this; },
    async get() { return { docs: [] }; }
  };
  const rows = {
    "usernameReservations/author_1": { uid: "author" },
    "publicProfiles/author": { username: "author_1", discoverable: true, visibility: "public", displayName: "Author" }
  };
  const db = {
    collection(name) {
      return {
        doc(id) { return { async get() {
          const data = rows[name + "/" + id];
          return { exists: data !== undefined, data: () => data };
        } }; },
        where(field, operator, value) {
          if (name === "posts") return query.where(field, operator, value);
          if (name === "followEdges") {
            return { count: () => ({ get: async () => ({ data: () => ({ count: 0 }) }) }) };
          }
          assert.fail("Unexpected count query collection: " + name);
        }
      };
    },
    async getAll(...refs) { return refs.map(() => ({ exists: false })); }
  };
  const result = await listPosts({ db, uid: "viewer", requestedUsername: "author_1", type: "audio" });
  assert.deepEqual(result.posts, []);
  assert.ok(filters.some(([field, operator, value]) => field === "type" && operator === "==" && value === "audio"));
});

test("followed-user audio filter is applied to each Firestore author batch", async () => {
  const filters = [];
  const query = {
    where(field, operator, value) { filters.push([field, operator, value]); return this; },
    orderBy(field) { filters.push(["orderBy", field]); return this; },
    limit(value) { filters.push(["limit", value]); return this; },
    async get() { return { docs: [] }; }
  };
  const db = {
    collection(name) {
      return {
        doc(id) { return { id, collection: name, async get() {
          if (name === "publicProfiles" && id === "author") {
            return { exists: true, data: () => ({ username: "author_1", discoverable: true, visibility: "public" }) };
          }
          return { exists: false, data: () => undefined };
        } }; },
        where(field, operator, value) {
          if (name === "followEdges") {
            assert.equal(field, "followerUid"); assert.equal(value, "viewer");
            return { limit: () => ({ get: async () => ({ docs: [{ data: () => ({ followedUid: "author" }) }] }) }) };
          }
          assert.equal(name, "posts");
          return query.where(field, operator, value);
        }
      };
    },
    async getAll(...refs) { return refs.map(ref => ref.collection === "publicProfiles" && ref.id === "author"
      ? ({ exists: true, data: () => ({ username: "author_1", discoverable: true, visibility: "public" }) })
      : ({ exists: false, data: () => undefined })); }
  };
  const result = await listFollowingPosts({ db, uid: "viewer", type: "audio" });
  assert.deepEqual(result, { posts: [], nextCursor: null });
  assert.ok(filters.some(([field, operator, value]) => field === "type" && operator === "==" && value === "audio"));
});
