const { IdentityError } = require("./identity");
const { FieldValue } = require("firebase-admin/firestore");
const fail = (code, message) => new IdentityError(code, message);
const NOTIFICATION_ID = /^[A-Za-z0-9_-]{16,80}$/;

function iso(value) {
  if (!value) return null;
  const date = typeof value.toDate === "function" ? value.toDate() : new Date(value);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

async function listNotifications({ db, uid, cursor = null, limit = 20 }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (!Number.isInteger(limit) || limit < 1 || limit > 50) {
    throw fail("invalid_limit", "Notification page limit must be between 1 and 50.");
  }
  if (cursor !== null && (typeof cursor !== "string" || !NOTIFICATION_ID.test(cursor))) {
    throw fail("invalid_cursor", "The notification cursor is invalid.");
  }
  const deletion = await db.collection("accountDeletionJobs").doc(uid).get();
  const state = deletion.exists ? deletion.data() : null;
  if (state && (state.status !== "retryable" || state.recoveryFailed === true)) {
    throw fail("account_deletion_in_progress", "This account is being deleted.");
  }
  let query = db.collection("notifications")
    .where("recipientUid", "==", uid)
    .orderBy("createdAt", "desc");
  if (cursor) {
    const cursorDoc = await db.collection("notifications").doc(cursor).get();
    if (!cursorDoc.exists || cursorDoc.data().recipientUid !== uid) {
      throw fail("invalid_cursor", "The notification cursor is invalid.");
    }
    query = query.startAfter(cursorDoc);
  }
  const snapshot = await query.limit(limit + 1).get();
  const hasMore = snapshot.docs.length > limit;
  const docs = snapshot.docs.slice(0, limit);
  const items = docs.map(doc => {
    const data = doc.data() || {};
    return {
      id: doc.id,
      type: data.type,
      actorUid: data.actorUid || null,
      actorUsername: data.actorUsername || null,
      actorDisplayName: data.actorDisplayName || null,
      entityId: data.entityId || null,
      preview: data.preview || null,
      readAt: iso(data.readAt),
      createdAt: iso(data.createdAt)
    };
  });
  return {
    items,
    nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null,
    unreadCountInPage: docs.filter(doc => !doc.data().readAt).length
  };
}

async function markNotificationRead({ db, uid, notificationId, read }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof notificationId !== "string" || !NOTIFICATION_ID.test(notificationId)) {
    throw fail("notification_not_found", "Notification not found.");
  }
  if (typeof read !== "boolean") throw fail("invalid_notification_state", "Choose whether the notification is read.");
  const ref = db.collection("notifications").doc(notificationId);
  return db.runTransaction(async tx => {
    const [notification, deletion] = await Promise.all([
      tx.get(ref),
      tx.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    if (deletion.exists && (deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true)) {
      throw fail("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!notification.exists || notification.data().recipientUid !== uid) {
      throw fail("notification_not_found", "Notification not found.");
    }
    tx.update(ref, { readAt: read ? FieldValue.serverTimestamp() : null });
    return { id: notificationId, read };
  });
}

async function deleteNotification({ db, uid, notificationId }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  if (typeof notificationId !== "string" || !NOTIFICATION_ID.test(notificationId)) {
    throw fail("notification_not_found", "Notification not found.");
  }
  const ref = db.collection("notifications").doc(notificationId);
  return db.runTransaction(async tx => {
    const [notification, deletion] = await Promise.all([
      tx.get(ref),
      tx.get(db.collection("accountDeletionJobs").doc(uid))
    ]);
    if (deletion.exists && (deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true)) {
      throw fail("account_deletion_in_progress", "This account is being deleted.");
    }
    if (!notification.exists || notification.data().recipientUid !== uid) {
      throw fail("notification_not_found", "Notification not found.");
    }
    tx.delete(ref);
    return { id: notificationId, deleted: true };
  });
}

module.exports = { listNotifications, markNotificationRead, deleteNotification, NOTIFICATION_ID };
