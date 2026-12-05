const { FieldValue } = require("firebase-admin/firestore");

const USERNAME_PATTERN = /^[a-z0-9][a-z0-9_]{1,18}[a-z0-9]$/;
const RESERVED_USERNAMES = new Set([
  "admin", "administrator", "api", "help", "mobster", "moderator",
  "null", "official", "root", "security", "staff", "support", "undefined"
]);
const USERNAME_CHANGE_COOLDOWN_MS = 30 * 24 * 60 * 60 * 1000;

class IdentityError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "IdentityError";
    this.code = code;
  }
}

function normalizeUsername(value) {
  if (typeof value !== "string") {
    throw new IdentityError("invalid_username", "Choose a username containing 3 to 20 letters, numbers, or underscores.");
  }
  const username = value.trim().replace(/^@/, "").toLowerCase();
  if (!USERNAME_PATTERN.test(username)) {
    throw new IdentityError("invalid_username", "Username must be 3–20 characters, use letters, numbers, or underscores, and start and end with a letter or number.");
  }
  if (RESERVED_USERNAMES.has(username)) {
    throw new IdentityError("reserved_username", "That username is reserved.");
  }
  return username;
}

function timestampMillis(value) {
  if (!value) return null;
  if (typeof value.toMillis === "function") return value.toMillis();
  if (value instanceof Date) return value.getTime();
  return null;
}

