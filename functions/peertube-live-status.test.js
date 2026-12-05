const test = require("node:test");
const assert = require("node:assert/strict");
const {
  createPeerTubeLiveStatusAdapter,
  normalizePeerTubeHost,
  parsePeerTubeStreamId
} = require("./peertube-live-status");

const HOST = "videos.example.org";
const UUID = "9c9de5e8-0a1e-484a-b099-e80766180a6d";
const STREAM = HOST + "/" + UUID;

function video({ isLive = true, state = 1, privacy = 1, uuid = UUID } = {}) {
  return {
    uuid,
    shortUUID: "2y84q2MQUMWPbiEcxNXMgC",
    isLive,
    state: { id: state },
    privacy: { id: privacy }
  };
}

function response(payload, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    json: async () => payload
  };
}

test("normalizes only public DNS hostnames for the exact allowlist", () => {
  assert.equal(normalizePeerTubeHost(" Videos.Example.org. "), HOST);
  assert.equal(normalizePeerTubeHost("localhost"), null);
  assert.equal(normalizePeerTubeHost("127.0.0.1"), null);
  assert.equal(normalizePeerTubeHost("videos.example.org:8443"), null);
  assert.equal(normalizePeerTubeHost("user@videos.example.org"), null);
  assert.equal(normalizePeerTubeHost("videos.example.org/path"), null);
});

test("parses a host-qualified PeerTube UUID without accepting URL or path injection", () => {
  assert.deepEqual(parsePeerTubeStreamId(STREAM), { host: HOST, videoId: UUID });
  assert.equal(parsePeerTubeStreamId("Videos.Example.org/" + UUID), null);
  assert.equal(parsePeerTubeStreamId("https://" + HOST + "/videos/watch/" + UUID), null);
  assert.equal(parsePeerTubeStreamId(HOST + "/../" + UUID), null);
  assert.equal(parsePeerTubeStreamId(HOST + "/short"), null);
});

test("fails closed without an explicit instance allowlist and does not fetch", async () => {
  let calls = 0;
  const adapter = createPeerTubeLiveStatusAdapter({
    allowedHosts: "",
    fetchImpl: async () => { calls += 1; return response(video()); }
  });
  assert.deepEqual(await adapter.verify({ providerStreamId: STREAM }), { status: "unverifiable" });
  assert.equal(calls, 0);
});

test("checks the documented public video endpoint without credentials or redirects", async () => {
  let request;
  const adapter = createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async (url, options) => {
      request = { url: url.toString(), options };
      return response(video());
    }
  });
  assert.deepEqual(await adapter.verify({ providerStreamId: STREAM }), { status: "live" });
  assert.equal(request.url, "https://" + HOST + "/api/v1/videos/" + UUID);
  assert.equal(request.options.method, "GET");
  assert.equal(request.options.redirect, "error");
  assert.deepEqual(request.options.headers, { Accept: "application/json" });
  assert.equal("Authorization" in request.options.headers, false);
});

test("accepts short UUIDs but keeps instance allowlists exact", async () => {
  const shortId = "2y84q2MQUMWPbiEcxNXMgC";
  let calls = 0;
  const notAllowlisted = createPeerTubeLiveStatusAdapter({
    allowedHosts: ["example.org"],
    fetchImpl: async () => { calls += 1; return response(video()); }
  });
  assert.deepEqual(await notAllowlisted.verify({ providerStreamId: HOST + "/" + shortId }), { status: "unverifiable" });
  assert.equal(calls, 0);

  const allowlisted = createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => {
      calls += 1;
      return response({ ...video(), shortUUID: shortId });
    }
  });
  assert.deepEqual(await allowlisted.verify({ providerStreamId: HOST + "/" + shortId }), { status: "live" });
  assert.equal(calls, 1);
});

test("maps PeerTube waiting, ended and non-live states without promoting VOD", async () => {
  const make = payload => createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => response(payload)
  });
  assert.deepEqual(await make(video({ state: 4 })).verify({ providerStreamId: STREAM }), { status: "upcoming" });
  assert.deepEqual(await make(video({ state: 5 })).verify({ providerStreamId: STREAM }), { status: "ended" });
  assert.deepEqual(await make(video({ isLive: false })).verify({ providerStreamId: STREAM }), { status: "unavailable" });
});

test("private, mismatched and unknown video records fail closed", async () => {
  const make = payload => createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => response(payload)
  });
  assert.deepEqual(await make(video({ privacy: 2 })).verify({ providerStreamId: STREAM }), { status: "unavailable" });
  assert.deepEqual(await make(video({ uuid: "another-video-id" })).verify({ providerStreamId: STREAM }), { status: "unavailable" });
  assert.deepEqual(await make({ ...video(), state: { id: 99 } }).verify({ providerStreamId: STREAM }), { status: "unverifiable" });
  assert.deepEqual(await make({ ...video(), state: null }).verify({ providerStreamId: STREAM }), { status: "unverifiable" });
});

test("missing hosts, HTTP errors and request failures never verify a stream", async () => {
  const denied = createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => response({}, 403)
  });
  assert.deepEqual(await denied.verify({ providerStreamId: STREAM }), { status: "unverifiable" });
  const missing = createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => response({}, 404)
  });
  assert.deepEqual(await missing.verify({ providerStreamId: STREAM }), { status: "unavailable" });
  const failed = createPeerTubeLiveStatusAdapter({
    allowedHosts: [HOST],
    fetchImpl: async () => { throw new Error("network unavailable"); }
  });
  assert.deepEqual(await failed.verify({ providerStreamId: STREAM }), { status: "unverifiable" });
});
