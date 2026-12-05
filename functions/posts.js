const { FieldValue, FieldPath } = require("firebase-admin/firestore");
const { createHash, randomUUID } = require("node:crypto");
const { IdentityError, normalizeUsername } = require("./identity");
const { requirePermission, requirePermissionInTransaction, AuthorizationError } = require("./authorization");

const MAX_TEXT_LENGTH = 2000;
const MAX_AUDIO_BYTES = 25 * 1024 * 1024;
const POST_TYPES = new Set(["text", "voice", "audio"]);
const AUDIO_TYPES = new Set([
  "audio/aac", "audio/flac", "audio/mp4", "audio/x-m4a", "audio/mpeg",
  "audio/ogg", "audio/opus", "audio/wav", "audio/x-wav"
]);
const POST_ID_PATTERN = /^[A-Za-z0-9_-]{16,80}$/;
function postLikeId(postId, uid) {
  return createHash("sha256").update(postId + "\0" + uid).digest("hex");
}

function postReportId(uid, postId) {
  return createHash("sha256").update(uid + "\0" + postId).digest("hex");
}

function hasAudioSignature(contentType, header) {
  if (!Buffer.isBuffer(header) || header.length < 4) return false;
  const ascii = header.toString("ascii");
  switch (contentType) {
    case "audio/aac":
      return header[0] === 0xff && (header[1] & 0xf6) === 0xf0;
    case "audio/flac":
      return ascii.startsWith("fLaC");
    case "audio/mp4":
    case "audio/x-m4a":
      return ascii.slice(4, 8) === "ftyp";
    case "audio/mpeg":
      return ascii.startsWith("ID3") ||
        (header[0] === 0xff && (header[1] & 0xe0) === 0xe0);
    case "audio/ogg":
    case "audio/opus":
      return ascii.startsWith("OggS");
    case "audio/wav":
    case "audio/x-wav":
      return ascii.startsWith("RIFF") && ascii.slice(8, 12) === "WAVE";
    default:
      return false;
  }
}

function readIsoBox(buffer, offset, end) {
  if (!Buffer.isBuffer(buffer) || offset + 8 > end || end > buffer.length) return null;
  const shortSize = buffer.readUInt32BE(offset);
  const type = buffer.toString("ascii", offset + 4, offset + 8);
  let headerSize = 8;
  let size;
  if (shortSize === 1) {
    if (offset + 16 > end) return null;
    const extended = buffer.readBigUInt64BE(offset + 8);
    if (extended > BigInt(Number.MAX_SAFE_INTEGER)) return null;
    size = Number(extended);
    headerSize = 16;
  } else {
    size = shortSize === 0 ? end - offset : shortSize;
  }
  if (size < headerSize || offset + size > end) return null;
  return { type, start: offset + headerSize, end: offset + size, size };
}

function isAudioOnlyMp4Moov(moov) {
  const root = readIsoBox(moov, 0, moov.length);
  if (!root || root.type !== "moov" || root.end !== moov.length) return false;
  let audioTrackCount = 0;
  for (let offset = root.start; offset < root.end;) {
    const child = readIsoBox(moov, offset, root.end);
    if (!child) return false;
    if (child.type === "trak") {
      let media = null;
      for (let nested = child.start; nested < child.end;) {
        const part = readIsoBox(moov, nested, child.end);
        if (!part) return false;
        if (part.type === "mdia") {
          if (media !== null) return false;
          media = part;
        }
        nested = part.end;
      }
      if (!media) return false;
      let handler = null;
      for (let nested = media.start; nested < media.end;) {
        const part = readIsoBox(moov, nested, media.end);
        if (!part) return false;
        if (part.type === "hdlr") {
          if (part.start + 12 > part.end || handler !== null) return false;
          handler = moov.toString("ascii", part.start + 8, part.start + 12);
        }
        nested = part.end;
      }
      // Reject every non-audio track, including video, timed images and
      // unsupported auxiliary tracks. This is stricter than MIME checking.
      if (handler !== "soun") return false;
      audioTrackCount += 1;
    }
    offset = child.end;
  }
  return audioTrackCount > 0;
}

async function hasAudioOnlyMp4Tracks(file, objectSize) {
  let offset = 0;
  for (let boxes = 0; boxes < 64 && offset + 8 <= objectSize; boxes += 1) {
    const [header] = await file.download({ start: offset, end: Math.min(objectSize - 1, offset + 15) });
    if (!Buffer.isBuffer(header) || header.length < 8) return false;
    const shortSize = header.readUInt32BE(0);
    const type = header.toString("ascii", 4, 8);
    let boxSize;
    let headerSize = 8;
    if (shortSize === 1) {
      if (header.length < 16) return false;
      const extended = header.readBigUInt64BE(8);
      if (extended > BigInt(Number.MAX_SAFE_INTEGER)) return false;
      boxSize = Number(extended);
      headerSize = 16;
    } else {
      boxSize = shortSize === 0 ? objectSize - offset : shortSize;
    }
    if (boxSize < headerSize || offset + boxSize > objectSize) return false;
    if (type === "moov") {
      if (boxSize > 4 * 1024 * 1024) return false;
      const [moov] = await file.download({ start: offset, end: offset + boxSize - 1 });
      return isAudioOnlyMp4Moov(moov);
    }
    offset += boxSize;
  }
  return false;
}

