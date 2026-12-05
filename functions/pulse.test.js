const test = require("node:test");
const assert = require("node:assert/strict");
const { validateStreamId, validateExpression, PulseError, EXPRESSIONS } = require("./pulse");

test("Pulse accepts bounded Mobster stream identifiers", () => {
  assert.equal(validateStreamId("stream_123"), "stream_123");
  assert.throws(() => validateStreamId("../other-stream"), error =>
    error instanceof PulseError && error.code === "invalid_stream_id");
  assert.throws(() => validateStreamId(""), error =>
    error instanceof PulseError && error.code === "invalid_stream_id");
});

test("Pulse accepts expressive states and rejects arbitrary or approval-button values", () => {
  for (const expression of EXPRESSIONS) assert.equal(validateExpression(expression), expression);
  assert.throws(() => validateExpression("like"), error =>
    error instanceof PulseError && error.code === "invalid_expression");
  assert.throws(() => validateExpression("free-form user text"), error =>
    error instanceof PulseError && error.code === "invalid_expression");
});


// Lightweight transactional Firestore fake for exercising the Pulse service
// without connecting tests to a live Firebase project.
const { Timestamp } = require("firebase-admin/firestore");
const { createPulseService } = require("./pulse");

class PulseSnapshot {
  constructor(ref, data) { this.ref = ref; this.id = ref.id; this.exists = data !== undefined; this.value = data; }
  data() { return this.value; }
}
class PulseRef {
  constructor(db, path) { this.db = db; this.path = path; this.id = path.split("/").at(-1); }
  collection(name) { return new PulseCollection(this.db, this.path + "/" + name); }
  async get() { return new PulseSnapshot(this, this.db.docs.get(this.path)); }
}
class PulseCollection extends PulseRef {
  doc(id) { return new PulseRef(this.db, this.path + "/" + (id || "generated_" + (++this.db.ids))); }
  where(field, op, value) { return new PulseQuery(this.db, this.path, [{ field, op, value }]); }
}
class PulseQuery {
  constructor(db, path, filters = [], sort = null, max = Infinity) {
    Object.assign(this, { db, path, filters, sort, max });
  }
  where(field, op, value) { return new PulseQuery(this.db, this.path, [...this.filters, { field, op, value }], this.sort, this.max); }
  orderBy(field, direction) { return new PulseQuery(this.db, this.path, this.filters, { field, direction }, this.max); }
  limit(max) { return new PulseQuery(this.db, this.path, this.filters, this.sort, max); }
  async get() {
    const prefix = this.path + "/";
    let docs = [...this.db.docs.entries()]
      .filter(([path]) => path.startsWith(prefix) && !path.slice(prefix.length).includes("/"))
      .map(([path, value]) => new PulseSnapshot(new PulseRef(this.db, path), value))
      .filter(s => this.filters.every(({ field, op, value }) => {
        const actual = s.data()[field];
        return op === "==" ? actual === value :
          op === ">" ? actual?.toMillis?.() > value?.toMillis?.() : false;
      }));
    if (this.sort) {
      const { field, direction } = this.sort;
      docs.sort((a, b) => {
        const delta = (a.data()[field]?.toMillis?.() || 0) - (b.data()[field]?.toMillis?.() || 0);
        return direction === "desc" ? -delta : delta;
      });
    }
    return { docs: docs.slice(0, this.max) };
  }
}
class PulseFakeFirestore {
  constructor() { this.docs = new Map(); this.ids = 0; }
  collection(name) { return new PulseCollection(this, name); }
  runTransaction(fn) {
    const tx = {
      get: ref => ref.get(),
      create: (ref, data) => {
        if (this.docs.has(ref.path)) throw new Error("document already exists");
        this.docs.set(ref.path, data);
      },
      set: (ref, data) => this.docs.set(ref.path, data),
      update: (ref, patch) => {
        const previous = this.docs.get(ref.path);
        if (!previous) throw new Error("document does not exist");
        this.docs.set(ref.path, { ...previous, ...patch });
      },
      delete: ref => this.docs.delete(ref.path)
    };
    return fn(tx);
  }
}
const { createHash } = require("node:crypto");

