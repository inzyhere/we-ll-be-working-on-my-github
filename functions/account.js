const { FieldValue } = require("firebase-admin/firestore");

const DELETE_BATCH_SIZE = 400;
const DELETE_LEASE_MS = 3 * 60 * 1000;

function accountDeletionError(code, message) {
  const error = new Error(message);
  error.code = code;
  return error;
}

function timestampMillis(value) {
  if (value instanceof Date) return value.getTime();
  if (value && typeof value.toMillis === "function") return value.toMillis();
  return 0;
}

async function deleteMatchingDocuments(db, collectionName, field, uid, transform) {
  while (true) {
    const snapshot = await db.collection(collectionName)
      .where(field, "==", uid)
      .limit(DELETE_BATCH_SIZE)
      .get();
    if (snapshot.empty) return;
    const batch = db.batch();
    for (const document of snapshot.docs) {
      if (transform) batch.update(document.ref, transform());
      else batch.delete(document.ref);
    }
    await batch.commit();
    if (snapshot.size < DELETE_BATCH_SIZE) return;
  }
}


async function deleteAuthoredPostComments(db, uid) {
  const batchSize = 200;
  while (true) {
    const snapshot = await db.collection("postComments")
      .where("authorUid", "==", uid)
      .limit(batchSize)
      .get();
    if (snapshot.empty) return;

    await db.runTransaction(async transaction => {
      const commentSnapshots = await Promise.all(snapshot.docs.map(doc =>
        transaction.get(doc.ref)
      ));
      const liveComments = commentSnapshots.flatMap((comment, index) => {
        if (!comment.exists || comment.data().authorUid !== uid) return [];
        return [{ ref: snapshot.docs[index].ref, row: comment.data() }];
      });
      const countsByPost = new Map();
      liveComments.forEach(({ row }) => {
        if (row.status === "published" && typeof row.postId === "string") {
          countsByPost.set(row.postId, (countsByPost.get(row.postId) || 0) + 1);
        }
      });
      const postIds = [...countsByPost.keys()];
      const postRefs = postIds.map(postId => db.collection("posts").doc(postId));
      const postSnapshots = await Promise.all(postRefs.map(ref => transaction.get(ref)));

      liveComments.forEach(({ ref }) => transaction.delete(ref));
      postSnapshots.forEach((post, index) => {
        if (!post.exists || post.data().status !== "published") return;
        const current = Number.isSafeInteger(post.data().commentCount)
          ? Math.max(0, post.data().commentCount) : 0;
        transaction.update(postRefs[index], {
          commentCount: Math.max(0, current - countsByPost.get(postIds[index]))
        });
      });
    });

    if (snapshot.size < batchSize) return;
  }
}

/**
 * Delete one authenticated user's Mobster-owned account data.
 *
 * A server-only deletion lease blocks API and direct client data access while
 * cleanup is in progress. The Auth identity stays enabled until the final
 * deletion step, so an interrupted operation can be retried without locking
 * the owner out. The operation is idempotent; moderation evidence is retained
 * with account identifiers removed.
 */