function isSingleStreamOggOpus(buffer) {
  if (!Buffer.isBuffer(buffer) || buffer.length < 32) return false;
  let offset = 0;
  let serial = null;
  let expectedSequence = 0;
  let firstPacket = Buffer.alloc(0);
  let firstPacketComplete = false;
  let sawBos = false;
  let sawEos = false;
  let pages = 0;

  while (offset < buffer.length) {
    if (offset + 27 > buffer.length || buffer.toString("ascii", offset, offset + 4) !== "OggS" ||
        buffer[offset + 4] !== 0) return false;
    const headerType = buffer[offset + 5];
    if ((headerType & ~0x07) !== 0) return false;
    const pageSerial = buffer.readUInt32LE(offset + 14);
    const sequence = buffer.readUInt32LE(offset + 18);
    const segmentCount = buffer[offset + 26];
    const tableStart = offset + 27;
    const payloadStart = tableStart + segmentCount;
    if (payloadStart > buffer.length) return false;
    let payloadLength = 0;
    for (let i = 0; i < segmentCount; i += 1) payloadLength += buffer[tableStart + i];
    const pageEnd = payloadStart + payloadLength;
    if (pageEnd > buffer.length) return false;

    const bos = (headerType & 0x02) !== 0;
    const eos = (headerType & 0x04) !== 0;
    if (serial === null) {
      if (!bos || sequence !== 0) return false;
      serial = pageSerial;
      sawBos = true;
    } else if (pageSerial !== serial || bos) {
      // Reject multiplexed and chained streams; posts carry one Opus stream.
      return false;
    }
    if (sequence !== expectedSequence || sawEos) return false;
    expectedSequence += 1;

    let payloadOffset = payloadStart;
    for (let i = 0; i < segmentCount; i += 1) {
      const length = buffer[tableStart + i];
      if (!firstPacketComplete) {
        firstPacket = Buffer.concat([firstPacket, buffer.subarray(payloadOffset, payloadOffset + length)]);
        if (length < 255) {
          firstPacketComplete = true;
          if (firstPacket.length < 19 || firstPacket.toString("ascii", 0, 8) !== "OpusHead" ||
              firstPacket[8] !== 1) return false;
        }
      }
      payloadOffset += length;
    }
    if (eos) sawEos = true;
    offset = pageEnd;
    pages += 1;
    if (pages > 100_000) return false;
  }
  return sawBos && firstPacketComplete && sawEos && offset === buffer.length;
}

async function hasAudioOnlyOggOpus(file, objectSize) {
  if (!Number.isSafeInteger(objectSize) || objectSize < 32 || objectSize > MAX_AUDIO_BYTES) return false;
  const [content] = await file.download();
  return content.length === objectSize && isSingleStreamOggOpus(content);
}

const fail = (code, message) => new IdentityError(code, message);

function activeDeletion(data) {
  return data && (data.status !== "retryable" || data.recoveryFailed === true);
}

async function assertActorActive(tx, db, uid) {
  const deletion = await tx.get(db.collection("accountDeletionJobs").doc(uid));
  if (deletion.exists && activeDeletion(deletion.data())) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
}

async function resolveProfile(db, username, viewerUid) {
  const normalized = normalizeUsername(username);
  const reservation = await db.collection("usernameReservations").doc(normalized).get();
  if (!reservation.exists || typeof reservation.data().uid !== "string") {
    throw fail("profile_not_found", "Profile not found.");
  }
  const uid = reservation.data().uid;
  const profile = await db.collection("publicProfiles").doc(uid).get();
  if (!profile.exists || profile.data().username !== normalized ||
      (uid !== viewerUid && profile.data().discoverable !== true)) {
    throw fail("profile_not_found", "Profile not found.");
  }
  const deletion = await db.collection("accountDeletionJobs").doc(uid).get();
  if (deletion.exists && activeDeletion(deletion.data())) {
    throw fail("profile_not_found", "Profile not found.");
  }
  return { uid, profile: profile.data() };
}

function iso(value) {
  return value && typeof value.toDate === "function" ? value.toDate().toISOString() : null;
}

async function createPost({ db, bucket, uid, type, text = "", title = "", artist = "", rightsConfirmed = false, postId, mediaPath }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (!["text", "voice", "audio"].includes(type)) {
    throw fail("invalid_post_type", "Posts support text, Mobster voice recordings, or uploaded audio only.");
  }
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("invalid_post_id", "A valid post ID is required.");
  }
  if (typeof text !== "string" || text.length > MAX_TEXT_LENGTH ||
      (type === "text" && !text.trim()) ||
      (type !== "text" && text.trim().length > 500)) {
    throw fail("invalid_post_text", "Post text must be within the allowed length.");
  }

  if (type === "audio" && rightsConfirmed !== true) {
    throw fail("invalid_audio_rights_declaration", "Confirm that you own this audio or have permission to share it on Mobster.");
  }
  if (type !== "audio" && rightsConfirmed !== false) {
    throw fail("invalid_audio_rights_declaration", "The audio rights declaration is only valid for uploaded audio posts.");
  }
  if (typeof title !== "string" || title.trim().length > 120 ||
      typeof artist !== "string" || artist.trim().length > 80) {
    throw fail("invalid_post_metadata", "Audio title must be 120 characters or fewer and artist must be 80 characters or fewer.");
  }
  if (type === "text" && (title.trim() || artist.trim())) {
    throw fail("invalid_post_metadata", "Text posts cannot include audio title or artist metadata.");
  }

  let mediaMetadata = null;
  if (type === "text") {
    if (mediaPath !== undefined && mediaPath !== null && mediaPath !== "") {
      throw fail("invalid_post_media", "Text posts cannot include media attachments.");
    }
  } else {
    const expectedPath = `userPosts/${uid}/${postId}/media`;
    if (mediaPath !== expectedPath || !bucket) {
      throw fail("invalid_post_media", "Audio must be uploaded to the post's own Mobster audio path.");
    }
    try {
      const file = bucket.file(expectedPath);
      const [metadata] = await file.getMetadata();
      const size = Number(metadata.size);
      const contentType = String(metadata.contentType || "").toLowerCase().split(";")[0].trim();
      const custom = metadata.metadata || {};
      if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_AUDIO_BYTES ||
          !AUDIO_TYPES.has(contentType) || custom.ownerUid !== uid || custom.postId !== postId) {
        throw fail("invalid_post_media", "The uploaded file is not an allowed Mobster audio attachment.");
      }
      const [header] = await file.download({ start: 0, end: 15 });
      if (!hasAudioSignature(contentType, header)) {
        throw fail("invalid_post_media", "The uploaded file content does not match a supported audio format.");
      }
      if ((contentType === "audio/mp4" || contentType === "audio/x-m4a") && !(await hasAudioOnlyMp4Tracks(file, size))) {
        throw fail("invalid_post_media", "MP4 attachments must contain audio tracks only; video tracks are not allowed.");
      }
      if ((contentType === "audio/opus" || contentType === "audio/ogg") && !(await hasAudioOnlyOggOpus(file, size))) {
        throw fail("invalid_post_media", "Only audio-only Ogg Opus attachments are supported.");
      }
      mediaMetadata = { size, contentType };
    } catch (error) {
      if (error instanceof IdentityError) throw error;
      throw fail("invalid_post_media", "The audio upload could not be verified. Upload it again.");
    }
  }

  const postRef = db.collection("posts").doc(postId);
  await db.runTransaction(async tx => {
    await assertActorActive(tx, db, uid);
    const profileRef = db.collection("publicProfiles").doc(uid);
    const [profile, existing] = await Promise.all([tx.get(profileRef), tx.get(postRef)]);
    if (!profile.exists) {
      throw fail("profile_not_found", "Set up a discoverable profile before posting.");
    }
    if (existing.exists) throw fail("post_already_exists", "This post has already been published.");
    tx.create(postRef, {
      authorUid: uid,
      type,
      text: text.trim(),
      title: title.trim(),
      artist: artist.trim(),
      rightsConfirmed: type === "audio",
      rightsConfirmedAt: type === "audio" ? FieldValue.serverTimestamp() : null,
      mediaPath: mediaMetadata ? mediaPath : null,
      mediaSize: mediaMetadata ? mediaMetadata.size : null,
      mediaContentType: mediaMetadata ? mediaMetadata.contentType : null,
      status: "published",
      likeCount: 0,
      commentCount: 0,
      createdAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp()
    });
  });
  return { postId, type, text: text.trim(), title: title.trim(), artist: artist.trim(), rightsConfirmed: type === "audio", mediaPath: mediaMetadata ? mediaPath : null, mediaContentType: mediaMetadata ? mediaMetadata.contentType : null, mediaSize: mediaMetadata ? mediaMetadata.size : null, status: "published" };
}

