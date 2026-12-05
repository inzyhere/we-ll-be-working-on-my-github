"use strict";

const { randomUUID } = require("node:crypto");
const { FieldValue } = require("firebase-admin/firestore");
const { requirePermission } = require("./authorization");

const MAX_VIDEO_BYTES = 2 * 1024 * 1024 * 1024;
const MEDIA_ID = /^[0-9a-f-]{36}$/i;
const RIGHTS_BASES = new Set(["owns", "authorized", "licensed", "public_domain", "permission"]);

class CreatorMediaError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "CreatorMediaError";
    this.code = code;
  }
}

function validateCreatorMediaInput(input) {
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    throw new CreatorMediaError("invalid_media", "Provide video details.");
  }
  const allowed = new Set([
    "title", "description", "fileName", "contentType", "sizeBytes",
    "rightsBasis", "rightsAccepted"
  ]);
  if (Object.keys(input).some(key => !allowed.has(key))) {
    throw new CreatorMediaError("invalid_media", "The upload contains unsupported fields.");
  }
  const title = typeof input.title === "string" ? input.title.trim() : "";
  const description = typeof input.description === "string" ? input.description.trim() : "";
  const fileName = typeof input.fileName === "string" ? input.fileName.trim() : "";
  const contentType = typeof input.contentType === "string" ? input.contentType.trim().toLowerCase() : "";
  if (!title || title.length > 160) throw new CreatorMediaError("invalid_title", "Title must be 1–160 characters.");
  if (description.length > 5000) throw new CreatorMediaError("invalid_description", "Description must be 5,000 characters or fewer.");
  if (!fileName || fileName.length > 255 || /[\\/\u0000-\u001f]/.test(fileName)) {
    throw new CreatorMediaError("invalid_filename", "Choose a valid file name.");
  }
  if (!/^video\/[a-z0-9.+-]{1,100}$/.test(contentType)) {
    throw new CreatorMediaError("unsupported_media_type", "Only video uploads are supported in creator media.");
  }
  if (!Number.isSafeInteger(input.sizeBytes) || input.sizeBytes < 1 || input.sizeBytes > MAX_VIDEO_BYTES) {
    throw new CreatorMediaError("invalid_size", "Video size must be between 1 byte and 2 GB.");
  }
  if (!RIGHTS_BASES.has(input.rightsBasis) || input.rightsAccepted !== true) {
    throw new CreatorMediaError("rights_attestation_required", "Confirm a valid rights basis before uploading.");
  }
  return { title, description, fileName, contentType, sizeBytes: input.sizeBytes, rightsBasis: input.rightsBasis };
}

function detectCreatorVideoContainer(header) {
  if (!Buffer.isBuffer(header) || header.length < 12) return null;
  if (header.subarray(4, 8).toString("ascii") === "ftyp") return "mp4";
  if (header.subarray(0, 4).equals(Buffer.from([0x1a, 0x45, 0xdf, 0xa3]))) return "webm";
  if (header.subarray(0, 4).toString("ascii") === "RIFF" &&
      header.subarray(8, 12).toString("ascii") === "AVI ") return "avi";
  if (header.subarray(0, 4).equals(Buffer.from([0x00, 0x00, 0x01, 0xba])) ||
      header.subarray(0, 4).equals(Buffer.from([0x00, 0x00, 0x01, 0xb3]))) return "mpeg";
  return null;
}

async function inspectCreatorVideoHeader({ bucket, objectPath, contentType }) {
  if (!bucket || typeof objectPath !== "string" || !objectPath) {
    throw new CreatorMediaError("invalid_video_object", "The uploaded video object is invalid.");
  }
  const file = bucket.file(objectPath);
  const chunks = [];
  for await (const chunk of file.createReadStream({ start: 0, end: 63 })) chunks.push(chunk);
  const container = detectCreatorVideoContainer(Buffer.concat(chunks));
  const allowedTypes = {
    mp4: ["video/mp4", "video/quicktime", "video/3gpp", "video/x-m4v"],
    webm: ["video/webm"],
    avi: ["video/x-msvideo"],
    mpeg: ["video/mpeg"]
  };
  if (!container || !allowedTypes[container]?.includes(String(contentType || "").toLowerCase())) {
    throw new CreatorMediaError("invalid_video_container", "The uploaded video signature does not match its declared media type.");
  }
  return { container };
}

