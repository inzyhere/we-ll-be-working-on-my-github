"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const {
  validateCreatorMediaInput,
  detectCreatorVideoContainer,
  inspectCreatorVideoHeader,
  isCreatorMediaPublishable,
  publicationStateFor,
  tryPublishCreatorMedia,
  listProfileCreatorMedia,
  reviewCreatorMediaSafety,
  MAX_VIDEO_BYTES
} = require("./creator-media");

const valid = {
  title: "A Mobster creator video",
  description: "A short description",
  fileName: "clip.mp4",
  contentType: "video/mp4",
  sizeBytes: 1024,
  rightsBasis: "owns",
  rightsAccepted: true
};

test("creator media accepts bounded video metadata and explicit rights attestation", () => {
  const result = validateCreatorMediaInput(valid);
  assert.equal(result.title, valid.title);
  assert.equal(result.rightsBasis, "owns");
});

test("creator media rejects undeclared fields, unsupported MIME and oversized uploads", () => {
  assert.throws(() => validateCreatorMediaInput({ ...valid, ownerUid: "forged" }), { code: "invalid_media" });
  assert.throws(() => validateCreatorMediaInput({ ...valid, contentType: "image/png" }), { code: "unsupported_media_type" });
  assert.throws(() => validateCreatorMediaInput({ ...valid, sizeBytes: MAX_VIDEO_BYTES + 1 }), { code: "invalid_size" });
  assert.throws(() => validateCreatorMediaInput({ ...valid, rightsAccepted: false }), { code: "rights_attestation_required" });
});

test("a clean safety state without a trusted scan evidence record still blocks publication", async () => {
  const mediaId = "123e4567-e89b-12d3-a456-426614174000";
  const media = {
    mediaId,
    objectPath: `creatorMedia/creator-uid/${mediaId}/source`,
    objectGeneration: "1700000000000000",
    visibility: "public", deletedAt: null, uploadState: "uploaded",
    processingState: "ready", rightsState: "cleared",
    safetyState: "clean", safetyEvidenceRef: "missing-scan-record",
    moderationState: "approved", publicationState: "pending"
  };
  const db = {
    collection(name) { return { doc: id => ({ collection: name, id }) }; },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref.collection === "creatorMedia") return { exists: true, data: () => ({ ...media }) };
          return { exists: false, data: () => null };
        },
        update() { throw new Error("Publication must remain blocked."); }
      });
    }
  };
  const result = await tryPublishCreatorMedia({ db, mediaId });
  assert.equal(result.published, false);
  assert.deepEqual(result.blockedGates, ["safety"]);
});