async function safeCount(query) {
  try {
    if (!query || typeof query.count !== "function") return 0;
    const snapshot = await query.count().get();
    const count = snapshot.data()?.count;
    return Number.isSafeInteger(count) && count >= 0 ? count : 0;
  } catch {
    return 0;
  }
}

async function listPosts({ db, uid, requestedUsername, cursor = null, limit = 20, type = null }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (type !== null && type !== undefined && !POST_TYPES.has(type)) throw fail("invalid_post_filter", "Choose text, voice or audio posts.");
  const target = await resolveProfile(db, requestedUsername, uid);
  const own = target.uid === uid;
  const [blockedByViewer, blockedViewer, follow, deletion] = await Promise.all([
    db.collection("blockEdges").doc(uid + "__" + target.uid).get(),
    db.collection("blockEdges").doc(target.uid + "__" + uid).get(),
    db.collection("followEdges").doc(uid + "__" + target.uid).get(),
    db.collection("accountDeletionJobs").doc(uid).get()
  ]);
  if (deletion.exists && activeDeletion(deletion.data())) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  if (blockedByViewer.exists || blockedViewer.exists) {
    throw fail("profile_not_found", "Profile not found.");
  }
  if (!own && target.profile.visibility !== "public" && !follow.exists) {
    throw fail("profile_not_found", "Profile not found.");
  }

  const [postCount, followerCount, followingCount] = await Promise.all([
    safeCount(db.collection("posts").where("authorUid", "==", target.uid)
      .where("status", "==", "published")),
    safeCount(db.collection("followEdges").where("followedUid", "==", target.uid)),
    safeCount(db.collection("followEdges").where("followerUid", "==", target.uid))
  ]);

  const pageSize = Math.max(1, Math.min(Number.isInteger(limit) ? limit : 20, 30));
  let query = db.collection("posts").where("authorUid", "==", target.uid)
    .where("status", "==", "published");
  if (type) query = query.where("type", "==", type);
  query = query.orderBy("createdAt", "desc").limit(pageSize + 1);
  if (cursor) {
    if (typeof cursor !== "string" || cursor.length > 120) {
      throw fail("invalid_cursor", "The post page cursor is invalid.");
    }
    const cursorDoc = await db.collection("posts").doc(cursor).get();
    if (!cursorDoc.exists || cursorDoc.data().authorUid !== target.uid ||
        (type && cursorDoc.data().type !== type)) {
      throw fail("invalid_cursor", "The post page cursor is invalid.");
    }
    query = query.startAfter(cursorDoc);
  }
  const snapshot = await query.get();
  const hasMore = snapshot.docs.length > pageSize;
  const docs = snapshot.docs.slice(0, pageSize);
  const likeSnapshots = docs.length ? await db.getAll(...docs.map(doc =>
    db.collection("postLikes").doc(postLikeId(doc.id, uid)))) : [];
  return {
    profile: {
      username: target.profile.username,
      displayName: target.profile.displayName || "",
      photoPath: target.profile.photoPath || "",
      postCount,
      followerCount,
      followingCount
    },
    posts: docs.map((doc, index) => {
      const row = doc.data();
      return {
        postId: doc.id,
        likeCount: Number.isSafeInteger(row.likeCount) ? Math.max(0, row.likeCount) : 0,
        commentCount: Number.isSafeInteger(row.commentCount) ? Math.max(0, row.commentCount) : 0,
        likedByViewer: likeSnapshots[index]?.exists === true,
        type: row.type,
        text: row.text || "",
        title: row.title || "",
        artist: row.artist || "",
        mediaPath: row.mediaPath || null,
        mediaContentType: row.mediaContentType || null,
        mediaSize: row.mediaSize || null,
        createdAt: iso(row.createdAt)
      };
    }),
    nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null
  };
}


