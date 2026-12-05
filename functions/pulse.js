const { Timestamp, FieldValue } = require("firebase-admin/firestore");
const { createHash } = require("node:crypto");

const MOMENT_TTL_MS = 30_000;
const MAX_MOMENT_LIFETIME_MS = 90_000;
const MIN_CHANGE_INTERVAL_MS = 1_000;
const MIN_MOMENT_START_INTERVAL_MS = 4_000;
const VERIFICATION_WINDOW_MS = 60_000;
const MAX_VERIFICATIONS_PER_WINDOW = 12;

// These are expressive states, not approval/disapproval controls. Keep the
// vocabulary compact and revise it through product validation before UI freeze.
const EXPRESSIONS = new Set([
  "excited", "amused", "surprised", "curious",
  "confused", "appreciative", "disagreeing", "frustrated"
]);

class PulseError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "PulseError";
    this.code = code;
  }
}

function validateStreamId(streamId) {
  if (typeof streamId !== "string" ||
      !/^[A-Za-z0-9_-]{1,160}$/.test(streamId)) {
    throw new PulseError("invalid_stream_id", "The live stream identifier is invalid.");
  }
  return streamId;
}

function validateExpression(expression) {
  if (typeof expression !== "string" || !EXPRESSIONS.has(expression)) {
    throw new PulseError("invalid_expression", "Choose a supported Pulse expression.");
  }
  return expression;
}

function activeMomentPayload(momentId, data) {
  return {
    momentId,
    streamId: data.streamId,
    expressionCounts: data.expressionCounts || {},
    participantCount: Number(data.participantCount || 0),
    audienceVisible: data.audienceVisible === true,
    startedAt: data.startedAt?.toDate?.()?.toISOString?.() || null,
    expiresAt: data.expiresAt?.toDate?.()?.toISOString?.() || null
  };
}

