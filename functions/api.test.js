const test = require("node:test");
const assert = require("node:assert/strict");
const { createApiHandler } = require("./api");
const { IdentityError } = require("./identity");

function response() {
  return {
    statusCode: 200,
    headers: {},
    body: undefined,
    status(code) { this.statusCode = code; return this; },
    set(name, value) { this.headers[name] = value; return this; },
    send(body) { this.body = body; return this; }
  };
}

async function invoke(handler, { method = "GET", path = "/v1/health", headers = {}, body, query } = {}) {
  const res = response();
  await handler({ method, path, headers, body, query }, res);
  return { ...res, json: res.body ? JSON.parse(res.body) : null };
}


test("global video discovery requires authentication and forwards bounded search inputs", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    searchDiscoverableVideos: async args => {
      received = args;
      return { providerId: "youtube", items: [], nextCursor: null };
    }
  });
  const denied = await invoke(handler, {
    path: "/v1/discover/videos", query: { q: "railways" }
  });
  assert.equal(denied.statusCode, 401);

  const invalid = await invoke(handler, {
    path: "/v1/discover/videos",
    headers: { authorization: "Bearer valid-token" },
    query: { q: "Indian railways", limit: "21" }
  });
  assert.equal(invalid.statusCode, 400);
  const result = await invoke(handler, {
    path: "/v1/discover/videos",
    headers: { authorization: "Bearer valid-token" },
    query: { q: "Indian railways", limit: "10", region: "IN", lang: "hi", cursor: "page_2" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(received.uid, "verified-viewer");
  assert.equal(received.query, "Indian railways");
  assert.equal(received.limit, 10);
  assert.equal(received.regionCode, "IN");
  assert.equal(received.language, "hi");
  assert.equal(received.cursor, "page_2");
  assert.deepEqual(result.json.data.items, []);
});

test("global video discovery maps provider failures without exposing internal details", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    searchDiscoverableVideos: async () => {
      const error = new Error("Provider request failed");
      error.code = "provider_search_failed";
      error.status = 502;
      throw error;
    }
  });
  const result = await invoke(handler, {
    path: "/v1/discover/videos",
    headers: { authorization: "Bearer valid-token" },
    query: { q: "public videos" }
  });
  assert.equal(result.statusCode, 502);
  assert.equal(result.json.error.code, "provider_search_failed");
});

test("staff moderation queue requires verified authentication and forwards only the verified principal", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-staff", admin: true }),
    listModerationReports: async args => { received = args; return { type: args.type, reports: [], nextCursor: null }; }
  });
  const denied = await invoke(handler, { path: "/v1/staff/reports" });
  assert.equal(denied.statusCode, 401);
  const allowed = await invoke(handler, {
    path: "/v1/staff/reports", headers: { authorization: "Bearer staff-token" },
    query: { type: "users", limit: "10" }
  });
  assert.equal(allowed.statusCode, 200);
  assert.equal(received.uid, "verified-staff");
  assert.equal(received.type, "users");
  assert.equal(received.limit, 10);
  assert.equal(allowed.json.data.reports.length, 0);
});

test("staff moderation updates reject extra fields and pass verified staff identity", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-staff", admin: true }),
    updateModerationReport: async args => { received = args; return { reportId: args.reportId, status: args.status }; }
  });
  const rejected = await invoke(handler, {
    method: "PATCH", path: "/v1/staff/reports/posts/report_1",
    headers: { authorization: "Bearer staff-token" },
    body: { status: "dismissed", actorUid: "forged" }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(received, undefined);
  const accepted = await invoke(handler, {
    method: "PATCH", path: "/v1/staff/reports/posts/report_1",
    headers: { authorization: "Bearer staff-token" },
    body: { status: "dismissed", note: "Reviewed" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.equal(received.uid, "verified-staff");
  assert.equal(received.reportId, "report_1");
  assert.equal(received.status, "dismissed");
});


test("staff directory and audit routes require verified authentication and forward the verified UID", async () => {
  let membersArgs, auditArgs;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-admin", admin: true }),
    listStaffMembers: async args => { membersArgs = args; return { items: [], nextCursor: null }; },
    listStaffAudit: async args => { auditArgs = args; return { items: [], nextCursor: null }; }
  });
  const denied = await invoke(handler, { path: "/v1/staff/members" });
  assert.equal(denied.statusCode, 401);
  const members = await invoke(handler, {
    path: "/v1/staff/members", headers: { authorization: "Bearer admin-token" },
    query: { limit: "5" }
  });
  assert.equal(members.statusCode, 200);
  assert.equal(membersArgs.uid, "verified-admin");
  assert.equal(membersArgs.limit, 5);
  const audit = await invoke(handler, {
    path: "/v1/staff/audit", headers: { authorization: "Bearer admin-token" }
  });
  assert.equal(audit.statusCode, 200);
  assert.equal(auditArgs.uid, "verified-admin");
});


test("administrator staff assignment validates its allowlist and uses verified actor identity", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-admin" }),
    assignStaffMembership: async args => { received = args; return { uid: args.targetUid, role: args.role }; }
  });
  const denied = await invoke(handler, { method: "POST", path: "/v1/admin/staff", body: { uid: "employee-1", role: "employee", permissions: [] } });
  assert.equal(denied.statusCode, 401);
  const rejected = await invoke(handler, {
    method: "POST", path: "/v1/admin/staff",
    headers: { authorization: "Bearer admin-token" },
    body: { uid: "employee-1", role: "employee", permissions: [], admin: true }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(received, undefined);
  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/admin/staff",
    headers: { authorization: "Bearer admin-token" },
    body: { uid: "employee-1", role: "employee", permissions: ["reports:read"] }
  });
  assert.equal(accepted.statusCode, 200);
  assert.equal(received.actorUid, "verified-admin");
  assert.equal(received.targetUid, "employee-1");
});

test("administrator staff removal is authenticated and bodyless", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-admin" }),
    removeStaffMembership: async args => { received = args; return { uid: args.targetUid, removed: true }; }
  });
  const rejected = await invoke(handler, {
    method: "DELETE", path: "/v1/admin/staff/employee-1",
    headers: { authorization: "Bearer admin-token" }, body: { actorUid: "forged" }
  });
  assert.equal(rejected.statusCode, 400);
  const accepted = await invoke(handler, {
    method: "DELETE", path: "/v1/admin/staff/employee-1",
    headers: { authorization: "Bearer admin-token" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, { actorUid: "verified-admin", targetUid: "employee-1" });
});


test("staff post moderation requires verified authentication and passes only verified actor identity", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-moderator" }),
    moderatePost: async args => { received = args; return { postId: args.postId, status: "hidden" }; }
  });
  const denied = await invoke(handler, {
    method: "PATCH", path: "/v1/staff/posts/post_identifier_001", body: { action: "hide" }
  });
  assert.equal(denied.statusCode, 401);
  const rejected = await invoke(handler, {
    method: "PATCH", path: "/v1/staff/posts/post_identifier_001",
    headers: { authorization: "Bearer moderator-token" },
    body: { action: "hide", uid: "forged" }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(received, undefined);
  const accepted = await invoke(handler, {
    method: "PATCH", path: "/v1/staff/posts/post_identifier_001",
    headers: { authorization: "Bearer moderator-token" },
    body: { action: "hide", note: "Policy violation" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.equal(received.uid, "verified-moderator");
  assert.equal(received.action, "hide");
});

test("health endpoint is public and reports API version", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => { throw new Error("must not be called"); } });
  const result = await invoke(handler);
  assert.equal(result.statusCode, 200);
  assert.deepEqual(result.json, { data: { status: "ok", apiVersion: "v1" } });
  assert.equal(result.headers["Cache-Control"], "no-store");
});