async function claimUsername({ db, uid, requestedUsername, now = Date.now }) {
  const username = normalizeUsername(requestedUsername);
  if (!uid) throw new IdentityError("unauthenticated", "Sign in is required.");

  const userRef = db.collection("users").doc(uid);
  const publicProfileRef = db.collection("publicProfiles").doc(uid);
  const reservationRef = db.collection("usernameReservations").doc(username);
  const credentialRef = db.collection("usernameLoginCredentials").doc(uid);

  return db.runTransaction(async (transaction) => {
    const [userSnapshot, profileSnapshot, reservationSnapshot, deletionSnapshot, credentialSnapshot] = await Promise.all([
      transaction.get(userRef),
      transaction.get(publicProfileRef),
      transaction.get(reservationRef),
      transaction.get(db.collection("accountDeletionJobs").doc(uid)),
      transaction.get(credentialRef)
    ]);
    const deletionState = deletionSnapshot.exists ? deletionSnapshot.data() : null;
    if (deletionState && (
      deletionState.status !== "retryable" || deletionState.recoveryFailed === true
    )) {
      throw new IdentityError("account_deletion_in_progress", "This account is being deleted.");
    }

    if (!userSnapshot.exists) {
      throw new IdentityError("profile_not_found", "Complete account setup before choosing a username.");
    }

    const previousProfile = profileSnapshot.exists ? profileSnapshot.data() : {};
    const previousUsername = typeof previousProfile.username === "string"
      ? previousProfile.username
      : null;

    if (reservationSnapshot.exists && reservationSnapshot.data().uid !== uid) {
      throw new IdentityError("username_taken", "That username is already taken.");
    }

    const isChanging = Boolean(previousUsername && previousUsername !== username);
    if (isChanging) {
      const lastChange = timestampMillis(previousProfile.lastUsernameChangeAt);
      if (lastChange !== null && now() - lastChange < USERNAME_CHANGE_COOLDOWN_MS) {
        throw new IdentityError("username_change_cooldown", "You can change your username once every 30 days.");
      }
    }

    let previousReservationSnapshot = null;
    let previousReservationRef = null;
    if (isChanging) {
      previousReservationRef = db.collection("usernameReservations").doc(previousUsername);
      previousReservationSnapshot = await transaction.get(previousReservationRef);
    }

    // Keep the server-only username/password lookup in the same transaction
    // as the public username reservation so a rename cannot strand sign-in.
    const credentialUsername = credentialSnapshot.exists &&
      typeof credentialSnapshot.data().username === "string"
      ? credentialSnapshot.data().username : null;
    const credentialUsernameChanging = credentialSnapshot.exists && credentialUsername !== username;
    const nextLoginIndexRef = credentialSnapshot.exists
      ? db.collection("usernameLoginIndex").doc(username) : null;
    const previousLoginIndexRef = credentialUsernameChanging && credentialUsername
      ? db.collection("usernameLoginIndex").doc(credentialUsername) : null;
    let nextLoginIndexSnapshot = null;
    let previousLoginIndexSnapshot = null;
    if (credentialSnapshot.exists) {
      const reads = [transaction.get(nextLoginIndexRef)];
      if (previousLoginIndexRef && previousLoginIndexRef.path !== nextLoginIndexRef.path) {
        reads.push(transaction.get(previousLoginIndexRef));
      }
      const results = await Promise.all(reads);
      nextLoginIndexSnapshot = results[0];
      previousLoginIndexSnapshot = previousLoginIndexRef && previousLoginIndexRef.path !== nextLoginIndexRef.path
        ? results[1] : null;
    }

    const serverNow = FieldValue.serverTimestamp();
    // Never copy private account fields into the public profile implicitly.
    // A future profile-edit API must require an explicit user choice.
    const displayName = typeof previousProfile.displayName === "string"
      ? previousProfile.displayName.slice(0, 40)
      : "";

    if (!reservationSnapshot.exists) {
      transaction.create(reservationRef, { uid, createdAt: serverNow });
    }
    if (isChanging && previousReservationSnapshot && previousReservationSnapshot.exists &&
        previousReservationSnapshot.data().uid === uid) {
      transaction.delete(previousReservationRef);
    }

    const publicProfile = {
      username,
      usernameNormalized: username,
      displayName,
      bio: typeof previousProfile.bio === "string" ? previousProfile.bio.slice(0, 160) : "",
      visibility: previousProfile.visibility === "public" ? "public" : "private",
      discoverable: previousProfile.discoverable === true,
      photoPath: typeof previousProfile.photoPath === "string" ? previousProfile.photoPath : "",
      createdAt: previousProfile.createdAt || serverNow,
      updatedAt: serverNow
    };
    // The initial claim starts the same 30-day cooldown as a later change.
    publicProfile.lastUsernameChangeAt = isChanging
      ? serverNow
      : (previousProfile.lastUsernameChangeAt || serverNow);

    transaction.set(publicProfileRef, publicProfile);
    if (credentialSnapshot.exists) {
      if (nextLoginIndexSnapshot && nextLoginIndexSnapshot.exists &&
          nextLoginIndexSnapshot.data().uid !== uid) {
        throw new IdentityError("username_taken", "That username is not available for password sign-in.");
      }
      if (previousLoginIndexRef && previousLoginIndexRef.path !== nextLoginIndexRef.path &&
          previousLoginIndexSnapshot && previousLoginIndexSnapshot.exists &&
          previousLoginIndexSnapshot.data().uid === uid) {
        transaction.delete(previousLoginIndexRef);
      }
      transaction.set(nextLoginIndexRef, { uid, updatedAt: serverNow });
      transaction.set(credentialRef, { username, updatedAt: serverNow }, { merge: true });
    }
    return {
      username,
      visibility: publicProfile.visibility,
      discoverable: publicProfile.discoverable
    };
  });
}

function validateProfilePatch(patch) {
  if (!patch || typeof patch !== "object" || Array.isArray(patch)) {
    throw new IdentityError("invalid_profile", "Provide profile fields to update.");
  }
  const allowed = new Set(["displayName", "bio", "visibility", "discoverable"]);
  if (Object.keys(patch).length === 0 || Object.keys(patch).some((key) => !allowed.has(key))) {
    throw new IdentityError("invalid_profile", "Only displayName, bio, visibility, and discoverable may be changed.");
  }
  const normalized = {};
  if (Object.prototype.hasOwnProperty.call(patch, "displayName")) {
    if (typeof patch.displayName !== "string" || patch.displayName.trim().length > 40) {
      throw new IdentityError("invalid_display_name", "Display name must be 40 characters or fewer.");
    }
    normalized.displayName = patch.displayName.trim();
  }
  if (Object.prototype.hasOwnProperty.call(patch, "bio")) {
    if (typeof patch.bio !== "string" || patch.bio.trim().length > 160) {
      throw new IdentityError("invalid_bio", "Bio must be 160 characters or fewer.");
    }
    normalized.bio = patch.bio.trim();
  }
  if (Object.prototype.hasOwnProperty.call(patch, "visibility")) {
    if (patch.visibility !== "private" && patch.visibility !== "public") {
      throw new IdentityError("invalid_visibility", "Visibility must be private or public.");
    }
    normalized.visibility = patch.visibility;
  }
  if (Object.prototype.hasOwnProperty.call(patch, "discoverable")) {
    if (typeof patch.discoverable !== "boolean") {
      throw new IdentityError("invalid_discoverability", "Discoverable must be a boolean.");
    }
    normalized.discoverable = patch.discoverable;
  }
  return normalized;
}