async function getMyPost({ db, uid, postId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  const [deletion, snapshot] = await Promise.all([
    db.collection("accountDeletionJobs").doc(uid).get(),
    db.collection("posts").doc(postId).get()
  ]);
  if (deletion.exists && activeDeletion(deletion.data())) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  if (!snapshot.exists || snapshot.data().authorUid !== uid ||
      snapshot.data().status !== "published") {
    throw fail("post_not_found", "Post not found.");
  }
  const row = snapshot.data();
  return {
    postId,
    type: row.type,
    text: row.text || "",
    title: row.title || "",
    artist: row.artist || "",
    mediaPath: row.mediaPath || null,
    mediaContentType: row.mediaContentType || null,
    mediaSize: row.mediaSize || null,
    status: row.status
  };
}

function encodeFeedCursor(createdAt, postId) {
  const seconds = createdAt && createdAt.seconds;
  const nanoseconds = createdAt && createdAt.nanoseconds;
  if (!Number.isSafeInteger(seconds) || seconds < 0 ||
      !Number.isInteger(nanoseconds) || nanoseconds < 0 || nanoseconds >= 1_000_000_000 ||
      typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("invalid_cursor", "The post page cursor is invalid.");
  }
  return Buffer.from(JSON.stringify({ s: seconds, n: nanoseconds, id: postId }), "utf8").toString("base64url");
}

function decodeFeedCursor(cursor) {
  if (typeof cursor !== "string" || cursor.length > 512 ||
      !/^[A-Za-z0-9_-]+$/.test(cursor)) {
    throw fail("invalid_cursor", "The post page cursor is invalid.");
  }
  try {
    const parsed = JSON.parse(Buffer.from(cursor, "base64url").toString("utf8"));
    if (!Number.isSafeInteger(parsed.s) || parsed.s < 0 ||
        !Number.isInteger(parsed.n) || parsed.n < 0 || parsed.n >= 1_000_000_000 ||
        typeof parsed.id !== "string" || !POST_ID_PATTERN.test(parsed.id)) {
      throw new Error("invalid cursor payload");
    }
    return parsed;
  } catch (_) {
    throw fail("invalid_cursor", "The post page cursor is invalid.");
  }
}

/** A bounded, privacy-aware feed of posts from accounts the caller currently follows. */
async function listFollowingPosts({ db, uid, cursor = null, limit = 20, type = null }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (type !== null && type !== undefined && !POST_TYPES.has(type)) throw fail("invalid_post_filter", "Choose text, voice or audio posts.");
  const pageSize = Math.max(1, Math.min(Number.isInteger(limit) ? limit : 20, 30));
  const [viewerDeletion, follows] = await Promise.all([
    db.collection("accountDeletionJobs").doc(uid).get(),
    db.collection("followEdges").where("followerUid", "==", uid).limit(200).get()
  ]);
  if (viewerDeletion.exists && activeDeletion(viewerDeletion.data())) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }

  const followedUids = [...new Set(follows.docs.map(edge => edge.data().followedUid)
    .filter(target => typeof target === "string" && target !== uid))];
  if (!followedUids.length) return { posts: [], nextCursor: null };

  // Read both block directions by deterministic edge ID. A large block list
  // must never be truncated by a query limit and accidentally expose a post.
  const blockSnapshots = await db.getAll(...followedUids.flatMap(target => [
    db.collection("blockEdges").doc(uid + "__" + target),
    db.collection("blockEdges").doc(target + "__" + uid)
  ]));
  const allowedUids = followedUids.filter((_, index) =>
    !blockSnapshots[index * 2]?.exists && !blockSnapshots[index * 2 + 1]?.exists);
  if (!allowedUids.length) return { posts: [], nextCursor: null };

  const profiles = await db.getAll(...allowedUids.map(target =>
    db.collection("publicProfiles").doc(target)));
  const eligible = [];
  profiles.forEach((snapshot, index) => {
    if (!snapshot.exists) return;
    const profile = snapshot.data();
    if (profile.discoverable === true && typeof profile.username === "string" && profile.username) {
      eligible.push({
        uid: allowedUids[index],
        username: profile.username,
        displayName: profile.displayName || "",
        photoPath: profile.photoPath || ""
      });
    }
  });
  if (!eligible.length) return { posts: [], nextCursor: null };

  const authorUids = eligible.map(profile => profile.uid);
  const authorByUid = new Map(eligible.map(profile => [profile.uid, profile]));
  const authorDeletion = await db.getAll(...authorUids.map(target =>
    db.collection("accountDeletionJobs").doc(target)));
  const deleting = new Set();
  authorDeletion.forEach((snapshot, index) => {
    if (snapshot.exists && activeDeletion(snapshot.data())) deleting.add(authorUids[index]);
  });
  const activeAuthors = authorUids.filter(authorUid => !deleting.has(authorUid));
  if (!activeAuthors.length) return { posts: [], nextCursor: null };

  let after = null;
  if (cursor) {
    const decoded = decodeFeedCursor(cursor);
    const cursorSnapshot = await db.collection("posts").doc(decoded.id).get();
    if (!cursorSnapshot.exists || cursorSnapshot.data().status !== "published" ||
        (type && cursorSnapshot.data().type !== type) || !activeAuthors.includes(cursorSnapshot.data().authorUid)) {
      throw fail("invalid_cursor", "The post page cursor is invalid.");
    }
    const createdAt = cursorSnapshot.data().createdAt;
    if (!createdAt || createdAt.seconds !== decoded.s ||
        createdAt.nanoseconds !== decoded.n) {
      throw fail("invalid_cursor", "The post page cursor is invalid.");
    }
    after = { createdAt, id: decoded.id };
  }

  const batches = [];
  for (let index = 0; index < activeAuthors.length; index += 30) {
    batches.push(activeAuthors.slice(index, index + 30));
  }
  const snapshots = await Promise.all(batches.map(async authors => {
    let query = db.collection("posts")
      .where("authorUid", "in", authors)
      .where("status", "==", "published");
    if (type) query = query.where("type", "==", type);
    query = query.orderBy("createdAt", "desc")
      .orderBy(FieldPath.documentId(), "desc")
      .limit(pageSize + 1);
    if (after) query = query.startAfter(after.createdAt, after.id);
    return query.get();
  }));

  const rows = snapshots.flatMap(snapshot => snapshot.docs.map(doc => {
    const row = doc.data();
    return { id: doc.id, row, createdAt: row.createdAt };
  })).filter(item => item.createdAt && typeof item.createdAt.toMillis === "function");
  rows.sort((a, b) =>
    b.createdAt.seconds - a.createdAt.seconds ||
    b.createdAt.nanoseconds - a.createdAt.nanoseconds ||
    (a.id < b.id ? 1 : a.id > b.id ? -1 : 0));
  const page = rows.slice(0, pageSize);
  const likeSnapshots = page.length ? await db.getAll(...page.map(item =>
    db.collection("postLikes").doc(postLikeId(item.id, uid)))) : [];
  return {
    posts: page.map(({ id, row, createdAt }, index) => {
      const author = authorByUid.get(row.authorUid);
      return {
        postId: id,
        likeCount: Number.isSafeInteger(row.likeCount) ? Math.max(0, row.likeCount) : 0,
        commentCount: Number.isSafeInteger(row.commentCount) ? Math.max(0, row.commentCount) : 0,
        likedByViewer: likeSnapshots[index]?.exists === true,
        type: row.type,
        text: row.text || "",
        title: row.title || "",
        artist: row.artist || "",
        mediaPath: row.mediaPath || null,
        mediaContentType: row.mediaContentType || null,
        mediaSize: row.mediaSize || null,
        createdAt: iso(createdAt),
        author: {
          username: author.username,
          displayName: author.displayName,
          photoPath: author.photoPath
        }
      };
    }),
    nextCursor: rows.length > pageSize && page.length
      ? encodeFeedCursor(page[page.length - 1].createdAt, page[page.length - 1].id)
      : null
  };
}