test("identity endpoint rejects requests without bearer token", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => ({ uid: "unexpected" }) });
  const result = await invoke(handler, { path: "/v1/me" });
  assert.equal(result.statusCode, 401);
  assert.equal(result.json.error.code, "unauthenticated");
});

test("identity endpoint verifies revoked-token status and returns only principal id", async () => {
  let checkRevoked = false;
  const handler = createApiHandler({
    verifyIdToken: async (_token, check) => {
      checkRevoked = check;
      return { uid: "mobster-user-123", email: "private@example.invalid" };
    }
  });
  const result = await invoke(handler, {
    path: "/v1/me",
    headers: { authorization: "Bearer test-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(checkRevoked, true);
  assert.deepEqual(result.json, { data: { principalId: "mobster-user-123", authenticated: true } });
  assert.equal(JSON.stringify(result.json).includes("private@example.invalid"), false);
});

test("identity endpoint rejects invalid tokens", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => { throw new Error("invalid"); } });
  const result = await invoke(handler, {
    path: "/v1/me",
    headers: { authorization: "Bearer bad-token" }
  });
  assert.equal(result.statusCode, 401);
});

test("owner post confirmation route requires authentication and returns owned post data", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-owner" }),
    getMyPost: async args => {
      received = args;
      return { postId: args.postId, type: "text", text: "confirmed" };
    }
  });
  const result = await invoke(handler, {
    method: "GET", path: "/v1/me/posts/post_identifier_001",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(received, { uid: "verified-owner", postId: "post_identifier_001" });
  assert.deepEqual(result.json.data, {
    postId: "post_identifier_001", type: "text", text: "confirmed"
  });
});

test("username claim requires authentication", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "unexpected" }),
    claimUsername: async () => ({ username: "unexpected" })
  });
  const result = await invoke(handler, {
    method: "POST",
    path: "/v1/me/username",
    body: { username: "alice_1" }
  });
  assert.equal(result.statusCode, 401);
});

test("username claim passes only the verified UID and requested handle to the service", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-uid", email: "private@example.invalid" }),
    claimUsername: async (value) => {
      args = value;
      return { username: "alice_1", visibility: "private", discoverable: false };
    }
  });
  const result = await invoke(handler, {
    method: "POST",
    path: "/v1/me/username",
    headers: { authorization: "Bearer valid-token" },
    body: { username: "Alice_1" }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(args, { uid: "verified-uid", requestedUsername: "Alice_1" });
  assert.deepEqual(result.json.data, { username: "alice_1", visibility: "private", discoverable: false });
  assert.equal(JSON.stringify(result.json).includes("private@example.invalid"), false);
});

test("username claim rejects extra request fields", async () => {
  let called = false;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-uid" }),
    claimUsername: async () => { called = true; }
  });
  const result = await invoke(handler, {
    method: "POST",
    path: "/v1/me/username",
    headers: { authorization: "Bearer valid-token" },
    body: { username: "alice_1", email: "private@example.invalid" }
  });
  assert.equal(result.statusCode, 400);
  assert.equal(called, false);
});

test("username conflicts return a stable conflict response", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-uid" }),
    claimUsername: async () => { throw new IdentityError("username_taken", "That username is already taken."); }
  });
  const result = await invoke(handler, {
    method: "POST",
    path: "/v1/me/username",
    headers: { authorization: "Bearer valid-token" },
    body: { username: "alice_1" }
  });
  assert.equal(result.statusCode, 409);
  assert.equal(result.json.error.code, "username_taken");
});

test("recommendation model sync requires verified authentication", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    getRecommendationModel: async () => ({ configured: false, enabled: false, model: null, updatedAt: null })
  });
  const denied = await invoke(handler, { path: "/v1/me/recommendation-model" });
  assert.equal(denied.statusCode, 401);
  const allowed = await invoke(handler, {
    path: "/v1/me/recommendation-model",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(allowed.statusCode, 200);
  assert.deepEqual(allowed.json.data, { configured: false, enabled: false, model: null, updatedAt: null });
});

test("recommendation model sync accepts only explicit consent and model fields", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    setRecommendationModel: async (value) => { args = value; return { enabled: value.enabled, model: value.model }; }
  });
  const result = await invoke(handler, {
    method: "PUT", path: "/v1/me/recommendation-model",
    headers: { authorization: "Bearer valid-token" },
    body: { enabled: true, model: null }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(args, { uid: "verified-user", enabled: true, model: null });

  const invalid = await invoke(handler, {
    method: "PUT", path: "/v1/me/recommendation-model",
    headers: { authorization: "Bearer valid-token" },
    body: { enabled: true, model: null, history: ["private"] }
  });
  assert.equal(invalid.statusCode, 400);
});

test("unknown routes return a stable not-found error", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => ({ uid: "unused" }) });
  const result = await invoke(handler, { path: "/v1/private-debug" });
  assert.equal(result.statusCode, 404);
  assert.equal(result.json.error.code, "not_found");
});

test("browser origins are denied unless explicitly allowlisted", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => ({}), allowedOrigins: ["https://app.example.com"] });
  const denied = await invoke(handler, { headers: { origin: "https://evil.example" } });
  assert.equal(denied.statusCode, 403);
  const allowed = await invoke(handler, { headers: { origin: "https://app.example.com" } });
  assert.equal(allowed.statusCode, 200);
  assert.equal(allowed.headers["Access-Control-Allow-Origin"], "https://app.example.com");
});


test("profile update requires verified identity and rejects private contact fields", async () => {
  let called = false;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-uid" }),
    updatePublicProfile: async ({ uid, patch }) => {
      called = true;
      assert.equal(uid, "verified-uid");
      assert.deepEqual(patch, { displayName: "Alice" });
      return { username: "alice_1", displayName: "Alice", bio: "", visibility: "private", discoverable: false };
    }
  });
  const unauthorized = await invoke(handler, { method: "PATCH", path: "/v1/me/profile", body: { displayName: "Alice" } });
  assert.equal(unauthorized.statusCode, 401);
  const rejected = await invoke(handler, {
    method: "PATCH", path: "/v1/me/profile",
    headers: { authorization: "Bearer valid-token" }, body: { displayName: "Alice", email: "private@example.invalid" }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(called, false);
  const accepted = await invoke(handler, {
    method: "PATCH", path: "/v1/me/profile",
    headers: { authorization: "Bearer valid-token" }, body: { displayName: "Alice" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.equal(called, true);
  assert.equal(JSON.stringify(accepted.json).includes("email"), false);
});

test("public profile lookup returns only discoverable profile data", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => { throw new Error("public lookup must not require auth"); },
    getPublicProfileByUsername: async ({ requestedUsername }) => ({
      username: requestedUsername, displayName: "Alice", visibility: "public", bio: "Creator"
    })
  });
  const result = await invoke(handler, { method: "GET", path: "/v1/profiles/alice_1" });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(result.json.data, { username: "alice_1", displayName: "Alice", visibility: "public", bio: "Creator" });
});


