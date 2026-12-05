const test = require("node:test");
const assert = require("node:assert/strict");
const {
  createYouTubeDiscoveryAdapter,
  createGlobalDiscoveryService,
  normalizeSearchRequest,
  youtubeQuotaDayKey
} = require("./global-discovery");

function response(payload, ok = true, status = 200) {
  return { ok, status, json: async () => payload };
}

test("aligns discovery quota day boundaries with YouTube Pacific Time reset", () => {
  assert.equal(youtubeQuotaDayKey(Date.parse("2026-11-26T07:59:00Z")), "2026-11-25");
  assert.equal(youtubeQuotaDayKey(Date.parse("2026-11-26T08:01:00Z")), "2026-11-26");
});

test("normalizes and bounds global video search inputs", () => {
  assert.deepEqual(normalizeSearchRequest({
    query: "  Indian   railway\n\t stations  ",
    limit: 10,
    regionCode: "in",
    language: "hi"
  }), {
    query: "Indian railway stations",
    cursor: null,
    limit: 10,
    regionCode: "IN",
    language: "hi"
  });
  assert.throws(() => normalizeSearchRequest({ query: "x" }), error => error.code === "invalid_discovery_query");
  assert.throws(() => normalizeSearchRequest({ query: "video", limit: 21 }), error => error.code === "invalid_discovery_limit");
  assert.throws(() => normalizeSearchRequest({ query: "video", regionCode: "IND" }), error => error.code === "invalid_discovery_region");
});

test("maps supported YouTube search results into provider-neutral content records", async () => {
  let requested;
  const adapter = createYouTubeDiscoveryAdapter({
    apiKey: "test-secret",
    fetchImpl: async url => {
      requested = new URL(url);
      return response({
        nextPageToken: "next-page",
        items: [{
          id: { videoId: "abcdefghijk" },
          snippet: {
            title: "A video",
            description: "Description",
            channelTitle: "Creator",
            channelId: "channel_1",
            publishedAt: "2026-01-01T00:00:00Z",
            liveBroadcastContent: "live",
            thumbnails: { high: { url: "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg" } }
          }
        }]
      });
    }
  });
  const result = await adapter.search({
    query: "live music",
    regionCode: "IN",
    language: "hi",
    limit: 10
  });
  assert.equal(requested.searchParams.get("q"), "live music");
  assert.equal(requested.searchParams.get("regionCode"), "IN");
  assert.equal(requested.searchParams.get("relevanceLanguage"), "hi");
  assert.equal(requested.searchParams.get("key"), "test-secret");
  assert.equal(result.nextCursor, "next-page");
  assert.deepEqual(result.items[0], {
    contentId: "youtube:abcdefghijk",
    providerId: "youtube",
    providerContentId: "abcdefghijk",
    canonicalUrl: "https://www.youtube.com/watch?v=abcdefghijk",
    title: "A video",
    description: "Description",
    creatorName: "Creator",
    creatorId: "channel_1",
    thumbnailUrl: "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
    publishedAt: "2026-01-01T00:00:00Z",
    contentType: "live",
    liveState: "live",
    availabilityState: "unknown"
  });
});

test("rejects malformed provider items and unsafe thumbnail hosts", async () => {
  const adapter = createYouTubeDiscoveryAdapter({
    apiKey: "test-secret",
    fetchImpl: async () => response({
      items: [
        { id: { videoId: "abcdefghijk" }, snippet: { title: "Safe", thumbnails: { high: { url: "http://i.ytimg.com/a.jpg" } } } },
        { id: { videoId: "not-a-video-id" }, snippet: { title: "Bad" } },
        { id: { videoId: "lmnopqrstuv" }, snippet: { title: "Unsafe", thumbnails: { high: { url: "https://evil.example/a.jpg" } } } }
      ]
    })
  });
  const result = await adapter.search({ query: "safe videos" });
  assert.equal(result.items.length, 2);
  assert.equal(result.items[0].thumbnailUrl, "");
  assert.equal(result.items[1].thumbnailUrl, "");
  assert.equal(result.items[0].contentType, "video");
});