function isCreatorMediaScanEvidenceValid(media, evidence) {
  return Boolean(media && evidence &&
    evidence.mediaId === media.mediaId &&
    evidence.objectPath === media.objectPath &&
    String(evidence.objectGeneration || "") === String(media.objectGeneration || "") &&
    evidence.status === "completed" &&
    evidence.verdict === "clean" &&
    typeof evidence.scanEngine === "string" && evidence.scanEngine.trim().length > 0 &&
    typeof evidence.scanVersion === "string" && evidence.scanVersion.trim().length > 0 &&
    typeof evidence.sha256 === "string" && /^[a-f0-9]{64}$/i.test(evidence.sha256) &&
    evidence.completedAt != null);
}

function isCreatorMediaPublishable(media) {
  return Boolean(media &&
    media.visibility === "public" &&
    media.deletedAt == null &&
    media.uploadState === "uploaded" &&
    media.processingState === "ready" &&
    media.rightsState === "cleared" &&
    media.safetyState === "clean" &&
    typeof media.safetyEvidenceRef === "string" && media.safetyEvidenceRef.length >= 6 &&
    media.moderationState === "approved");
}

function publicationStateFor(media) {
  return isCreatorMediaPublishable(media) ? "published" : "pending";
}

async function createCreatorMedia({ db, uid, input }) {
  if (typeof uid !== "string" || !uid) throw new CreatorMediaError("unauthenticated", "Sign in first.");
  const normalized = validateCreatorMediaInput(input);
  const mediaId = randomUUID();
  const objectPath = `creatorMedia/${uid}/${mediaId}/source`;
  const ref = db.collection("creatorMedia").doc(mediaId);
  await db.runTransaction(async tx => {
    const deletion = await tx.get(db.collection("accountDeletionJobs").doc(uid));
    if (deletion.exists && (
      deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true
    )) {
      throw new CreatorMediaError("account_deletion_in_progress", "This account is being deleted.");
    }
    tx.create(ref, {
      mediaId, ownerUid: uid, ...normalized, objectPath,
      visibility: "public",
      uploadState: "awaiting_upload",
      processingState: "queued",
      rightsState: "attested",
      rightsAttestedAt: FieldValue.serverTimestamp(),
      safetyState: "pending",
      moderationState: "pending",
      publicationState: "pending",
      createdAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
      publishedAt: null,
      deletedAt: null
    });
  });
  return { mediaId, objectPath, uploadState: "awaiting_upload", publicationState: "pending" };
}

async function tryPublishCreatorMedia({ db, mediaId }) {
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("invalid_media_id", "Invalid media ID.");
  const ref = db.collection("creatorMedia").doc(mediaId);
  return db.runTransaction(async tx => {
    const snapshot = await tx.get(ref);
    if (!snapshot.exists) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
    const media = snapshot.data();
    if (!isCreatorMediaPublishable(media)) {
      return {
        mediaId,
        publicationState: media.publicationState || "pending",
        published: false,
        blockedGates: [
          media.uploadState === "uploaded" ? null : "upload",
          media.processingState === "ready" ? null : "processing",
          media.rightsState === "cleared" ? null : "rights",
          media.safetyState === "clean" && typeof media.safetyEvidenceRef === "string" &&
            media.safetyEvidenceRef.length >= 6 ? null : "safety",
          media.moderationState === "approved" ? null : "moderation",
          media.visibility === "public" && media.deletedAt == null ? null : "visibility"
        ].filter(Boolean)
      };
    }
    if (media.publicationState === "published") {
      return { mediaId, publicationState: "published", published: true, alreadyPublished: true };
    }
    const evidenceSnapshot = await tx.get(
      db.collection("creatorMediaScanEvidence").doc(media.safetyEvidenceRef)
    );
    if (!evidenceSnapshot.exists ||
        !isCreatorMediaScanEvidenceValid(media, evidenceSnapshot.data())) {
      return { mediaId, publicationState: media.publicationState || "pending", published: false, blockedGates: ["safety"] };
    }
    tx.update(ref, {
      publicationState: "published",
      publishedAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp()
    });
    return { mediaId, publicationState: "published", published: true, alreadyPublished: false };
  });
}

