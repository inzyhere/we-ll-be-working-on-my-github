const test=require("node:test"),assert=require("node:assert/strict");
const {followUser,respondToFollowRequest,blockUser,unblockUser,listFollowRequests,listFollowingUsers,reportUser}=require("./social");
function fakeDb(seed={}){const docs=new Map(Object.entries(seed));let id=0;const db={docs,collection(c){return{doc(n){const path=c+"/"+n;return{path,async get(){const d=docs.get(path);return{exists:d!==undefined,data:()=>d};}};},where(field,op,value){const filters=[[field,value]];const query={where(nextField,nextOp,nextValue){filters.push([nextField,nextValue]);return query;},limit(max){return{async get(){const out=[];for(const[p,d]of docs)if(p.startsWith(c+"/")&&filters.every(([f,v])=>d[f]===v)&&out.length<max)out.push({data:()=>d});return{docs:out};}};}};return query;},async add(v){const p=c+"/auto"+(++id);docs.set(p,v);return{path:p};}};},async getAll(...refs){return refs.map(r=>{const d=docs.get(r.path);return{exists:d!==undefined,data:()=>d};});},async runTransaction(fn){const writes=[],tx={async get(r){const d=docs.get(r.path);return{exists:d!==undefined,data:()=>d};},create(r,v){writes.push(["create",r.path,v]);},delete(r){writes.push(["delete",r.path]);}};const result=await fn(tx);for(const[k,p,v]of writes){if(k==="delete")docs.delete(p);else{if(docs.has(p))throw Error("already exists");docs.set(p,v);}}return result;}};return db;}
const seed=(visibility="public")=>({"usernameReservations/alice_1":{uid:"alice"},"usernameReservations/bob_22":{uid:"bob"},"publicProfiles/alice":{username:"alice_1",displayName:"Alice",visibility:"public",discoverable:true},"publicProfiles/bob":{username:"bob_22",displayName:"Bob",visibility,discoverable:true}});
test("public follow creates a follow edge",async()=>{const db=fakeDb(seed());assert.deepEqual(await followUser({db,uid:"alice",requestedUsername:"bob_22"}),{status:"following"});assert.ok(db.docs.has("followEdges/alice__bob"));assert.equal(db.docs.get("notifications/undefined").recipientUid,"bob");assert.equal(db.docs.get("notifications/undefined").type,"new_follower");assert.equal(db.docs.get("notifications/undefined").actorUsername,"alice_1");});
test("private follow creates a pending request",async()=>{const db=fakeDb(seed("private"));assert.deepEqual(await followUser({db,uid:"alice",requestedUsername:"bob_22"}),{status:"requested"});assert.ok(db.docs.has("followRequests/bob__alice"));assert.equal(db.docs.has("followEdges/alice__bob"),false);assert.equal(db.docs.get("notifications/undefined").type,"follow_request");});
test("private profile owner can accept a pending request",async()=>{const db=fakeDb({...seed("private"),"followRequests/bob__alice":{requesterUid:"alice",targetUid:"bob"}});assert.deepEqual(await respondToFollowRequest({db,uid:"bob",requesterUsername:"alice_1",decision:"accept"}),{status:"following"});assert.ok(db.docs.has("followEdges/alice__bob"));assert.equal(db.docs.has("followRequests/bob__alice"),false);assert.equal(db.docs.get("notifications/undefined").type,"follow_accepted");});
test("block removes both directions of follows and requests",async()=>{const db=fakeDb({...seed(),"followEdges/alice__bob":{},"followEdges/bob__alice":{},"followRequests/alice__bob":{},"followRequests/bob__alice":{}});await blockUser({db,uid:"alice",requestedUsername:"bob_22"});for(const p of["followEdges/alice__bob","followEdges/bob__alice","followRequests/alice__bob","followRequests/bob__alice"])assert.equal(db.docs.has(p),false);await assert.rejects(followUser({db,uid:"bob",requestedUsername:"alice_1"}),e=>e.code==="interaction_unavailable");});
test("unblock removes only the caller's block",async()=>{const db=fakeDb({...seed(),"blockEdges/alice__bob":{},"blockEdges/bob__alice":{}});await unblockUser({db,uid:"alice",requestedUsername:"bob_22"});assert.equal(db.docs.has("blockEdges/alice__bob"),false);assert.equal(db.docs.has("blockEdges/bob__alice"),true);});
test("follow request inbox exposes minimal profile data",async()=>{const db=fakeDb({...seed("private"),"followRequests/bob__alice":{requesterUid:"alice",targetUid:"bob"}});assert.deepEqual(await listFollowRequests({db,uid:"bob"}),{requests:[{username:"alice_1",displayName:"Alice",requestedAt:null}]});});
test("report stores private moderation data and validates reason",async()=>{const db=fakeDb(seed());assert.deepEqual(await reportUser({db,uid:"alice",requestedUsername:"bob_22",reason:"spam"}),{status:"received"});const r=[...db.docs.entries()].find(([p])=>p.startsWith("userReports/"))[1];assert.equal(r.reportedUid,"bob");assert.equal(r.status,"open");await assert.rejects(reportUser({db,uid:"alice",requestedUsername:"bob_22",reason:"bad"}),e=>e.code==="invalid_report_reason");});

