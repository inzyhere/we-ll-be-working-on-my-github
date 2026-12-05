const { FieldValue } = require("firebase-admin/firestore");

const PREFERENCE_BY_TYPE = Object.freeze({
  new_follower: "newFollower",
  follow_request: "followRequest",
  follow_accepted: "followAccepted",
  post_comment: "postComment",
  post_like: "postLike"
});
const INVALID_TOKEN_CODES = new Set([
  "messaging/invalid-registration-token",
  "messaging/registration-token-not-registered"
]);

function pushCopy(notification) {
  const actor = notification.actorDisplayName || notification.actorUsername || "Someone";
  switch (notification.type) {
    case "new_follower": return { title: "New follower", body: actor + " started following you." };
    case "follow_request": return { title: "Follow request", body: actor + " requested to follow you." };
    case "follow_accepted": return { title: "Follow request accepted", body: actor + " accepted your follow request." };
    case "post_comment": return { title: "New comment", body: actor + " commented on your post." };
    case "post_like": return { title: "New like", body: actor + " liked your post." };
    default: return { title: "Mobster notification", body: "You have a new notification." };
  }
}

async function deliverNotificationPush({ db, messaging, notificationId, notification }) {
  if (!db || !messaging || typeof messaging.sendEachForMulticast !== "function") {
    throw new Error("Push delivery is unavailable.");
  }
  if (!notification || typeof notification.recipientUid !== "string" || !notification.recipientUid) {
    return { status: "skipped", reason: "invalid_notification" };
  }
  const notificationRef = db.collection("notifications").doc(notificationId);
  const leaseUntil = new Date(Date.now() + 90_000);
  const claimedNotification = await db.runTransaction(async tx => {
    const current = await tx.get(notificationRef);
    if (!current.exists) return null;
    const data = current.data() || {};
    const actorUid = typeof data.actorUid === "string" ? data.actorUid : null;
    const [recipientDeletion, actorDeletion] = await Promise.all([
      tx.get(db.collection("accountDeletionJobs").doc(data.recipientUid || notification.recipientUid)),
      actorUid
        ? tx.get(db.collection("accountDeletionJobs").doc(actorUid))
        : Promise.resolve({ exists: false, data: () => null })
    ]);
    if (recipientDeletion.exists &&
        (recipientDeletion.data().status !== "retryable" || recipientDeletion.data().recoveryFailed === true)) {
      tx.update(notificationRef, {
        pushStatus: "skipped",
        pushSkipReason: "account_deletion_in_progress",
        pushUpdatedAt: FieldValue.serverTimestamp()
      });
      return null;
    }
    if (data.pushStatus === "sent" || data.pushStatus === "skipped") return null;
    if (data.pushStatus === "sending" && data.pushLeaseUntil &&
        data.pushLeaseUntil.toMillis?.() > Date.now()) {
      const error = new Error("Push delivery is already in progress.");
      error.code = "push_delivery_in_progress";
      throw error;
    }
    if (typeof data.recipientUid !== "string" || !data.recipientUid) return null;
    tx.update(notificationRef, {
      pushStatus: "sending",
      pushLeaseUntil: leaseUntil,
      pushAttempts: (Number.isSafeInteger(data.pushAttempts) ? data.pushAttempts : 0) + 1
    });
    // Use the current Firestore document, not the trigger's potentially stale
    // event snapshot. Also suppress actor identity as soon as the actor's
    // deletion lease begins, even if the account cleanup has not anonymized
    // this notification document yet.
    if (actorDeletion.exists &&
        (actorDeletion.data().status !== "retryable" || actorDeletion.data().recoveryFailed === true)) {
      return {
        ...data,
        actorUid: null,
        actorUsername: null,
        actorDisplayName: null,
        preview: null
      };
    }
    return data;
  });
  if (!claimedNotification) return { status: "skipped", reason: "already_processed" };
  const deliveryNotification = claimedNotification;
  const recipientUid = deliveryNotification.recipientUid;

  try {
    const [preferenceSnapshot, devices] = await Promise.all([
      db.collection("notificationPreferences").doc(recipientUid).get(),
      db.collection("pushDevices").where("uid", "==", recipientUid).limit(100).get()
    ]);
    const preferences = preferenceSnapshot.exists ? preferenceSnapshot.data() : {};
    const preferenceKey = PREFERENCE_BY_TYPE[deliveryNotification.type];
    if (preferences.pushEnabled === false || (preferenceKey && preferences[preferenceKey] === false)) {
      await notificationRef.update({
        pushStatus: "skipped",
        pushSkipReason: "disabled_by_user",
        pushLeaseUntil: FieldValue.delete(),
        pushUpdatedAt: FieldValue.serverTimestamp()
      });
      return { status: "skipped", reason: "disabled_by_user" };
    }
    const rows = devices.docs.filter(doc => typeof doc.data().token === "string" && doc.data().token);
    if (!rows.length) {
      await notificationRef.update({
        pushStatus: "skipped",
        pushSkipReason: "no_registered_devices",
        pushLeaseUntil: FieldValue.delete(),
        pushUpdatedAt: FieldValue.serverTimestamp()
      });
      return { status: "skipped", reason: "no_registered_devices" };
    }

    const copy = pushCopy(deliveryNotification);
    const payload = {
      tokens: rows.map(doc => doc.data().token),
      notification: copy,
      data: {
        notificationId: String(notificationId),
        type: String(deliveryNotification.type || "unknown"),
        entityId: String(deliveryNotification.entityId || "")
      },
      android: { priority: "high", notification: { channelId: "mobster_notifications" } },
      apns: { payload: { aps: { sound: "default" } } },
      webpush: { notification: { ...copy } }
    };
    const result = await messaging.sendEachForMulticast(payload);
    const invalid = [];
    result.responses.forEach((response, index) => {
      if (!response.success && INVALID_TOKEN_CODES.has(response.error?.code)) invalid.push(rows[index].ref);
    });
    if (invalid.length) {
      const batch = db.batch();
      invalid.forEach(ref => batch.delete(ref));
      await batch.commit();
    }
    if (result.successCount < 1) {
      await notificationRef.update({
        pushStatus: "failed",
        pushLeaseUntil: FieldValue.delete(),
        pushUpdatedAt: FieldValue.serverTimestamp(),
        pushFailureCount: result.failureCount
      });
      throw new Error("No registered device accepted the push notification.");
    }
    await notificationRef.update({
      pushStatus: "sent",
      pushLeaseUntil: FieldValue.delete(),
      pushUpdatedAt: FieldValue.serverTimestamp(),
      pushSuccessCount: result.successCount,
      pushFailureCount: result.failureCount
    });
    return { status: "sent", successCount: result.successCount, failureCount: result.failureCount };
  } catch (error) {
    if (error.code === "push_delivery_in_progress") throw error;
    try {
      await notificationRef.update({
        pushStatus: "failed",
        pushLeaseUntil: FieldValue.delete(),
        pushUpdatedAt: FieldValue.serverTimestamp()
      });
    } catch (_) {}
    throw error;
  }
}

module.exports = { deliverNotificationPush, pushCopy, PREFERENCE_BY_TYPE };