function pulseHarness() {
  const db = new PulseFakeFirestore();
  let now = 1_000_000;
  const rawService = createPulseService({
    db,
    clock: () => now,
    verifyLiveStream: async () => ({ status: "live" })
  });
  const canonical = streamId => "live_" + createHash("sha256")
    .update("youtube\n" + streamId).digest("hex");
  const withIdentity = args => ({
    ...args,
    streamId: canonical(args.streamId),
    provider: "youtube",
    providerStreamId: args.streamId
  });
  const service = {
    createPulseMoment: args => rawService.createPulseMoment(withIdentity(args)),
    joinPulseMoment: args => rawService.joinPulseMoment(withIdentity(args)),
    leavePulseMoment: args => rawService.leavePulseMoment(withIdentity(args)),
    listActivePulseMoments: args => rawService.listActivePulseMoments({
      ...args, streamId: canonical(args.streamId)
    })
  };
  return { db, service, advance: ms => { now += ms; } };
}

test("Pulse creation and joining expose aggregates but keep viewer identities private", async () => {
  const { db, service } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "u1", streamId: "live_1", expression: "excited" });
  const joined = await service.joinPulseMoment({ uid: "u2", streamId: "live_1", momentId: first.momentId, expression: "amused" });
  const aggregate = db.docs.get("livePulseMoments/" + first.momentId);
  assert.equal(joined.participantCount, 0);
  assert.deepEqual(aggregate.expressionCounts, {});
  assert.equal(aggregate.audienceVisible, false);
  const privateState = db.docs.get("livePulseMomentState/" + first.momentId);
  assert.deepEqual(privateState.expressionCounts, { excited: 1, amused: 1 });
  assert.equal(privateState.participantCount, 2);
  assert.equal(Object.hasOwn(aggregate, "uid"), false);
  assert.equal(db.docs.has("livePulseMoments/" + first.momentId + "/participants/u1"), true);
  assert.equal(db.docs.has("livePulseMoments/" + first.momentId + "/participants/u2"), true);
});

test("joining an existing moment lets a viewer change expression without double counting", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "u1", streamId: "live_2", expression: "excited" });
  advance(1_001);
  await service.joinPulseMoment({ uid: "u2", streamId: "live_2", momentId: first.momentId, expression: "amused" });
  advance(1_001);
  const changed = await service.joinPulseMoment({ uid: "u2", streamId: "live_2", momentId: first.momentId, expression: "frustrated" });
  assert.equal(changed.participantCount, 0);
  assert.deepEqual(changed.expressionCounts, {});
});

test("leaving a Pulse removes only the caller's contribution and can be repeated safely", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "u1", streamId: "live_3", expression: "surprised" });
  advance(1_001);
  await service.joinPulseMoment({ uid: "u2", streamId: "live_3", momentId: first.momentId, expression: "curious" });
  advance(1_001);
  await service.leavePulseMoment({ uid: "u2", streamId: "live_3", momentId: first.momentId });
  await service.leavePulseMoment({ uid: "u2", streamId: "live_3", momentId: first.momentId });
  const state = await service.listActivePulseMoments({ streamId: "live_3" });
  assert.equal(state.moments[0].participantCount, 0);
  assert.deepEqual(state.moments[0].expressionCounts, {});
});

test("active Pulse listing restores only the requesting viewer's participation", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "viewer_one", streamId: "restore_live", expression: "excited" });
  advance(4_001);
  await service.createPulseMoment({ uid: "viewer_two", streamId: "restore_live", expression: "curious" });

  const forViewerOne = await service.listActivePulseMoments({ uid: "viewer_one", streamId: "restore_live" });
  const byMoment = new Map(forViewerOne.moments.map(moment => [moment.momentId, moment.viewerParticipating]));
  assert.equal(byMoment.get(first.momentId), true);
  assert.equal([...byMoment.values()].filter(Boolean).length, 1);

  const forAnonymousListing = await service.listActivePulseMoments({ streamId: "restore_live" });
  assert.equal(forAnonymousListing.moments.every(moment => moment.viewerParticipating === false), true);
});

test("expired moments cannot be joined and are excluded from the active audience", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "u1", streamId: "live_4", expression: "appreciative" });
  advance(30_001);
  await assert.rejects(
    service.joinPulseMoment({ uid: "u2", streamId: "live_4", momentId: first.momentId, expression: "amused" }),
    error => error instanceof PulseError && error.code === "moment_expired"
  );
  assert.deepEqual((await service.listActivePulseMoments({ streamId: "live_4" })).moments, []);
});