test("authenticated profile GET returns the caller's own profile through the service", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-uid" }),
    getCurrentPublicProfile: async ({ uid }) => ({
      username: "alice_1", displayName: "Alice", bio: "", visibility: "private", discoverable: false
    })
  });
  const result = await invoke(handler, {
    method: "GET", path: "/v1/me/profile", headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(result.json.data.visibility, "private");
  assert.equal(JSON.stringify(result.json).includes("email"), false);
});

test("social routes require authentication and use the verified UID",async()=>{
 let args;
 const handler=createApiHandler({verifyIdToken:async()=>({uid:"trusted",email:"private@example.invalid"}),followUser:async a=>(args=a,{status:"requested"})});
 const noAuth=await invoke(handler,{method:"POST",path:"/v1/profiles/bob_22/follow"});
 assert.equal(noAuth.statusCode,401);
 const ok=await invoke(handler,{method:"POST",path:"/v1/profiles/bob_22/follow",headers:{authorization:"Bearer token"}});
 assert.equal(ok.statusCode,200);
 assert.deepEqual(args,{uid:"trusted",requestedUsername:"bob_22"});
 assert.equal(JSON.stringify(ok.json).includes("private@example.invalid"),false);
});
test("report route rejects caller-supplied extra fields",async()=>{
 let called=false;
 const handler=createApiHandler({verifyIdToken:async()=>({uid:"trusted"}),reportUser:async()=>{called=true;return{status:"received"};}});
 const r=await invoke(handler,{method:"POST",path:"/v1/profiles/bob_22/report",headers:{authorization:"Bearer token"},body:{reason:"spam",email:"private@example.invalid"}});
 assert.equal(r.statusCode,400);assert.equal(called,false);
});

test("blocked-account inbox is authenticated and scoped to verified UID",async()=>{
 let requestedUid;
 const handler=createApiHandler({verifyIdToken:async()=>({uid:"verified"}),listBlockedUsers:async({uid})=>{requestedUid=uid;return{blocked:[]};}});
 const r=await invoke(handler,{method:"GET",path:"/v1/me/blocks",headers:{authorization:"Bearer token"}});
 assert.equal(r.statusCode,200);assert.equal(requestedUid,"verified");
});
test("following recommendation endpoint is authenticated and owner-scoped", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async (_token, checkRevoked) => {
      assert.equal(checkRevoked, true);
      return { uid: "verified-user" };
    },
    listFollowingUsers: async (value) => {
      args = value;
      return { followed: [{ username: "creator_1", displayName: "Creator" }] };
    }
  });
  const denied = await invoke(handler, { path: "/v1/me/following" });
  assert.equal(denied.statusCode, 401);
  const allowed = await invoke(handler, {
    path: "/v1/me/following",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(allowed.statusCode, 200);
  assert.deepEqual(args, { uid: "verified-user" });
  assert.deepEqual(allowed.json.data, {
    followed: [{ username: "creator_1", displayName: "Creator" }]
  });
});


test("profile picture API requires authentication and validates ownership through the service", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    setProfilePicture: async (args) => { received = args; return { photoPath: args.objectPath || "" }; }
  });
  const denied = await invoke(handler, { method: "PUT", path: "/v1/me/profile-picture", body: { objectPath: "x" } });
  assert.equal(denied.statusCode, 401);
  const invalid = await invoke(handler, {
    method: "PUT", path: "/v1/me/profile-picture",
    headers: { authorization: "Bearer valid-token" }, body: { objectPath: "x", uid: "attacker" }
  });
  assert.equal(invalid.statusCode, 400);
  assert.equal(received, undefined);
  const accepted = await invoke(handler, {
    method: "PUT", path: "/v1/me/profile-picture",
    headers: { authorization: "Bearer valid-token" },
    body: { objectPath: "profilePictures/verified-user/1234567890abcdef.jpg" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, { uid: "verified-user", objectPath: "profilePictures/verified-user/1234567890abcdef.jpg" });
  const removed = await invoke(handler, {
    method: "DELETE", path: "/v1/me/profile-picture",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(removed.statusCode, 200);
  assert.deepEqual(received, { uid: "verified-user", objectPath: null });
});

test("private account-profile sync derives all identity fields from verified token claims", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async (_token, checkRevoked) => {
      assert.equal(checkRevoked, true);
      return {
        uid: "trusted-account",
        email: "private@example.invalid",
        email_verified: true,
        name: "Verified Name",
        picture: "https://accounts.example.invalid/avatar"
      };
    },
    syncPrivateAccountProfile: async (args) => {
      received = args;
      return { synced: true };
    }
  });

  const denied = await invoke(handler, {
    method: "POST", path: "/v1/me/account-profile",
    body: { uid: "attacker", email: "attacker@example.invalid" }
  });
  assert.equal(denied.statusCode, 401);

  const rejectedBody = await invoke(handler, {
    method: "POST", path: "/v1/me/account-profile",
    headers: { authorization: "Bearer valid-token" },
    body: { uid: "attacker", email: "attacker@example.invalid" }
  });
  assert.equal(rejectedBody.statusCode, 400);
  assert.equal(received, undefined);

  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/me/account-profile",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, {
    uid: "trusted-account",
    claims: {
      uid: "trusted-account",
      email: "private@example.invalid",
      email_verified: true,
      name: "Verified Name",
      picture: "https://accounts.example.invalid/avatar"
    }
  });
  assert.deepEqual(accepted.json.data, { synced: true });
});


test("account deletion requires a recent verified sign-in and invokes only the authenticated UID", async () => {
  let received = null;
  let revokedCheck = false;
  const handler = createApiHandler({
    verifyIdToken: async (_token, checkRevoked) => {
      revokedCheck = checkRevoked;
      return { uid: "trusted-delete-user", auth_time: Math.floor(Date.now() / 1000) };
    },
    deleteAccount: async args => { received = args; return { deleted: true }; }
  });
  const missing = await invoke(handler, { method: "DELETE", path: "/v1/me/account" });
  assert.equal(missing.statusCode, 401);
  assert.equal(received, null);

  const success = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer fresh-token" }
  });
  assert.equal(success.statusCode, 200);
  assert.equal(revokedCheck, true);
  assert.deepEqual(received, { uid: "trusted-delete-user" });
  assert.deepEqual(success.json, { data: { deleted: true } });
});

test("account deletion rejects stale authentication and client-supplied identity", async () => {
  let deleted = false;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "trusted-delete-user", auth_time: 1 }),
    deleteAccount: async () => { deleted = true; }
  });
  const stale = await invoke(handler, {
    method: "DELETE", path: "/v1/me/account",
    headers: { authorization: "Bearer stale-token" }
  });
  assert.equal(stale.statusCode, 401);
  assert.equal(stale.json.error.code, "recent_login_required");

  const body = await invoke(handler, {
    method: "DELETE", path: "/v1/me/account",
    headers: { authorization: "Bearer stale-token" },
    body: { uid: "attacker" }
  });
  assert.equal(body.statusCode, 400);
  assert.equal(body.json.error.code, "invalid_request");

  for (const invalidBody of [[], "unexpected", 7]) {
    const invalid = await invoke(handler, {
      method: "DELETE", path: "/v1/me/account",
      headers: { authorization: "Bearer stale-token" },
      body: invalidBody
    });
    assert.equal(invalid.statusCode, 400);
    assert.equal(invalid.json.error.code, "invalid_request");
  }
  assert.equal(deleted, false);
});