async function listMyCreatorMedia({ db, uid, limit = 50 }) {
  if (typeof uid !== "string" || !uid) throw new CreatorMediaError("unauthenticated", "Sign in first.");
  const bounded = Number.isInteger(limit) ? Math.max(1, Math.min(limit, 50)) : 50;
  const snapshot = await db.collection("creatorMedia")
    .where("ownerUid", "==", uid)
    .orderBy("createdAt", "desc")
    .limit(bounded)
    .get();
  return {
    items: snapshot.docs.map(doc => {
      const value = doc.data();
      return {
        mediaId: value.mediaId,
        title: value.title,
        description: value.description,
        fileName: value.fileName,
        contentType: value.contentType,
        sizeBytes: value.sizeBytes,
        uploadState: value.uploadState,
        processingState: value.processingState,
        rightsState: value.rightsState,
        safetyState: value.safetyState,
        moderationState: value.moderationState,
        publicationState: value.publicationState,
        detectedContainer: value.detectedContainer || null,
        failureCode: value.failureCode || null,
        createdAt: value.createdAt && typeof value.createdAt.toDate === "function"
          ? value.createdAt.toDate().toISOString() : null
      };
    })
  };
}

async function listDiscoverableCreatorMedia({ db, bucket, uid, cursor = null, limit = 20, now = Date.now() }) {
  if (typeof uid !== "string" || !uid) throw new CreatorMediaError("unauthenticated", "Sign in first.");
  const pageSize = Number.isInteger(limit) ? Math.max(1, Math.min(limit, 20)) : 20;
  let query = db.collection("creatorMedia")
    .where("publicationState", "==", "published")
    .orderBy("createdAt", "desc")
    .limit(pageSize + 1);
  if (cursor !== null) {
    if (typeof cursor !== "string" || !MEDIA_ID.test(cursor)) {
      throw new CreatorMediaError("invalid_cursor", "The creator media cursor is invalid.");
    }
    const cursorDoc = await db.collection("creatorMedia").doc(cursor).get();
    if (!cursorDoc.exists || cursorDoc.data().publicationState !== "published") {
      throw new CreatorMediaError("invalid_cursor", "The creator media cursor is invalid.");
    }
    query = query.startAfter(cursorDoc);
  }
  const snapshot = await query.get();
  const hasMore = snapshot.docs.length > pageSize;
  const docs = snapshot.docs.slice(0, pageSize);
  const ownerIds = [...new Set(docs.map(doc => doc.data().ownerUid).filter(value =>
    typeof value === "string" && value && value !== uid
  ))];
  const [profiles, blocks, follows, deletions] = ownerIds.length ? await Promise.all([
    db.getAll(...ownerIds.map(owner => db.collection("publicProfiles").doc(owner))),
    db.getAll(...ownerIds.flatMap(owner => [
      db.collection("blockEdges").doc(uid + "__" + owner),
      db.collection("blockEdges").doc(owner + "__" + uid)
    ])),
    db.getAll(...ownerIds.map(owner => db.collection("followEdges").doc(uid + "__" + owner))),
    db.getAll(...ownerIds.map(owner => db.collection("accountDeletionJobs").doc(owner)))
  ]) : [[], [], [], []];
  const profileByOwner = new Map(ownerIds.map((owner, index) => [owner, profiles[index]]));
  const followByOwner = new Map(ownerIds.map((owner, index) => [owner, follows[index]]));
  const deletionByOwner = new Map(ownerIds.map((owner, index) => [owner, deletions[index]]));
  const items = [];
  for (const doc of docs) {
    const media = doc.data();
    if (!isCreatorMediaPublishable(media) || !bucket || !media.objectPath) continue;
    const file = bucket.file(media.objectPath);
    const [fileExists] = await file.exists();
    if (!fileExists) continue;
    const [playbackUrl] = await file.getSignedUrl({
      action: "read",
      expires: now + 10 * 60 * 1000
    });
    const owner = media.ownerUid;
    if (owner === uid) {
      items.push({
        mediaId: doc.id, title: media.title, description: media.description,
        contentType: media.contentType, sizeBytes: media.sizeBytes,
        creatorUsername: "", creatorDisplayName: "You",
        publishedAt: media.publishedAt && media.publishedAt.toDate().toISOString(),
        playbackUrl
      });
      continue;
    }
    const ownerIndex = ownerIds.indexOf(owner);
    if (ownerIndex < 0 || blocks[ownerIndex * 2]?.exists || blocks[ownerIndex * 2 + 1]?.exists) continue;
    const profileSnapshot = profileByOwner.get(owner);
    const deletion = deletionByOwner.get(owner);
    if (!profileSnapshot?.exists || !profileSnapshot.data().discoverable ||
        (deletion?.exists && (
          deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true
        ))) continue;
    const profile = profileSnapshot.data();
    const followsOwner = followByOwner.get(owner)?.exists === true;
    if (profile.visibility !== "public" && !followsOwner) continue;
    items.push({
      mediaId: doc.id, title: media.title, description: media.description,
      contentType: media.contentType, sizeBytes: media.sizeBytes,
      creatorUsername: profile.username || "",
      creatorDisplayName: profile.displayName || "",
      creatorPhotoPath: profile.photoPath || "",
      publishedAt: media.publishedAt && media.publishedAt.toDate().toISOString(),
      playbackUrl
    });
  }
  return {
    items,
    nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null
  };
}