test("fails closed when provider credentials or API responses are unavailable", async () => {
  const noKey = createYouTubeDiscoveryAdapter({ apiKey: "" });
  await assert.rejects(noKey.search({ query: "public videos" }), error => error.status === 503);

  const failed = createYouTubeDiscoveryAdapter({
    apiKey: "test-secret",
    fetchImpl: async () => response({}, false, 403)
  });
  await assert.rejects(failed.search({ query: "public videos" }), error => error.status === 503);
});


function fakeFirestore() {
  const documents = new Map();
  const db = {
    collection(name) {
      return {
        doc(id) { return { key: name + "/" + id }; }
      };
    },
    async runTransaction(callback) {
      return callback({
        async get(reference) {
          const value = documents.get(reference.key);
          return { exists: value !== undefined, data: () => value };
        },
        set(reference, value, options = {}) {
          const previous = options.merge ? documents.get(reference.key) || {} : {};
          documents.set(reference.key, { ...previous, ...value });
        }
      });
    }
  };
  return { db, documents };
}

test("invalid search input does not consume the provider quota", async () => {
  const { db } = fakeFirestore();
  let providerCalls = 0;
  const service = createGlobalDiscoveryService({
    db,
    clock: () => Date.UTC(2026, 10, 26, 12, 0, 0),
    globalDailyLimit: 1,
    adapters: [{
      providerId: "youtube",
      search: async () => { providerCalls += 1; return { items: [] }; }
    }]
  });
  await assert.rejects(
    service.search({ uid: "viewer-1", query: "x" }),
    error => error.code === "invalid_discovery_query"
  );
  await service.search({ uid: "viewer-1", query: "valid query" });
  assert.equal(providerCalls, 1);
});

test("global discovery enforces per-user minute limits before provider requests", async () => {
  const { db } = fakeFirestore();
  let providerCalls = 0;
  const service = createGlobalDiscoveryService({
    db,
    clock: () => Date.UTC(2026, 10, 26, 12, 0, 0),
    userMinuteLimit: 1,
    adapters: [{
      providerId: "youtube",
      search: async () => { providerCalls += 1; return { items: [] }; }
    }]
  });
  await service.search({ uid: "viewer-1", query: "first query" });
  await assert.rejects(
    service.search({ uid: "viewer-1", query: "second query" }),
    error => error.status === 429 && error.code === "discovery_rate_limited"
  );
  assert.equal(providerCalls, 1);
});

test("global discovery enforces a shared daily provider budget across accounts", async () => {
  const { db } = fakeFirestore();
  let providerCalls = 0;
  const service = createGlobalDiscoveryService({
    db,
    clock: () => Date.UTC(2026, 10, 26, 12, 0, 0),
    globalDailyLimit: 1,
    userMinuteLimit: 10,
    adapters: [{
      providerId: "youtube",
      search: async () => { providerCalls += 1; return { items: [] }; }
    }]
  });
  await service.search({ uid: "viewer-1", query: "first query" });
  await assert.rejects(
    service.search({ uid: "viewer-2", query: "second query" }),
    error => error.status === 429 && error.code === "discovery_quota_exhausted"
  );
  assert.equal(providerCalls, 1);
});

test("global discovery routes through registered supported adapters", async () => {
  let received;
  const service = createGlobalDiscoveryService({
    adapters: [{
      providerId: "youtube",
      search: async input => { received = input; return { providerId: "youtube", items: [], nextCursor: null }; }
    }]
  });
  const result = await service.search({ query: "public videos", limit: 5 });
  assert.equal(received.query, "public videos");
  assert.equal(result.providerId, "youtube");
});


test("missing provider credentials do not consume the shared search quota", async () => {
  const { db, documents } = fakeFirestore();
  const adapter = createYouTubeDiscoveryAdapter({
    apiKey: "",
    fetchImpl: async () => {
      throw new Error("The provider must not be called without credentials.");
    }
  });
  const service = createGlobalDiscoveryService({
    db,
    globalDailyLimit: 1,
    adapters: [adapter]
  });
  await assert.rejects(
    service.search({ uid: "viewer-1", query: "valid query" }),
    error => error.status === 503 && error.code === "discovery_unavailable"
  );
  assert.equal(documents.size, 0);
});
