const test = require("node:test");
const assert = require("node:assert/strict");
const {
  normalizePermissions,
  getCurrentStaffMembership,
  requirePermission,
  requirePermissionInTransaction,
  setStaffMembership,
  removeStaffMembership
} = require("./authorization");

function fakeDb(seed = {}) {
  const docs = new Map(Object.entries(seed));
  let generatedId = 0;
  const ref = path => ({
    path,
    async get() {
      const value = docs.get(path);
      return { exists: value !== undefined, data: () => value };
    }
  });
  return {
    docs,
    collection(name) {
      return {
        doc(id) { return ref(name + "/" + (id || "generated-" + (++generatedId))); }
      };
    },
    async runTransaction(callback) {
      const writes = [];
      const tx = {
        async get(documentRef) {
          const value = docs.get(documentRef.path);
          return { exists: value !== undefined, data: () => value };
        },
        set(documentRef, value) { writes.push(["set", documentRef.path, value]); },
        create(documentRef, value) { writes.push(["create", documentRef.path, value]); },
        delete(documentRef) { writes.push(["delete", documentRef.path]); }
      };
      const result = await callback(tx);
      for (const [operation, path, value] of writes) {
        if (operation === "delete") docs.delete(path);
        else if (operation === "create" && docs.has(path)) throw new Error("already exists");
        else docs.set(path, value);
      }
      return result;
    }
  };
}

test("permission normalization deduplicates and rejects wildcard or malformed grants", () => {
  assert.deepEqual(
    normalizePermissions(["reports:read", "users:manage", "staff_audit:read", "reports:read"]),
    ["reports:read", "staff_audit:read", "users:manage"]
  );
  assert.throws(() => normalizePermissions(["admin:*"]), error => error.code === "invalid_permissions");
  assert.throws(() => normalizePermissions(["reports"]), error => error.code === "invalid_permissions");
  assert.throws(() => normalizePermissions(["reports:" + "a".repeat(70)]),
    error => error.code === "invalid_permissions");
  assert.throws(() => normalizePermissions(Array(81).fill("reports:read")),
    error => error.code === "invalid_permissions");
});

test("permission checks allow administrators and only explicit active staff grants", async () => {
  const db = fakeDb({
    "staffMemberships/manager-1": {
      uid: "manager-1", role: "manager", status: "active",
      permissions: ["reports:read", "reports:review"]
    },
    "staffMemberships/employee-1": {
      uid: "employee-1", role: "employee", status: "suspended",
      permissions: ["reports:read"]
    }
  });
  assert.deepEqual(
    await requirePermission({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: true } }) }, uid: "admin-1", claims: { admin: true }, permission: "anything:manage" }),
    { uid: "admin-1", role: "admin", permissions: ["*"] }
  );
  assert.equal(
    (await requirePermission({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: {} }) }, uid: "manager-1", permission: "reports:review" })).role,
    "manager"
  );
  await assert.rejects(
    requirePermission({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: {} }) }, uid: "manager-1", permission: "users:delete" }),
    error => error.code === "permission_denied"
  );
  await assert.rejects(
    requirePermission({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: {} }) }, uid: "employee-1", permission: "reports:read" }),
    error => error.code === "permission_denied"
  );
  await assert.rejects(
    requirePermission({ db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: {} }) }, uid: "missing", permission: "reports:read" }),
    error => error.code === "permission_denied"
  );
});


test("mutating staff permissions are checked against the same transaction snapshot", async () => {
  const db = fakeDb({
    "staffMemberships/manager-1": {
      uid: "manager-1", role: "manager", status: "active",
      permissions: ["content:moderate", "reports:resolve"]
    },
    "staffMemberships/revoked-1": {
      uid: "revoked-1", role: "manager", status: "inactive",
      permissions: ["content:moderate"]
    }
  });
  await db.runTransaction(async tx => {
    const grant = await requirePermissionInTransaction({
      tx, db, uid: "manager-1", permission: "content:moderate"
    });
    assert.equal(grant.role, "manager");
  });
  await assert.rejects(
    db.runTransaction(tx => requirePermissionInTransaction({
      tx, db, uid: "revoked-1", permission: "content:moderate"
    })),
    error => error.code === "permission_denied"
  );
  await db.runTransaction(async tx => {
    const grant = await requirePermissionInTransaction({
      tx, db, uid: "admin-1", claims: { admin: true }, adminVerified: true, permission: "content:moderate"
    });
    assert.equal(grant.role, "admin");
  });
});


test("stale administrator token claims do not bypass live Auth revocation", async () => {
  const db = fakeDb();
  await assert.rejects(
    requirePermission({
      db,
      auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: false } }) },
      uid: "admin-1",
      claims: { admin: true },
      permission: "reports:read"
    }),
    error => error.code === "permission_denied"
  );
  await assert.rejects(
    requirePermission({
      db,
      auth: { getUser: async uid => ({ uid, disabled: true, customClaims: { admin: true } }) },
      uid: "disabled-admin",
      claims: { admin: true },
      permission: "reports:read"
    }),
    error => error.code === "permission_denied"
  );
});