async function listProfileCreatorMedia({ db, bucket, uid, username, cursor = null, limit = 20, now = Date.now() }) {
  if (typeof uid !== "string" || !uid || typeof username !== "string" || !username.trim()) {
    throw new CreatorMediaError("unauthenticated", "Sign in first.");
  }
  const normalized = username.trim().replace(/^@/, "").toLowerCase();
  if (!/^[a-z0-9_]{3,20}$/.test(normalized)) {
    throw new CreatorMediaError("profile_not_found", "Profile not found.");
  }
  const reservation = await db.collection("usernameReservations").doc(normalized).get();
  if (!reservation.exists || typeof reservation.data().uid !== "string") {
    throw new CreatorMediaError("profile_not_found", "Profile not found.");
  }
  const ownerUid = reservation.data().uid;
  const [profileSnap, deletionSnap] = await Promise.all([
    db.collection("publicProfiles").doc(ownerUid).get(),
    db.collection("accountDeletionJobs").doc(ownerUid).get()
  ]);
  if (!profileSnap.exists || !profileSnap.data().discoverable ||
      (deletionSnap.exists && (deletionSnap.data().status !== "retryable" || deletionSnap.data().recoveryFailed === true))) {
    throw new CreatorMediaError("profile_not_found", "Profile not found.");
  }
  const profile = profileSnap.data();
  if (ownerUid !== uid) {
    const [viewerBlock, ownerBlock, follows] = await Promise.all([
      db.collection("blockEdges").doc(uid + "__" + ownerUid).get(),
      db.collection("blockEdges").doc(ownerUid + "__" + uid).get(),
      db.collection("followEdges").doc(uid + "__" + ownerUid).get()
    ]);
    if (viewerBlock.exists || ownerBlock.exists ||
        (profile.visibility !== "public" && !follows.exists)) {
      throw new CreatorMediaError("profile_not_found", "Profile not found.");
    }
  }
  const pageSize = Number.isInteger(limit) ? Math.max(1, Math.min(limit, 20)) : 20;
  let query = db.collection("creatorMedia")
    .where("ownerUid", "==", ownerUid)
    .where("publicationState", "==", "published")
    .orderBy("createdAt", "desc")
    .limit(pageSize + 1);
  if (cursor !== null) {
    if (typeof cursor !== "string" || !MEDIA_ID.test(cursor)) {
      throw new CreatorMediaError("invalid_cursor", "The creator media cursor is invalid.");
    }
    const cursorDoc = await db.collection("creatorMedia").doc(cursor).get();
    if (!cursorDoc.exists || cursorDoc.data().ownerUid !== ownerUid ||
        cursorDoc.data().publicationState !== "published") {
      throw new CreatorMediaError("invalid_cursor", "The creator media cursor is invalid.");
    }
    query = query.startAfter(cursorDoc);
  }
  const snapshot = await query.get();
  const hasMore = snapshot.docs.length > pageSize;
  const docs = snapshot.docs.slice(0, pageSize);
  const items = [];
  for (const doc of docs) {
    const value = doc.data();
    if (!isCreatorMediaPublishable(value) || !bucket || !value.objectPath) continue;
    const file = bucket.file(value.objectPath);
    const [exists] = await file.exists();
    if (!exists) continue;
    const [playbackUrl] = await file.getSignedUrl({ action: "read", expires: now + 10 * 60 * 1000 });
    items.push({
      mediaId: doc.id, title: value.title, description: value.description,
      contentType: value.contentType, sizeBytes: value.sizeBytes,
      creatorUsername: profile.username || normalized,
      creatorDisplayName: profile.displayName || "",
      creatorPhotoPath: profile.photoPath || "",
      publishedAt: value.publishedAt && value.publishedAt.toDate().toISOString(),
      playbackUrl
    });
  }
  return { items, nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null };
}

