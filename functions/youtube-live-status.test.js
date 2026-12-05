const test = require("node:test");
const assert = require("node:assert/strict");
const { createYouTubeLiveStatusAdapter } = require("./youtube-live-status");

function response(items, ok = true) {
  return { ok, json: async () => ({ items }) };
}

test("maps official YouTube live and upcoming broadcast states", async () => {
  const live = createYouTubeLiveStatusAdapter({
    apiKey: "test-key",
    fetchImpl: async () => response([{
      id: "abc123",
      snippet: { liveBroadcastContent: "live" }
    }])
  });
  assert.deepEqual(await live.verify({ providerStreamId: "abc123" }), { status: "live" });

  const upcoming = createYouTubeLiveStatusAdapter({
    apiKey: "test-key",
    fetchImpl: async () => response([{
      id: "abc123",
      snippet: { liveBroadcastContent: "upcoming" }
    }])
  });
  assert.deepEqual(await upcoming.verify({ providerStreamId: "abc123" }), { status: "upcoming" });
});

test("distinguishes ended and unavailable broadcasts", async () => {
  const ended = createYouTubeLiveStatusAdapter({
    apiKey: "test-key",
    fetchImpl: async () => response([{
      id: "abc123",
      snippet: { liveBroadcastContent: "none" },
      liveStreamingDetails: { actualEndTime: "2026-01-01T00:00:00Z" }
    }])
  });
  assert.deepEqual(await ended.verify({ providerStreamId: "abc123" }), { status: "ended" });

  const missing = createYouTubeLiveStatusAdapter({
    apiKey: "test-key",
    fetchImpl: async () => response([])
  });
  assert.deepEqual(await missing.verify({ providerStreamId: "missing" }), { status: "unavailable" });
});

test("fails closed when credentials or provider response are unavailable", async () => {
  const noKey = createYouTubeLiveStatusAdapter({ apiKey: "", fetchImpl: async () => response([]) });
  assert.deepEqual(await noKey.verify({ providerStreamId: "abc123" }), { status: "unverifiable" });

  const failed = createYouTubeLiveStatusAdapter({
    apiKey: "test-key",
    fetchImpl: async () => response([], false)
  });
  assert.deepEqual(await failed.verify({ providerStreamId: "abc123" }), { status: "unverifiable" });
});