async function readPostAccess({ db, uid, postId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  const [viewerDeletion, postSnapshot] = await Promise.all([
    db.collection("accountDeletionJobs").doc(uid).get(),
    db.collection("posts").doc(postId).get()
  ]);
  if (viewerDeletion.exists && activeDeletion(viewerDeletion.data())) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  if (!postSnapshot.exists || postSnapshot.data().status !== "published") {
    throw fail("post_not_found", "Post not found.");
  }
  const post = postSnapshot.data();
  const authorUid = post.authorUid;
  if (typeof authorUid !== "string" || !authorUid) throw fail("post_not_found", "Post not found.");
  const [authorDeletion, profile, viewerBlock, authorBlock, follow] = await Promise.all([
    db.collection("accountDeletionJobs").doc(authorUid).get(),
    db.collection("publicProfiles").doc(authorUid).get(),
    db.collection("blockEdges").doc(uid + "__" + authorUid).get(),
    db.collection("blockEdges").doc(authorUid + "__" + uid).get(),
    db.collection("followEdges").doc(uid + "__" + authorUid).get()
  ]);
  const owner = uid === authorUid;
  if ((authorDeletion.exists && activeDeletion(authorDeletion.data())) || !profile.exists) {
    throw fail("post_not_found", "Post not found.");
  }
  const author = profile.data();
  if (!owner && (viewerBlock.exists || authorBlock.exists || author.discoverable !== true ||
      (author.visibility !== "public" && !follow.exists))) {
    throw fail("post_not_found", "Post not found.");
  }
  return { post, author, owner };
}

async function createPostComment({ db, uid, postId, text, commentId: requestedCommentId = null }) {
  if (typeof text !== "string" || !text.trim() || text.trim().length > 1000) {
    throw fail("invalid_comment", "Comments must contain 1–1000 characters.");
  }
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  const commentId = requestedCommentId === null ? randomUUID() : requestedCommentId;
  if (typeof commentId !== "string" || !POST_ID_PATTERN.test(commentId)) {
    throw fail("invalid_comment_id", "A valid comment ID is required.");
  }
  const postRef = db.collection("posts").doc(postId);
  const commentRef = db.collection("postComments").doc(commentId);
  const notificationRef = db.collection("notifications").doc();
  let alreadyExisted = false;
  await db.runTransaction(async tx => {
    const [viewerDeletion, postSnapshot, existingComment] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(uid)),
      tx.get(postRef),
      tx.get(commentRef)
    ]);
    if (viewerDeletion.exists && activeDeletion(viewerDeletion.data())) {
      throw fail("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!postSnapshot.exists || postSnapshot.data().status !== "published") {
      throw fail("post_not_found", "Post not found.");
    }
    const post = postSnapshot.data();
    const authorUid = post.authorUid;
    if (typeof authorUid !== "string" || !authorUid) {
      throw fail("post_not_found", "Post not found.");
    }
    const [authorDeletion, profile, viewerBlock, authorBlock, follow, actorProfile] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(authorUid)),
      tx.get(db.collection("publicProfiles").doc(authorUid)),
      tx.get(db.collection("blockEdges").doc(uid + "__" + authorUid)),
      tx.get(db.collection("blockEdges").doc(authorUid + "__" + uid)),
      tx.get(db.collection("followEdges").doc(uid + "__" + authorUid)),
      tx.get(db.collection("publicProfiles").doc(uid))
    ]);
    const owner = uid === authorUid;
    if ((authorDeletion.exists && activeDeletion(authorDeletion.data())) || !profile.exists ||
        (!owner && (viewerBlock.exists || authorBlock.exists || profile.data().discoverable !== true ||
          (profile.data().visibility !== "public" && !follow.exists)))) {
      throw fail("post_not_found", "Post not found.");
    }
    if (existingComment.exists) {
      const existing = existingComment.data();
      if (existing.postId === postId && existing.authorUid === uid &&
          existing.text === text.trim() && existing.status === "published") {
        alreadyExisted = true;
        return;
      }
      throw fail("comment_already_exists", "This comment ID is already in use.");
    }
    const count = Number.isSafeInteger(post.commentCount) ? Math.max(0, post.commentCount) : 0;
    tx.create(commentRef, {
      postId,
      postAuthorUid: authorUid,
      authorUid: uid,
      text: text.trim(),
      status: "published",
      createdAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp()
    });
    tx.update(postRef, { commentCount: count + 1, updatedAt: FieldValue.serverTimestamp() });
    if (uid !== authorUid) tx.create(notificationRef, {
      recipientUid: authorUid, actorUid: uid, actorUsername: actorProfile.exists ? actorProfile.data().username : null,
      actorDisplayName: actorProfile.exists ? actorProfile.data().displayName : null,
      type: "post_comment", entityId: postId,
      preview: text.trim().slice(0, 120), createdAt: FieldValue.serverTimestamp(), readAt: null
    });
  });
  return { commentId, postId, text: text.trim(), status: "published", alreadyExisted };
}

