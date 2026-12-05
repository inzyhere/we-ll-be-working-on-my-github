const { IdentityError } = require("./identity");
const fail = (code, message) => new IdentityError(code, message);

function normalizeQuery(value) {
  if (typeof value !== "string") throw fail("invalid_discovery_query", "Enter a username prefix.");
  const query = value.trim().toLowerCase();
  if (!/^[a-z0-9_]{2,20}$/.test(query)) {
    throw fail("invalid_discovery_query", "Username search must contain 2–20 letters, numbers or underscores.");
  }
  return query;
}

function activeDeletion(data) {
  return data && (data.status !== "retryable" || data.recoveryFailed === true);
}

async function searchDiscoverableUsers({ db, uid, query: rawQuery, cursor = null, limit = 20 }) {
  if (!uid) throw fail("unauthenticated", "Sign in is required.");
  const queryText = normalizeQuery(rawQuery);
  if (!Number.isInteger(limit) || limit < 1 || limit > 30) {
    throw fail("invalid_limit", "User search page limit must be between 1 and 30.");
  }
  if (cursor !== null && (typeof cursor !== "string" || !cursor.length || cursor.length > 128 || cursor.includes("/"))) {
    throw fail("invalid_cursor", "The user search cursor is invalid.");
  }
  let search = db.collection("publicProfiles")
    .where("discoverable", "==", true)
    .orderBy("usernameNormalized")
    .startAt(queryText)
    .endAt(queryText + "\uf8ff")
    .limit(limit + 1);
  if (cursor) {
    const cursorSnapshot = await db.collection("publicProfiles").doc(cursor).get();
    const cursorProfile = cursorSnapshot.exists ? cursorSnapshot.data() : null;
    if (!cursorProfile || cursorProfile.discoverable !== true ||
        typeof cursorProfile.usernameNormalized !== "string" ||
        !cursorProfile.usernameNormalized.startsWith(queryText)) {
      throw fail("invalid_cursor", "The user search cursor is invalid.");
    }
    search = search.startAfter(cursorSnapshot);
  }
  const snapshot = await search.get();
  const hasMore = snapshot.docs.length > limit;
  const docs = snapshot.docs.slice(0, limit);
  const candidates = docs.filter(doc => doc.id !== uid && doc.data().discoverable === true);
  if (!candidates.length) {
    return { users: [], nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null };
  }
  const blockRefs = candidates.flatMap(doc => [
    db.collection("blockEdges").doc(uid + "__" + doc.id),
    db.collection("blockEdges").doc(doc.id + "__" + uid)
  ]);
  const deletionRefs = candidates.map(doc => db.collection("accountDeletionJobs").doc(doc.id));
  const followRefs = candidates.map(doc => db.collection("followEdges").doc(uid + "__" + doc.id));
  const requestRefs = candidates.map(doc => db.collection("followRequests").doc(doc.id + "__" + uid));
  const [blocks, deletions, follows, requests] = await Promise.all([
    db.getAll(...blockRefs),
    db.getAll(...deletionRefs),
    db.getAll(...followRefs),
    db.getAll(...requestRefs)
  ]);
  const users = [];
  candidates.forEach((doc, index) => {
    if (blocks[index * 2]?.exists || blocks[index * 2 + 1]?.exists) return;
    if (deletions[index]?.exists && activeDeletion(deletions[index].data())) return;
    const data = doc.data();
    if (typeof data.username !== "string" || !data.username) return;
    users.push({
      username: data.username,
      displayName: typeof data.displayName === "string" ? data.displayName : "",
      visibility: data.visibility === "private" ? "private" : "public",
      relationship: follows[index]?.exists ? "following" : requests[index]?.exists ? "requested" : "none"
    });
  });
  return {
    users,
    nextCursor: hasMore && docs.length ? docs[docs.length - 1].id : null
  };
}

module.exports = { searchDiscoverableUsers, normalizeQuery };