async function listCreatorMediaModerationQueue({ db, auth, uid, claims = {}, limit = 30 }) {
  await requirePermission({ db, auth, uid, claims, permission: "media:moderate" });
  const pageSize = Number.isInteger(limit) ? Math.max(1, Math.min(limit, 50)) : 30;
  const snapshot = await db.collection("creatorMedia")
    .where("moderationState", "in", ["pending", "review"])
    .orderBy("createdAt", "asc")
    .limit(pageSize)
    .get();
  return {
    items: snapshot.docs.map(doc => {
      const media = doc.data();
      return {
        mediaId: doc.id, title: media.title, description: media.description,
        fileName: media.fileName, contentType: media.contentType,
        sizeBytes: media.sizeBytes, ownerUid: media.ownerUid,
        uploadState: media.uploadState, processingState: media.processingState,
        rightsState: media.rightsState, safetyState: media.safetyState,
        moderationState: media.moderationState, publicationState: media.publicationState,
        createdAt: media.createdAt && media.createdAt.toDate().toISOString()
      };
    })
  };
}

async function listCreatorMediaGateReviewQueue({ db, auth, uid, claims = {}, gate, limit = 30 }) {
  const permission = gate === "rights" ? "media:rights_review"
    : gate === "safety" ? "media:safety_review" : null;
  if (!permission) throw new CreatorMediaError("invalid_review_gate", "Choose a valid creator media review gate.");
  await requirePermission({ db, auth, uid, claims, permission });
  const pageSize = Number.isInteger(limit) ? Math.max(1, Math.min(limit, 50)) : 30;
  let query = db.collection("creatorMedia");
  if (gate === "rights") {
    query = query.where("rightsState", "in", ["attested", "review"]);
  } else {
    query = query.where("safetyState", "in", ["pending", "review"])
      .where("processingState", "==", "ready");
  }
  const snapshot = await query.orderBy("createdAt", "asc").limit(pageSize).get();
  return {
    items: snapshot.docs.map(doc => {
      const media = doc.data();
      return {
        mediaId: doc.id, title: media.title, description: media.description,
        fileName: media.fileName, contentType: media.contentType,
        sizeBytes: media.sizeBytes, ownerUid: media.ownerUid,
        uploadState: media.uploadState, processingState: media.processingState,
        detectedContainer: media.detectedContainer || null,
        rightsBasis: media.rightsBasis, rightsState: media.rightsState,
        safetyState: media.safetyState, moderationState: media.moderationState,
        publicationState: media.publicationState,
        createdAt: media.createdAt && media.createdAt.toDate().toISOString()
      };
    })
  };
}

