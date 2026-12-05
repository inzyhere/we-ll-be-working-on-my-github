const { FieldValue } = require("firebase-admin/firestore");
const { IdentityError, normalizeUsername } = require("./identity");
const REPORT_REASONS = new Set(["spam","harassment","impersonation","harmful_content","other"]);
const fail=(code,message)=>new IdentityError(code,message);
async function assertSocialActorActive(tx,db,uid){const deletion=await tx.get(db.collection("accountDeletionJobs").doc(uid));const state=deletion.exists?deletion.data():null;if(state&&(state.status!=="retryable"||state.recoveryFailed===true))throw fail("account_deletion_in_progress","This account is being deleted.");}
function refs(db,a,b){return{follow:db.collection("followEdges").doc(a+"__"+b),reverseFollow:db.collection("followEdges").doc(b+"__"+a),request:db.collection("followRequests").doc(b+"__"+a),reverseRequest:db.collection("followRequests").doc(a+"__"+b),block:db.collection("blockEdges").doc(a+"__"+b),reverseBlock:db.collection("blockEdges").doc(b+"__"+a)};}
async function targetFor(tx,db,value){const username=normalizeUsername(value),reservation=await tx.get(db.collection("usernameReservations").doc(username));if(!reservation.exists||typeof reservation.data().uid!=="string")throw fail("profile_not_found","Profile not found.");const uid=reservation.data().uid,profile=await tx.get(db.collection("publicProfiles").doc(uid));if(!profile.exists||profile.data().username!==username)throw fail("profile_not_found","Profile not found.");const deletion=await tx.get(db.collection("accountDeletionJobs").doc(uid));const state=deletion.exists?deletion.data():null;if(state&&(state.status!=="retryable"||state.recoveryFailed===true))throw fail("profile_not_found","Profile not found.");return{uid,username,profile:profile.data()};}
async function followUser({db,uid,requestedUsername}){if(!uid)throw fail("unauthenticated","Sign in is required.");const notificationRef=db.collection("notifications").doc();return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requestedUsername);if(t.uid===uid)throw fail("cannot_follow_self","You cannot follow your own account.");if(t.profile.discoverable!==true)throw fail("profile_not_found","Profile not found.");const r=refs(db,uid,t.uid),[b,rb,e,q,actorProfile]=await Promise.all([tx.get(r.block),tx.get(r.reverseBlock),tx.get(r.follow),tx.get(r.request),tx.get(db.collection("publicProfiles").doc(uid))]);if(b.exists||rb.exists)throw fail("interaction_unavailable","This account is unavailable.");if(e.exists)return{status:"following"};if(t.profile.visibility!=="public"){if(!q.exists){tx.create(r.request,{requesterUid:uid,targetUid:t.uid,createdAt:FieldValue.serverTimestamp()});tx.create(notificationRef,{recipientUid:t.uid,actorUid:uid,actorUsername:actorProfile.exists?actorProfile.data().username:null,actorDisplayName:actorProfile.exists?actorProfile.data().displayName:null,type:"follow_request",createdAt:FieldValue.serverTimestamp(),readAt:null});}return{status:"requested"};}tx.create(r.follow,{followerUid:uid,followedUid:t.uid,createdAt:FieldValue.serverTimestamp()});tx.create(notificationRef,{recipientUid:t.uid,actorUid:uid,actorUsername:actorProfile.exists?actorProfile.data().username:null,actorDisplayName:actorProfile.exists?actorProfile.data().displayName:null,type:"new_follower",createdAt:FieldValue.serverTimestamp(),readAt:null});if(q.exists)tx.delete(r.request);return{status:"following"};});}
async function unfollowUser({db,uid,requestedUsername}){if(!uid)throw fail("unauthenticated","Sign in is required.");return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requestedUsername);if(t.uid===uid)throw fail("cannot_follow_self","Invalid account.");const r=refs(db,uid,t.uid),[e,q]=await Promise.all([tx.get(r.follow),tx.get(r.request)]);if(e.exists)tx.delete(r.follow);if(q.exists)tx.delete(r.request);return{status:"not_following"};});}
async function respondToFollowRequest({db,uid,requesterUsername,decision}){if(!uid)throw fail("unauthenticated","Sign in is required.");if(!["accept","decline"].includes(decision))throw fail("invalid_decision","Choose accept or decline.");const notificationRef=db.collection("notifications").doc();return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requesterUsername);if(t.uid===uid)throw fail("invalid_decision","Invalid follow request.");const r=refs(db,t.uid,uid),[q,b,rb,actorProfile]=await Promise.all([tx.get(r.request),tx.get(r.block),tx.get(r.reverseBlock),tx.get(db.collection("publicProfiles").doc(uid))]);if(!q.exists)throw fail("follow_request_not_found","Follow request not found.");if(b.exists||rb.exists)throw fail("interaction_unavailable","This account is unavailable.");if(decision==="accept"){const e=await tx.get(r.follow);if(!e.exists)tx.create(r.follow,{followerUid:t.uid,followedUid:uid,createdAt:FieldValue.serverTimestamp()});tx.create(notificationRef,{recipientUid:t.uid,actorUid:uid,actorUsername:actorProfile.exists?actorProfile.data().username:null,actorDisplayName:actorProfile.exists?actorProfile.data().displayName:null,type:"follow_accepted",createdAt:FieldValue.serverTimestamp(),readAt:null});}tx.delete(r.request);return{status:decision==="accept"?"following":"declined"};});}
async function listFollowRequests({ db, uid }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  const snapshot = await db.collection("followRequests")
    .where("targetUid", "==", uid)
    .limit(100)
    .get();
  const rows = snapshot.docs
    .map(item => item.data())
    .filter(data => typeof data.requesterUid === "string" && data.requesterUid !== uid);
  if (!rows.length) return { requests: [] };

  // Batch profile and both-direction block reads instead of issuing two
  // sequential reads per request. This keeps the inbox responsive at its cap.
  const requesterUids = [...new Set(rows.map(row => row.requesterUid))];
  const profileRefs = requesterUids.map(requesterUid =>
    db.collection("publicProfiles").doc(requesterUid));
  const blockRefs = requesterUids.flatMap(requesterUid => [
    db.collection("blockEdges").doc(uid + "__" + requesterUid),
    db.collection("blockEdges").doc(requesterUid + "__" + uid)
  ]);
  const [profiles, blocks] = await Promise.all([
    db.getAll(...profileRefs),
    db.getAll(...blockRefs)
  ]);
  const profileByUid = new Map(requesterUids.map((requesterUid, index) =>
    [requesterUid, profiles[index]]));
  const blocked = new Set();
  requesterUids.forEach((requesterUid, index) => {
    if (blocks[index * 2]?.exists || blocks[index * 2 + 1]?.exists) {
      blocked.add(requesterUid);
    }
  });

  const requests = [];
  for (const row of rows) {
    if (blocked.has(row.requesterUid)) continue;
    const profile = profileByUid.get(row.requesterUid);
    if (!profile?.exists) continue;
    const data = profile.data();
    if (typeof data.username !== "string" || !data.username) continue;
    requests.push({
      username: data.username,
      displayName: typeof data.displayName === "string" ? data.displayName : "",
      requestedAt: row.createdAt && typeof row.createdAt.toDate === "function"
        ? row.createdAt.toDate().toISOString()
        : null
    });
  }
  return { requests };
}
async function blockUser({db,uid,requestedUsername}){if(!uid)throw fail("unauthenticated","Sign in is required.");return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requestedUsername);if(t.uid===uid)throw fail("cannot_block_self","You cannot block your own account.");const r=refs(db,uid,t.uid),s=await Promise.all([r.block,r.reverseBlock,r.follow,r.reverseFollow,r.request,r.reverseRequest].map(x=>tx.get(x)));if(!s[0].exists)tx.create(r.block,{blockerUid:uid,blockedUid:t.uid,createdAt:FieldValue.serverTimestamp()});const refsToDelete=[r.block,r.reverseBlock,r.follow,r.reverseFollow,r.request,r.reverseRequest];for(let i=2;i<6;i++)if(s[i].exists)tx.delete(refsToDelete[i]);return{status:"blocked"};});}
async function unblockUser({db,uid,requestedUsername}){if(!uid)throw fail("unauthenticated","Sign in is required.");return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requestedUsername);if(t.uid===uid)throw fail("cannot_block_self","Invalid account.");const r=db.collection("blockEdges").doc(uid+"__"+t.uid),s=await tx.get(r);if(s.exists)tx.delete(r);return{status:"unblocked"};});}
async function reportUser({db,uid,requestedUsername,reason,details=""}){if(!uid)throw fail("unauthenticated","Sign in is required.");if(typeof reason!=="string"||!REPORT_REASONS.has(reason))throw fail("invalid_report_reason","Choose a valid report reason.");if(typeof details!=="string"||details.trim().length>500)throw fail("invalid_report_details","Report details must be 500 characters or fewer.");return db.runTransaction(async tx=>{await assertSocialActorActive(tx,db,uid);const t=await targetFor(tx,db,requestedUsername);if(t.uid===uid)throw fail("cannot_report_self","You cannot report your own account.");tx.create(db.collection("userReports").doc(),{reporterUid:uid,reportedUid:t.uid,reason,details:details.trim(),status:"open",createdAt:FieldValue.serverTimestamp()});return{status:"received"};});}