async function listPostComments({ db, uid, postId, cursor = null, limit = 20 }) {
  await readPostAccess({ db, uid, postId });
  const pageSize = Math.max(1, Math.min(Number.isInteger(limit) ? limit : 20, 30));
  let query = db.collection("postComments")
    .where("postId", "==", postId)
    .where("status", "==", "published")
    .orderBy("createdAt", "asc")
    .orderBy(FieldPath.documentId(), "asc")
    .limit(pageSize + 1);
  if (cursor) {
    const decoded = decodeFeedCursor(cursor);
    const cursorSnapshot = await db.collection("postComments").doc(decoded.id).get();
    if (!cursorSnapshot.exists || cursorSnapshot.data().postId !== postId ||
        cursorSnapshot.data().status !== "published") {
      throw fail("invalid_cursor", "The comment page cursor is invalid.");
    }
    const createdAt = cursorSnapshot.data().createdAt;
    if (!createdAt || createdAt.seconds !== decoded.s || createdAt.nanoseconds !== decoded.n) {
      throw fail("invalid_cursor", "The comment page cursor is invalid.");
    }
    query = query.startAfter(createdAt, decoded.id);
  }
  const snapshot = await query.get();
  const hasMore = snapshot.docs.length > pageSize;
  const docs = snapshot.docs.slice(0, pageSize);
  const authorUids = [...new Set(docs.map(doc => doc.data().authorUid).filter(Boolean))];
  const [profiles, deletions, blocks, follows] = authorUids.length ? await Promise.all([
    db.getAll(...authorUids.map(authorUid => db.collection("publicProfiles").doc(authorUid))),
    db.getAll(...authorUids.map(authorUid => db.collection("accountDeletionJobs").doc(authorUid))),
    db.getAll(...authorUids.flatMap(authorUid => [
      db.collection("blockEdges").doc(uid + "__" + authorUid),
      db.collection("blockEdges").doc(authorUid + "__" + uid)
    ])),
    db.getAll(...authorUids.map(authorUid =>
      db.collection("followEdges").doc(uid + "__" + authorUid)))
  ]) : [[], [], [], []];
  const authors = new Map();
  authorUids.forEach((authorUid, index) => {
    const profile = profiles[index];
    const deletion = deletions[index];
    if ((deletion.exists && activeDeletion(deletion.data())) ||
        blocks[index * 2]?.exists || blocks[index * 2 + 1]?.exists) return;
    const row = profile.exists ? profile.data() : {};
    const isSelf = authorUid === uid;
    const mayRevealProfile = isSelf || (row.discoverable === true &&
      (row.visibility === "public" || follows[index]?.exists === true));
    authors.set(authorUid, mayRevealProfile ? {
      username: row.username || "",
      displayName: row.displayName || row.username || "Mobster"
    } : { username: "", displayName: "Mobster" });
  });
  const comments = docs.flatMap(doc => {
    const row = doc.data();
    const author = authors.get(row.authorUid);
    if (!author) return [];
    return [{
      commentId: doc.id,
      postId,
      text: row.text || "",
      createdAt: iso(row.createdAt),
      authorUsername: author.username,
      authorDisplayName: author.displayName,
      canDelete: row.authorUid === uid || row.postAuthorUid === uid
    }];
  });
  const last = docs[docs.length - 1];
  return {
    comments,
    nextCursor: hasMore && last
      ? encodeFeedCursor(last.data().createdAt, last.id)
      : null
  };
}

async function deletePostComment({ db, uid, postId, commentId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId) ||
      typeof commentId !== "string" || !POST_ID_PATTERN.test(commentId)) {
    throw fail("comment_not_found", "Comment not found.");
  }
  const postRef = db.collection("posts").doc(postId);
  const commentRef = db.collection("postComments").doc(commentId);
  return db.runTransaction(async tx => {
    const [viewerDeletion, postSnapshot, commentSnapshot] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(uid)),
      tx.get(postRef),
      tx.get(commentRef)
    ]);
    if (viewerDeletion.exists && activeDeletion(viewerDeletion.data())) {
      throw fail("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!postSnapshot.exists || !commentSnapshot.exists ||
        commentSnapshot.data().postId !== postId ||
        commentSnapshot.data().status !== "published") {
      throw fail("comment_not_found", "Comment not found.");
    }
    const post = postSnapshot.data();
    const comment = commentSnapshot.data();
    if (comment.authorUid !== uid && post.authorUid !== uid) {
      throw fail("comment_not_found", "Comment not found.");
    }
    tx.delete(commentRef);
    if (post.status === "published") {
      const count = Number.isSafeInteger(post.commentCount) ? Math.max(0, post.commentCount) : 0;
      tx.update(postRef, {
        commentCount: Math.max(0, count - 1),
        updatedAt: FieldValue.serverTimestamp()
      });
    }
    return { deleted: true, commentId };
  });
}

