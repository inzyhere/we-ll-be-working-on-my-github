const test = require("node:test");
const assert = require("node:assert/strict");
const {
  RecommendationSyncError,
  validateRecommendationModel,
  getRecommendationModel,
  setRecommendationModel
} = require("./recommendation-sync");

function validModel() {
  return {
    version: 1,
    algorithm: "mobster_local_pairwise_v1",
    trained_at: "2026-11-22T00:00:00.000Z",
    weights: { home: { query_overlap: 1.4 }, shorts: { query_overlap: 1.2 } },
    training: {
      home: {
        examples: 12, positive: 6, negative: 6, pairs: 9,
        updated: true, promoted: true, rejected: false, rebuilt: true,
        candidate_accuracy: 1, incumbent_accuracy: 0.75,
        candidate_loss: 0.2, incumbent_loss: 0.5,
        holdout_pairs: 9, last_event_at: 1763769600000
      },
      shorts: {
        examples: 8, positive: 4, negative: 4, pairs: 4,
        updated: false, promoted: false, rejected: false, rebuilt: false,
        candidate_accuracy: null, incumbent_accuracy: null,
        candidate_loss: null, incumbent_loss: null,
        holdout_pairs: 0, last_event_at: 1763769600000
      }
    }
  };
}

test("model validation accepts only bounded model weights and metrics", () => {
  const model = validateRecommendationModel(validModel());
  assert.equal(model.algorithm, "mobster_local_pairwise_v1");
  assert.equal(model.weights.home.query_overlap, 1.4);
});

test("model validation rejects raw event payloads and unknown fields", () => {
  const model = validModel();
  model.feedback_events = [{ url: "private-video-url" }];
  assert.throws(() => validateRecommendationModel(model),
    (error) => error instanceof RecommendationSyncError && error.code === "invalid_model");
});

test("model validation rejects oversized and non-finite weights", () => {
  const model = validModel();
  model.weights.home.query_overlap = 99;
  assert.throws(() => validateRecommendationModel(model), /bounds/);
});

test("cloud model validation rejects lexical keys that could reveal interests or identities", () => {
  for (const key of ["email:user_example_com", "word:celebrity_gossip", "creator:orbital_lab",
    "creator_word:alice", "platform:youtube"]) {
    const model = validModel();
    model.weights.home[key] = 0.5;
    assert.throws(() => validateRecommendationModel(model), /unsupported features/);
  }
});

test("cloud model validation accepts only aggregate ranking features", () => {
  const model = validModel();
  model.weights.home["surface:home"] = 0.4;
  model.weights.home["duration:short"] = 0.2;
  const safe = validateRecommendationModel(model);
  assert.equal(safe.weights.home["surface:home"], 0.4);
  assert.equal(safe.weights.home["duration:short"], 0.2);
});

test("disabled sync deletes model data but retains a revocation tombstone", async () => {
  let saved;
  const db = {
    collection: (name) => ({
      doc: (uid) => ({
        get: async () => ({ exists: false }),
        set: async (value) => { saved = { name, uid, value }; }
      })
    }),
    async runTransaction(callback) {
      return callback({
        get: reference => reference.get(),
        set: (reference, value) => reference.set(value)
      });
    }
  };
  const result = await setRecommendationModel({ db, uid: "verified-user", enabled: false });
  assert.equal(saved.name, "recommendationModels");
  assert.equal(saved.uid, "verified-user");
  assert.equal(saved.value.enabled, false);
  assert.equal(saved.value.model, null);
  assert.deepEqual(result, { enabled: false, model: null });
});

test("enabled sync stores only the validated model under the verified UID", async () => {
  let saved;
  const db = {
    collection: (name) => ({
      doc: (uid) => ({
        get: async () => ({ exists: false }),
        set: async (value) => { saved = { name, uid, value }; }
      })
    }),
    async runTransaction(callback) {
      return callback({
        get: reference => reference.get(),
        set: (reference, value) => reference.set(value)
      });
    }
  };
  const result = await setRecommendationModel({
    db, uid: "verified-user", enabled: true, model: validModel()
  });
  assert.equal(saved.name, "recommendationModels");
  assert.equal(saved.uid, "verified-user");
  assert.equal(saved.value.enabled, true);
  assert.equal(saved.value.model.weights.home.query_overlap, 1.4);
  assert.equal(result.enabled, true);
});

test("cloud opt-out tombstone is distinguishable from first-time setup", async () => {
  const db = { collection: () => ({ doc: () => ({
    get: async () => ({
      exists: true,
      data: () => ({ enabled: false, model: null, updatedAt: { toDate: () => new Date("2026-11-22T00:00:00Z") } })
    })
  }) }) };
  assert.deepEqual(await getRecommendationModel({ db, uid: "verified-user" }), {
    configured: true, enabled: false, model: null, updatedAt: "2026-11-22T00:00:00.000Z"
  });
});

test("missing cloud model defaults to sync disabled", async () => {
  const db = { collection: () => ({ doc: () => ({ get: async () => ({ exists: false }) }) }) };
  assert.deepEqual(await getRecommendationModel({ db, uid: "verified-user" }),
    { configured: false, enabled: false, model: null, updatedAt: null });
});


test("cloud model sync refuses writes while account deletion is active", async () => {
  const db = {
    collection: name => ({
      doc: uid => ({
        async get() {
          return name === "accountDeletionJobs" && uid === "deleting-user"
            ? { exists: true, data: () => ({ status: "in_progress" }) }
            : { exists: false };
        },
        async set() { throw new Error("model write must not happen"); }
      })
    }),
    async runTransaction(callback) {
      return callback({
        get: reference => reference.get(),
        set: (reference, value) => reference.set(value)
      });
    }
  };
  await assert.rejects(
    setRecommendationModel({
      db, uid: "deleting-user", enabled: false, model: null
    }),
    error => error instanceof RecommendationSyncError &&
      error.code === "account_deletion_in_progress"
  );
});
