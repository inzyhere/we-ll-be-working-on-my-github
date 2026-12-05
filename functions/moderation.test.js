const test = require("node:test");
const assert = require("node:assert/strict");
const { listModerationReports, updateModerationReport, ModerationError } = require("./moderation");

function admin() { return { uid: "staff-1", claims: { admin: true }, auth: { getUser: async uid => ({ uid, disabled: false, customClaims: { admin: true } }) } }; }

test("moderation queue returns bounded, minimal report projections and a next cursor", async () => {
  const rows = [
    { id: "r2", data: () => ({ reporterUid: "u1", reportedUid: "u2", postId: "p2", reason: "spam", details: "x", status: "open", createdAt: new Date("2026-01-02T00:00:00Z"), privateField: "must-not-leak" }) },
    { id: "r1", data: () => ({ reporterUid: "u3", reportedUid: "u4", reason: "other", status: "open", createdAt: new Date("2026-01-01T00:00:00Z") }) }
  ];
  const query = {
    orderBy() { return this; },
    startAfter() { return this; },
    limit(value) { this.pageLimit = value; return this; },
    async get() { return { docs: rows.slice(0, this.pageLimit) }; }
  };
  const db = {
    collection(name) {
      if (name === "accountDeletionJobs") return { doc: () => ({ collection: name, id: "staff-1", get: async () => ({ exists: false }) }) };
      assert.equal(name, "postReports");
      return { orderBy: () => query };
    }
  };
  const result = await listModerationReports({ db, ...admin(), type: "posts", limit: 1 });
  assert.equal(result.reports.length, 1);
  assert.equal(result.reports[0].reportId, "r2");
  assert.equal(result.reports[0].createdAt, "2026-01-02T00:00:00.000Z");
  assert.equal("privateField" in result.reports[0], false);
  assert.equal(result.nextCursor, "r2");
});

test("moderation queue rejects non-staff callers", async () => {
  const db = { collection: () => ({ doc: () => ({ get: async () => ({ exists: false }) }) }) };
  await assert.rejects(
    listModerationReports({ db, uid: "ordinary-user", type: "posts" }),
    error => error.name === "AuthorizationError" && error.code === "permission_denied"
  );
});

test("moderation actions atomically update open reports and append an audit record", async () => {
  const writes = [];
  const reportSnapshot = { exists: true, data: () => ({ status: "open" }) };
  const reportRef = { id: "report-1", get: async () => reportSnapshot };
  const db = {
    collection(name) {
      if (name === "accountDeletionJobs") return { doc: id => ({ collection: name, id, get: async () => ({ exists: false }) }) };
      if (name === "postReports") return { doc: id => ({ ...reportRef, collection: name, id }) };
      if (name === "moderationAudit") return { doc: () => ({ collection: name, id: "audit-1" }) };
      throw new Error("Unexpected collection " + name);
    },
    async runTransaction(callback) {
      return callback({
        get: async ref => ref.collection === "accountDeletionJobs" || ref.collection === "staffMemberships"
          ? { exists: false } : reportSnapshot,
        update: (ref, data) => writes.push({ kind: "update", collection: "postReports", id: ref.id, data }),
        create: (ref, data) => writes.push({ kind: "create", collection: "moderationAudit", id: ref.id, data })
      });
    }
  };
  const result = await updateModerationReport({
    db, ...admin(), type: "posts", reportId: "report-1", status: "actioned", note: "Reviewed by staff"
  });
  assert.deepEqual(result, { reportId: "report-1", status: "actioned" });
  assert.equal(writes.length, 2);
  assert.equal(writes[0].data.status, "actioned");
  assert.equal(writes[0].data.reviewedBy, "staff-1");
  assert.equal(writes[1].data.action, "actioned");
  assert.equal(writes[1].data.actorUid, "staff-1");
});

test("moderation actions reject already-processed reports", async () => {
  const db = {
    collection(name) {
      return { doc: id => ({ id, get: async () => ({ exists: false }) }) };
    },
    async runTransaction(callback) {
      return callback({
        get: async ref => ref.id === "staff-1" ? { exists: false } : ({ exists: true, data: () => ({ status: "dismissed" }) }),
        update() { throw new Error("must not update"); },
        create() { throw new Error("must not audit"); }
      });
    }
  };
  await assert.rejects(
    updateModerationReport({ db, ...admin(), type: "users", reportId: "r1", status: "actioned" }),
    error => error instanceof ModerationError && error.code === "report_already_processed"
  );
});

test("moderation service rejects invalid filters and statuses", async () => {
  const db = { collection: () => ({ doc: id => ({ id, get: async () => ({ exists: false }) }), orderBy: () => ({}) }) };
  await assert.rejects(
    listModerationReports({ db, ...admin(), type: "everything" }),
    error => error instanceof ModerationError && error.code === "invalid_report_type"
  );
  await assert.rejects(
    updateModerationReport({ db, ...admin(), type: "posts", reportId: "r1", status: "delete" }),
    error => error instanceof ModerationError && error.code === "invalid_status"
  );
});