async function setPostLike({ db, uid, postId, liked }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  if (typeof liked !== "boolean") {
    throw fail("invalid_post_like", "Choose whether the post is liked.");
  }
  const postRef = db.collection("posts").doc(postId);
  const likeRef = db.collection("postLikes").doc(postLikeId(postId, uid));
  const notificationRef = db.collection("notifications").doc();
  return db.runTransaction(async tx => {
    const [viewerDeletion, post, existingLike] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(uid)),
      tx.get(postRef),
      tx.get(likeRef)
    ]);
    if (viewerDeletion.exists && activeDeletion(viewerDeletion.data())) {
      throw fail("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!post.exists || post.data().status !== "published") {
      throw fail("post_not_found", "Post not found.");
    }
    const row = post.data();
    const authorUid = row.authorUid;
    if (typeof authorUid !== "string" || !authorUid) {
      throw fail("post_not_found", "Post not found.");
    }
    const [authorDeletion, profile, viewerBlock, authorBlock, follow, actorProfile] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(authorUid)),
      tx.get(db.collection("publicProfiles").doc(authorUid)),
      tx.get(db.collection("blockEdges").doc(uid + "__" + authorUid)),
      tx.get(db.collection("blockEdges").doc(authorUid + "__" + uid)),
      tx.get(db.collection("followEdges").doc(uid + "__" + authorUid)),
      tx.get(db.collection("publicProfiles").doc(uid))
    ]);
    const owner = uid === authorUid;
    if ((authorDeletion.exists && activeDeletion(authorDeletion.data())) || !profile.exists) {
      throw fail("post_not_found", "Post not found.");
    }
    const author = profile.data();
    if (!owner && (viewerBlock.exists || authorBlock.exists || author.discoverable !== true ||
        (author.visibility !== "public" && !follow.exists))) {
      throw fail("post_not_found", "Post not found.");
    }

    const count = Number.isSafeInteger(row.likeCount) ? Math.max(0, row.likeCount) : 0;
    let nextCount = count;
    let nextLiked = existingLike.exists;
    if (liked && !existingLike.exists) {
      tx.create(likeRef, {
        postId,
        authorUid,
        actorUid: uid,
        createdAt: FieldValue.serverTimestamp()
      });
      nextCount = count + 1;
      nextLiked = true;
      if (uid !== authorUid) tx.create(notificationRef, {
        recipientUid: authorUid, actorUid: uid, actorUsername: actorProfile.exists ? actorProfile.data().username : null,
        actorDisplayName: actorProfile.exists ? actorProfile.data().displayName : null,
        type: "post_like", entityId: postId,
        createdAt: FieldValue.serverTimestamp(), readAt: null
      });
    } else if (!liked && existingLike.exists) {
      tx.delete(likeRef);
      nextCount = Math.max(0, count - 1);
      nextLiked = false;
    }
    if (nextCount !== count) {
      tx.update(postRef, { likeCount: nextCount, updatedAt: FieldValue.serverTimestamp() });
    }
    return { postId, liked: nextLiked, likeCount: nextCount };
  });
}

async function deletePost({ db, bucket, uid, postId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("invalid_post_id", "A valid post ID is required.");
  }
  const ref = db.collection("posts").doc(postId);
  let mediaPath = null;
  await db.runTransaction(async tx => {
    await assertActorActive(tx, db, uid);
    const post = await tx.get(ref);
    if (!post.exists || post.data().authorUid !== uid ||
        !["published", "hidden", "deleting"].includes(post.data().status)) {
      throw fail("post_not_found", "Post not found.");
    }
    mediaPath = post.data().mediaPath || null;
    // Hide the post and revoke audio access before cleanup. If any later step
    // fails, the owner can safely retry this same delete request.
    if (post.data().status !== "deleting") {
      tx.update(ref, { status: "deleting", updatedAt: FieldValue.serverTimestamp() });
    }
  });
  let likes = await db.collection("postLikes").where("postId", "==", postId).limit(400).get();
  while (!likes.empty) {
    const batch = db.batch();
    likes.docs.forEach(doc => batch.delete(doc.ref));
    await batch.commit();
    if (likes.size < 400) break;
    likes = await db.collection("postLikes").where("postId", "==", postId).limit(400).get();
  }
  let comments = await db.collection("postComments").where("postId", "==", postId).limit(400).get();
  while (!comments.empty) {
    const batch = db.batch();
    comments.docs.forEach(doc => batch.delete(doc.ref));
    await batch.commit();
    if (comments.size < 400) break;
    comments = await db.collection("postComments").where("postId", "==", postId).limit(400).get();
  }
  if (mediaPath && bucket) {
    await bucket.file(mediaPath).delete({ ignoreNotFound: true });
  }
  await ref.delete();
  return { deleted: true, postId };
}

