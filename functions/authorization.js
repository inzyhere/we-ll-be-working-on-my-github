const { FieldValue } = require("firebase-admin/firestore");

const STAFF_ROLES = new Set(["manager", "employee"]);
const PERMISSION_PATTERN = /^[a-z][a-z0-9_-]*:[a-z][a-z0-9_-]*$/;
const MAX_PERMISSIONS = 80;

function deletionIsActive(snapshot) {
  if (!snapshot || !snapshot.exists) return false;
  const data = snapshot.data() || {};
  return data.status !== "retryable" || data.recoveryFailed === true;
}

class AuthorizationError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "AuthorizationError";
    this.code = code;
  }
}

function normalizePermissions(value) {
  if (!Array.isArray(value) || value.length > MAX_PERMISSIONS) {
    throw new AuthorizationError("invalid_permissions", "Provide a bounded list of explicit permissions.");
  }
  const permissions = [...new Set(value.map(item =>
    typeof item === "string" ? item.trim().toLowerCase() : ""
  ))];
  if (permissions.some(permission =>
    permission.length > 64 || !PERMISSION_PATTERN.test(permission) || permission === "admin:*"
  )) {
    throw new AuthorizationError("invalid_permissions", "Permissions must use explicit namespaced grants such as reports:read.");
  }
  return permissions.sort();
}

async function getCurrentStaffMembership({ db, uid, claims = {} }) {
  if (!uid || typeof uid !== "string") {
    throw new AuthorizationError("unauthenticated", "Sign in is required.");
  }
  if (claims?.admin === true) {
    return { role: "admin", permissions: ["*"], status: "active" };
  }
  const snapshot = await db.collection("staffMemberships").doc(uid).get();
  if (!snapshot.exists) return { role: null, permissions: [], status: "none" };
  const membership = snapshot.data();
  if (membership.status !== "active" || !STAFF_ROLES.has(membership.role)) {
    return { role: null, permissions: [], status: "inactive" };
  }
  try {
    return {
      role: membership.role,
      permissions: normalizePermissions(membership.permissions || []),
      status: "active"
    };
  } catch (_) {
    return { role: null, permissions: [], status: "invalid" };
  }
}

async function requirePermission({ db, auth, uid, claims = {}, permission }) {
  if (!uid || typeof uid !== "string") {
    throw new AuthorizationError("unauthenticated", "Sign in is required.");
  }
  if (typeof permission !== "string" || !PERMISSION_PATTERN.test(permission)) {
    throw new AuthorizationError("invalid_permission", "A valid permission is required.");
  }
  const deletion = await db.collection("accountDeletionJobs").doc(uid).get();
  if (deletionIsActive(deletion)) {
    throw new AuthorizationError("account_deletion_in_progress", "This account is being deleted.");
  }
  if (!auth || typeof auth.getUser !== "function") {
    throw new AuthorizationError("permission_denied", "Current account status could not be verified.");
  }
  let actor;
  try { actor = await auth.getUser(uid); } catch (_) {
    throw new AuthorizationError("permission_denied", "Current account status could not be verified.");
  }
  if (actor.disabled === true) {
    throw new AuthorizationError("permission_denied", "Disabled accounts cannot access staff operations.");
  }
  if (claims?.admin === true) {
    if (actor.customClaims?.admin !== true) {
      throw new AuthorizationError("permission_denied", "Only a current Mobster administrator may perform this action.");
    }
    return { uid, role: "admin", permissions: ["*"] };
  }
  const membership = await getCurrentStaffMembership({ db, uid });
  if (membership.status !== "active") {
    throw new AuthorizationError("permission_denied", "This account does not have active staff access.");
  }
  if (!membership.permissions.includes("*") && !membership.permissions.includes(permission)) {
    throw new AuthorizationError("permission_denied", "This account does not have the required permission.");
  }
  return { uid, role: membership.role, permissions: membership.permissions };
}