test("blocked account list returns only the caller's blocked public handles",async()=>{
 const db=fakeDb({...seed(),"blockEdges/alice__bob":{blockerUid:"alice",blockedUid:"bob"},"blockEdges/bob__alice":{blockerUid:"bob",blockedUid:"alice"}});
 const {listBlockedUsers}=require("./social");
 assert.deepEqual(await listBlockedUsers({db,uid:"alice"}),{blocked:[{username:"bob_22",displayName:"Bob"}]});
});

test("following recommendations expose only current, unblocked followed handles",async()=>{
 const {listFollowingUsers}=require("./social");
 const db=fakeDb({...seed(),
  "followEdges/alice__bob":{followerUid:"alice",followedUid:"bob"},
  "followEdges/alice__charlie":{followerUid:"alice",followedUid:"charlie"},
  "publicProfiles/charlie":{username:"charlie_3",displayName:"Charlie"},
  "blockEdges/alice__charlie":{blockerUid:"alice",blockedUid:"charlie"}
 });
 assert.deepEqual(await listFollowingUsers({db,uid:"alice"}),{
  followed:[{username:"bob_22",displayName:"Bob"}]
 });
});

test("following recommendation snapshot batches reads and omits either-direction blocks",async()=>{
 const db=fakeDb({
  "followEdges/alice__bob":{followerUid:"alice",followedUid:"bob"},
  "followEdges/alice__carol":{followerUid:"alice",followedUid:"carol"},
  "followEdges/alice__missing":{followerUid:"alice",followedUid:"missing"},
  "publicProfiles/bob":{username:"bob_22",displayName:"Bob"},
  "publicProfiles/carol":{username:"carol_3",displayName:"Carol"},
  "blockEdges/alice__carol":{blockerUid:"alice",blockedUid:"carol"}
 });
 assert.deepEqual(await listFollowingUsers({db,uid:"alice"}),{
  followed:[{username:"bob_22",displayName:"Bob"}]
 });
 assert.deepEqual(await listFollowingUsers({db,uid:"alice"}),{
  followed:[{username:"bob_22",displayName:"Bob"}]
 });
});

test("following snapshot also omits people who blocked the caller",async()=>{
 const db=fakeDb({
  "followEdges/alice__bob":{followerUid:"alice",followedUid:"bob"},
  "blockEdges/bob__alice":{blockerUid:"bob",blockedUid:"alice"}
 });
 assert.deepEqual(await listFollowingUsers({db,uid:"alice"}),{followed:[]});
});


test("follow requests require discoverability while private discoverable profiles remain followable", async () => {
  const privateDb = fakeDb(seed("private"));
  assert.deepEqual(
    await followUser({ db: privateDb, uid: "alice", requestedUsername: "bob_22" }),
    { status: "requested" }
  );
  const hiddenDb = fakeDb(seed("private"));
  hiddenDb.docs.get("publicProfiles/bob").discoverable = false;
  await assert.rejects(
    followUser({ db: hiddenDb, uid: "alice", requestedUsername: "bob_22" }),
    error => error.code === "profile_not_found"
  );
});


test("social actions reject stale username reservations that no longer match the profile", async () => {
  const db = fakeDb(seed());
  db.docs.get("publicProfiles/bob").username = "different_handle";
  await assert.rejects(
    followUser({ db, uid: "alice", requestedUsername: "bob_22" }),
    error => error.code === "profile_not_found"
  );
});


test("follow inbox omits requests when either side has blocked the other", async () => {
  const { listFollowRequests } = require("./social");
  const ownerBlocked = fakeDb({
    ...seed("private"),
    "followRequests/bob__alice": { requesterUid: "alice", targetUid: "bob" },
    "blockEdges/bob__alice": { blockerUid: "bob", blockedUid: "alice" }
  });
  assert.deepEqual(await listFollowRequests({ db: ownerBlocked, uid: "bob" }), { requests: [] });

  const requesterBlocked = fakeDb({
    ...seed("private"),
    "followRequests/bob__alice": { requesterUid: "alice", targetUid: "bob" },
    "blockEdges/alice__bob": { blockerUid: "alice", blockedUid: "bob" }
  });
  assert.deepEqual(await listFollowRequests({ db: requesterBlocked, uid: "bob" }), { requests: [] });
});


test("social actions reject targets with active account deletion jobs", async () => {
  const db = fakeDb({
    ...seed(),
    "accountDeletionJobs/bob": {
      status: "in_progress", leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    followUser({ db, uid: "alice", requestedUsername: "bob_22" }),
    error => error.code === "profile_not_found"
  );
});


test("social mutations cannot create new edges or reports after the actor starts deletion", async () => {
  const db = fakeDb({
    ...seed(),
    "accountDeletionJobs/alice": {
      status: "in_progress",
      leaseUntil: new Date(Date.now() + 60_000)
    }
  });
  await assert.rejects(
    followUser({ db, uid: "alice", requestedUsername: "bob_22" }),
    error => error.code === "account_deletion_in_progress"
  );
  await assert.rejects(
    reportUser({ db, uid: "alice", requestedUsername: "bob_22", reason: "spam" }),
    error => error.code === "account_deletion_in_progress"
  );
  assert.equal(db.docs.has("followEdges/alice__bob"), false);
  assert.equal([...db.docs.keys()].some(key => key.startsWith("userReports/")), false);
});
