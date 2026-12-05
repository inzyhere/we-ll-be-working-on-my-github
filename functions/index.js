const { onCall, onRequest, HttpsError } = require("firebase-functions/v2/https");
const { onDocumentCreated, onDocumentUpdated } = require("firebase-functions/v2/firestore");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { onObjectFinalized } = require("firebase-functions/v2/storage");
const { createApiHandler } = require("./api");
const { createCreatorMedia, listMyCreatorMedia, listDiscoverableCreatorMedia, listProfileCreatorMedia, listCreatorMediaModerationQueue, listCreatorMediaGateReviewQueue, moderateCreatorMedia, reviewCreatorMediaRights, reviewCreatorMediaSafety, getCreatorMediaPlaybackUrl, markCreatorMediaUploaded, tryPublishCreatorMedia, inspectCreatorVideoHeader } = require("./creator-media");
const { claimUsername, syncPrivateAccountProfile, setProfilePicture, getCurrentPublicProfile, updatePublicProfile, getPublicProfileByUsername } = require("./identity");
const { followUser, unfollowUser, respondToFollowRequest, listFollowRequests, listFollowingUsers, blockUser, unblockUser, listBlockedUsers, reportUser } = require("./social");
const { getRecommendationModel, setRecommendationModel } = require("./recommendation-sync");
const { deleteMobsterAccount } = require("./account");
const { createVerifiedEmailAuthService } = require("./verified-email-auth");
const { createPost, listPosts, getMyPost, listFollowingPosts, createPostComment, listPostComments, deletePostComment, setPostLike, deletePost, reportPost, getPostAudioUrl, moderatePost } = require("./posts");
const { AuthorizationError, getCurrentStaffMembership, setStaffMembership, removeStaffMembership } = require("./authorization");
const { listModerationReports, updateModerationReport } = require("./moderation");
const { listStaffMembers, listStaffAudit } = require("./staff-directory");
const { listNotifications, markNotificationRead, deleteNotification } = require("./notifications");
const { registerDevice, unregisterDevice, getNotificationPreferences, updateNotificationPreferences } = require("./notification-settings");
const { deliverNotificationPush } = require("./push-delivery");
const { searchDiscoverableUsers } = require("./discovery");
const { createYouTubeDiscoveryAdapter, createGlobalDiscoveryService } = require("./global-discovery");
const { createPulseService } = require("./pulse");
const { createLiveStreamVerifier } = require("./live-stream-verification");
const { createYouTubeLiveStatusAdapter } = require("./youtube-live-status");
const { createPeerTubeLiveStatusAdapter } = require("./peertube-live-status");
const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore } = require("firebase-admin/firestore");
const { getStorage } = require("firebase-admin/storage");
const { getMessaging } = require("firebase-admin/messaging");
const { FieldValue } = require("firebase-admin/firestore");
const { defineSecret } = require("firebase-functions/params");

const youtubeDataApiKey = defineSecret("YOUTUBE_DATA_API_KEY");
const contactEmailHmacKey = defineSecret("MOBSTER_CONTACT_EMAIL_HMAC_KEY");

initializeApp();
const db = getFirestore();
const bucket = getStorage().bucket();
const verifiedEmailAuth = createVerifiedEmailAuthService({ db, auth: getAuth(), emailDigestKey: () => contactEmailHmacKey.value() });
const globalDiscovery = createGlobalDiscoveryService({
  db,
  adapters: [createYouTubeDiscoveryAdapter({ apiKey: () => youtubeDataApiKey.value() })]
});
const liveStreamVerifier = createLiveStreamVerifier({
  adapters: {
    youtube: createYouTubeLiveStatusAdapter({ apiKey: () => youtubeDataApiKey.value() }),
    peertube: createPeerTubeLiveStatusAdapter({ allowedHosts: () => process.env.PEERTUBE_LIVE_INSTANCE_ALLOWLIST || "" })
  }
});
const pulseService = createPulseService({
  db,
  verifyLiveStream: args => liveStreamVerifier.verify(args)
});

const allowedWebOrigins = String(process.env.MOBSTER_ALLOWED_WEB_ORIGINS || "")
  .split(",")
  .map((origin) => origin.trim())
  .filter(Boolean);