async function deleteMobsterAccount({ db, bucket, auth, uid }) {
  if (!uid || typeof uid !== "string") {
    const error = new Error("A valid account is required.");
    error.code = "unauthenticated";
    throw error;
  }
  if (!db || !auth || typeof auth.deleteUser !== "function") {
    throw new Error("Account deletion is temporarily unavailable.");
  }
  if (!bucket || typeof bucket.deleteFiles !== "function") {
    throw new Error("Profile-picture cleanup is unavailable; account deletion was not finalized.");
  }
  if (typeof db.recursiveDelete !== "function") {
    throw new Error("Recursive account cleanup is unavailable; account deletion was not finalized.");
  }

  const deletionJobRef = db.collection("accountDeletionJobs").doc(uid);
  const now = Date.now();
  await db.runTransaction(async transaction => {
    const snapshot = await transaction.get(deletionJobRef);
    const previous = snapshot.exists ? snapshot.data() : {};
    if (previous.status === "in_progress" && timestampMillis(previous.leaseUntil) > now) {
      throw accountDeletionError(
        "account_deletion_in_progress",
        "Account deletion is already running. Retry after a short wait."
      );
    }
    transaction.set(deletionJobRef, {
      status: "in_progress",
      attempt: Number.isSafeInteger(previous.attempt) ? previous.attempt + 1 : 1,
      startedAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
      leaseUntil: new Date(now + DELETE_LEASE_MS)
    }, { merge: true });
  });

  try {
    // API and Firestore/Storage rules reject all other account access while
    // this server-only deletion lease is active.
    // Remove relationships in both directions so no orphaned social edges
    // continue to reference the deleted UID.
    await Promise.all([
      deleteMatchingDocuments(db, "followEdges", "followerUid", uid),
      deleteMatchingDocuments(db, "followEdges", "followedUid", uid),
      deleteMatchingDocuments(db, "followRequests", "requesterUid", uid),
      deleteMatchingDocuments(db, "followRequests", "targetUid", uid),
      deleteMatchingDocuments(db, "blockEdges", "blockerUid", uid),
      deleteMatchingDocuments(db, "blockEdges", "blockedUid", uid),
      deleteMatchingDocuments(db, "posts", "authorUid", uid),
      deleteAuthoredPostComments(db, uid),
      deleteMatchingDocuments(db, "postComments", "postAuthorUid", uid),
      deleteMatchingDocuments(db, "postLikes", "actorUid", uid),
      deleteMatchingDocuments(db, "postLikes", "authorUid", uid),
      deleteMatchingDocuments(db, "notifications", "recipientUid", uid),
      deleteMatchingDocuments(db, "pushDevices", "uid", uid)
    ]);

    // Remove inbox entries owned by the deleted account and anonymize actor references in other users' inboxes.
    await deleteMatchingDocuments(db, "notifications", "actorUid", uid, () => ({
      actorUid: FieldValue.delete(),
      actorUsername: FieldValue.delete(),
      actorDisplayName: FieldValue.delete(),
      actorAccountDeleted: true,
      preview: FieldValue.delete()
    }));

    // Preserve moderation evidence while removing personal account identifiers.
    await deleteMatchingDocuments(db, "userReports", "reporterUid", uid, () => ({
      reporterUid: FieldValue.delete(),
      reporterAccountDeleted: true
    }));
    await deleteMatchingDocuments(db, "userReports", "reportedUid", uid, () => ({
      reportedUid: FieldValue.delete(),
      reportedAccountDeleted: true
    }));

    await deleteMatchingDocuments(db, "postReports", "reporterUid", uid, () => ({
      reporterUid: FieldValue.delete(),
      reporterAccountDeleted: true
    }));
    await deleteMatchingDocuments(db, "postReports", "reportedUid", uid, () => ({
      reportedUid: FieldValue.delete(),
      reportedAccountDeleted: true
    }));

    // Remove any staff membership and anonymize retained staff audit references.
    await db.collection("staffMemberships").doc(uid).delete();
    await db.collection("notificationPreferences").doc(uid).delete();
    await deleteMatchingDocuments(db, "staffMembershipAudit", "actorUid", uid, () => ({
      actorUid: FieldValue.delete(),
      actorAccountDeleted: true
    }));
    await deleteMatchingDocuments(db, "staffMembershipAudit", "targetUid", uid, () => ({
      targetUid: FieldValue.delete(),
      targetAccountDeleted: true
    }));

    // Remove private verified-email and username-password authentication records.
    const credential = await db.collection("usernameLoginCredentials").doc(uid).get();
    if (credential.exists && credential.data().username) {
      await db.collection("usernameLoginIndex").doc(credential.data().username).delete();
    }
    await db.collection("usernameLoginCredentials").doc(uid).delete();
    await deleteMatchingDocuments(db, "usernameLoginIndex", "uid", uid);
    await deleteMatchingDocuments(db, "contactEmailReservations", "uid", uid);
    await deleteMatchingDocuments(db, "usernameLoginRateLimits", "uid", uid);

    // Remove every reservation owned by this UID, including stale legacy claims.
    await deleteMatchingDocuments(db, "usernameReservations", "uid", uid);

    // Creator video source objects and their private Firestore records belong
    // to the account and must be removed as part of the same deletion workflow.
    await deleteMatchingDocuments(db, "creatorMedia", "ownerUid", uid);
    await Promise.all([
      bucket.deleteFiles({ prefix: `profilePictures/${uid}/`, force: true }),
      bucket.deleteFiles({ prefix: `userPosts/${uid}/`, force: true }),
      bucket.deleteFiles({ prefix: `creatorMedia/${uid}/`, force: true })
    ]);

    await db.collection("publicProfiles").doc(uid).delete();
    await db.collection("recommendationModels").doc(uid).delete();

    // The root account may contain savedVideos, history, private and future
    // subcollections. Recursive deletion prevents orphaned private descendants.
    await db.recursiveDelete(db.collection("users").doc(uid));

    // Delete the Firebase identity last, after all Mobster-owned data is removed.
    try {
      await auth.deleteUser(uid);
    } catch (error) {
      // A retry may arrive after Auth deletion succeeded but before the
      // previous invocation cleared its job marker.
      if (!error || error.code !== "auth/user-not-found") throw error;
    }
    // The Auth deletion is final. A stale job marker is harmless and can be
    // cleaned later; never turn a successful deletion into a reported failure.
    await deletionJobRef.delete().catch(cleanupError => {
      console.error("Mobster account deletion completed but its job marker remains.", {
        cleanupCode: cleanupError && cleanupError.code
      });
    });
    return { deleted: true };
  } catch (error) {
    // Keep the Auth identity enabled. A normal failure releases the access
    // lock so the owner can use the account again and reauthenticate for retry.
    await deletionJobRef.set({
      status: "retryable",
      recoveryFailed: false,
      leaseUntil: new Date(0),
      updatedAt: FieldValue.serverTimestamp()
    }, { merge: true }).catch(async markerError => {
      // If Firestore is unavailable, try clearing the lock. If both operations
      // fail, the in-progress marker remains resumable after the lease expires.
      await deletionJobRef.delete().catch(deleteError => {
        console.error("Mobster account cleanup could not update or clear its job marker.", {
          markerCode: markerError && markerError.code,
          deleteCode: deleteError && deleteError.code
        });
      });
    });
    throw error;
  }
}

module.exports = { deleteMobsterAccount, deleteAuthoredPostComments };