async function reviewCreatorMediaSafety({ db, auth, uid, claims = {}, mediaId, decision, evidenceRef, note = "" }) {
  await requirePermission({ db, auth, uid, claims, permission: "media:safety_review" });
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
  if (!["clean", "rejected", "review"].includes(decision)) {
    throw new CreatorMediaError("invalid_safety_decision", "Choose clean, rejected or review.");
  }
  if (typeof evidenceRef !== "string" || !/^[A-Za-z0-9._:-]{6,256}$/.test(evidenceRef)) {
    throw new CreatorMediaError("safety_evidence_required", "Provide a valid safety scan evidence reference.");
  }
  if (typeof note !== "string" || note.trim().length > 1000) {
    throw new CreatorMediaError("invalid_safety_note", "Safety review note must be 1,000 characters or fewer.");
  }
  const ref = db.collection("creatorMedia").doc(mediaId);
  const auditRef = db.collection("creatorMediaSafetyAudit").doc();
  return db.runTransaction(async tx => {
    const snapshot = await tx.get(ref);
    if (!snapshot.exists) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
    const media = snapshot.data();
    if (media.uploadState !== "uploaded" || media.processingState !== "ready") {
      throw new CreatorMediaError("media_not_processed", "The video must pass upload and container verification before safety review.");
    }
    if (media.safetyState !== "pending" && media.safetyState !== "review") {
      throw new CreatorMediaError("safety_already_resolved", "This safety review has already been resolved.");
    }
    if (decision === "clean") {
      const evidenceRefDoc = db.collection("creatorMediaScanEvidence").doc(evidenceRef);
      const evidenceSnapshot = await tx.get(evidenceRefDoc);
      if (!evidenceSnapshot.exists) {
        throw new CreatorMediaError("verified_scan_evidence_required", "A verified server-side scan result is required before marking this video clean.");
      }
      const evidence = evidenceSnapshot.data();
      if (!isCreatorMediaScanEvidenceValid(media, evidence)) {
        throw new CreatorMediaError("invalid_scan_evidence", "The scan evidence does not match this uploaded video or is incomplete.");
      }
    }
    tx.update(ref, {
      safetyState: decision,
      safetyEvidenceRef: evidenceRef,
      safetyReviewNote: note.trim(),
      safetyReviewedBy: uid,
      safetyReviewedAt: FieldValue.serverTimestamp(),
      ...(decision === "rejected" ? { publicationState: "rejected" } : {}),
      updatedAt: FieldValue.serverTimestamp()
    });
    tx.create(auditRef, {
      mediaId, actorUid: uid, previousState: media.safetyState,
      decision, evidenceRef, note: note.trim(), createdAt: FieldValue.serverTimestamp()
    });
    return { mediaId, safetyState: decision };
  });
}

async function reviewCreatorMediaRights({ db, auth, uid, claims = {}, mediaId, decision, note = "" }) {
  await requirePermission({ db, auth, uid, claims, permission: "media:rights_review" });
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
  if (!["cleared", "rejected", "review"].includes(decision)) {
    throw new CreatorMediaError("invalid_rights_decision", "Choose cleared, rejected or review.");
  }
  if (typeof note !== "string" || note.trim().length > 1000) {
    throw new CreatorMediaError("invalid_rights_note", "Rights review note must be 1,000 characters or fewer.");
  }
  const ref = db.collection("creatorMedia").doc(mediaId);
  const auditRef = db.collection("creatorMediaRightsAudit").doc();
  return db.runTransaction(async tx => {
    const snapshot = await tx.get(ref);
    if (!snapshot.exists) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
    const media = snapshot.data();
    if (media.rightsState !== "attested" && media.rightsState !== "review") {
      throw new CreatorMediaError("rights_already_resolved", "This rights declaration has already been resolved.");
    }
    tx.update(ref, {
      rightsState: decision,
      rightsReviewNote: note.trim(),
      rightsReviewedBy: uid,
      rightsReviewedAt: FieldValue.serverTimestamp(),
      ...(decision === "rejected" ? { publicationState: "rejected" } : {}),
      updatedAt: FieldValue.serverTimestamp()
    });
    tx.create(auditRef, {
      mediaId, actorUid: uid, previousState: media.rightsState,
      decision, note: note.trim(), createdAt: FieldValue.serverTimestamp()
    });
    return { mediaId, rightsState: decision };
  });
}

