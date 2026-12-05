const HOST_PATTERN = /^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const VIDEO_ID_PATTERN = /^[A-Za-z0-9_-]{6,64}$/;

function normalizePeerTubeHost(value) {
  if (typeof value !== "string") return null;
  const host = value.trim().toLowerCase().replace(/\.$/, "");
  if (!HOST_PATTERN.test(host) || /^\d{1,3}(?:\.\d{1,3}){3}$/.test(host) ||
      host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
    return null;
  }
  try {
    const parsed = new URL("https://" + host);
    if (parsed.hostname !== host || parsed.port || parsed.username || parsed.password ||
        parsed.pathname !== "/" || parsed.search || parsed.hash) return null;
  } catch (_) {
    return null;
  }
  return host;
}

function parsePeerTubeStreamId(value) {
  if (typeof value !== "string") return null;
  const nativeId = value.trim();
  if (!nativeId || nativeId.length > 320) return null;
  const separator = nativeId.indexOf("/");
  if (separator <= 0 || nativeId.indexOf("/", separator + 1) !== -1) return null;
  const rawHost = nativeId.slice(0, separator);
  const host = normalizePeerTubeHost(rawHost);
  const videoId = nativeId.slice(separator + 1);
  if (!host || rawHost !== host || !VIDEO_ID_PATTERN.test(videoId)) return null;
  return { host, videoId };
}

function resolveAllowedHosts(value) {
  try {
    const raw = typeof value === "function" ? value() : value;
    const entries = Array.isArray(raw) ? raw : String(raw || "").split(",");
    return new Set(entries.map(normalizePeerTubeHost).filter(Boolean));
  } catch (_) {
    return new Set();
  }
}

/**
 * Public PeerTube live-status adapter.
 *
 * SepiaSearch results can reference arbitrary federated instances, so the
 * hostname is never fetched unless it appears in an explicit exact-host
 * allowlist controlled by the server operator. Redirects are disabled to
 * prevent an allowlisted instance from redirecting the verifier elsewhere.
 * The public GET endpoint needs no user token; private/password-protected
 * streams remain unverifiable and therefore cannot start/join Pulse.
 */
function createPeerTubeLiveStatusAdapter({
  allowedHosts = process.env.PEERTUBE_LIVE_INSTANCE_ALLOWLIST,
  fetchImpl = globalThis.fetch
} = {}) {
  return {
    async verify({ providerStreamId, signal } = {}) {
      const parsed = parsePeerTubeStreamId(providerStreamId);
      if (!parsed || typeof fetchImpl !== "function") return { status: "unverifiable" };
      const allowlist = resolveAllowedHosts(allowedHosts);
      if (!allowlist.has(parsed.host)) return { status: "unverifiable" };

      const url = new URL("/api/v1/videos/" + encodeURIComponent(parsed.videoId), "https://" + parsed.host);
      try {
        const response = await fetchImpl(url, {
          method: "GET",
          headers: { Accept: "application/json" },
          redirect: "error",
          signal
        });
        if (response.status === 404) return { status: "unavailable" };
        if (!response.ok) return { status: "unverifiable" };
        const payload = await response.json();
        if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
          return { status: "unverifiable" };
        }
        if (payload.uuid !== parsed.videoId && payload.shortUUID !== parsed.videoId) {
          return { status: "unavailable" };
        }
        if (payload.privacy?.id !== 1) return { status: "unavailable" };

        const stateId = payload.state?.id;
        if (!Number.isInteger(stateId) || typeof payload.isLive !== "boolean") {
          return { status: "unverifiable" };
        }
        if (stateId === 4) return { status: "upcoming" };
        if (stateId === 5) return { status: "ended" };
        if (stateId === 1 && payload.isLive === true) return { status: "live" };
        if (stateId === 1 && payload.isLive === false) return { status: "unavailable" };
        return { status: "unverifiable" };
      } catch (_) {
        return { status: "unverifiable" };
      }
    }
  };
}

module.exports = {
  createPeerTubeLiveStatusAdapter,
  normalizePeerTubeHost,
  parsePeerTubeStreamId
};