test("creator media cannot publish until upload, processing, rights, safety and moderation all pass", () => {
  const base = {
    visibility: "public", deletedAt: null, uploadState: "uploaded",
    processingState: "ready", rightsState: "cleared",
    safetyState: "clean", safetyEvidenceRef: "trusted-scan-123", moderationState: "approved"
  };
  assert.equal(isCreatorMediaPublishable(base), true);
  assert.equal(publicationStateFor(base), "published");
  assert.equal(isCreatorMediaPublishable({ ...base, safetyEvidenceRef: undefined }), false);
  assert.equal(publicationStateFor({ ...base, safetyEvidenceRef: undefined }), "pending");
  for (const gate of ["uploadState", "processingState", "rightsState", "safetyState", "moderationState"]) {
    const blocked = { ...base, [gate]: "pending" };
    assert.equal(isCreatorMediaPublishable(blocked), false, gate);
    assert.equal(publicationStateFor(blocked), "pending", gate);
  }
  assert.equal(isCreatorMediaPublishable({ ...base, visibility: "private" }), false);
  assert.equal(isCreatorMediaPublishable({ ...base, deletedAt: "deleted" }), false);
});
test("creator video container verification recognizes supported signatures and rejects spoofed MIME headers", () => {
  assert.equal(detectCreatorVideoContainer(Buffer.from([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6f, 0x6d])), "mp4");
  assert.equal(detectCreatorVideoContainer(Buffer.from([0x1a, 0x45, 0xdf, 0xa3, 0x93, 0x42, 0x86, 0x81, 0x01, 0x42, 0xf7, 0x81])), "webm");
  assert.equal(detectCreatorVideoContainer(Buffer.from("RIFF0000AVI ")), "avi");
  assert.equal(detectCreatorVideoContainer(Buffer.from("not a video container")), null);
  assert.equal(detectCreatorVideoContainer(Buffer.from([0, 1, 2])), null);
});
test("server-side creator video inspection rejects a content-type and container mismatch", async () => {
  const { Readable } = require("node:stream");
  const header = Buffer.from([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6f, 0x6d]);
  const bucket = { file: () => ({ createReadStream: () => Readable.from([header]) }) };
  const valid = await inspectCreatorVideoHeader({
    bucket, objectPath: "creatorMedia/u/m/source", contentType: "video/mp4"
  });
  assert.equal(valid.container, "mp4");
  await assert.rejects(
    inspectCreatorVideoHeader({
      bucket, objectPath: "creatorMedia/u/m/source", contentType: "video/webm"
    }),
    { code: "invalid_video_container" }
  );
});
test("automatic creator publication updates only after every independent gate passes", async () => {
  const media = {
    mediaId: "123e4567-e89b-12d3-a456-426614174000",
    objectPath: "creatorMedia/creator-uid/123e4567-e89b-12d3-a456-426614174000/source",
    objectGeneration: "1700000000000000",
    visibility: "public", deletedAt: null, uploadState: "uploaded",
    processingState: "ready", rightsState: "attested",
    safetyState: "pending", safetyEvidenceRef: "trusted-scan-123",
    moderationState: "approved", publicationState: "pending"
  };
  const evidence = {
    mediaId: media.mediaId,
    objectPath: media.objectPath,
    objectGeneration: media.objectGeneration,
    status: "completed", verdict: "clean",
    scanEngine: "clamav", scanVersion: "1.4.2",
    sha256: "c".repeat(64), completedAt: new Date()
  };
  let update;
  const db = {
    collection(name) { return { doc: id => ({ collection: name, id }) }; },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref.collection === "creatorMedia") return { exists: true, data: () => ({ ...media }) };
          if (ref.collection === "creatorMediaScanEvidence") return { exists: true, data: () => ({ ...evidence }) };
          return { exists: false, data: () => null };
        },
        update(_ref, value) { update = value; }
      });
    }
  };
  const blocked = await tryPublishCreatorMedia({ db, mediaId: "123e4567-e89b-12d3-a456-426614174000" });
  assert.equal(blocked.published, false);
  assert.deepEqual(blocked.blockedGates, ["rights", "safety"]);
  assert.equal(update, undefined);
  media.rightsState = "cleared";
  media.safetyState = "clean";
  const published = await tryPublishCreatorMedia({ db, mediaId: "123e4567-e89b-12d3-a456-426614174000" });
  assert.equal(published.published, true);
  assert.equal(update.publicationState, "published");
  assert.ok(update.publishedAt);
});


test("profile creator videos stay hidden for private profiles until the viewer follows", async () => {
  const documents = {
    usernameReservations: { uid: "creator-1" },
    publicProfiles: { username: "creator", discoverable: true, visibility: "private" },
    accountDeletionJobs: null,
    blockEdges: null,
    followEdges: null
  };
  const db = {
    collection(name) {
      return {
        doc() {
          return {
            async get() {
              const value = documents[name];
              return { exists: value !== null, data: () => value };
            }
          };
        }
      };
    }
  };
  await assert.rejects(
    listProfileCreatorMedia({ db, bucket: {}, uid: "viewer-1", username: "creator" }),
    { code: "profile_not_found" }
  );
});

test("profile creator videos are hidden when either account has blocked the viewer", async () => {
  const db = {
    collection(name) {
      return {
        doc(id) {
          return {
            async get() {
              if (name === "usernameReservations") return { exists: true, data: () => ({ uid: "creator-1" }) };
              if (name === "publicProfiles") return { exists: true, data: () => ({ username: "creator", discoverable: true, visibility: "public" }) };
              if (name === "accountDeletionJobs") return { exists: false, data: () => null };
              if (name === "blockEdges" && id === "viewer-1__creator-1") return { exists: true, data: () => ({}) };
              return { exists: false, data: () => null };
            }
          };
        }
      };
    }
  };
  await assert.rejects(
    listProfileCreatorMedia({ db, bucket: {}, uid: "viewer-1", username: "@creator" }),
    { code: "profile_not_found" }
  );
});