// Remove expired username sign-in throttles. Account-linked buckets are also
// deleted synchronously during account deletion; IP-only buckets expire here.
exports.cleanupMobsterUsernameLoginRateLimits = onSchedule("every 24 hours", async () => {
  const now = new Date();
  for (let page = 0; page < 20; page += 1) {
    const snapshot = await db.collection("usernameLoginRateLimits")
      .where("expiresAt", "<=", now)
      .limit(400)
      .get();
    if (snapshot.empty) break;
    const batch = db.batch();
    snapshot.docs.forEach(document => batch.delete(document.ref));
    await batch.commit();
    if (snapshot.size < 400) break;
  }
});

exports.deliverMobsterNotificationPush = onDocumentCreated(
  { document: "notifications/{notificationId}", retry: true },
  async event => {
    if (!event.data) return;
    await deliverNotificationPush({
      db,
      messaging: getMessaging(),
      notificationId: event.params.notificationId,
      notification: event.data.data()
    });
  }
);

// Storage finalization is the trusted signal that upload bytes have arrived.
// Any trusted processing/moderation adapter that updates a gate can complete
// publication automatically. This trigger never marks a gate as passed itself.
exports.autoPublishReadyMobsterCreatorMedia = onDocumentUpdated(
  { document: "creatorMedia/{mediaId}", retry: true },
  async event => {
    if (!event.data) return;
    const before = event.data.before.data() || {};
    const after = event.data.after.data() || {};
    const gateFields = [
      "uploadState", "processingState", "rightsState",
      "safetyState", "moderationState", "visibility", "deletedAt"
    ];
    if (!gateFields.some(field => before[field] !== after[field]) ||
        after.publicationState === "published") return;
    await tryPublishCreatorMedia({ db, mediaId: event.params.mediaId });
  }
);

exports.verifyMobsterCreatorMediaUpload = onObjectFinalized(
  { retry: true, memory: "512MiB", timeoutSeconds: 60 },
  async event => {
    const object = event.data || {};
    const match = String(object.name || "").match(/^creatorMedia\/([^/]+)\/([0-9a-f-]{36})\/source$/i);
    if (!match || !object.bucket) return;
    const [, uid, mediaId] = match;
    const ref = db.collection("creatorMedia").doc(mediaId);
    const snapshot = await ref.get();
    if (!snapshot.exists) return;
    const media = snapshot.data();
    if (media.ownerUid !== uid || media.objectPath !== object.name) return;
    const size = Number(object.size);
    const contentType = String(object.contentType || "").toLowerCase();
    const custom = object.metadata || {};
    const objectGeneration = String(object.generation || "");
    const valid = custom.ownerUid === uid && custom.mediaId === mediaId &&
      objectGeneration.length > 0 &&
      size === media.sizeBytes && size > 0 && size <= 2 * 1024 * 1024 * 1024 &&
      contentType === media.contentType && contentType.startsWith("video/");
    if (!valid) {
      await ref.update({
        uploadState: "failed",
        processingState: "failed",
        failureCode: "uploaded_object_mismatch",
        updatedAt: FieldValue.serverTimestamp()
      });
      return;
    }
    let inspection;
    try {
      inspection = await inspectCreatorVideoHeader({ bucket, objectPath: object.name, contentType });
    } catch (error) {
      if (error && error.code === "invalid_video_container") {
        await ref.update({
          uploadState: "failed",
          processingState: "failed",
          failureCode: "invalid_video_container",
          updatedAt: FieldValue.serverTimestamp()
        });
        return;
      }
      throw error;
    }
    const jobRef = db.collection("creatorMediaProcessingJobs").doc(mediaId);
    await db.runTransaction(async tx => {
      const [current, existingJob] = await Promise.all([tx.get(ref), tx.get(jobRef)]);
      if (!current.exists || current.data().ownerUid !== uid ||
          current.data().objectPath !== object.name) return;
      const previousJob = existingJob.exists ? existingJob.data() : null;
      if (previousJob && String(previousJob.objectGeneration || "") === objectGeneration) {
        return;
      }
      tx.update(ref, {
        uploadState: "uploaded",
        processingState: "queued",
        detectedContainer: inspection.container,
        containerVerifiedAt: FieldValue.serverTimestamp(),
        objectGeneration,
        updatedAt: FieldValue.serverTimestamp()
      });
      tx.set(jobRef, {
        mediaId,
        ownerUid: uid,
        objectPath: object.name,
        objectGeneration,
        status: "queued",
        attemptCount: 0,
        maxAttempts: 5,
        leaseOwner: null,
        leaseToken: null,
        leaseExpiresAt: null,
        nextAttemptAt: FieldValue.serverTimestamp(),
        lastErrorCode: null,
        createdAt: previousJob?.createdAt || FieldValue.serverTimestamp(),
        updatedAt: FieldValue.serverTimestamp()
      });
    });
  }
);

