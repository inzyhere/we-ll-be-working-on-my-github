const YOUTUBE_SEARCH_URL = "https://www.googleapis.com/youtube/v3/search";

function discoveryError(code, message, status = 400) {
  const error = new Error(message);
  error.code = code;
  error.status = status;
  return error;
}

function normalizeSearchRequest({ query, cursor = null, limit = 20, regionCode, language }) {
  if (typeof query !== "string") {
    throw discoveryError("invalid_discovery_query", "Enter a video search query.");
  }
  const normalizedQuery = query.trim().replace(/\s+/g, " ");
  if (normalizedQuery.length < 2 || normalizedQuery.length > 200) {
    throw discoveryError("invalid_discovery_query", "Video search must contain 2–200 characters.");
  }
  if (!Number.isInteger(limit) || limit < 1 || limit > 20) {
    throw discoveryError("invalid_discovery_limit", "Video search page size must be between 1 and 20.");
  }
  if (cursor !== null && (typeof cursor !== "string" || !cursor.trim() || cursor.length > 500)) {
    throw discoveryError("invalid_discovery_cursor", "The video search cursor is invalid.");
  }
  const normalizedRegion = regionCode === undefined ? undefined : String(regionCode).toUpperCase();
  if (normalizedRegion !== undefined && !/^[A-Z]{2}$/.test(normalizedRegion)) {
    throw discoveryError("invalid_discovery_region", "Region must be a two-letter country code.");
  }
  const normalizedLanguage = language === undefined ? undefined : String(language).toLowerCase();
  if (normalizedLanguage !== undefined && !/^[a-z]{2,3}(?:-[a-z]{2})?$/.test(normalizedLanguage)) {
    throw discoveryError("invalid_discovery_language", "Language code is invalid.");
  }
  return {
    query: normalizedQuery,
    cursor: cursor || null,
    limit,
    regionCode: normalizedRegion,
    language: normalizedLanguage
  };
}

function safeThumbnail(value) {
  if (typeof value !== "string") return "";
  try {
    const url = new URL(value);
    return url.protocol === "https:" && url.hostname === "i.ytimg.com" ? url.toString() : "";
  } catch (_) {
    return "";
  }
}

/**
 * First allowlisted global-discovery adapter. This uses YouTube's supported
 * Data API, not page scraping or undocumented endpoints. It returns transient
 * search results; durable canonical indexing is a separate ingestion stage.
 */
function createYouTubeDiscoveryAdapter({
  apiKey = process.env.YOUTUBE_DATA_API_KEY,
  fetchImpl = globalThis.fetch,
  timeoutMs = 5_000
} = {}) {
  function readApiKey() {
    try {
      const value = typeof apiKey === "function" ? apiKey() : apiKey;
      return typeof value === "string" ? value.trim() : "";
    } catch (_) {
      return "";
    }
  }

  return {
    providerId: "youtube",
    isConfigured() {
      return Boolean(readApiKey());
    },
    async search(input) {
      const request = normalizeSearchRequest(input);
      const credential = readApiKey();
      if (!credential) {
        throw discoveryError("discovery_unavailable", "Video discovery is not configured yet.", 503);
      }
      if (typeof fetchImpl !== "function") {
        throw discoveryError("discovery_unavailable", "Video discovery is temporarily unavailable.", 503);
      }

      const url = new URL(YOUTUBE_SEARCH_URL);
      url.searchParams.set("part", "snippet");
      url.searchParams.set("type", "video");
      url.searchParams.set("q", request.query);
      url.searchParams.set("maxResults", String(request.limit));
      url.searchParams.set("safeSearch", "moderate");
      url.searchParams.set("key", credential);
      if (request.cursor) url.searchParams.set("pageToken", request.cursor);
      if (request.regionCode) url.searchParams.set("regionCode", request.regionCode);
      if (request.language) url.searchParams.set("relevanceLanguage", request.language);

      const controller = new AbortController();
      const timeout = setTimeout(() => controller.abort(), timeoutMs);
      try {
        const response = await fetchImpl(url, {
          method: "GET",
          headers: { Accept: "application/json" },
          signal: controller.signal
        });
        if (!response.ok) {
          const status = response.status === 403 ? 503 : 502;
          throw discoveryError("provider_search_failed", "YouTube video search is temporarily unavailable.", status);
        }
        const payload = await response.json();
        if (!payload || !Array.isArray(payload.items)) {
          throw discoveryError("invalid_provider_response", "The video provider returned an invalid response.", 502);
        }
        const items = payload.items.flatMap(item => {
          const id = item && item.id && item.id.videoId;
          const snippet = item && item.snippet;
          if (typeof id !== "string" || !/^[A-Za-z0-9_-]{11}$/.test(id) || !snippet) return [];
          const liveState = ["live", "upcoming"].includes(snippet.liveBroadcastContent)
            ? snippet.liveBroadcastContent : "none";
          return [{
            contentId: "youtube:" + id,
            providerId: "youtube",
            providerContentId: id,
            canonicalUrl: "https://www.youtube.com/watch?v=" + id,
            title: typeof snippet.title === "string" ? snippet.title.slice(0, 300) : "",
            description: typeof snippet.description === "string" ? snippet.description.slice(0, 1_000) : "",
            creatorName: typeof snippet.channelTitle === "string" ? snippet.channelTitle.slice(0, 160) : "",
            creatorId: typeof snippet.channelId === "string" ? snippet.channelId.slice(0, 128) : "",
            thumbnailUrl: safeThumbnail(snippet.thumbnails?.high?.url || snippet.thumbnails?.medium?.url || snippet.thumbnails?.default?.url),
            publishedAt: typeof snippet.publishedAt === "string" ? snippet.publishedAt : null,
            // Search results do not expose enough metadata to distinguish Shorts from long-form videos.
            contentType: liveState === "live" || liveState === "upcoming" ? "live" : "video",
            liveState,
            availabilityState: "unknown"
          }];
        });
        return {
          providerId: "youtube",
          items,
          nextCursor: typeof payload.nextPageToken === "string" ? payload.nextPageToken : null
        };
      } catch (error) {
        if (error && error.code) throw error;
        throw discoveryError(
          "provider_search_failed",
          "Video search could not reach the provider. Try again shortly.",
          502
        );
      } finally {
        clearTimeout(timeout);
      }
    }
  };
}