function safetyReviewFixture({ evidence = null } = {}) {
  const mediaId = "123e4567-e89b-12d3-a456-426614174000";
  const media = {
    mediaId,
    ownerUid: "creator-uid",
    objectPath: "creatorMedia/creator-uid/123e4567-e89b-12d3-a456-426614174000/source",
    objectGeneration: "1700000000000000",
    uploadState: "uploaded",
    processingState: "ready",
    safetyState: "pending"
  };
  const updates = [];
  const creates = [];
  let generatedId = 0;
  const db = {
    collection(name) {
      return {
        doc(id) {
          return {
            collection: name,
            id: id || `generated-${++generatedId}`,
            async get() {
              if (name === "accountDeletionJobs") return { exists: false, data: () => null };
              if (name === "staffMemberships") {
                return { exists: true, data: () => ({ status: "active", role: "manager", permissions: ["media:safety_review"] }) };
              }
              return { exists: false, data: () => null };
            }
          };
        }
      };
    },
    async runTransaction(callback) {
      return callback({
        async get(ref) {
          if (ref.collection === "creatorMedia" && ref.id === mediaId) {
            return { exists: true, data: () => ({ ...media }) };
          }
          if (ref.collection === "creatorMediaScanEvidence" && evidence) {
            return { exists: true, data: () => ({ ...evidence }) };
          }
          return { exists: false, data: () => null };
        },
        update(_ref, value) { updates.push(value); },
        create(_ref, value) { creates.push(value); }
      });
    }
  };
  const auth = { async getUser() { return { disabled: false, customClaims: {} }; } };
  return { db, auth, mediaId, updates, creates };
}

test("creator safety cannot be cleared with a caller-supplied evidence reference alone", async () => {
  const fixture = safetyReviewFixture();
  await assert.rejects(
    reviewCreatorMediaSafety({
      ...fixture, uid: "staff-uid", mediaId: fixture.mediaId,
      decision: "clean", evidenceRef: "scanner-result-123"
    }),
    { code: "verified_scan_evidence_required" }
  );
  assert.equal(fixture.updates.length, 0);
  assert.equal(fixture.creates.length, 0);
});

test("creator safety rejects scan evidence for a different Storage object generation", async () => {
  const fixture = safetyReviewFixture({
    evidence: {
      mediaId: "123e4567-e89b-12d3-a456-426614174000",
      objectPath: "creatorMedia/creator-uid/123e4567-e89b-12d3-a456-426614174000/source",
      objectGeneration: "a-different-generation",
      status: "completed",
      verdict: "clean",
      scanEngine: "clamav",
      scanVersion: "1.4.2",
      sha256: "b".repeat(64),
      completedAt: new Date()
    }
  });
  await assert.rejects(
    reviewCreatorMediaSafety({
      ...fixture, uid: "staff-uid", mediaId: fixture.mediaId,
      decision: "clean", evidenceRef: "scanner-result-456"
    }),
    { code: "invalid_scan_evidence" }
  );
  assert.equal(fixture.updates.length, 0);
});

test("creator safety accepts only complete scan evidence bound to the uploaded object generation", async () => {
  const fixture = safetyReviewFixture({
    evidence: {
      mediaId: "123e4567-e89b-12d3-a456-426614174000",
      objectPath: "creatorMedia/creator-uid/123e4567-e89b-12d3-a456-426614174000/source",
      objectGeneration: "1700000000000000",
      status: "completed",
      verdict: "clean",
      scanEngine: "clamav",
      scanVersion: "1.4.2",
      sha256: "a".repeat(64),
      completedAt: new Date()
    }
  });
  const result = await reviewCreatorMediaSafety({
    ...fixture, uid: "staff-uid", mediaId: fixture.mediaId,
    decision: "clean", evidenceRef: "scanner-result-123"
  });
  assert.equal(result.safetyState, "clean");
  assert.equal(fixture.updates[0].safetyState, "clean");
  assert.equal(fixture.updates[0].safetyEvidenceRef, "scanner-result-123");
  assert.equal(fixture.creates.length, 1);
});