exports.mobsterApiV1 = onRequest(
  { cors: false, timeoutSeconds: 120, memory: "512MiB", secrets: [youtubeDataApiKey, contactEmailHmacKey] },
  createApiHandler({
    verifyIdToken: (token, checkRevoked) => getAuth().verifyIdToken(token, checkRevoked),
    getContactEmail: args => verifiedEmailAuth.getContactEmail(args),
    bindVerifiedContactEmail: args => verifiedEmailAuth.bindVerifiedContactEmail(args),
    enrollUsernamePassword: args => verifiedEmailAuth.enrollUsernamePassword(args),
    getUsernamePasswordStatus: args => verifiedEmailAuth.getUsernamePasswordStatus(args),
    updateUsernamePassword: args => verifiedEmailAuth.updateUsernamePassword(args),
    exchangeUsernamePassword: args => verifiedEmailAuth.exchangeUsernamePassword(args),
    isAccountDeletionInProgress: async uid => {
      const job = await db.collection("accountDeletionJobs").doc(uid).get();
      if (!job.exists) return false;
      const data = job.data();
      return data.status !== "retryable" || data.recoveryFailed === true;
    },
    verifyDeletionRetry: async token => {
      const claims = await getAuth().verifyIdToken(token, false);
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        throw new Error("Invalid account deletion retry identity.");
      }
      // This server-only marker is written only after the initial request has
      // passed the five-minute recent-authentication check.
      const job = await db.collection("accountDeletionJobs").doc(claims.uid).get();
      const jobData = job.exists ? job.data() : null;
      const resumable = jobData && (
        jobData.status === "in_progress" ||
        (jobData.status === "retryable" && jobData.recoveryFailed === true)
      );
      if (!resumable) {
        throw new Error("No interrupted account deletion requires token-based recovery.");
      }
      return claims;
    },
    createCreatorMedia: (args) => createCreatorMedia({ db, ...args }),
    listMyCreatorMedia: (args) => listMyCreatorMedia({ db, ...args }),
    listDiscoverableCreatorMedia: (args) => listDiscoverableCreatorMedia({ db, bucket, ...args }),
    listProfileCreatorMedia: (args) => listProfileCreatorMedia({ db, bucket, ...args }),
    getCreatorMediaPlaybackUrl: (args) => getCreatorMediaPlaybackUrl({ db, bucket, ...args }),
    listCreatorMediaModerationQueue: (args) => listCreatorMediaModerationQueue({ db, auth: getAuth(), ...args }),
    listCreatorMediaGateReviewQueue: (args) => listCreatorMediaGateReviewQueue({ db, auth: getAuth(), ...args }),
    moderateCreatorMedia: (args) => moderateCreatorMedia({ db, auth: getAuth(), ...args }),
    reviewCreatorMediaRights: (args) => reviewCreatorMediaRights({ db, auth: getAuth(), ...args }),
    reviewCreatorMediaSafety: (args) => reviewCreatorMediaSafety({ db, auth: getAuth(), ...args }),
    markCreatorMediaUploaded: (args) => markCreatorMediaUploaded({ db, bucket, ...args }),
    syncPrivateAccountProfile: (args) => syncPrivateAccountProfile({ db, ...args }),
    setProfilePicture: (args) => setProfilePicture({ db, bucket, ...args }),
    claimUsername: ({ uid, requestedUsername }) => claimUsername({
      db,
      uid,
      requestedUsername
    }),
    getCurrentPublicProfile: ({ uid }) => getCurrentPublicProfile({ db, uid }),
    updatePublicProfile: ({ uid, patch }) => updatePublicProfile({ db, uid, patch }),
    getPublicProfileByUsername: ({ requestedUsername, viewerUid }) => getPublicProfileByUsername({ db, requestedUsername, viewerUid }),
    followUser: (args) => followUser({ db, ...args }),
    unfollowUser: (args) => unfollowUser({ db, ...args }),
    respondToFollowRequest: (args) => respondToFollowRequest({ db, ...args }),
    listFollowRequests: (args) => listFollowRequests({ db, ...args }),
    listFollowingUsers: (args) => listFollowingUsers({ db, ...args }),
    blockUser: (args) => blockUser({ db, ...args }),
    unblockUser: (args) => unblockUser({ db, ...args }),
    listBlockedUsers: (args) => listBlockedUsers({ db, ...args }),
    reportUser: (args) => reportUser({ db, ...args }),
    createPost: (args) => createPost({ db, bucket, ...args }),
    listPosts: (args) => listPosts({ db, ...args }),
    getMyPost: (args) => getMyPost({ db, ...args }),
    listFollowingPosts: (args) => listFollowingPosts({ db, ...args }),
    createPostComment: (args) => createPostComment({ db, ...args }),
    listPostComments: (args) => listPostComments({ db, ...args }),
    deletePostComment: (args) => deletePostComment({ db, ...args }),
    setPostLike: (args) => setPostLike({ db, ...args }),
    deletePost: (args) => deletePost({ db, bucket, ...args }),
    reportPost: (args) => reportPost({ db, ...args }),
    getPostAudioUrl: (args) => getPostAudioUrl({ db, bucket, ...args }),
    getRecommendationModel: (args) => getRecommendationModel({ db, ...args }),
    setRecommendationModel: (args) => setRecommendationModel({ db, ...args }),
    deleteAccount: ({ uid }) => deleteMobsterAccount({ db, bucket, auth: getAuth(), uid }),
    listModerationReports: (args) => listModerationReports({ db, auth: getAuth(), ...args }),
    updateModerationReport: (args) => updateModerationReport({ db, auth: getAuth(), ...args }),
    listStaffMembers: (args) => listStaffMembers({ db, auth: getAuth(), ...args }),
    listStaffAudit: (args) => listStaffAudit({ db, auth: getAuth(), ...args }),
    assignStaffMembership: (args) => setStaffMembership({ db, auth: getAuth(), ...args }),
    removeStaffMembership: (args) => removeStaffMembership({ db, auth: getAuth(), ...args }),
    moderatePost: (args) => moderatePost({ db, auth: getAuth(), ...args }),
    listNotifications: (args) => listNotifications({ db, ...args }),
    markNotificationRead: (args) => markNotificationRead({ db, ...args }),
    deleteNotification: (args) => deleteNotification({ db, ...args }),
    registerDevice: (args) => registerDevice({ db, ...args }),
    unregisterDevice: (args) => unregisterDevice({ db, ...args }),
    getNotificationPreferences: (args) => getNotificationPreferences({ db, ...args }),
    updateNotificationPreferences: (args) => updateNotificationPreferences({ db, ...args }),
    searchDiscoverableUsers: (args) => searchDiscoverableUsers({ db, ...args }),
    searchDiscoverableVideos: (args) => globalDiscovery.search(args),
    createPulseMoment: (args) => pulseService.createPulseMoment(args),
    joinPulseMoment: (args) => pulseService.joinPulseMoment(args),
    leavePulseMoment: (args) => pulseService.leavePulseMoment(args),
    listActivePulseMoments: (args) => pulseService.listActivePulseMoments(args),
    allowedOrigins: allowedWebOrigins
  })
);