test("account deletion retry accepts only a server-verified deletion job when the original token is stale", async () => {
  let deletedUid = null;
  const handler = createApiHandler({
    verifyIdToken: async () => ({
      uid: "retry-user",
      auth_time: 1
    }),
    verifyDeletionRetry: async token => {
      assert.equal(token, "prior-token");
      return { uid: "retry-user", auth_time: 1 };
    },
    deleteAccount: async ({ uid }) => { deletedUid = uid; return { deleted: true }; }
  });
  const result = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer prior-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(deletedUid, "retry-user");
});

test("account deletion retry can recover a revoked token only with an active server-side job", async () => {
  let deletedUid = null;
  const handler = createApiHandler({
    verifyIdToken: async () => { throw new Error("disabled account token"); },
    verifyDeletionRetry: async token => {
      assert.equal(token, "interrupted-token");
      return { uid: "interrupted-user", auth_time: 1 };
    },
    deleteAccount: async ({ uid }) => { deletedUid = uid; return { deleted: true }; }
  });
  const result = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer interrupted-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(deletedUid, "interrupted-user");
});

test("account deletion retry rejects when the server-side recovery marker is absent", async () => {
  let deleted = false;
  const handler = createApiHandler({
    verifyIdToken: async () => { throw new Error("revoked"); },
    verifyDeletionRetry: async () => { throw new Error("no deletion job"); },
    deleteAccount: async () => { deleted = true; }
  });
  const result = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer revoked-token" }
  });
  assert.equal(result.statusCode, 401);
  assert.equal(deleted, false);
});

test("account deletion returns conflict while another deletion lease is active", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "busy-user", auth_time: Math.floor(Date.now() / 1000) }),
    deleteAccount: async () => {
      const error = new Error("already running");
      error.code = "account_deletion_in_progress";
      throw error;
    }
  });
  const result = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer fresh-token" }
  });
  assert.equal(result.statusCode, 409);
  assert.equal(result.json.error.code, "account_deletion_in_progress");
});


test("account deletion lock blocks every authenticated Mobster API surface", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "deleting-user", auth_time: Math.floor(Date.now() / 1000) }),
    isAccountDeletionInProgress: async uid => {
      assert.equal(uid, "deleting-user");
      return true;
    },
    getRecommendationModel: async () => { throw new Error("must not be called"); },
    getCurrentPublicProfile: async () => { throw new Error("must not be called"); },
    getPublicProfileByUsername: async () => { throw new Error("must not be called"); },
    followUser: async () => { throw new Error("must not be called"); }
  });
  for (const path of [
    "/v1/me/recommendation-model",
    "/v1/me/profile",
    "/v1/profiles/alice_1",
    "/v1/profiles/alice_1/follow"
  ]) {
    const result = await invoke(handler, {
      method: path.endsWith("/follow") ? "POST" : "GET",
      path,
      headers: { authorization: "Bearer valid-token" }
    });
    assert.equal(result.statusCode, 423, path);
    assert.equal(result.json.error.code, "account_deletion_in_progress", path);
  }
});

test("account API fails closed when deletion state cannot be checked", async () => {
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "unknown-state-user", auth_time: Math.floor(Date.now() / 1000) }),
    isAccountDeletionInProgress: async () => { throw new Error("Firestore unavailable"); },
    getCurrentPublicProfile: async () => { throw new Error("must not be called"); }
  });
  const result = await invoke(handler, {
    method: "GET",
    path: "/v1/me/profile",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(result.statusCode, 503);
  assert.equal(result.json.error.code, "account_state_unavailable");
});


test("account deletion endpoint remains reachable while the account access lock is active", async () => {
  let deleteCalls = 0;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "deleting-user", auth_time: Math.floor(Date.now() / 1000) }),
    isAccountDeletionInProgress: async () => true,
    deleteAccount: async ({ uid }) => {
      assert.equal(uid, "deleting-user");
      deleteCalls += 1;
      return { deleted: true };
    }
  });
  const result = await invoke(handler, {
    method: "DELETE",
    path: "/v1/me/account",
    headers: { authorization: "Bearer fresh-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(deleteCalls, 1);
});


test("post publishing requires verified auth and rejects image/video fields", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    createPost: async value => { args = value; return { postId: value.postId, type: value.type }; }
  });
  const denied = await invoke(handler, {
    method: "POST", path: "/v1/me/posts",
    body: { type: "text", text: "hello", postId: "post_identifier_001" }
  });
  assert.equal(denied.statusCode, 401);

  const rejected = await invoke(handler, {
    method: "POST", path: "/v1/me/posts",
    headers: { authorization: "Bearer token" },
    body: { type: "text", text: "hello", postId: "post_identifier_001", imageUrl: "https://example.invalid/x.png" }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(args, undefined);

  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/me/posts",
    headers: { authorization: "Bearer token" },
    body: { type: "audio", text: "caption", title: "Track", artist: "Artist", rightsConfirmed: true, postId: "post_identifier_001" }
  });
  assert.equal(accepted.statusCode, 201);
  assert.deepEqual(args, {
    uid: "verified-user", type: "audio", text: "caption", title: "Track", artist: "Artist", rightsConfirmed: true,
    postId: "post_identifier_001", mediaPath: undefined
  });
});

test("post listing is authenticated, paginated and uses the path username", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "viewer" }),
    listPosts: async value => { args = value; return { posts: [], nextCursor: null }; }
  });
  const denied = await invoke(handler, { path: "/v1/profiles/creator_1/posts" });
  assert.equal(denied.statusCode, 401);
  const accepted = await invoke(handler, {
    path: "/v1/profiles/creator_1/posts",
    headers: { authorization: "Bearer token" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(args, {
    uid: "viewer", requestedUsername: "creator_1", cursor: null, limit: 20
  });
});

test("post deletion is owner-scoped by the verified UID", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-owner" }),
    deletePost: async value => { args = value; return { deleted: true }; }
  });
  const result = await invoke(handler, {
    method: "DELETE", path: "/v1/me/posts/post_identifier_001",
    headers: { authorization: "Bearer token" }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(args, { uid: "verified-owner", postId: "post_identifier_001" });
});


test("post reports require verified auth and reject extra request fields", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-reporter" }),
    reportPost: async value => { args = value; return { status: "received" }; }
  });
  const denied = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/report",
    body: { reason: "spam" }
  });
  assert.equal(denied.statusCode, 401);
  const rejected = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/report",
    headers: { authorization: "Bearer token" },
    body: { reason: "spam", authorUid: "forged" }
  });
  assert.equal(rejected.statusCode, 400);
  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/report",
    headers: { authorization: "Bearer token" },
    body: { reason: "spam", details: "Suspicious link" }
  });
  assert.equal(accepted.statusCode, 202);
  assert.deepEqual(args, {
    uid: "verified-reporter", postId: "post_identifier_001",
    reason: "spam", details: "Suspicious link"
  });
});


