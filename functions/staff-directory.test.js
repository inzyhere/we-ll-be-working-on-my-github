const test = require("node:test");
const assert = require("node:assert/strict");
const { listStaffMembers, listStaffAudit } = require("./staff-directory");

test("staff directory requires staff:read and returns bounded membership projections", async () => {
  const rows = [
    { id: "staff-2", data: () => ({ uid: "staff-2", role: "manager", permissions: ["reports:read"], status: "active", updatedAt: new Date("2026-02-02T00:00:00Z"), secret: "not returned" }) },
    { id: "staff-1", data: () => ({ uid: "staff-1", role: "employee", permissions: [], status: "active", updatedAt: new Date("2026-02-01T00:00:00Z") }) }
  ];
  const query = {
    orderBy() { return this; },
    limit(value) { this.pageLimit = value; return this; },
    async get() { return { docs: rows.slice(0, this.pageLimit) }; }
  };
  const db = { collection(name) {
    if (name === "accountDeletionJobs") return { doc: () => ({ get: async () => ({ exists: false }) }) };
    assert.equal(name, "staffMemberships");
    return { orderBy: () => query };
  } };
  const result = await listStaffMembers({ db, uid: "admin", claims: { admin: true }, auth: { getUser: async uid => ({ uid, customClaims: { admin: true } }) }, limit: 1 });
  assert.equal(result.items.length, 1);
  assert.equal(result.items[0].uid, "staff-2");
  assert.equal(result.items[0].role, "manager");
  assert.equal("secret" in result.items[0], false);
  assert.equal(result.nextCursor, "staff-2");
});

test("staff audit requires its separate permission and projects audit events", async () => {
  const query = {
    orderBy() { return this; },
    limit() { return this; },
    async get() {
      return { docs: [{ id: "audit-1", data: () => ({
        actorUid: "admin", targetUid: "employee", action: "staff_membership_assigned",
        role: "employee", previousRole: null, createdAt: new Date("2026-03-01T00:00:00Z"),
        privatePayload: "not returned"
      }) }] };
    }
  };
  const db = { collection(name) {
    if (name === "accountDeletionJobs") return { doc: () => ({ get: async () => ({ exists: false }) }) };
    assert.equal(name, "staffMembershipAudit");
    return { orderBy: () => query };
  } };
  const result = await listStaffAudit({ db, uid: "admin", claims: { admin: true }, auth: { getUser: async uid => ({ uid, customClaims: { admin: true } }) } });
  assert.equal(result.items[0].action, "staff_membership_assigned");
  assert.equal("privatePayload" in result.items[0], false);
});

test("staff directory denies callers without staff permissions", async () => {
  const db = { collection: () => ({ doc: () => ({ get: async () => ({ exists: false }) }) }) };
  await assert.rejects(
    listStaffMembers({ db, uid: "ordinary-user" }),
    error => error.code === "permission_denied"
  );
});
