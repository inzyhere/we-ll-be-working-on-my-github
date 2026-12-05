"use strict";

const { FieldValue } = require("firebase-admin/firestore");

class RecommendationSyncError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "RecommendationSyncError";
    this.code = code;
  }
}

function isObject(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function boundedInteger(value, maximum = 100000) {
  return Number.isInteger(value) && value >= 0 && value <= maximum;
}

function validateRecommendationModel(model) {
  if (model === null || model === undefined) return null;
  if (!isObject(model) || JSON.stringify(model).length > 64 * 1024 ||
      Object.keys(model).some((key) => !["version", "algorithm", "trained_at", "weights", "training"].includes(key)) ||
      model.version !== 1 || model.algorithm !== "mobster_local_pairwise_v1" ||
      typeof model.trained_at !== "string" || model.trained_at.length > 40 ||
      !Number.isFinite(Date.parse(model.trained_at)) ||
      !isObject(model.weights) || !isObject(model.training)) {
    throw new RecommendationSyncError("invalid_model", "The recommendation model format is invalid.");
  }

  const weights = {};
  let totalWeights = 0;
  const fixedFeatures = new Set([
    "bias", "has_thumbnail", "query_overlap", "history_overlap",
    "negative_history_overlap", "creator_affinity", "topic_affinity",
    "freshness", "popularity", "novelty", "followed_creator",
    "friend_share_signal", "friend_like_signal", "content_quality",
    "playability", "language_match"
  ]);

  for (const surface of ["home", "shorts"]) {
    if (model.weights[surface] === undefined) continue;
    const source = model.weights[surface];
    if (!isObject(source) || Object.keys(source).length === 0) {
      throw new RecommendationSyncError("invalid_model", "Model weights are invalid.");
    }
    const safe = {};
    for (const [key, value] of Object.entries(source)) {
      totalWeights += 1;
      const validAggregateFeature =
        /^surface:(home|shorts)$/.test(key) ||
        /^duration:(unknown|short|medium|long)$/.test(key);
      if (key.length < 1 || key.length > 120 ||
          (!fixedFeatures.has(key) && !validAggregateFeature) ||
          !Number.isFinite(value) || Math.abs(value) > 5) {
        throw new RecommendationSyncError("invalid_model", "Model weights contain unsupported features or exceed numeric bounds.");
      }
      safe[key] = value;
    }
    weights[surface] = safe;
  }
  if (totalWeights === 0 || totalWeights > 400 ||
      Object.keys(model.weights).some((key) => !["home", "shorts"].includes(key))) {
    throw new RecommendationSyncError("invalid_model", "The model must contain bounded Home or Shorts weights.");
  }

  const training = {};
  for (const surface of ["home", "shorts"]) {
    const row = model.training[surface];
    if (row === undefined) continue;
    if (!isObject(row) ||
        Object.keys(row).some((key) => ![
          "examples", "positive", "negative", "pairs", "updated", "promoted",
          "rejected", "rebuilt", "candidate_accuracy", "incumbent_accuracy",
          "candidate_loss", "incumbent_loss", "holdout_pairs", "last_event_at"
        ].includes(key)) ||
        !boundedInteger(row.examples) || !boundedInteger(row.positive) ||
        !boundedInteger(row.negative) || !boundedInteger(row.pairs) ||
        !boundedInteger(row.holdout_pairs) ||
        !Number.isSafeInteger(row.last_event_at) || row.last_event_at < 0 ||
        ["updated", "promoted", "rejected", "rebuilt"].some((key) => typeof row[key] !== "boolean")) {
      throw new RecommendationSyncError("invalid_model", "Model training metadata is invalid.");
    }
    for (const key of ["candidate_accuracy", "incumbent_accuracy"]) {
      if (row[key] !== null && row[key] !== undefined &&
          (!Number.isFinite(row[key]) || row[key] < 0 || row[key] > 1)) {
        throw new RecommendationSyncError("invalid_model", "Model accuracy metadata is invalid.");
      }
    }
    for (const key of ["candidate_loss", "incumbent_loss"]) {
      if (row[key] !== null && row[key] !== undefined &&
          (!Number.isFinite(row[key]) || row[key] < 0 || row[key] > 100)) {
        throw new RecommendationSyncError("invalid_model", "Model loss metadata is invalid.");
      }
    }
    training[surface] = {
      examples: row.examples, positive: row.positive, negative: row.negative,
      pairs: row.pairs, updated: row.updated, promoted: row.promoted,
      rejected: row.rejected, rebuilt: row.rebuilt,
      candidate_accuracy: row.candidate_accuracy ?? null,
      incumbent_accuracy: row.incumbent_accuracy ?? null,
      candidate_loss: row.candidate_loss ?? null,
      incumbent_loss: row.incumbent_loss ?? null,
      holdout_pairs: row.holdout_pairs, last_event_at: row.last_event_at
    };
  }
  if (Object.keys(model.training).some((key) => !["home", "shorts"].includes(key))) {
    throw new RecommendationSyncError("invalid_model", "Model training metadata contains an unknown surface.");
  }
  return {
    version: 1,
    algorithm: "mobster_local_pairwise_v1",
    trained_at: model.trained_at,
    weights,
    training
  };
}

async function getRecommendationModel({ db, uid }) {
  if (!uid) throw new RecommendationSyncError("unauthenticated", "Sign in is required.");
  const snapshot = await db.collection("recommendationModels").doc(uid).get();
  if (!snapshot.exists) return { configured: false, enabled: false, model: null, updatedAt: null };
  const data = snapshot.data() || {};
  if (data.enabled !== true) {
    const updatedAt = data.updatedAt && typeof data.updatedAt.toDate === "function"
      ? data.updatedAt.toDate().toISOString() : null;
    return { configured: true, enabled: false, model: null, updatedAt };
  }
  let model = null;
  try { model = validateRecommendationModel(data.model); } catch (_) { model = null; }
  const updatedAt = data.updatedAt && typeof data.updatedAt.toDate === "function"
    ? data.updatedAt.toDate().toISOString() : null;
  return { configured: true, enabled: true, model, updatedAt };
}

async function setRecommendationModel({ db, uid, enabled, model }) {
  if (!uid) throw new RecommendationSyncError("unauthenticated", "Sign in is required.");
  if (typeof enabled !== "boolean") {
    throw new RecommendationSyncError("invalid_consent", "A recommendation-sync consent choice is required.");
  }
  const ref = db.collection("recommendationModels").doc(uid);
  const value = enabled
    ? {
        enabled: true,
        model: validateRecommendationModel(model),
        updatedAt: FieldValue.serverTimestamp()
      }
    : {
        // Keep a model-free revocation marker so other opted-in devices do not
        // mistake a deliberate opt-out for a never-configured account.
        enabled: false,
        model: null,
        updatedAt: FieldValue.serverTimestamp()
      };
  await db.runTransaction(async transaction => {
    const deletion = await transaction.get(db.collection("accountDeletionJobs").doc(uid));
    const state = deletion.exists ? deletion.data() : null;
    if (state && (
      state.status !== "retryable" || state.recoveryFailed === true
    )) {
      throw new RecommendationSyncError("account_deletion_in_progress", "This account is being deleted.");
    }
    transaction.set(ref, value);
  });
  return enabled
    ? { enabled: true, model: value.model }
    : { enabled: false, model: null };
}

module.exports = {
  RecommendationSyncError,
  validateRecommendationModel,
  getRecommendationModel,
  setRecommendationModel
};