async function listFollowingUsers({ db, uid }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");

  // Read relationship edges in bounded batches, not three Firestore reads per
  // followed account. This endpoint is refreshed infrequently by the client.
  const [follows, blockedByMe, blockedMe] = await Promise.all([
    db.collection("followEdges").where("followerUid", "==", uid).limit(200).get(),
    db.collection("blockEdges").where("blockerUid", "==", uid).limit(200).get(),
    db.collection("blockEdges").where("blockedUid", "==", uid).limit(200).get()
  ]);
  const blocked = new Set();
  for (const row of blockedByMe.docs) {
    const target = row.data().blockedUid;
    if (typeof target === "string") blocked.add(target);
  }
  for (const row of blockedMe.docs) {
    const target = row.data().blockerUid;
    if (typeof target === "string") blocked.add(target);
  }

  const targets = [...new Set(follows.docs.map(row => row.data().followedUid)
    .filter(target => typeof target === "string" && target !== uid && !blocked.has(target)))];
  if (!targets.length) return { followed: [] };

  const profileRefs = targets.map(target => db.collection("publicProfiles").doc(target));
  const profiles = await db.getAll(...profileRefs);
  const followed = [];
  for (const profile of profiles) {
    if (!profile.exists) continue;
    const data = profile.data();
    if (typeof data.username !== "string" || !data.username) continue;
    followed.push({
      username: data.username,
      displayName: typeof data.displayName === "string" ? data.displayName : ""
    });
  }
  return { followed };
}

async function listBlockedUsers({ db, uid }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  const snapshot = await db.collection("blockEdges")
    .where("blockerUid", "==", uid)
    .limit(200)
    .get();
  const targetUids = [...new Set(snapshot.docs
    .map(item => item.data().blockedUid)
    .filter(targetUid => typeof targetUid === "string" && targetUid !== uid))];
  if (!targetUids.length) return { blocked: [] };
  const profiles = await db.getAll(...targetUids.map(targetUid =>
    db.collection("publicProfiles").doc(targetUid)));
  const blocked = [];
  for (const profile of profiles) {
    if (!profile.exists) continue;
    const data = profile.data();
    if (typeof data.username !== "string" || !data.username) continue;
    blocked.push({
      username: data.username,
      displayName: typeof data.displayName === "string" ? data.displayName : ""
    });
  }
  return { blocked };
}

module.exports={followUser,unfollowUser,respondToFollowRequest,listFollowRequests,listFollowingUsers,blockUser,unblockUser,listBlockedUsers,reportUser,REPORT_REASONS};