// Server-side UID allowlist. Configure MOBSTER_BOOTSTRAP_ADMIN_UIDS outside source control.
const bootstrapAdminUids = new Set(
  String(process.env.MOBSTER_BOOTSTRAP_ADMIN_UIDS || "")
    .split(",")
    .map((uid) => uid.trim())
    .filter(Boolean)
);

function deletionJobIsActive(data) {
  return data && (
    data.status === "in_progress" ||
    (data.status === "retryable" && data.recoveryFailed === true)
  );
}

async function assertAccountNotDeleting(uid) {
  const job = await db.collection("accountDeletionJobs").doc(uid).get();
  if (job.exists && deletionJobIsActive(job.data())) {
    throw new HttpsError("failed-precondition", "This account is being deleted and cannot perform staff operations.");
  }
}

exports.claimMobsterAdmin = onCall(
  { enforceAppCheck: false },
  async (request) => {
    if (!request.auth) {
      throw new HttpsError("unauthenticated", "Sign in with Google first.");
    }

    if (!bootstrapAdminUids.has(request.auth.uid)) {
      throw new HttpsError("permission-denied", "This account is not authorized for Mobster administration.");
    }

    await assertAccountNotDeleting(request.auth.uid);
    const user = await getAuth().getUser(request.auth.uid);
    if (user.disabled === true) {
      throw new HttpsError("permission-denied", "Disabled accounts cannot claim administrator access.");
    }
    await getAuth().setCustomUserClaims(user.uid, {
      ...(user.customClaims || {}),
      admin: true
    });
    const auditRef = db.collection("staffMembershipAudit").doc();
    await db.runTransaction(async tx => {
      const deletion = await tx.get(db.collection("accountDeletionJobs").doc(user.uid));
      if (deletion.exists && deletionJobIsActive(deletion.data())) {
        throw new HttpsError("failed-precondition", "This account is being deleted and cannot claim administrator access.");
      }
      tx.create(auditRef, {
        actorUid: user.uid,
        targetUid: user.uid,
        action: user.customClaims?.admin === true
          ? "administrator_bootstrap_verified"
          : "administrator_bootstrap_granted",
        role: "admin",
        createdAt: FieldValue.serverTimestamp()
      });
    });

    return { success: true, message: "Administrator access assigned. Refresh your ID token." };
  }
);