async function getCurrentPublicProfile({ db, uid }) {
  if (!uid) throw new IdentityError("unauthenticated", "Sign in is required.");
  const snapshot = await db.collection("publicProfiles").doc(uid).get();
  if (!snapshot.exists) throw new IdentityError("profile_not_found", "Claim a username before editing your public profile.");
  const profile = snapshot.data();
  return {
    username: profile.username,
    displayName: typeof profile.displayName === "string" ? profile.displayName : "",
    bio: typeof profile.bio === "string" ? profile.bio : "",
    visibility: profile.visibility === "public" ? "public" : "private",
    discoverable: profile.discoverable === true,
    photoPath: typeof profile.photoPath === "string" ? profile.photoPath : ""
  };
}

async function updatePublicProfile({ db, uid, patch }) {
  if (!uid) throw new IdentityError("unauthenticated", "Sign in is required.");
  const normalized = validateProfilePatch(patch);
  const profileRef = db.collection("publicProfiles").doc(uid);
  return db.runTransaction(async (transaction) => {
    const [snapshot, deletionSnapshot] = await Promise.all([
      transaction.get(profileRef),
      transaction.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    const deletionState = deletionSnapshot.exists ? deletionSnapshot.data() : null;
    if (deletionState && (
      deletionState.status !== "retryable" || deletionState.recoveryFailed === true
    )) {
      throw new IdentityError("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!snapshot.exists) {
      throw new IdentityError("profile_not_found", "Claim a username before editing your public profile.");
    }
    const current = snapshot.data();
    const nextVisibility = normalized.visibility || current.visibility || "private";
    const nextDiscoverable = Object.prototype.hasOwnProperty.call(normalized, "discoverable")
      ? normalized.discoverable
      : current.discoverable === true;
    const displayName = Object.prototype.hasOwnProperty.call(normalized, "displayName")
      ? normalized.displayName : (typeof current.displayName === "string" ? current.displayName : "");
    const bio = Object.prototype.hasOwnProperty.call(normalized, "bio")
      ? normalized.bio : (typeof current.bio === "string" ? current.bio : "");
    // Rebuild from an explicit public-field allowlist instead of spreading an
    // existing document. This also strips accidental legacy/private fields.
    transaction.set(profileRef, {
      username: current.username,
      usernameNormalized: current.usernameNormalized || current.username,
      displayName,
      bio,
      visibility: nextVisibility,
      discoverable: nextDiscoverable,
      photoPath: typeof current.photoPath === "string" ? current.photoPath : "",
      createdAt: current.createdAt || FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
      lastUsernameChangeAt: current.lastUsernameChangeAt || FieldValue.serverTimestamp()
    });
    return {
      username: current.username,
      displayName,
      bio,
      visibility: nextVisibility,
      discoverable: nextDiscoverable,
      photoPath: typeof current.photoPath === "string" ? current.photoPath : ""
    };
  });
}

async function getPublicProfileByUsername({ db, requestedUsername, viewerUid }) {
  const username = normalizeUsername(requestedUsername);
  const reservationRef = db.collection("usernameReservations").doc(username);
  return db.runTransaction(async (transaction) => {
    const reservation = await transaction.get(reservationRef);
    if (!reservation.exists || typeof reservation.data().uid !== "string") {
      throw new IdentityError("profile_not_found", "Profile not found.");
    }
    const targetUid = reservation.data().uid;
    const profileRef = db.collection("publicProfiles").doc(targetUid);
    const snapshot = await transaction.get(profileRef);
    if (!snapshot.exists) throw new IdentityError("profile_not_found", "Profile not found.");
    const profile = snapshot.data();
    const deletionJob = await transaction.get(
      db.collection("accountDeletionJobs").doc(targetUid)
    );
    const deletionState = deletionJob.exists ? deletionJob.data() : null;
    if (deletionState && (
      deletionState.status !== "retryable" || deletionState.recoveryFailed === true
    )) {
      throw new IdentityError("profile_not_found", "Profile not found.");
    }
    // Discoverability controls whether an account can be found. Visibility
    // controls how much profile information is exposed and whether follows need approval.
    if (profile.discoverable !== true) {
      throw new IdentityError("profile_not_found", "Profile not found.");
    }
    let relationship = "none";
    if (viewerUid && viewerUid !== targetUid) {
      const [blocked, blockedBy, following, pending] = await Promise.all([
        transaction.get(db.collection("blockEdges").doc(viewerUid + "__" + targetUid)),
        transaction.get(db.collection("blockEdges").doc(targetUid + "__" + viewerUid)),
        transaction.get(db.collection("followEdges").doc(viewerUid + "__" + targetUid)),
        transaction.get(db.collection("followRequests").doc(targetUid + "__" + viewerUid))
      ]);
      if (blocked.exists || blockedBy.exists) {
        throw new IdentityError("profile_not_found", "Profile not found.");
      }
      if (following.exists) relationship = "following";
      else if (pending.exists) relationship = "requested";
    }
    return {
      username: profile.username,
      displayName: typeof profile.displayName === "string" ? profile.displayName : "",
      visibility: profile.visibility === "public" ? "public" : "private",
      // Private profiles remain discoverable for follow requests, but their bio
      // is not exposed until the owner changes visibility to public.
      bio: profile.visibility === "public" && typeof profile.bio === "string" ? profile.bio : "",
      photoPath: typeof profile.photoPath === "string" ? profile.photoPath : "",
      relationship
    };
  });
}


const PROFILE_IMAGE_MAX_BYTES = 5 * 1024 * 1024;
const PROFILE_IMAGE_CONTENT_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);

function hasValidImageSignature(bytes, contentType) {
  if (!Buffer.isBuffer(bytes)) return false;
  if (contentType === "image/jpeg") {
    return bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;
  }
  if (contentType === "image/png") {
    return bytes.length >= 8 &&
      bytes.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]));
  }
  if (contentType === "image/webp") {
    return bytes.length >= 12 &&
      bytes.toString("ascii", 0, 4) === "RIFF" &&
      bytes.toString("ascii", 8, 12) === "WEBP";
  }
  return false;
}

