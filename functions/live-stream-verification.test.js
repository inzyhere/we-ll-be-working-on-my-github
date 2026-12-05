const test = require("node:test");
const assert = require("node:assert/strict");
const {
  createLiveStreamVerifier,
  normalizeProvider,
  normalizeNativeStreamId
} = require("./live-stream-verification");

test("normalizes provider and native broadcast identifiers", () => {
  assert.equal(normalizeProvider(" YouTube "), "youtube");
  assert.equal(normalizeProvider("bad/provider"), null);
  assert.equal(normalizeNativeStreamId(" abc "), "abc");
  assert.equal(normalizeNativeStreamId(" "), null);
});

test("fails closed when no official provider adapter is configured", async () => {
  const verifier = createLiveStreamVerifier();
  const response = await verifier.verify({
    provider: "youtube",
    providerStreamId: "broadcast-123"
  });
  assert.equal(response.status, "unverifiable");
});

test("does not treat malformed adapter responses as live", async () => {
  const verifier = createLiveStreamVerifier({
    adapters: { example: { verify: async () => ({ status: "maybe_live" }) } }
  });
  const response = await verifier.verify({
    provider: "example",
    providerStreamId: "broadcast-123"
  });
  assert.equal(response.status, "unverifiable");
});

test("caches confirmed status only for a bounded interval", async () => {
  let now = 1_000;
  let calls = 0;
  const verifier = createLiveStreamVerifier({
    clock: () => now,
    cacheTtlMs: 10_000,
    adapters: { example: { verify: async () => {
      calls += 1;
      return { status: "live" };
    } } }
  });
  const input = { provider: "example", providerStreamId: "broadcast-123" };
  assert.equal((await verifier.verify(input)).status, "live");
  assert.equal((await verifier.verify(input)).status, "live");
  assert.equal(calls, 1);
  now += 10_001;
  assert.equal((await verifier.verify(input)).status, "live");
  assert.equal(calls, 2);
});

test("maps adapter exceptions and timeouts to unverifiable", async () => {
  const verifier = createLiveStreamVerifier({
    timeoutMs: 100,
    adapters: { example: { verify: async () => {
      throw new Error("provider unavailable");
    } } }
  });
  const response = await verifier.verify({
    provider: "example",
    providerStreamId: "broadcast-123"
  });
  assert.equal(response.status, "unverifiable");
});

test("aborts a provider request when the verifier deadline expires", async () => {
  let observedSignal;
  const verifier = createLiveStreamVerifier({
    timeoutMs: 100,
    adapters: { example: { verify: async ({ signal }) => {
      observedSignal = signal;
      return new Promise(() => {});
    } } }
  });
  const response = await verifier.verify({
    provider: "example",
    providerStreamId: "slow-broadcast"
  });
  assert.equal(response.status, "unverifiable");
  assert.equal(observedSignal instanceof AbortSignal, true);
  assert.equal(observedSignal.aborted, true);
});

test("bounds cache cardinality when callers submit many unique stream IDs", async () => {
  let calls = 0;
  const verifier = createLiveStreamVerifier({
    maxCacheEntries: 2,
    adapters: { example: { verify: async () => {
      calls += 1;
      return { status: "live" };
    } } }
  });
  for (const providerStreamId of ["one", "two", "three"]) {
    assert.equal((await verifier.verify({ provider: "example", providerStreamId })).status, "live");
  }
  // The oldest entry is evicted instead of allowing unbounded process memory.
  assert.equal((await verifier.verify({ provider: "example", providerStreamId: "one" })).status, "live");
  assert.equal(calls, 4);
});

test("coalesces concurrent status checks for the same provider broadcast", async () => {
  let calls = 0;
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  const verifier = createLiveStreamVerifier({
    adapters: { example: { verify: async () => {
      calls += 1;
      await gate;
      return { status: "live" };
    } } }
  });
  const input = { provider: "example", providerStreamId: "same-broadcast" };
  const first = verifier.verify(input);
  const second = verifier.verify(input);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(calls, 1);
  release();
  const [a, b] = await Promise.all([first, second]);
  assert.equal(a.status, "live");
  assert.equal(b.status, "live");
  assert.equal(calls, 1);
});
