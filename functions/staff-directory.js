const { requirePermission } = require("./authorization");

const COLLECTIONS = Object.freeze({ members: "staffMemberships", audit: "staffMembershipAudit" });

function toIso(value) {
  if (!value) return null;
  const date = typeof value.toDate === "function" ? value.toDate() : new Date(value);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

async function pageCollection({ db, auth, uid, claims = {}, kind, cursor = null, limit = 20 }) {
  const collection = COLLECTIONS[kind];
  if (!collection) throw new Error("Unsupported staff directory view.");
  const permission = kind === "members" ? "staff:read" : "staff_audit:read";
  await requirePermission({ db, auth, uid, claims, permission });
  if (!Number.isInteger(limit) || limit < 1 || limit > 50) {
    const error = new Error("Page limit must be between 1 and 50.");
    error.code = "invalid_limit";
    throw error;
  }
  if (cursor !== null && (typeof cursor !== "string" || !/^[A-Za-z0-9_-]{1,150}$/.test(cursor))) {
    const error = new Error("The staff page cursor is invalid.");
    error.code = "invalid_cursor";
    throw error;
  }

  const sortField = kind === "members" ? "updatedAt" : "createdAt";
  let query = db.collection(collection).orderBy(sortField, "desc");
  if (cursor) {
    const cursorDoc = await db.collection(collection).doc(cursor).get();
    if (!cursorDoc.exists) {
      const error = new Error("The staff page cursor was not found.");
      error.code = "invalid_cursor";
      throw error;
    }
    query = query.startAfter(cursorDoc);
  }
  const snapshot = await query.limit(limit + 1).get();
  const hasMore = snapshot.docs.length > limit;
  const docs = snapshot.docs.slice(0, limit);
  const items = docs.map(doc => {
    const data = doc.data() || {};
    if (kind === "members") {
      return {
        uid: typeof data.uid === "string" ? data.uid : doc.id,
        role: data.role || null,
        permissions: Array.isArray(data.permissions) ? data.permissions.filter(value => typeof value === "string").slice(0, 80) : [],
        status: data.status || "inactive",
        createdAt: toIso(data.createdAt),
        updatedAt: toIso(data.updatedAt),
        updatedBy: data.updatedBy || null
      };
    }
    return {
      auditId: doc.id,
      actorUid: data.actorUid || null,
      targetUid: data.targetUid || null,
      action: data.action || "unknown",
      role: data.role || null,
      previousRole: data.previousRole || null,
      createdAt: toIso(data.createdAt)
    };
  });
  return { items, nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null };
}

async function listStaffMembers(args) {
  return pageCollection({ ...args, kind: "members" });
}

async function listStaffAudit(args) {
  return pageCollection({ ...args, kind: "audit" });
}

module.exports = { listStaffMembers, listStaffAudit };