async function setProfilePicture({ db, bucket, uid, objectPath }) {
  if (!uid) throw new IdentityError("unauthenticated", "Sign in is required.");
  let photoPath = "";
  if (objectPath !== null) {
    const prefix = `profilePictures/${uid}/`;
    const filename = typeof objectPath === "string" && objectPath.startsWith(prefix)
      ? objectPath.slice(prefix.length) : "";
    if (!filename || filename.includes("/") ||
        !/^[A-Za-z0-9_-]{16,80}\.(?:jpg|jpeg|png|webp)$/i.test(filename)) {
      throw new IdentityError("invalid_profile_picture", "Upload a supported image to your own profile-picture folder first.");
    }
    if (!bucket || typeof bucket.file !== "function") {
      throw new IdentityError("profile_picture_unavailable", "Profile-picture storage is unavailable.");
    }
    const file = bucket.file(objectPath);
    let metadata;
    try {
      [metadata] = await file.getMetadata();
    } catch (_) {
      throw new IdentityError("invalid_profile_picture", "The uploaded profile picture could not be found.");
    }
    const size = Number(metadata && metadata.size);
    const contentType = metadata && metadata.contentType;
    if (!PROFILE_IMAGE_CONTENT_TYPES.has(contentType) ||
        !Number.isFinite(size) || size <= 0 || size > PROFILE_IMAGE_MAX_BYTES ||
        typeof file.download !== "function") {
      throw new IdentityError("invalid_profile_picture", "Profile pictures must be JPEG, PNG, or WebP images up to 5 MB.");
    }
    let bytes;
    try {
      [bytes] = await file.download();
    } catch (_) {
      throw new IdentityError("invalid_profile_picture", "The uploaded profile picture could not be verified.");
    }
    const extension = filename.slice(filename.lastIndexOf(".") + 1).toLowerCase();
    const extensionMatchesType =
      (contentType === "image/jpeg" && ["jpg", "jpeg"].includes(extension)) ||
      (contentType === "image/png" && extension === "png") ||
      (contentType === "image/webp" && extension === "webp");
    if (!Buffer.isBuffer(bytes) || bytes.length !== size ||
        !extensionMatchesType || !hasValidImageSignature(bytes, contentType)) {
      throw new IdentityError("invalid_profile_picture", "The uploaded file does not match its declared image type.");
    }
    photoPath = objectPath;
  }

  const profileRef = db.collection("publicProfiles").doc(uid);
  const previousPhotoPath = await db.runTransaction(async (transaction) => {
    const [snapshot, deletionSnapshot] = await Promise.all([
      transaction.get(profileRef),
      transaction.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    const deletionState = deletionSnapshot.exists ? deletionSnapshot.data() : null;
    if (deletionState && (
      deletionState.status !== "retryable" || deletionState.recoveryFailed === true
    )) {
      throw new IdentityError("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!snapshot.exists) {
      throw new IdentityError("profile_not_found", "Claim a username before adding a profile picture.");
    }
    const previous = typeof snapshot.data().photoPath === "string"
      ? snapshot.data().photoPath
      : "";
    transaction.update(profileRef, {
      photoPath,
      updatedAt: FieldValue.serverTimestamp()
    });
    return previous;
  });

  // Remove the superseded object after the profile transaction commits. Only
  // delete paths inside this user's own folder; a cleanup failure must not
  // roll back a successful profile update.
  const ownedPrefix = `profilePictures/${uid}/`;
  const previousFilename = previousPhotoPath.startsWith(ownedPrefix)
    ? previousPhotoPath.slice(ownedPrefix.length)
    : "";
  if (/^[A-Za-z0-9_-]{16,80}\.(?:jpg|jpeg|png|webp)$/i.test(previousFilename) &&
      previousPhotoPath !== photoPath && bucket && typeof bucket.file === "function") {
    await bucket.file(previousPhotoPath).delete({ ignoreNotFound: true }).catch(error => {
      console.error("Mobster profile picture was updated but the previous image could not be removed.", {
        cleanupCode: error && error.code
      });
    });
  }
  return { photoPath };
}

async function syncPrivateAccountProfile({ db, uid, claims }) {
  if (!uid || !claims || claims.uid !== uid) {
    throw new IdentityError("unauthenticated", "Sign in is required.");
  }
  const reference = db.collection("users").doc(uid);
  return db.runTransaction(async (transaction) => {
    const [existing, deletionSnapshot] = await Promise.all([
      transaction.get(reference),
      transaction.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    const deletionState = deletionSnapshot.exists ? deletionSnapshot.data() : null;
    if (deletionState && (
      deletionState.status !== "retryable" || deletionState.recoveryFailed === true
    )) {
      throw new IdentityError("account_deletion_in_progress", "This account is being deleted.");
    }
    const current = existing.exists ? existing.data() : {};
    const providerPhoto = typeof claims.picture === "string" && claims.picture.startsWith("https://")
      ? claims.picture.slice(0, 2048)
      : "";
    // Contact email is stored only in users/{uid}/private/contact by the
    // verified-email service. Keep this legacy root field empty and strip any
    // prior value so it cannot leak into other account/profile consumers.
    const profile = {
      uid,
      displayName: typeof claims.name === "string"
        ? claims.name.trim().slice(0, 40)
        : (typeof current.displayName === "string" ? current.displayName.slice(0, 40) : ""),
      email: "",
      photoUrl: providerPhoto || (typeof current.photoUrl === "string" && current.photoUrl.startsWith("https://")
        ? current.photoUrl.slice(0, 2048) : ""),
      schemaVersion: 1,
      createdAt: current.createdAt || FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp()
    };
    // Replace the root profile with the explicit schema to strip legacy or
    // client-injected fields. Subcollections remain intact.
    transaction.set(reference, profile);
    return { principalId: uid, profileInitialized: true };
  });
}

module.exports = {
  IdentityError,
  normalizeUsername,
  claimUsername,
  validateProfilePatch,
  getCurrentPublicProfile,
  updatePublicProfile,
  getPublicProfileByUsername,
  setProfilePicture,
  syncPrivateAccountProfile,
  USERNAME_CHANGE_COOLDOWN_MS
};

