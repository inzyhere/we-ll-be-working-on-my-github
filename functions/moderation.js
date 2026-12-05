const { FieldValue } = require("firebase-admin/firestore");
const { requirePermission, requirePermissionInTransaction, AuthorizationError } = require("./authorization");

const REPORT_COLLECTIONS = Object.freeze({
  posts: "postReports",
  users: "userReports"
});

class ModerationError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "ModerationError";
    this.code = code;
  }
}

function iso(value) {
  if (!value) return null;
  const date = typeof value.toDate === "function" ? value.toDate() : new Date(value);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

async function listModerationReports({ db, auth, uid, claims = {}, type = "posts", cursor = null, limit = 20 }) {
  await requirePermission({ db, auth, uid, claims, permission: "reports:read" });
  const collection = REPORT_COLLECTIONS[type];
  if (!collection) throw new ModerationError("invalid_report_type", "Choose posts or users.");
  if (!Number.isInteger(limit) || limit < 1 || limit > 50) {
    throw new ModerationError("invalid_limit", "Report page limit must be between 1 and 50.");
  }
  if (cursor !== null && (typeof cursor !== "string" || !/^[A-Za-z0-9_-]{1,150}$/.test(cursor))) {
    throw new ModerationError("invalid_cursor", "The report page cursor is invalid.");
  }

  let query = db.collection(collection).orderBy("createdAt", "desc");
  if (cursor) {
    const cursorSnapshot = await db.collection(collection).doc(cursor).get();
    if (!cursorSnapshot.exists) throw new ModerationError("invalid_cursor", "The report page cursor was not found.");
    query = query.startAfter(cursorSnapshot);
  }
  const snapshot = await query.limit(limit + 1).get();
  const hasMore = snapshot.docs.length > limit;
  const page = snapshot.docs.slice(0, limit);
  const reports = page.map(doc => {
    const data = doc.data() || {};
    return {
      reportId: doc.id,
      reporterUid: data.reporterUid || null,
      reportedUid: data.reportedUid || null,
      postId: type === "posts" ? data.postId || null : null,
      reason: data.reason || "other",
      details: data.details || "",
      status: data.status || "open",
      createdAt: iso(data.createdAt),
      updatedAt: iso(data.updatedAt)
    };
  });
  return {
    type,
    reports,
    nextCursor: hasMore && page.length ? page[page.length - 1].id : null
  };
}

async function updateModerationReport({ db, auth, uid, claims = {}, type = "posts", reportId, status, note = "" }) {
  const collection = REPORT_COLLECTIONS[type];
  if (!collection) throw new ModerationError("invalid_report_type", "Choose posts or users.");
  if (typeof reportId !== "string" || !/^[A-Za-z0-9_-]{1,150}$/.test(reportId)) {
    throw new ModerationError("invalid_report_id", "A valid report ID is required.");
  }
  if (!["dismissed", "actioned"].includes(status)) {
    throw new ModerationError("invalid_status", "Status must be dismissed or actioned.");
  }
  if (typeof note !== "string" || note.trim().length > 500) {
    throw new ModerationError("invalid_note", "The moderation note must be 500 characters or fewer.");
  }

  const permission = await requirePermission({ db, auth, uid, claims, permission: "reports:resolve" });
  const reportRef = db.collection(collection).doc(reportId);
  const auditRef = db.collection("moderationAudit").doc();
  await db.runTransaction(async tx => {
    await requirePermissionInTransaction({ tx, db, uid, claims, adminVerified: permission.role === "admin", permission: "reports:resolve" });
    const report = await tx.get(reportRef);
    if (!report.exists) throw new ModerationError("report_not_found", "The report was not found.");
    const data = report.data() || {};
    if (data.status !== "open") {
      throw new ModerationError("report_already_processed", "This report has already been processed.");
    }
    tx.update(reportRef, {
      status,
      reviewedBy: uid,
      reviewedAt: FieldValue.serverTimestamp(),
      moderationNote: note.trim()
    });
    tx.create(auditRef, {
      actorUid: uid,
      reportType: type,
      reportId,
      action: status,
      note: note.trim(),
      previousStatus: "open",
      createdAt: FieldValue.serverTimestamp()
    });
  });
  return { reportId, status };
}

module.exports = { ModerationError, listModerationReports, updateModerationReport, REPORT_COLLECTIONS };