test("post audio URL endpoint requires auth and delegates by verified post ID", async () => {
  let args;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "viewer" }),
    getPostAudioUrl: async value => { args = value; return { url: "https://signed.example/audio", expiresAt: 123 }; }
  });
  const denied = await invoke(handler, { path: "/v1/posts/post_identifier_001/audio" });
  assert.equal(denied.statusCode, 401);
  const accepted = await invoke(handler, {
    path: "/v1/posts/post_identifier_001/audio",
    headers: { authorization: "Bearer token" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(args, { uid: "viewer", postId: "post_identifier_001" });
});

test("post audio URL endpoint requires authentication and passes only verified identity", async () => {
  let received = null;
  const handler = createApiHandler({
    verifyIdToken: async (_token, checkRevoked) => {
      assert.equal(checkRevoked, true);
      return { uid: "trusted-viewer" };
    },
    getPostAudioUrl: async args => {
      received = args;
      return { url: "https://signed.example/audio", expiresAt: 123456 };
    }
  });

  const denied = await invoke(handler, { path: "/v1/posts/post_identifier_001/audio" });
  assert.equal(denied.statusCode, 401);
  assert.equal(received, null);

  const wrongMethod = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/audio",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(wrongMethod.statusCode, 405);
  assert.equal(received, null);

  const accepted = await invoke(handler, {
    path: "/v1/posts/post_identifier_001/audio",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, { uid: "trusted-viewer", postId: "post_identifier_001" });
  assert.deepEqual(accepted.json.data, {
    url: "https://signed.example/audio", expiresAt: 123456
  });
});

test("following feed endpoint requires authentication and passes a bounded page request", async () => {
  let received = null;
  const handler = createApiHandler({
    verifyIdToken: async (_token, checkRevoked) => {
      assert.equal(checkRevoked, true);
      return { uid: "trusted-viewer" };
    },
    listFollowingPosts: async args => {
      received = args;
      return { posts: [], nextCursor: null };
    }
  });
  const denied = await invoke(handler, { path: "/v1/me/feed" });
  assert.equal(denied.statusCode, 401);
  assert.equal(received, null);

  const wrongMethod = await invoke(handler, {
    method: "POST", path: "/v1/me/feed",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(wrongMethod.statusCode, 405);
  assert.equal(received, null);

  const accepted = await invoke(handler, {
    path: "/v1/me/feed",
    headers: { authorization: "Bearer valid-token" },
    query: { cursor: "opaque_cursor", limit: "12" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, { uid: "trusted-viewer", cursor: "opaque_cursor", limit: 12 });
  assert.deepEqual(accepted.json.data, { posts: [], nextCursor: null });

  const invalidLimit = await invoke(handler, {
    path: "/v1/me/feed",
    headers: { authorization: "Bearer valid-token" },
    query: { limit: "31" }
  });
  assert.equal(invalidLimit.statusCode, 400);
});

test("post comment routes authenticate, validate payloads and delegate scoped operations", async () => {
  const calls = [];
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "trusted-viewer" }),
    listPostComments: async args => { calls.push(["list", args]); return { comments: [], nextCursor: null }; },
    createPostComment: async args => { calls.push(["create", args]); return { commentId: "comment_identifier_001", ...args }; },
    deletePostComment: async args => { calls.push(["delete", args]); return { deleted: true }; }
  });
  const denied = await invoke(handler, { path: "/v1/posts/post_identifier_001/comments" });
  assert.equal(denied.statusCode, 401);
  assert.equal(calls.length, 0);

  const listed = await invoke(handler, {
    path: "/v1/posts/post_identifier_001/comments",
    headers: { authorization: "Bearer valid-token" },
    query: { cursor: "opaque", limit: "12" }
  });
  assert.equal(listed.statusCode, 200);
  assert.deepEqual(calls[0], ["list", {
    uid: "trusted-viewer", postId: "post_identifier_001", cursor: "opaque", limit: 12
  }]);

  const invalid = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/comments",
    headers: { authorization: "Bearer valid-token" },
    body: { text: "Hello", authorUid: "spoofed" }
  });
  assert.equal(invalid.statusCode, 400);
  assert.equal(calls.length, 1);

  const created = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/comments",
    headers: { authorization: "Bearer valid-token" }, body: { text: "Hello", commentId: "comment_identifier_001" }
  });
  assert.equal(created.statusCode, 201);
  assert.deepEqual(calls[1], ["create", {
    uid: "trusted-viewer", postId: "post_identifier_001", text: "Hello", commentId: "comment_identifier_001"
  }]);

  const deleted = await invoke(handler, {
    method: "DELETE",
    path: "/v1/posts/post_identifier_001/comments/comment_identifier_001",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(deleted.statusCode, 200);
  assert.deepEqual(calls[2], ["delete", {
    uid: "trusted-viewer", postId: "post_identifier_001", commentId: "comment_identifier_001"
  }]);
});

