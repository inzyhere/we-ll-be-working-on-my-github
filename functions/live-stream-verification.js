const ALLOWED_STATUSES = new Set([
  "live", "upcoming", "ended", "unavailable", "unverifiable"
]);
const DEFAULT_TIMEOUT_MS = 4_000;
const DEFAULT_CACHE_TTL_MS = 5_000;
const MAX_CACHE_TTL_MS = 30_000;
const DEFAULT_MAX_CACHE_ENTRIES = 1_000;

function normalizeProvider(value) {
  if (typeof value !== "string") return null;
  const provider = value.trim().toLowerCase();
  return /^[a-z0-9._-]{1,80}$/.test(provider) ? provider : null;
}

function normalizeNativeStreamId(value) {
  if (typeof value !== "string") return null;
  const streamId = value.trim();
  return streamId.length > 0 && streamId.length <= 2_048 ? streamId : null;
}

function result(status, checkedAt, cacheTtlMs = 0) {
  return {
    status: ALLOWED_STATUSES.has(status) ? status : "unverifiable",
    checkedAt: new Date(checkedAt).toISOString(),
    cacheTtlMs
  };
}

/**
 * Server-only provider verification boundary.
 *
 * Adapters must use documented provider status APIs and return a status from
 * the closed vocabulary. Client metadata is never accepted as verification.
 * An empty registry intentionally fails closed as "unverifiable".
 */
function createLiveStreamVerifier({
  adapters = {},
  clock = () => Date.now(),
  timeoutMs = DEFAULT_TIMEOUT_MS,
  cacheTtlMs = DEFAULT_CACHE_TTL_MS,
  maxCacheEntries = DEFAULT_MAX_CACHE_ENTRIES
} = {}) {
  const registry = new Map();
  for (const [key, adapter] of Object.entries(adapters)) {
    const provider = normalizeProvider(key);
    if (!provider || !adapter || typeof adapter.verify !== "function") continue;
    registry.set(provider, adapter);
  }

  const safeTimeout = Number.isFinite(timeoutMs)
    ? Math.min(Math.max(Math.floor(timeoutMs), 100), 15_000)
    : DEFAULT_TIMEOUT_MS;
  const safeCacheTtl = Number.isFinite(cacheTtlMs)
    ? Math.min(Math.max(Math.floor(cacheTtlMs), 0), MAX_CACHE_TTL_MS)
    : DEFAULT_CACHE_TTL_MS;
  const safeMaxCacheEntries = Number.isFinite(maxCacheEntries)
    ? Math.min(Math.max(Math.floor(maxCacheEntries), 1), 10_000)
    : DEFAULT_MAX_CACHE_ENTRIES;
  const cache = new Map();
  const inFlight = new Map();

  async function verify({ provider: rawProvider, providerStreamId: rawStreamId } = {}) {
    const provider = normalizeProvider(rawProvider);
    const providerStreamId = normalizeNativeStreamId(rawStreamId);
    const startedAt = clock();
    if (!provider || !providerStreamId) return result("unverifiable", startedAt);

    const adapter = registry.get(provider);
    if (!adapter) return result("unverifiable", startedAt);

    const key = `${provider}\n${providerStreamId}`;
    const cached = cache.get(key);
    if (cached && cached.expiresAt > startedAt) {
      return result(cached.status, cached.checkedAt, Math.max(0, cached.expiresAt - startedAt));
    }
    if (cached) cache.delete(key);

    // Concurrent viewers checking the same broadcast share one provider
    // request, preventing a burst from multiplying API quota consumption.
    let request = inFlight.get(key);
    if (!request) {
      request = (async () => {
        let timeout;
        const controller = new AbortController();
        try {
          const response = await Promise.race([
            Promise.resolve().then(() => adapter.verify({
              provider,
              providerStreamId,
              signal: controller.signal
            })),
            new Promise((_, reject) => {
              timeout = setTimeout(() => {
                controller.abort();
                reject(new Error("provider_timeout"));
              }, safeTimeout);
            })
          ]);
          const status = response && ALLOWED_STATUSES.has(response.status)
            ? response.status
            : "unverifiable";
          const checkedAt = clock();
          const ttl = status === "unverifiable" || status === "unavailable" ? 0 : safeCacheTtl;
          if (ttl > 0) {
            // Provider stream IDs are user-supplied. Bound cache cardinality so a
            // stream of unique IDs cannot grow a warm function instance forever.
            for (const [cachedKey, entry] of cache) {
              if (entry.expiresAt <= checkedAt) cache.delete(cachedKey);
            }
            while (cache.size >= safeMaxCacheEntries) {
              const oldestKey = cache.keys().next().value;
              if (oldestKey === undefined) break;
              cache.delete(oldestKey);
            }
            cache.set(key, { status, checkedAt, expiresAt: checkedAt + ttl });
          }
          return { status, checkedAt, cacheTtlMs: ttl };
        } catch (_) {
          return { status: "unverifiable", checkedAt: clock(), cacheTtlMs: 0 };
        } finally {
          if (timeout) clearTimeout(timeout);
        }
      })();
      inFlight.set(key, request);
    }
    try {
      const verified = await request;
      return result(verified.status, verified.checkedAt, verified.cacheTtlMs);
    } finally {
      if (inFlight.get(key) === request) inFlight.delete(key);
    }
  }

  return { verify };
}

module.exports = {
  createLiveStreamVerifier,
  normalizeProvider,
  normalizeNativeStreamId
};