test("only an administrator can assign explicit manager or employee permissions", async () => {
  const db = fakeDb();
  const auth = {
    async getUser(uid) {
      if (uid === "admin-1") return { uid, customClaims: { admin: true } };
      if (uid === "staff-1") return { uid, customClaims: {} };
      throw new Error("user not found");
    }
  };
  const result = await setStaffMembership({
    db, auth, actorUid: "admin-1", targetUid: "staff-1",
    role: "manager", permissions: ["reports:review", "reports:read"]
  });
  assert.deepEqual(result, {
    uid: "staff-1", role: "manager",
    permissions: ["reports:read", "reports:review"], status: "active"
  });
  assert.equal(db.docs.get("staffMemberships/staff-1").updatedBy, "admin-1");
  assert.equal(db.docs.get("staffMembershipAudit/generated-1").action, "staff_membership_assigned");
  assert.deepEqual(db.docs.get("staffMembershipAudit/generated-1").previousPermissions, []);
  await assert.rejects(
    setStaffMembership({
      db, auth, actorUid: "staff-1", targetUid: "another-user",
      role: "employee", permissions: ["reports:read"]
    }),
    error => error.code === "permission_denied"
  );
  await assert.rejects(
    setStaffMembership({
      db, auth, actorUid: "admin-1", targetUid: "another-user",
      role: "admin", permissions: ["reports:read"]
    }),
    error => error.code === "invalid_role"
  );
});

test("staff access removal is administrator-only and audited", async () => {
  const db = fakeDb({
    "staffMemberships/staff-1": {
      uid: "staff-1", role: "employee", status: "active", permissions: ["reports:read"]
    }
  });
  const auth = {
    async getUser(uid) {
      return { uid, customClaims: uid === "admin-1" ? { admin: true } : {} };
    }
  };
  assert.deepEqual(
    await removeStaffMembership({ db, auth, actorUid: "admin-1", targetUid: "staff-1" }),
    { uid: "staff-1", removed: true }
  );
  assert.equal(db.docs.has("staffMemberships/staff-1"), false);
  assert.equal(db.docs.get("staffMembershipAudit/generated-1").action, "staff_membership_removed");
  await assert.rejects(
    removeStaffMembership({ db, auth, actorUid: "staff-1", targetUid: "other" }),
    error => error.code === "permission_denied"
  );
});


test("administrator can remove an orphaned staff membership after the Auth user is gone", async () => {
  const db = fakeDb({
    "staffMemberships/deleted-user": {
      uid: "deleted-user", role: "employee", status: "active", permissions: ["reports:read"]
    }
  });
  const auth = {
    async getUser(uid) {
      if (uid === "admin-1") return { uid, customClaims: { admin: true } };
      throw new Error("user not found");
    }
  };
  assert.deepEqual(
    await removeStaffMembership({ db, auth, actorUid: "admin-1", targetUid: "deleted-user" }),
    { uid: "deleted-user", removed: true }
  );
  assert.equal(db.docs.has("staffMemberships/deleted-user"), false);
});


test("staff membership snapshot exposes only the caller's active role and explicit grants", async () => {
  const db = fakeDb({
    "staffMemberships/manager-1": {
      uid: "manager-1", role: "manager", status: "active", permissions: ["reports:read"]
    },
    "staffMemberships/suspended-1": {
      uid: "suspended-1", role: "employee", status: "suspended", permissions: ["reports:read"]
    }
  });
  assert.deepEqual(
    await getCurrentStaffMembership({ db, uid: "manager-1" }),
    { role: "manager", permissions: ["reports:read"], status: "active" }
  );
  assert.deepEqual(
    await getCurrentStaffMembership({ db, uid: "suspended-1" }),
    { role: null, permissions: [], status: "inactive" }
  );
  assert.deepEqual(
    await getCurrentStaffMembership({ db, uid: "admin-1", claims: { admin: true } }),
    { role: "admin", permissions: ["*"], status: "active" }
  );
  assert.deepEqual(
    await getCurrentStaffMembership({ db, uid: "ordinary-user" }),
    { role: null, permissions: [], status: "none" }
  );
});


test("staff grants and removals cannot race an account deletion lease", async () => {
  const db = fakeDb({
    "accountDeletionJobs/deleting-user": {
      status: "in_progress",
      leaseUntil: new Date(Date.now() + 60_000)
    },
    "staffMemberships/deleting-user": {
      uid: "deleting-user", role: "employee", status: "active", permissions: ["reports:read"]
    }
  });
  const auth = {
    async getUser(uid) {
      return { uid, customClaims: uid === "admin-1" ? { admin: true } : {} };
    }
  };
  await assert.rejects(
    setStaffMembership({
      db, auth, actorUid: "admin-1", targetUid: "deleting-user",
      role: "manager", permissions: ["reports:review"]
    }),
    error => error.code === "account_deletion_in_progress"
  );
  await assert.rejects(
    removeStaffMembership({ db, auth, actorUid: "admin-1", targetUid: "deleting-user" }),
    error => error.code === "account_deletion_in_progress"
  );

  const deletingAdminDb = fakeDb({
    "accountDeletionJobs/admin-1": {
      status: "in_progress",
      leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    setStaffMembership({
      db: deletingAdminDb, auth, actorUid: "admin-1", targetUid: "active-user",
      role: "employee", permissions: ["reports:read"]
    }),
    error => error.code === "account_deletion_in_progress"
  );
  assert.equal(db.docs.get("staffMemberships/deleting-user").role, "employee");
});


test("administrator permissions are also suspended during account deletion", async () => {
  const db = fakeDb({
    "accountDeletionJobs/admin-1": {
      status: "in_progress",
      leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    requirePermission({
      db, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: true } }) },
      uid: "admin-1", claims: { admin: true }, permission: "reports:read"
    }),
    error => error.code === "account_deletion_in_progress"
  );
});