test("post like endpoint requires auth and maps POST/DELETE to idempotent state changes", async () => {
  const received = [];
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "trusted-viewer" }),
    setPostLike: async args => {
      received.push(args);
      return { postId: args.postId, liked: args.liked, likeCount: args.liked ? 4 : 3 };
    }
  });
  const denied = await invoke(handler, { path: "/v1/posts/post_identifier_001/like" });
  assert.equal(denied.statusCode, 401);
  assert.equal(received.length, 0);

  const invalidBody = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/like",
    headers: { authorization: "Bearer valid-token" }, body: "unexpected"
  });
  assert.equal(invalidBody.statusCode, 400);
  assert.equal(received.length, 0);

  const liked = await invoke(handler, {
    method: "POST", path: "/v1/posts/post_identifier_001/like",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(liked.statusCode, 200);
  assert.deepEqual(received[0], {
    uid: "trusted-viewer", postId: "post_identifier_001", liked: true
  });

  const unliked = await invoke(handler, {
    method: "DELETE", path: "/v1/posts/post_identifier_001/like",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(unliked.statusCode, 200);
  assert.deepEqual(received[1], {
    uid: "trusted-viewer", postId: "post_identifier_001", liked: false
  });
});



test("notification inbox routes authenticate, paginate and restrict mutations to owned IDs", async () => {
  const calls = [];
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    listNotifications: async args => { calls.push(["list", args]); return { items: [], nextCursor: null, unreadCountInPage: 0 }; },
    markNotificationRead: async args => { calls.push(["read", args]); return { id: args.notificationId, read: args.read }; },
    deleteNotification: async args => { calls.push(["delete", args]); return { id: args.notificationId, deleted: true }; }
  });
  const denied = await invoke(handler, { path: "/v1/me/notifications" });
  assert.equal(denied.statusCode, 401);
  const page = await invoke(handler, {
    path: "/v1/me/notifications", headers: { authorization: "Bearer valid-token" },
    query: { limit: "10", cursor: "notification_0000001" }
  });
  assert.equal(page.statusCode, 200);
  assert.deepEqual(calls[0], ["list", { uid: "verified-user", cursor: "notification_0000001", limit: 10 }]);
  const invalid = await invoke(handler, {
    method: "PATCH", path: "/v1/me/notifications/notification_0000001",
    headers: { authorization: "Bearer valid-token" }, body: { read: true, recipientUid: "forged" }
  });
  assert.equal(invalid.statusCode, 400);
  const marked = await invoke(handler, {
    method: "PATCH", path: "/v1/me/notifications/notification_0000001",
    headers: { authorization: "Bearer valid-token" }, body: { read: true }
  });
  assert.equal(marked.statusCode, 200);
  assert.deepEqual(calls[1], ["read", { uid: "verified-user", notificationId: "notification_0000001", read: true }]);
  const removed = await invoke(handler, {
    method: "DELETE", path: "/v1/me/notifications/notification_0000001",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(removed.statusCode, 200);
  assert.deepEqual(calls[2], ["delete", { uid: "verified-user", notificationId: "notification_0000001" }]);
});


test("device registration and notification preferences use the authenticated account", async () => {
  const calls = [];
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-user" }),
    registerDevice: async args => { calls.push(["register", args]); return { deviceId: "a".repeat(64), registered: true }; },
    unregisterDevice: async args => { calls.push(["unregister", args]); return { deviceId: args.deviceId, deleted: true }; },
    getNotificationPreferences: async args => { calls.push(["getPreferences", args]); return { pushEnabled: true }; },
    updateNotificationPreferences: async args => { calls.push(["updatePreferences", args]); return { pushEnabled: false }; }
  });
  const registered = await invoke(handler, {
    method: "POST", path: "/v1/me/devices", headers: { authorization: "Bearer valid-token" },
    body: { token: "fcm:" + "x".repeat(160), platform: "android" }
  });
  assert.equal(registered.statusCode, 201);
  assert.equal(calls[0][1].uid, "verified-user");
  const removed = await invoke(handler, {
    method: "DELETE", path: "/v1/me/devices/" + "a".repeat(64),
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(removed.statusCode, 200);
  assert.equal(calls[1][1].uid, "verified-user");
  const preferences = await invoke(handler, {
    path: "/v1/me/notification-preferences", headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(preferences.statusCode, 200);
  const updated = await invoke(handler, {
    method: "PATCH", path: "/v1/me/notification-preferences",
    headers: { authorization: "Bearer valid-token" }, body: { pushEnabled: false }
  });
  assert.equal(updated.statusCode, 200);
  assert.deepEqual(calls[3][1], { uid: "verified-user", patch: { pushEnabled: false } });
});


test("discoverable user search is authenticated and forwards bounded query parameters", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    searchDiscoverableUsers: async args => { received = args; return { users: [], nextCursor: null }; }
  });
  const denied = await invoke(handler, { path: "/v1/discover/users", query: { q: "alice" } });
  assert.equal(denied.statusCode, 401);
  const invalid = await invoke(handler, {
    path: "/v1/discover/users", headers: { authorization: "Bearer valid-token" },
    query: { q: "alice", limit: "31" }
  });
  assert.equal(invalid.statusCode, 400);
  const found = await invoke(handler, {
    path: "/v1/discover/users", headers: { authorization: "Bearer valid-token" },
    query: { q: "ali", cursor: "previous-user", limit: "10" }
  });
  assert.equal(found.statusCode, 200);
  assert.deepEqual(received, { uid: "verified-viewer", query: "ali", cursor: "previous-user", limit: 10 });
});

test("profile and following feeds accept only supported post type filters", async () => {
  const handler = createApiHandler({ verifyIdToken: async () => ({ uid: "viewer" }),
    listPosts: async value => value, listFollowingPosts: async value => value });
  const badProfile = await invoke(handler, {
    path: "/v1/profiles/creator_1/posts", headers: { authorization: "Bearer token" },
    query: { type: "image" }
  });
  assert.equal(badProfile.statusCode, 400);
  const audioProfile = await invoke(handler, {
    path: "/v1/profiles/creator_1/posts", headers: { authorization: "Bearer token" },
    query: { type: "audio" }
  });
  assert.equal(audioProfile.statusCode, 200);
  assert.equal(JSON.parse(audioProfile.body).data.type, "audio");
  const audioFeed = await invoke(handler, {
    path: "/v1/me/feed", headers: { authorization: "Bearer token" },
    query: { type: "audio" }
  });
  assert.equal(audioFeed.statusCode, 200);
  assert.equal(JSON.parse(audioFeed.body).data.type, "audio");
});


test("Pulse routes require authentication and forward only the verified viewer identity", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    createPulseMoment: async args => {
      received = args;
      return { momentId: "moment_1", streamId: args.streamId, participantCount: 1 };
    },
    listActivePulseMoments: async args => {
      received = args;
      return { moments: [] };
    }
  });

  const denied = await invoke(handler, {
    method: "POST", path: "/v1/live/stream_1/pulse",
    body: { expression: "excited" }
  });
  assert.equal(denied.statusCode, 401);

  const created = await invoke(handler, {
    method: "POST", path: "/v1/live/stream_1/pulse",
    headers: { authorization: "Bearer viewer-token" },
    body: { expression: "excited", uid: "forged-user" }
  });
  assert.equal(created.statusCode, 400);
  assert.equal(received, undefined);

  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/live/stream_1/pulse",
    headers: { authorization: "Bearer viewer-token" },
    body: { expression: "excited", provider: "youtube", providerStreamId: "video_1" }
  });
  assert.equal(accepted.statusCode, 201);
  assert.equal(received.uid, "verified-viewer");
  assert.equal(received.streamId, "stream_1");
  assert.equal(received.expression, "excited");
  assert.equal(received.provider, "youtube");
  assert.equal(received.providerStreamId, "video_1");

  const state = await invoke(handler, {
    method: "GET", path: "/v1/live/stream_1/pulse",
    headers: { authorization: "Bearer viewer-token" }
  });
  assert.equal(state.statusCode, 200);
  assert.deepEqual(state.json.data.moments, []);
  assert.equal(received.uid, "verified-viewer");
});


test("Pulse join and withdrawal routes preserve the authenticated viewer identity", async () => {
  let joinedArgs;
  let leftArgs;
  const handler = createApiHandler({
    verifyIdToken: async token => token === "viewer-token" ? ({ uid: "verified-viewer" }) : null,
    joinPulseMoment: async args => {
      joinedArgs = args;
      return { momentId: args.momentId, streamId: args.streamId, participantCount: 2 };
    },
    leavePulseMoment: async args => {
      leftArgs = args;
      return { momentId: args.momentId, left: true };
    }
  });

  const joined = await invoke(handler, {
    method: "POST",
    path: "/v1/live/live_123/pulse/moment_456/join",
    headers: { authorization: "Bearer viewer-token" },
    body: { expression: "frustrated", provider: "youtube", providerStreamId: "video_1" }
  });
  assert.equal(joined.statusCode, 200);
  assert.deepEqual(joinedArgs, {
    uid: "verified-viewer",
    streamId: "live_123",
    momentId: "moment_456",
    provider: "youtube",
    providerStreamId: "video_1",
    expression: "frustrated"
  });

  const left = await invoke(handler, {
    method: "DELETE",
    path: "/v1/live/live_123/pulse/moment_456/participation",
    headers: { authorization: "Bearer viewer-token" }
  });
  assert.equal(left.statusCode, 200);
  assert.deepEqual(leftArgs, {
    uid: "verified-viewer",
    streamId: "live_123",
    momentId: "moment_456"
  });
});