async function moderateCreatorMedia({ db, auth, uid, claims = {}, mediaId, decision, note = "" }) {
  await requirePermission({ db, auth, uid, claims, permission: "media:moderate" });
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
  if (!["approved", "rejected", "review"].includes(decision)) {
    throw new CreatorMediaError("invalid_moderation_decision", "Choose approved, rejected or review.");
  }
  if (typeof note !== "string" || note.trim().length > 1000) {
    throw new CreatorMediaError("invalid_moderation_note", "Moderation note must be 1,000 characters or fewer.");
  }
  const ref = db.collection("creatorMedia").doc(mediaId);
  const auditRef = db.collection("creatorMediaModerationAudit").doc();
  return db.runTransaction(async tx => {
    const snapshot = await tx.get(ref);
    if (!snapshot.exists) throw new CreatorMediaError("media_not_found", "Creator media was not found.");
    const media = snapshot.data();
    if (media.moderationState !== "pending" && media.moderationState !== "review") {
      throw new CreatorMediaError("moderation_already_resolved", "This video has already been moderated.");
    }
    tx.update(ref, {
      moderationState: decision,
      moderationNote: note.trim(),
      moderatedBy: uid,
      moderatedAt: FieldValue.serverTimestamp(),
      ...(decision === "rejected" ? { publicationState: "rejected" } : {}),
      updatedAt: FieldValue.serverTimestamp()
    });
    tx.create(auditRef, {
      mediaId, actorUid: uid, previousState: media.moderationState,
      decision, note: note.trim(), createdAt: FieldValue.serverTimestamp()
    });
    return { mediaId, moderationState: decision };
  });
}

async function getCreatorMediaPlaybackUrl({ db, bucket, uid, mediaId, now = Date.now() }) {
  if (typeof uid !== "string" || !uid) throw new CreatorMediaError("unauthenticated", "Sign in first.");
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("media_not_found", "Video not found.");
  const snapshot = await db.collection("creatorMedia").doc(mediaId).get();
  if (!snapshot.exists) throw new CreatorMediaError("media_not_found", "Video not found.");
  const media = snapshot.data();
  if (!isCreatorMediaPublishable(media) || media.publicationState !== "published") {
    throw new CreatorMediaError("media_not_found", "Video not found.");
  }
  const ownerUid = media.ownerUid;
  const [viewerDeletion, ownerDeletion] = await Promise.all([
    db.collection("accountDeletionJobs").doc(uid).get(),
    db.collection("accountDeletionJobs").doc(ownerUid).get()
  ]);
  const activeDeletion = value => value.exists && (
    value.data().status !== "retryable" || value.data().recoveryFailed === true
  );
  if (activeDeletion(viewerDeletion)) throw new CreatorMediaError("account_deletion_in_progress", "This account is being deleted.");
  if (activeDeletion(ownerDeletion)) throw new CreatorMediaError("media_not_found", "Video not found.");
  if (ownerUid !== uid) {
    const [profile, viewerBlock, ownerBlock, follow] = await Promise.all([
      db.collection("publicProfiles").doc(ownerUid).get(),
      db.collection("blockEdges").doc(uid + "__" + ownerUid).get(),
      db.collection("blockEdges").doc(ownerUid + "__" + uid).get(),
      db.collection("followEdges").doc(uid + "__" + ownerUid).get()
    ]);
    if (!profile.exists || profile.data().discoverable !== true ||
        (profile.data().visibility !== "public" && !follow.exists) ||
        viewerBlock.exists || ownerBlock.exists) {
      throw new CreatorMediaError("media_not_found", "Video not found.");
    }
  }
  const file = bucket.file(media.objectPath);
  const [exists] = await file.exists();
  if (!exists) throw new CreatorMediaError("media_unavailable", "This video is temporarily unavailable.");
  const [url] = await file.getSignedUrl({ action: "read", expires: now + 10 * 60 * 1000 });
  return { mediaId, url, expiresAt: new Date(now + 10 * 60 * 1000).toISOString() };
}