async function requireMobsterAdmin(request) {
  if (!request.auth) throw new HttpsError("unauthenticated", "Sign in is required.");
  const actor = await getAuth().getUser(request.auth.uid);
  if (actor.disabled === true) {
    throw new HttpsError("permission-denied", "Disabled accounts cannot manage staff access.");
  }
  if (actor.customClaims?.admin !== true) {
    throw new HttpsError("permission-denied", "Only a Mobster administrator can manage staff access.");
  }
  await assertAccountNotDeleting(actor.uid);
  return actor.uid;
}

function mapAuthorizationError(error) {
  if (!(error instanceof AuthorizationError)) {
    console.error("Mobster staff authorization operation failed.", error);
    return new HttpsError("internal", "Staff access could not be updated.");
  }
  if (error.code === "permission_denied") return new HttpsError("permission-denied", error.message);
  if (error.code === "unauthenticated") return new HttpsError("unauthenticated", error.message);
  if (error.code === "account_deletion_in_progress") return new HttpsError("failed-precondition", error.message);
  return new HttpsError("invalid-argument", error.message);
}

/**
 * Return only the caller's own current staff role and explicit permissions.
 * Read the current Auth claims server-side so a stale ID token cannot preserve
 * administrator UI access after a claim has been revoked.
 */
exports.getMobsterStaffMembership = onCall(
  { enforceAppCheck: false },
  async request => {
    if (!request.auth) throw new HttpsError("unauthenticated", "Sign in is required.");
    if (request.data && (
      typeof request.data !== "object" ||
      Array.isArray(request.data) ||
      Object.keys(request.data).length > 0
    )) {
      throw new HttpsError("invalid-argument", "This endpoint does not accept a request body.");
    }
    try {
      await assertAccountNotDeleting(request.auth.uid);
      const user = await getAuth().getUser(request.auth.uid);
      if (user.disabled === true) {
        throw new HttpsError("permission-denied", "Disabled accounts cannot retrieve staff access.");
      }
      return await getCurrentStaffMembership({
        db,
        uid: user.uid,
        claims: user.customClaims || {}
      });
    } catch (error) {
      if (error instanceof AuthorizationError) throw mapAuthorizationError(error);
      console.error("Mobster staff membership lookup failed.", error);
      throw new HttpsError("internal", "Staff access could not be retrieved.");
    }
  }
);

/**
 * Staff grants are stored in server-only documents, never in user-editable
 * profile fields or client-writable custom claims.
 */
exports.setMobsterStaffMembership = onCall(
  { enforceAppCheck: false },
  async request => {
    const actorUid = await requireMobsterAdmin(request);
    const data = request.data;
    if (!data || typeof data !== "object" || Array.isArray(data) ||
        Object.keys(data).some(key => !["uid", "role", "permissions"].includes(key))) {
      throw new HttpsError("invalid-argument", "Provide only uid, role and explicit permissions.");
    }
    try {
      return await setStaffMembership({
        db, auth: getAuth(), actorUid,
        targetUid: data.uid, role: data.role, permissions: data.permissions
      });
    } catch (error) {
      throw mapAuthorizationError(error);
    }
  }
);