async function reportPost({ db, uid, postId, reason, details = "" }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  const allowedReasons = new Set(["spam", "harassment", "impersonation", "harmful_content", "copyright", "other"]);
  if (typeof reason !== "string" || !allowedReasons.has(reason)) {
    throw fail("invalid_report_reason", "Choose a valid report reason.");
  }
  if (typeof details !== "string" || details.trim().length > 500) {
    throw fail("invalid_report_details", "Report details must be 500 characters or fewer.");
  }
  return db.runTransaction(async tx => {
    await assertActorActive(tx, db, uid);
    const postRef = db.collection("posts").doc(postId);
    const reportRef = db.collection("postReports").doc(postReportId(uid, postId));
    const [post, existingReport] = await Promise.all([tx.get(postRef), tx.get(reportRef)]);
    if (!post.exists || post.data().status !== "published" || post.data().authorUid === uid) {
      throw fail("post_not_found", "Post not found.");
    }
    const authorUid = post.data().authorUid;
    if (typeof authorUid !== "string" || !authorUid) throw fail("post_not_found", "Post not found.");
    const [authorDeletion, profile, viewerBlock, authorBlock, follow] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(authorUid)),
      tx.get(db.collection("publicProfiles").doc(authorUid)),
      tx.get(db.collection("blockEdges").doc(uid + "__" + authorUid)),
      tx.get(db.collection("blockEdges").doc(authorUid + "__" + uid)),
      tx.get(db.collection("followEdges").doc(uid + "__" + authorUid))
    ]);
    if ((authorDeletion.exists && activeDeletion(authorDeletion.data())) || !profile.exists ||
        viewerBlock.exists || authorBlock.exists || profile.data().discoverable !== true ||
        (profile.data().visibility !== "public" && !follow.exists)) {
      throw fail("post_not_found", "Post not found.");
    }
    if (existingReport.exists) return { status: "already_received" };
    tx.create(reportRef, {
      reporterUid: uid,
      reportedUid: post.data().authorUid,
      postId,
      reason,
      details: details.trim(),
      status: "open",
      createdAt: FieldValue.serverTimestamp()
    });
    return { status: "received" };
  });
}


async function moderatePost({ db, auth, uid, claims = {}, postId, action, note = "" }) {
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw new IdentityError("post_not_found", "Post not found.");
  }
  if (!["hide", "restore"].includes(action)) {
    throw new IdentityError("invalid_moderation_action", "Choose hide or restore.");
  }
  if (typeof note !== "string" || note.trim().length > 500) {
    throw new IdentityError("invalid_moderation_note", "The moderation note must be 500 characters or fewer.");
  }
  const permission = await requirePermission({ db, auth, uid, claims, permission: "content:moderate" });
  const postRef = db.collection("posts").doc(postId);
  const auditRef = db.collection("moderationAudit").doc();
  return db.runTransaction(async tx => {
    await requirePermissionInTransaction({ tx, db, uid, claims, adminVerified: permission.role === "admin", permission: "content:moderate" });
    const [postSnapshot, deletion] = await Promise.all([
      tx.get(postRef),
      tx.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    if (deletion.exists && activeDeletion(deletion.data())) {
      throw new AuthorizationError("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!postSnapshot.exists) throw new IdentityError("post_not_found", "Post not found.");
    const post = postSnapshot.data();
    const expectedStatus = action === "hide" ? "published" : "hidden";
    if (post.status !== expectedStatus) {
      throw new IdentityError("post_state_conflict", "The post is not in a state that supports this action.");
    }
    const nextStatus = action === "hide" ? "hidden" : "published";
    tx.update(postRef, {
      status: nextStatus,
      moderatedBy: uid,
      moderationNote: note.trim(),
      moderatedAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp()
    });
    tx.create(auditRef, {
      actorUid: uid,
      targetUid: post.authorUid || null,
      postId,
      action: action === "hide" ? "post_hidden" : "post_restored",
      note: note.trim(),
      createdAt: FieldValue.serverTimestamp()
    });
    return { postId, status: nextStatus };
  });
}

async function getPostAudioUrl({ db, bucket, uid, postId, now = Date.now }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof postId !== "string" || !POST_ID_PATTERN.test(postId)) {
    throw fail("post_not_found", "Post not found.");
  }
  const postRef = db.collection("posts").doc(postId);
  const postSnapshot = await postRef.get();
  if (!postSnapshot.exists || postSnapshot.data().status !== "published") {
    throw fail("post_not_found", "Post not found.");
  }
  const post = postSnapshot.data();
  const authorUid = post.authorUid;
  const expectedPath = `userPosts/${authorUid}/${postId}/media`;
  if (!authorUid || post.mediaPath !== expectedPath || !bucket) {
    throw fail("post_audio_unavailable", "This post has no playable audio.");
  }
  const [viewerDeletion, authorDeletion, profile, viewerBlock, authorBlock, follow] = await Promise.all([
    db.collection("accountDeletionJobs").doc(uid).get(),
    db.collection("accountDeletionJobs").doc(authorUid).get(),
    db.collection("publicProfiles").doc(authorUid).get(),
    db.collection("blockEdges").doc(uid + "__" + authorUid).get(),
    db.collection("blockEdges").doc(authorUid + "__" + uid).get(),
    db.collection("followEdges").doc(uid + "__" + authorUid).get()
  ]);
  if ((viewerDeletion.exists && activeDeletion(viewerDeletion.data()))) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  if ((authorDeletion.exists && activeDeletion(authorDeletion.data())) || !profile.exists) {
    throw fail("post_not_found", "Post not found.");
  }
  const owner = uid === authorUid;
  const author = profile.data();
  if (!owner && (viewerBlock.exists || authorBlock.exists || author.discoverable !== true ||
      (author.visibility !== "public" && !follow.exists))) {
    throw fail("post_not_found", "Post not found.");
  }
  const file = bucket.file(expectedPath);
  try {
    await file.getMetadata();
    const expiresAt = now() + 60 * 60 * 1000;
    const [url] = await file.getSignedUrl({ action: "read", expires: expiresAt });
    return { url, expiresAt };
  } catch (_) {
    throw fail("post_audio_unavailable", "This post's audio is temporarily unavailable.");
  }
}

module.exports = { createPost, listPosts, getMyPost, listFollowingPosts, POST_TYPES, encodeFeedCursor, decodeFeedCursor, postLikeId, postReportId, createPostComment, listPostComments, deletePostComment, setPostLike, deletePost, reportPost, moderatePost, getPostAudioUrl, MAX_TEXT_LENGTH, MAX_AUDIO_BYTES, AUDIO_TYPES, hasAudioSignature, isAudioOnlyMp4Moov, hasAudioOnlyMp4Tracks, hasAudioOnlyOggOpus, isSingleStreamOggOpus };