async function markCreatorMediaUploaded({ db, bucket, uid, mediaId }) {
  if (!MEDIA_ID.test(String(mediaId || ""))) throw new CreatorMediaError("invalid_media_id", "Invalid media ID.");
  const ref = db.collection("creatorMedia").doc(mediaId);
  const initial = await ref.get();
  if (!initial.exists || initial.data().ownerUid !== uid) {
    throw new CreatorMediaError("media_not_found", "Upload not found.");
  }
  const media = initial.data();
  const file = bucket.file(media.objectPath);
  const [exists] = await file.exists();
  if (!exists) throw new CreatorMediaError("upload_not_found", "The uploaded video file was not found.");
  const [metadata] = await file.getMetadata();
  const size = Number(metadata.size);
  const contentType = String(metadata.contentType || "").toLowerCase();
  const custom = metadata.metadata || {};
  if (custom.ownerUid !== uid || custom.mediaId !== mediaId ||
      size !== media.sizeBytes || size < 1 || size > MAX_VIDEO_BYTES ||
      contentType !== media.contentType) {
    throw new CreatorMediaError("upload_verification_failed", "Uploaded file metadata does not match the declared upload.");
  }
  return db.runTransaction(async tx => {
    const current = await tx.get(ref);
    if (!current.exists || current.data().ownerUid !== uid ||
        current.data().objectPath !== media.objectPath ||
        current.data().sizeBytes !== size || current.data().contentType !== contentType) {
      throw new CreatorMediaError("media_not_found", "Upload record changed. Start the upload again.");
    }
    if (current.data().uploadState === "uploaded") {
      return {
        mediaId, title: current.data().title, description: current.data().description,
        fileName: current.data().fileName, contentType: current.data().contentType,
        sizeBytes: current.data().sizeBytes, uploadState: "uploaded",
        processingState: current.data().processingState, rightsState: current.data().rightsState,
        safetyState: current.data().safetyState, moderationState: current.data().moderationState,
        publicationState: current.data().publicationState
      };
    }
    tx.update(ref, {
      uploadState: "uploaded",
      processingState: "queued",
      objectGeneration: String(metadata.generation || ""),
      updatedAt: FieldValue.serverTimestamp()
    });
    return {
      mediaId, title: media.title, description: media.description,
      fileName: media.fileName, contentType: media.contentType, sizeBytes: media.sizeBytes,
      uploadState: "uploaded", processingState: "queued", rightsState: media.rightsState,
      safetyState: media.safetyState, moderationState: media.moderationState,
      publicationState: "pending"
    };
  });
}

module.exports = {
  CreatorMediaError,
  validateCreatorMediaInput,
  detectCreatorVideoContainer,
  inspectCreatorVideoHeader,
  isCreatorMediaPublishable,
  publicationStateFor,
  tryPublishCreatorMedia,
  createCreatorMedia,
  listMyCreatorMedia,
  listDiscoverableCreatorMedia,
  listProfileCreatorMedia,
  listCreatorMediaModerationQueue,
  listCreatorMediaGateReviewQueue,
  reviewCreatorMediaSafety,
  reviewCreatorMediaRights,
  moderateCreatorMedia,
  getCreatorMediaPlaybackUrl,
  markCreatorMediaUploaded,
  MAX_VIDEO_BYTES
};