async function requirePermissionInTransaction({ tx, db, uid, claims = {}, adminVerified = false, permission }) {
  if (!uid || typeof uid !== "string") {
    throw new AuthorizationError("unauthenticated", "Sign in is required.");
  }
  if (typeof permission !== "string" || !PERMISSION_PATTERN.test(permission)) {
    throw new AuthorizationError("invalid_permission", "A valid permission is required.");
  }
  const deletion = await tx.get(db.collection("accountDeletionJobs").doc(uid));
  if (deletionIsActive(deletion)) {
    throw new AuthorizationError("account_deletion_in_progress", "This account is being deleted.");
  }
  if (claims?.admin === true) {
    if (!adminVerified) throw new AuthorizationError("permission_denied", "Current administrator authority was not verified.");
    return { uid, role: "admin", permissions: ["*"] };
  }
  const snapshot = await tx.get(db.collection("staffMemberships").doc(uid));
  if (!snapshot.exists) {
    throw new AuthorizationError("permission_denied", "This account does not have active staff access.");
  }
  const membership = snapshot.data() || {};
  if (membership.status !== "active" || !STAFF_ROLES.has(membership.role)) {
    throw new AuthorizationError("permission_denied", "This account does not have active staff access.");
  }
  let permissions;
  try { permissions = normalizePermissions(membership.permissions || []); }
  catch (_) {
    throw new AuthorizationError("permission_denied", "This account's staff permissions are invalid.");
  }
  if (!permissions.includes("*") && !permissions.includes(permission)) {
    throw new AuthorizationError("permission_denied", "This account does not have the required permission.");
  }
  return { uid, role: membership.role, permissions };
}

async function setStaffMembership({ db, auth, actorUid, targetUid, role, permissions }) {
  if (!actorUid || !targetUid || typeof targetUid !== "string" || targetUid.length > 128) {
    throw new AuthorizationError("invalid_request", "A valid target account is required.");
  }
  if (!STAFF_ROLES.has(role)) {
    throw new AuthorizationError("invalid_role", "Staff role must be manager or employee.");
  }
  const grants = normalizePermissions(permissions);
  const actor = await auth.getUser(actorUid);
  if (actor.customClaims?.admin !== true) {
    throw new AuthorizationError("permission_denied", "Only a Mobster administrator can manage staff access.");
  }
  await auth.getUser(targetUid);

  const membershipRef = db.collection("staffMemberships").doc(targetUid);
  const auditRef = db.collection("staffMembershipAudit").doc();
  await db.runTransaction(async tx => {
    const [existing, targetDeletion, actorDeletion] = await Promise.all([
      tx.get(membershipRef),
      tx.get(db.collection("accountDeletionJobs").doc(targetUid)),
      tx.get(db.collection("accountDeletionJobs").doc(actorUid))
    ]);
    if (deletionIsActive(targetDeletion) || deletionIsActive(actorDeletion)) {
      throw new AuthorizationError("account_deletion_in_progress", "Staff access cannot be changed while either account is being deleted.");
    }
    tx.set(membershipRef, {
      uid: targetUid,
      role,
      permissions: grants,
      status: "active",
      createdAt: existing.exists && existing.data().createdAt
        ? existing.data().createdAt
        : FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
      updatedBy: actorUid
    });
    tx.create(auditRef, {
      actorUid,
      targetUid,
      action: "staff_membership_assigned",
      previousRole: existing.exists ? existing.data().role || null : null,
      previousPermissions: existing.exists ? existing.data().permissions || [] : [],
      role,
      permissions: grants,
      createdAt: FieldValue.serverTimestamp()
    });
  });
  return { uid: targetUid, role, permissions: grants, status: "active" };
}

async function removeStaffMembership({ db, auth, actorUid, targetUid }) {
  if (!actorUid || !targetUid || typeof targetUid !== "string" || targetUid.length > 128) {
    throw new AuthorizationError("invalid_request", "A valid target account is required.");
  }
  const actor = await auth.getUser(actorUid);
  if (actor.customClaims?.admin !== true) {
    throw new AuthorizationError("permission_denied", "Only a Mobster administrator can manage staff access.");
  }
  const membershipRef = db.collection("staffMemberships").doc(targetUid);
  const auditRef = db.collection("staffMembershipAudit").doc();
  await db.runTransaction(async tx => {
    const [existing, targetDeletion, actorDeletion] = await Promise.all([
      tx.get(membershipRef),
      tx.get(db.collection("accountDeletionJobs").doc(targetUid)),
      tx.get(db.collection("accountDeletionJobs").doc(actorUid))
    ]);
    if (deletionIsActive(targetDeletion) || deletionIsActive(actorDeletion)) {
      throw new AuthorizationError("account_deletion_in_progress", "Staff access cannot be changed while either account is being deleted.");
    }
    if (existing.exists) tx.delete(membershipRef);
    tx.create(auditRef, {
      actorUid,
      targetUid,
      action: "staff_membership_removed",
      previousRole: existing.exists ? existing.data().role : null,
      createdAt: FieldValue.serverTimestamp()
    });
  });
  return { uid: targetUid, removed: true };
}

module.exports = {
  AuthorizationError,
  STAFF_ROLES,
  normalizePermissions,
  getCurrentStaffMembership,
  requirePermission,
  requirePermissionInTransaction,
  setStaffMembership,
  removeStaffMembership
};