test("username password exchange returns a verified Firebase email only after credential verification", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "unexpected" }),
    exchangeUsernamePassword: async args => {
      received = args;
      return { email: "owner@example.com" };
    }
  });
  const result = await invoke(handler, {
    method: "POST",
    path: "/v1/auth/username",
    body: { username: "creator_01", password: "a-long-password" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(result.json.data.email, "owner@example.com");
  assert.equal(received.username, "creator_01");
  assert.equal(received.password, "a-long-password");
});

test("username password exchange rejects extra fields and throttles without exposing account details", async () => {
  let calls = 0;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "unused" }),
    exchangeUsernamePassword: async () => { calls += 1; const error = new Error("Too many sign-in attempts."); error.code = "rate_limited"; throw error; }
  });
  const malformed = await invoke(handler, {
    method: "POST", path: "/v1/auth/username",
    body: { username: "creator_01", password: "secret", email: "private@example.com" }
  });
  assert.equal(malformed.statusCode, 400);
  assert.equal(calls, 0);
  const limited = await invoke(handler, {
    method: "POST", path: "/v1/auth/username",
    body: { username: "creator_01", password: "secret" }
  });
  assert.equal(limited.statusCode, 429);
  assert.equal(calls, 1);
});

test("verified contact email binding trusts only verified Firebase token claims", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-1", email: "owner@example.com", email_verified: false, auth_time: Math.floor(Date.now() / 1000) }),
    bindVerifiedContactEmail: async args => { received = args; return { verified: true }; }
  });
  const denied = await invoke(handler, {
    method: "POST", path: "/v1/me/contact-email",
    headers: { authorization: "Bearer firebase-token" }, body: {}
  });
  assert.equal(denied.statusCode, 403);
  assert.equal(received, undefined);
});

test("verified contact email binding never accepts a client-supplied address", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-2", email: "verified@example.com", email_verified: true, auth_time: Math.floor(Date.now() / 1000) }),
    bindVerifiedContactEmail: async args => { received = args; return { verified: true }; }
  });
  const malformed = await invoke(handler, {
    method: "POST", path: "/v1/me/contact-email",
    headers: { authorization: "Bearer firebase-token" },
    body: { email: "attacker-controlled@example.com" }
  });
  assert.equal(malformed.statusCode, 400);
  assert.equal(received, undefined);
  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/me/contact-email",
    headers: { authorization: "Bearer firebase-token" }, body: {}
  });
  assert.equal(accepted.statusCode, 200);
  assert.deepEqual(received, { uid: "account-2", email: "verified@example.com", emailVerified: true });
  assert.equal(JSON.stringify(accepted.json).includes("verified@example.com"), false);
});

test("contact email status is masked and scoped to the authenticated UID", async () => {
  let requestedUid;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-3" }),
    getContactEmail: async args => { requestedUid = args.uid; return { email: "private@example.com", verified: true, verifiedAt: "2026-01-01T00:00:00.000Z" }; }
  });
  const result = await invoke(handler, {
    path: "/v1/me/contact-email",
    headers: { authorization: "Bearer firebase-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(requestedUid, "account-3");
  assert.equal(result.json.data.verified, true);
  assert.equal(result.json.data.email, "p•••e@example.com");
  assert.equal(JSON.stringify(result.json).includes("private@example.com"), false);
});

test("username credential enrollment requires recent authentication and forwards only the verified UID", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-4", email_verified: true, auth_time: Math.floor(Date.now() / 1000) - 90000 }),
    enrollUsernamePassword: async args => { received = args; return { enrolled: true }; }
  });
  const denied = await invoke(handler, {
    method: "POST", path: "/v1/me/username-credential",
    headers: { authorization: "Bearer firebase-token" },
    body: { username: "creator_01", password: "long-password-here" }
  });
  assert.equal(denied.statusCode, 401);
  assert.equal(received, undefined);
});


test("username credential status exposes only enrollment metadata for the authenticated UID", async () => {
  let receivedUid;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-5" }),
    getUsernamePasswordStatus: async args => { receivedUid = args.uid; return { enrolled: true, username: "creator_05" }; }
  });
  const result = await invoke(handler, {
    path: "/v1/me/username-credential",
    headers: { authorization: "Bearer firebase-token" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(receivedUid, "account-5");
  assert.deepEqual(result.json.data, { enrolled: true, username: "creator_05" });
  assert.equal(JSON.stringify(result.json).includes("passwordHash"), false);
});

test("username password changes require recent authentication and pass only the verified UID", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "account-6", auth_time: Math.floor(Date.now() / 1000) }),
    updateUsernamePassword: async args => { received = args; return { updated: true, enrolled: true }; }
  });
  const result = await invoke(handler, {
    method: "PUT", path: "/v1/me/username-credential",
    headers: { authorization: "Bearer firebase-token" },
    body: { password: "a-new-unique-password" }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(received, { uid: "account-6", password: "a-new-unique-password" });
});


test("username credential enrollment uses the authenticated UID and verified email claim", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({
      uid: "account-7", email: "verified@example.com", email_verified: true,
      auth_time: Math.floor(Date.now() / 1000)
    }),
    enrollUsernamePassword: async args => { received = args; return { enrolled: true }; }
  });
  const result = await invoke(handler, {
    method: "POST", path: "/v1/me/username-credential",
    headers: { authorization: "Bearer firebase-token" },
    body: { username: "creator_07", password: "a-very-long-password" }
  });
  assert.equal(result.statusCode, 200);
  assert.deepEqual(received, {
    uid: "account-7", username: "creator_07",
    password: "a-very-long-password", verifiedEmail: "verified@example.com"
  });
});


test("creator video upload endpoints require verified Mobster identity and use server-derived UID", async () => {
  let created, listed;
  const handler = createApiHandler({
    verifyIdToken: async token => token === "valid" ? ({ uid: "verified-creator" }) : Promise.reject(new Error("bad token")),
    createCreatorMedia: async args => { created = args; return { mediaId: "media-1", objectPath: "creatorMedia/verified-creator/media-1/source" }; },
    listMyCreatorMedia: async args => { listed = args; return { items: [] }; }
  });
  const denied = await invoke(handler, { method: "POST", path: "/v1/me/creator-media", body: {} });
  assert.equal(denied.statusCode, 401);
  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/me/creator-media",
    headers: { authorization: "Bearer valid" },
    body: { title: "Video", rightsBasis: "owns", rightsAccepted: true }
  });
  assert.equal(accepted.statusCode, 201);
  assert.equal(created.uid, "verified-creator");
  assert.equal(created.input.title, "Video");
  const page = await invoke(handler, {
    method: "GET", path: "/v1/me/creator-media",
    headers: { authorization: "Bearer valid" }, query: { limit: "12" }
  });
  assert.equal(page.statusCode, 200);
  assert.equal(listed.uid, "verified-creator");
  assert.equal(listed.limit, 12);
});