test("Pulse hides expression aggregates until five distinct viewers participate", async () => {
  const { db, service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "u1", streamId: "live_privacy", expression: "excited" });
  for (let i = 2; i <= 4; i++) {
    advance(1_001);
    await service.joinPulseMoment({ uid: "u" + i, streamId: "live_privacy", momentId: first.momentId, expression: i % 2 ? "amused" : "curious" });
  }
  let publicMoment = db.docs.get("livePulseMoments/" + first.momentId);
  assert.equal(publicMoment.audienceVisible, false);
  assert.deepEqual(publicMoment.expressionCounts, {});
  assert.equal(publicMoment.participantCount, 0);
  advance(1_001);
  const fifth = await service.joinPulseMoment({ uid: "u5", streamId: "live_privacy", momentId: first.momentId, expression: "surprised" });
  publicMoment = db.docs.get("livePulseMoments/" + first.momentId);
  assert.equal(fifth.audienceVisible, true);
  assert.equal(publicMoment.participantCount, 5);
  assert.equal(Object.values(publicMoment.expressionCounts).reduce((sum, count) => sum + count, 0), 5);
  advance(1_001);
  await service.leavePulseMoment({ uid: "u5", streamId: "live_privacy", momentId: first.momentId });
  publicMoment = db.docs.get("livePulseMoments/" + first.momentId);
  assert.equal(publicMoment.audienceVisible, false);
  assert.deepEqual(publicMoment.expressionCounts, {});
  assert.equal(publicMoment.participantCount, 0);
});


test("Pulse rate-limits one viewer across different moments on the same stream", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "host1", streamId: "shared_live", expression: "excited" });
  advance(4_001);
  const second = await service.createPulseMoment({ uid: "host2", streamId: "shared_live", expression: "curious" });
  advance(1_001);

  await service.joinPulseMoment({
    uid: "viewer", streamId: "shared_live", momentId: first.momentId, expression: "amused"
  });
  advance(500);
  await assert.rejects(
    service.joinPulseMoment({
      uid: "viewer", streamId: "shared_live", momentId: second.momentId, expression: "surprised"
    }),
    error => error instanceof PulseError && error.code === "rate_limited"
  );
});


test("Pulse withdrawals share the cross-moment viewer action limit", async () => {
  const { service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "host1", streamId: "leave_limit", expression: "excited" });
  advance(4_001);
  const second = await service.createPulseMoment({ uid: "host2", streamId: "leave_limit", expression: "curious" });
  advance(1_001);
  await service.joinPulseMoment({
    uid: "viewer", streamId: "leave_limit", momentId: first.momentId, expression: "amused"
  });
  advance(1_001);
  await service.leavePulseMoment({ uid: "viewer", streamId: "leave_limit", momentId: first.momentId });
  advance(500);
  await assert.rejects(
    service.joinPulseMoment({
      uid: "viewer", streamId: "leave_limit", momentId: second.momentId, expression: "surprised"
    }),
    error => error instanceof PulseError && error.code === "rate_limited"
  );
});


test("repeating the same Pulse expression is idempotent and does not refresh writes", async () => {
  const { db, service, advance } = pulseHarness();
  const first = await service.createPulseMoment({ uid: "host", streamId: "idempotent_live", expression: "excited" });
  advance(1_001);
  await service.joinPulseMoment({
    uid: "viewer", streamId: "idempotent_live", momentId: first.momentId, expression: "amused"
  });
  const participantPath = "livePulseMoments/" + first.momentId + "/participants/viewer";
  const momentPath = "livePulseMoments/" + first.momentId;
  const participantUpdatedAt = db.docs.get(participantPath).updatedAt.toMillis();
  const momentUpdatedAt = db.docs.get(momentPath).updatedAt.toMillis();

  advance(1_001);
  const repeated = await service.joinPulseMoment({
    uid: "viewer", streamId: "idempotent_live", momentId: first.momentId, expression: "amused"
  });

  assert.equal(repeated.momentId, first.momentId);
  assert.equal(db.docs.get(participantPath).updatedAt.toMillis(), participantUpdatedAt);
  assert.equal(db.docs.get(momentPath).updatedAt.toMillis(), momentUpdatedAt);
});

test("limits each account's provider verification attempts across distinct streams", async () => {
  const { service, db, advance } = pulseHarness();
  for (let index = 0; index < 12; index += 1) {
    await service.createPulseMoment({
      uid: "verification-abuser",
      streamId: "unique_stream_" + index,
      expression: "curious"
    });
  }
  await assert.rejects(
    service.createPulseMoment({
      uid: "verification-abuser",
      streamId: "thirteenth_stream",
      expression: "curious"
    }),
    error => error instanceof PulseError && error.code === "rate_limited"
  );
  assert.equal(db.docs.has("livePulseVerificationLimits/" +
    createHash("sha256").update("verification-abuser").digest("hex")), true);
  advance(60_001);
  await service.createPulseMoment({
    uid: "verification-abuser",
    streamId: "after_window_stream",
    expression: "curious"
  });
});