function createPulseService({ db, clock = () => Date.now(), verifyLiveStream = null }) {
  if (!db) throw new TypeError("A Firestore database is required.");

  async function consumeVerificationBudget(uid) {
    const uidHash = createHash("sha256").update(uid).digest("hex");
    const budgetRef = db.collection("livePulseVerificationLimits").doc(uidHash);
    const now = clock();
    await db.runTransaction(async tx => {
      const snapshot = await tx.get(budgetRef);
      const current = snapshot.exists ? snapshot.data() : {};
      const windowStartedAt = current.windowStartedAt?.toMillis?.() || 0;
      const inWindow = windowStartedAt > 0 && now - windowStartedAt < VERIFICATION_WINDOW_MS;
      const count = inWindow ? Number(current.count || 0) : 0;
      if (count >= MAX_VERIFICATIONS_PER_WINDOW) {
        throw new PulseError("rate_limited", "Too many live-stream checks. Wait a minute and try again.");
      }
      tx.set(budgetRef, {
        windowStartedAt: Timestamp.fromMillis(inWindow ? windowStartedAt : now),
        count: count + 1,
        expiresAt: Timestamp.fromMillis(now + VERIFICATION_WINDOW_MS * 2)
      });
    });
  }

  async function assertVerifiedLiveStream({ streamId, provider, providerStreamId }) {
    const canonicalProvider = typeof provider === "string" ? provider.trim().toLowerCase() : "";
    const nativeId = typeof providerStreamId === "string" ? providerStreamId.trim() : "";
    if (!/^[a-z0-9._-]{1,80}$/.test(canonicalProvider) || !nativeId || nativeId.length > 2048) {
      throw new PulseError("stream_unverifiable", "This stream cannot be verified by its provider.");
    }
    const expectedId = "live_" + createHash("sha256")
      .update(canonicalProvider + "\n" + nativeId).digest("hex");
    if (expectedId !== streamId) {
      throw new PulseError("invalid_stream_identity", "The provider stream identity does not match this Pulse.");
    }
    if (typeof verifyLiveStream !== "function") {
      throw new PulseError("stream_unverifiable", "Live stream verification is unavailable.");
    }
    const verification = await verifyLiveStream({ provider: canonicalProvider, providerStreamId: nativeId });
    if (verification?.status !== "live") {
      const code = verification?.status === "upcoming" || verification?.status === "ended"
        ? "stream_not_live"
        : verification?.status === "unavailable" ? "stream_unavailable" : "stream_unverifiable";
      throw new PulseError(code, code === "stream_not_live"
        ? "Pulse is available only while the stream is live."
        : code === "stream_unavailable"
          ? "This stream is unavailable from its provider."
          : "The stream live status could not be verified.");
    }
  }

  async function createPulseMoment({ uid, streamId, provider, providerStreamId, expression }) {
    validateStreamId(streamId);
    validateExpression(expression);
    if (typeof uid !== "string" || !uid) {
      throw new PulseError("unauthenticated", "Sign in to send a Pulse.");
    }
    await consumeVerificationBudget(uid);
    await assertVerifiedLiveStream({ streamId, provider, providerStreamId });

    const now = clock();
    const momentRef = db.collection("livePulseMoments").doc();
    const stateRef = db.collection("livePulseMomentState").doc(momentRef.id);
    const participantRef = momentRef.collection("participants").doc(uid);
    const rateLimitId = createHash("sha256").update(`${streamId}:${uid}`).digest("hex");
    const rateLimitRef = db.collection("livePulseRateLimits").doc(rateLimitId);
    const expiresAt = Timestamp.fromMillis(now + MOMENT_TTL_MS);
    const hardExpiresAt = Timestamp.fromMillis(now + MAX_MOMENT_LIFETIME_MS);

    await db.runTransaction(async tx => {
      const rateLimit = await tx.get(rateLimitRef);
      const lastActionAt = rateLimit.exists
        ? Math.max(
          rateLimit.data().lastStartedAt?.toMillis?.() || 0,
          rateLimit.data().lastActionAt?.toMillis?.() || 0
        )
        : 0;
      if (lastActionAt && now - lastActionAt < MIN_MOMENT_START_INTERVAL_MS) {
        throw new PulseError("rate_limited", "Give your last Pulse a moment before starting another.");
      }
      tx.create(stateRef, {
        participantCount: 1,
        expressionCounts: { [expression]: 1 },
        expiresAt: hardExpiresAt
      });
      tx.create(momentRef, {
        streamId,
        status: "active",
        startedAt: Timestamp.fromMillis(now),
        updatedAt: Timestamp.fromMillis(now),
        expiresAt,
        hardExpiresAt,
        participantCount: 0,
        expressionCounts: {},
        audienceVisible: false
      });
      tx.create(participantRef, {
        expression,
        createdAt: Timestamp.fromMillis(now),
        updatedAt: Timestamp.fromMillis(now),
        expiresAt: hardExpiresAt
      });
      tx.set(rateLimitRef, {
        lastStartedAt: Timestamp.fromMillis(now),
        expiresAt: Timestamp.fromMillis(now + MIN_MOMENT_START_INTERVAL_MS * 2)
      });
    });

    return activeMomentPayload(momentRef.id, {
      streamId, expressionCounts: {}, participantCount: 0,
      startedAt: Timestamp.fromMillis(now), expiresAt
    });
  }

  async function joinPulseMoment({ uid, streamId, momentId, provider, providerStreamId, expression }) {
    validateStreamId(streamId);
    validateExpression(expression);
    if (typeof uid !== "string" || !uid) {
      throw new PulseError("unauthenticated", "Sign in to join a Pulse.");
    }
    if (typeof momentId !== "string" || !/^[A-Za-z0-9_-]{1,160}$/.test(momentId)) {
      throw new PulseError("invalid_moment_id", "The Pulse moment identifier is invalid.");
    }
    await consumeVerificationBudget(uid);
    await assertVerifiedLiveStream({ streamId, provider, providerStreamId });

    const momentRef = db.collection("livePulseMoments").doc(momentId);
    const stateRef = db.collection("livePulseMomentState").doc(momentId);
    const participantRef = momentRef.collection("participants").doc(uid);
    const rateLimitId = createHash("sha256").update(`${streamId}:${uid}`).digest("hex");
    const rateLimitRef = db.collection("livePulseRateLimits").doc(rateLimitId);
    const now = clock();

    return db.runTransaction(async tx => {
      const [momentSnap, participantSnap, stateSnap, rateLimitSnap] = await Promise.all([
        tx.get(momentRef), tx.get(participantRef), tx.get(stateRef), tx.get(rateLimitRef)
      ]);
      if (!momentSnap.exists) throw new PulseError("moment_not_found", "This Pulse moment is no longer available.");
      const moment = momentSnap.data();
      if (moment.streamId !== streamId || moment.status !== "active" ||
          !moment.expiresAt || moment.expiresAt.toMillis() <= now) {
        throw new PulseError("moment_expired", "This Pulse moment has faded.");
      }

      const previous = participantSnap.exists ? participantSnap.data() : null;
      // Repeated taps on the viewer's current expression are idempotent. They
      // should not refresh the moment or write counters/rate-limit documents.
      if (previous?.expression === expression) {
        return activeMomentPayload(momentId, moment);
      }
      const rateLimit = rateLimitSnap.exists ? rateLimitSnap.data() : {};
      const lastActionAt = Math.max(
        rateLimit.lastStartedAt?.toMillis?.() || 0,
        rateLimit.lastActionAt?.toMillis?.() || 0,
        previous?.updatedAt?.toMillis?.() || 0
      );
      if (lastActionAt && now - lastActionAt < MIN_CHANGE_INTERVAL_MS) {
        throw new PulseError("rate_limited", "Wait a moment before sending or changing another Pulse.");
      }

      const state = stateSnap.exists ? stateSnap.data() : moment;
      const counts = { ...(state.expressionCounts || {}) };
      if (previous?.expression && counts[previous.expression] > 0) {
        counts[previous.expression] -= 1;
        if (counts[previous.expression] === 0) delete counts[previous.expression];
      }
      counts[expression] = (counts[expression] || 0) + 1;

      const hardExpiry = moment.hardExpiresAt?.toMillis?.() || now + MAX_MOMENT_LIFETIME_MS;
      const nextExpiry = Math.min(now + MOMENT_TTL_MS, hardExpiry);
      const participantCount = Number(state.participantCount || 0) + (previous ? 0 : 1);
      const audienceVisible = participantCount >= 5;

      tx.set(stateRef, {
        expressionCounts: counts,
        participantCount,
        expiresAt: Timestamp.fromMillis(hardExpiry)
      });
      tx.set(participantRef, {
        expression,
        createdAt: previous?.createdAt || Timestamp.fromMillis(now),
        updatedAt: Timestamp.fromMillis(now),
        expiresAt: Timestamp.fromMillis(hardExpiry)
      });
      tx.set(rateLimitRef, {
        ...rateLimit,
        lastActionAt: Timestamp.fromMillis(now),
        expiresAt: Timestamp.fromMillis(Math.max(
          rateLimit.expiresAt?.toMillis?.() || 0,
          now + MIN_MOMENT_START_INTERVAL_MS * 2
        ))
      }, { merge: true });
      tx.update(momentRef, {
        expressionCounts: audienceVisible ? counts : {},
        participantCount: audienceVisible ? participantCount : 0,
        audienceVisible,
        updatedAt: Timestamp.fromMillis(now),
        expiresAt: Timestamp.fromMillis(nextExpiry)
      });

      return activeMomentPayload(momentId, {
        ...moment,
        expressionCounts: audienceVisible ? counts : {},
        participantCount: audienceVisible ? participantCount : 0,
        audienceVisible,
        expiresAt: Timestamp.fromMillis(nextExpiry)
      });
    });
  }

  async function leavePulseMoment({ uid, streamId, momentId }) {
    validateStreamId(streamId);
    if (typeof uid !== "string" || !uid) {
      throw new PulseError("unauthenticated", "Sign in to leave a Pulse.");
    }
    if (typeof momentId !== "string" || !/^[A-Za-z0-9_-]{1,160}$/.test(momentId)) {
      throw new PulseError("invalid_moment_id", "The Pulse moment identifier is invalid.");
    }

    const momentRef = db.collection("livePulseMoments").doc(momentId);
    const stateRef = db.collection("livePulseMomentState").doc(momentId);
    const participantRef = momentRef.collection("participants").doc(uid);
    const rateLimitId = createHash("sha256").update(`${streamId}:${uid}`).digest("hex");
    const rateLimitRef = db.collection("livePulseRateLimits").doc(rateLimitId);
    const now = clock();
    await db.runTransaction(async tx => {
      const [momentSnap, participantSnap, stateSnap, rateLimitSnap] = await Promise.all([
        tx.get(momentRef), tx.get(participantRef), tx.get(stateRef), tx.get(rateLimitRef)
      ]);
      if (!momentSnap.exists || !participantSnap.exists) return;
      const moment = momentSnap.data();
      if (moment.streamId !== streamId) throw new PulseError("moment_not_found", "This Pulse moment was not found.");
      const participant = participantSnap.data();

      // Expired or inactive moments are no longer part of the shared audience
      // state. Still remove this viewer's private participation record, but do
      // not write to an aggregate document that viewers can no longer observe.
      if (moment.status !== "active" || !moment.expiresAt ||
          moment.expiresAt.toMillis() <= now) {
        tx.delete(participantRef);
        return;
      }

      const rateLimit = rateLimitSnap.exists ? rateLimitSnap.data() : {};
      const lastActionAt = Math.max(
        rateLimit.lastStartedAt?.toMillis?.() || 0,
        rateLimit.lastActionAt?.toMillis?.() || 0,
        participant.updatedAt?.toMillis?.() || 0
      );
      if (lastActionAt && now - lastActionAt < MIN_CHANGE_INTERVAL_MS) {
        throw new PulseError("rate_limited", "Wait a moment before changing another Pulse.");
      }

      const state = stateSnap.exists ? stateSnap.data() : moment;
      const counts = { ...(state.expressionCounts || {}) };
      if (counts[participant.expression] > 0) {
        counts[participant.expression] -= 1;
        if (counts[participant.expression] === 0) delete counts[participant.expression];
      }
      const participantCount = Math.max(0, Number(state.participantCount || 0) - 1);
      const audienceVisible = participantCount >= 5;
      tx.delete(participantRef);
      tx.set(rateLimitRef, {
        ...rateLimit,
        lastActionAt: Timestamp.fromMillis(now),
        expiresAt: Timestamp.fromMillis(Math.max(
          rateLimit.expiresAt?.toMillis?.() || 0,
          now + MIN_MOMENT_START_INTERVAL_MS * 2
        ))
      }, { merge: true });
      tx.set(stateRef, {
        expressionCounts: counts,
        participantCount,
        expiresAt: state.expiresAt || moment.hardExpiresAt
      });
      tx.update(momentRef, {
        expressionCounts: audienceVisible ? counts : {},
        participantCount: audienceVisible ? participantCount : 0,
        audienceVisible,
        updatedAt: FieldValue.serverTimestamp()
      });
    });
    return { momentId, left: true };
  }

  async function listActivePulseMoments({ uid, streamId, limit = 8 }) {
    validateStreamId(streamId);
    const safeLimit = Number.isInteger(limit) ? Math.min(Math.max(limit, 1), 12) : 8;
    const now = Timestamp.fromMillis(clock());
    const snapshot = await db.collection("livePulseMoments")
      .where("streamId", "==", streamId)
      .where("status", "==", "active")
      .where("expiresAt", ">", now)
      .orderBy("expiresAt", "asc")
      .limit(safeLimit)
      .get();
    const moments = await Promise.all(snapshot.docs.map(async doc => {
      // Return only the caller's own participation bit. Participant documents
      // remain server-only; no other viewer identity or expression is exposed.
      const ownParticipation = typeof uid === "string" && uid
        ? await doc.ref.collection("participants").doc(uid).get()
        : null;
      return {
        ...activeMomentPayload(doc.id, doc.data()),
        viewerParticipating: ownParticipation?.exists === true
      };
    }));
    return { moments };
  }

  return { createPulseMoment, joinPulseMoment, leavePulseMoment, listActivePulseMoments };
}

module.exports = {
  createPulseService, PulseError, validateStreamId, validateExpression, EXPRESSIONS
};
