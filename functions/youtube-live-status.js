const YOUTUBE_API_BASE = "https://www.googleapis.com/youtube/v3/videos";

function createYouTubeLiveStatusAdapter({
  apiKey = process.env.YOUTUBE_DATA_API_KEY,
  fetchImpl = globalThis.fetch,
  timeoutMs = 3_500
} = {}) {
  return {
    async verify({ providerStreamId, signal: upstreamSignal }) {
      let credential;
      try {
        credential = typeof apiKey === "function" ? apiKey() : apiKey;
      } catch (_) {
        return { status: "unverifiable" };
      }
      if (!credential || typeof fetchImpl !== "function" ||
          typeof providerStreamId !== "string" || !providerStreamId.trim() ||
          providerStreamId.length > 2048) return { status: "unverifiable" };
      const url = new URL(YOUTUBE_API_BASE);
      url.searchParams.set("part", "snippet,liveStreamingDetails");
      url.searchParams.set("id", providerStreamId);
      url.searchParams.set("key", credential);
      const controller = new AbortController();
      const abortFromUpstream = () => controller.abort();
      if (upstreamSignal?.aborted) controller.abort();
      else upstreamSignal?.addEventListener("abort", abortFromUpstream, { once: true });
      const timeout = setTimeout(() => controller.abort(), timeoutMs);
      try {
        const response = await fetchImpl(url, {
          method: "GET",
          headers: { Accept: "application/json" },
          signal: controller.signal
        });
        if (!response.ok) return { status: "unverifiable" };
        const payload = await response.json();
        if (!payload || !Array.isArray(payload.items)) return { status: "unverifiable" };
        const video = payload.items.find(item => item && item.id === providerStreamId);
        if (!video) return { status: "unavailable" };
        const liveState = video.snippet?.liveBroadcastContent;
        if (liveState === "live") return { status: "live" };
        if (liveState === "upcoming") return { status: "upcoming" };
        if (video.liveStreamingDetails?.actualEndTime) return { status: "ended" };
        return { status: "unavailable" };
      } catch (_) {
        return { status: "unverifiable" };
      } finally {
        clearTimeout(timeout);
        upstreamSignal?.removeEventListener("abort", abortFromUpstream);
      }
    }
  };
}

module.exports = { createYouTubeLiveStatusAdapter };