const GLOBAL_DAILY_SEARCH_BUDGET = 70;
const USER_DAILY_SEARCH_LIMIT = 20;
const USER_MINUTE_SEARCH_LIMIT = 5;

function youtubeQuotaDayKey(timestampMs) {
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat("en-US", {
      timeZone: "America/Los_Angeles",
      year: "numeric",
      month: "2-digit",
      day: "2-digit"
    }).formatToParts(new Date(timestampMs)).map(part => [part.type, part.value])
  );
  return parts.year + "-" + parts.month + "-" + parts.day;
}

function createGlobalDiscoveryService({
  adapters = [],
  db = null,
  clock = () => Date.now(),
  globalDailyLimit = GLOBAL_DAILY_SEARCH_BUDGET,
  userDailyLimit = USER_DAILY_SEARCH_LIMIT,
  userMinuteLimit = USER_MINUTE_SEARCH_LIMIT
} = {}) {
  const registry = new Map(adapters.map(adapter => [adapter.providerId, adapter]));

  async function consumeQuota(uid) {
    if (!db) return;
    if (typeof uid !== "string" || !uid || uid.length > 128 || uid.includes("/")) {
      throw discoveryError("unauthenticated", "Sign in before searching videos.", 401);
    }
    const now = clock();
    const dayKey = youtubeQuotaDayKey(now);
    const minuteStart = Math.floor(now / 60_000) * 60_000;
    const globalRef = db.collection("globalDiscoveryQuota").doc(dayKey);
    const userRef = db.collection("globalDiscoveryRateLimits").doc(uid);
    await db.runTransaction(async transaction => {
      const [globalSnapshot, userSnapshot] = await Promise.all([
        transaction.get(globalRef),
        transaction.get(userRef)
      ]);
      const globalCount = globalSnapshot.exists ? Number(globalSnapshot.data().requestCount || 0) : 0;
      const userData = userSnapshot.exists ? userSnapshot.data() : {};
      const userDayCount = userData.dayKey === dayKey ? Number(userData.dayCount || 0) : 0;
      const userMinuteCount = userData.minuteStart === minuteStart ? Number(userData.minuteCount || 0) : 0;
      if (globalCount >= globalDailyLimit) {
        throw discoveryError("discovery_quota_exhausted", "Video search has reached today's shared provider quota. Try again tomorrow.", 429);
      }
      if (userDayCount >= userDailyLimit || userMinuteCount >= userMinuteLimit) {
        throw discoveryError("discovery_rate_limited", "You're searching too quickly. Wait a little and try again.", 429);
      }
      transaction.set(globalRef, {
        requestCount: globalCount + 1,
        updatedAt: new Date(now)
      }, { merge: true });
      transaction.set(userRef, {
        dayKey,
        dayCount: userDayCount + 1,
        minuteStart,
        minuteCount: userMinuteCount + 1,
        updatedAt: new Date(now)
      }, { merge: true });
    });
  }

  return {
    async search({ uid, query, cursor = null, limit = 20, regionCode, language }) {
      const adapter = registry.get("youtube");
      if (!adapter) {
        throw discoveryError("discovery_unavailable", "No supported video discovery provider is configured.", 503);
      }
      const request = normalizeSearchRequest({ query, cursor, limit, regionCode, language });
      // A missing secret is a configuration failure, not a provider request.
      // Fail before consuming the shared daily budget so a misconfigured
      // deployment cannot burn the quota on requests that never reach YouTube.
      if (typeof adapter.isConfigured === "function" && !adapter.isConfigured()) {
        throw discoveryError("discovery_unavailable", "Video discovery is not configured yet.", 503);
      }
      await consumeQuota(uid);
      return adapter.search(request);
    }
  };
}

module.exports = {
  createYouTubeDiscoveryAdapter,
  createGlobalDiscoveryService,
  normalizeSearchRequest,
  youtubeQuotaDayKey
};