exports.removeMobsterStaffMembership = onCall(
  { enforceAppCheck: false },
  async request => {
    const actorUid = await requireMobsterAdmin(request);
    const data = request.data;
    if (!data || typeof data !== "object" || Array.isArray(data) ||
        Object.keys(data).some(key => key !== "uid")) {
      throw new HttpsError("invalid-argument", "Provide only the target uid.");
    }
    try {
      return await removeStaffMembership({
        db, auth: getAuth(), actorUid, targetUid: data.uid
      });
    } catch (error) {
      throw mapAuthorizationError(error);
    }
  }
);


/**
 * Only a bootstrap allowlisted account can revoke an administrator claim.
 * Bootstrap UIDs must first be removed from deployment configuration.
 */
exports.revokeMobsterAdmin = onCall(
  { enforceAppCheck: false },
  async request => {
    if (!request.auth) throw new HttpsError("unauthenticated", "Sign in is required.");
    if (!bootstrapAdminUids.has(request.auth.uid)) {
      throw new HttpsError("permission-denied", "Only a bootstrap administrator can revoke administrator access.");
    }
    await assertAccountNotDeleting(request.auth.uid);
    const actor = await getAuth().getUser(request.auth.uid);
    if (actor.disabled === true) {
      throw new HttpsError("permission-denied", "Disabled accounts cannot revoke administrator access.");
    }
    const data = request.data;
    if (!data || typeof data !== "object" || Array.isArray(data) ||
        Object.keys(data).some(key => key !== "uid") ||
        typeof data.uid !== "string" || !data.uid || data.uid.length > 128) {
      throw new HttpsError("invalid-argument", "Provide only a valid target uid.");
    }
    if (bootstrapAdminUids.has(data.uid)) {
      throw new HttpsError("failed-precondition", "Remove this UID from the bootstrap allowlist before revoking its administrator claim.");
    }
    const target = await getAuth().getUser(data.uid);
    const membershipRef = db.collection("staffMemberships").doc(data.uid);
    const auditRef = db.collection("staffMembershipAudit").doc();
    let previousStaffRole = null;
    await db.runTransaction(async tx => {
      const [membership, targetDeletion, actorDeletion] = await Promise.all([
        tx.get(membershipRef),
        tx.get(db.collection("accountDeletionJobs").doc(data.uid)),
        tx.get(db.collection("accountDeletionJobs").doc(request.auth.uid))
      ]);
      if ((targetDeletion.exists && deletionJobIsActive(targetDeletion.data())) ||
          (actorDeletion.exists && deletionJobIsActive(actorDeletion.data()))) {
        throw new HttpsError("failed-precondition", "Administrator access cannot be changed while either account is being deleted.");
      }
      if (membership.exists) {
        previousStaffRole = membership.data().role || null;
        tx.delete(membershipRef);
      }
      tx.create(auditRef, {
        actorUid: request.auth.uid,
        targetUid: data.uid,
        action: "administrator_revocation_started",
        previousStaffRole,
        createdAt: FieldValue.serverTimestamp()
      });
    });
    const claims = { ...(target.customClaims || {}) };
    delete claims.admin;
    await getAuth().setCustomUserClaims(data.uid, claims);
    await getAuth().revokeRefreshTokens(data.uid);
    const completedAuditRef = db.collection("staffMembershipAudit").doc();
    await db.runTransaction(async tx => {
      const [targetDeletion, actorDeletion] = await Promise.all([
        tx.get(db.collection("accountDeletionJobs").doc(data.uid)),
        tx.get(db.collection("accountDeletionJobs").doc(request.auth.uid))
      ]);
      if ((targetDeletion.exists && deletionJobIsActive(targetDeletion.data())) ||
          (actorDeletion.exists && deletionJobIsActive(actorDeletion.data()))) {
        throw new HttpsError("failed-precondition", "Administrator access cannot be changed while either account is being deleted.");
      }
      tx.create(completedAuditRef, {
        actorUid: request.auth.uid,
        targetUid: data.uid,
        action: "administrator_access_revoked",
        previousStaffRole,
        createdAt: FieldValue.serverTimestamp()
      });
    });
    return { uid: data.uid, revoked: true };
  }
);