test("creator video upload completion does not accept client-supplied metadata", async () => {
  let completed;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-creator" }),
    markCreatorMediaUploaded: async args => { completed = args; return { uploadState: "uploaded" }; }
  });
  const rejected = await invoke(handler, {
    method: "POST", path: "/v1/me/creator-media/123e4567-e89b-12d3-a456-426614174000/complete",
    headers: { authorization: "Bearer valid" }, body: { sizeBytes: 1, contentType: "video/mp4" }
  });
  assert.equal(rejected.statusCode, 400);
  assert.equal(completed, undefined);
  const accepted = await invoke(handler, {
    method: "POST", path: "/v1/me/creator-media/123e4567-e89b-12d3-a456-426614174000/complete",
    headers: { authorization: "Bearer valid" }
  });
  assert.equal(accepted.statusCode, 200);
  assert.equal(completed.uid, "verified-creator");
  assert.equal(completed.mediaId, "123e4567-e89b-12d3-a456-426614174000");
});


test("creator media discovery requires a Mobster identity and uses bounded cursors", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    listDiscoverableCreatorMedia: async args => {
      received = args;
      return { items: [], nextCursor: null };
    }
  });
  const denied = await invoke(handler, { path: "/v1/discover/creator-media" });
  assert.equal(denied.statusCode, 401);
  const result = await invoke(handler, {
    path: "/v1/discover/creator-media",
    headers: { authorization: "Bearer valid" },
    query: { limit: "12", cursor: "123e4567-e89b-12d3-a456-426614174000" }
  });
  assert.equal(result.statusCode, 200);
  assert.equal(received.uid, "verified-viewer");
  assert.equal(received.limit, 12);
  assert.equal(received.cursor, "123e4567-e89b-12d3-a456-426614174000");
});


test("creator video playback URL is issued only for the verified viewer", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-viewer" }),
    getCreatorMediaPlaybackUrl: async args => {
      received = args;
      return { mediaId: args.mediaId, url: "https://storage.example/signed", expiresAt: "2030-01-01T00:10:00.000Z" };
    }
  });
  const denied = await invoke(handler, {
    path: "/v1/creator-media/123e4567-e89b-12d3-a456-426614174000/playback"
  });
  assert.equal(denied.statusCode, 401);
  const allowed = await invoke(handler, {
    path: "/v1/creator-media/123e4567-e89b-12d3-a456-426614174000/playback",
    headers: { authorization: "Bearer valid" }
  });
  assert.equal(allowed.statusCode, 200);
  assert.equal(received.uid, "verified-viewer");
  assert.equal(received.mediaId, "123e4567-e89b-12d3-a456-426614174000");
});


test("creator video moderation routes pass only the verified staff identity", async () => {
  let listed, moderated;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-moderator", admin: true }),
    listCreatorMediaModerationQueue: async args => { listed = args; return { items: [] }; },
    moderateCreatorMedia: async args => { moderated = args; return { mediaId: args.mediaId, moderationState: args.decision }; }
  });
  const queue = await invoke(handler, {
    path: "/v1/staff/creator-media",
    headers: { authorization: "Bearer staff" },
    query: { limit: "10" }
  });
  assert.equal(queue.statusCode, 200);
  assert.equal(listed.uid, "verified-moderator");
  assert.equal(listed.limit, 10);
  const update = await invoke(handler, {
    method: "PATCH",
    path: "/v1/staff/creator-media/123e4567-e89b-12d3-a456-426614174000",
    headers: { authorization: "Bearer staff" },
    body: { decision: "approved", note: "Policy review passed." }
  });
  assert.equal(update.statusCode, 200);
  assert.equal(moderated.uid, "verified-moderator");
  assert.equal(moderated.decision, "approved");
  assert.equal(moderated.note, "Policy review passed.");
});

test("creator media rights review uses its own staff permission route", async () => {
  let reviewed;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-rights-reviewer" }),
    reviewCreatorMediaRights: async args => {
      reviewed = args;
      return { mediaId: args.mediaId, rightsState: args.decision };
    }
  });
  const response = await invoke(handler, {
    method: "PATCH",
    path: "/v1/staff/creator-media/123e4567-e89b-12d3-a456-426614174000/rights",
    headers: { authorization: "Bearer staff" },
    body: { decision: "cleared", note: "Ownership evidence reviewed." }
  });
  assert.equal(response.statusCode, 200);
  assert.equal(reviewed.uid, "verified-rights-reviewer");
  assert.equal(reviewed.decision, "cleared");
  assert.equal(reviewed.note, "Ownership evidence reviewed.");
});

test("creator media safety review requires evidence and forwards the verified staff identity", async () => {
  let reviewed;
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-safety-reviewer" }),
    reviewCreatorMediaSafety: async args => {
      reviewed = args;
      return { mediaId: args.mediaId, safetyState: args.decision };
    }
  });
  const invalid = await invoke(handler, {
    method: "PATCH",
    path: "/v1/staff/creator-media/123e4567-e89b-12d3-a456-426614174000/safety",
    headers: { authorization: "Bearer staff" },
    body: { decision: "clean" }
  });
  assert.equal(invalid.statusCode, 400);
  const response = await invoke(handler, {
    method: "PATCH",
    path: "/v1/staff/creator-media/123e4567-e89b-12d3-a456-426614174000/safety",
    headers: { authorization: "Bearer staff" },
    body: { decision: "clean", evidenceRef: "scanner-report-2026-0001", note: "External scan reviewed." }
  });
  assert.equal(response.statusCode, 200);
  assert.equal(reviewed.uid, "verified-safety-reviewer");
  assert.equal(reviewed.decision, "clean");
  assert.equal(reviewed.evidenceRef, "scanner-report-2026-0001");
});

test("creator media rights and safety review queues use the authenticated staff identity", async () => {
  const requested = [];
  const handler = createApiHandler({
    verifyIdToken: async () => ({ uid: "verified-reviewer" }),
    listCreatorMediaGateReviewQueue: async args => {
      requested.push(args);
      return { items: [] };
    }
  });
  for (const gate of ["rights", "safety"]) {
    const response = await invoke(handler, {
      method: "GET",
      path: "/v1/staff/creator-media/" + gate,
      headers: { authorization: "Bearer staff" },
      query: { limit: "12" }
    });
    assert.equal(response.statusCode, 200);
  }
  assert.deepEqual(requested.map(item => [item.uid, item.gate, item.limit]), [
    ["verified-reviewer", "rights", 12],
    ["verified-reviewer", "safety", 12]
  ]);
});


test("profile creator media requires auth and rejects multi-segment usernames", async () => {
  let received;
  const handler = createApiHandler({
    verifyIdToken: async token => {
      assert.equal(token, "valid-token");
      return { uid: "verified-viewer" };
    },
    listProfileCreatorMedia: async args => {
      received = args;
      return { items: [], nextCursor: null };
    }
  });

  const denied = await invoke(handler, { path: "/v1/profiles/creator/creator-media" });
  assert.equal(denied.statusCode, 401);

  const malformed = await invoke(handler, {
    path: "/v1/profiles/creator/extra/creator-media",
    headers: { authorization: "Bearer valid-token" }
  });
  assert.equal(malformed.statusCode, 404);

  const allowed = await invoke(handler, {
    path: "/v1/profiles/creator/creator-media",
    headers: { authorization: "Bearer valid-token" },
    query: { limit: "10" }
  });
  assert.equal(allowed.statusCode, 200);
  assert.equal(received.uid, "verified-viewer");
  assert.equal(received.username, "creator");
  assert.equal(received.limit, 10);
  assert.deepEqual(allowed.json.data.items, []);
});
