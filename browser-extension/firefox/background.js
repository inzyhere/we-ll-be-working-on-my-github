/* Mobster Firefox Android bridge. Candidate URLs remain in local extension storage. */
"use strict";

const candidateKey = (tabId) => "mobster_candidate_" + String(tabId);

function validHttpUrl(value) {
  if (typeof value !== "string" || value.length > 8192) return "";
  try {
    const url = new URL(value);
    return url.protocol === "http:" || url.protocol === "https:" ? url.href : "";
  } catch (_error) {
    return "";
  }
}

browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || message.type !== "mobster-media-candidate") return undefined;
  const tabId = sender && sender.tab ? sender.tab.id : undefined;
  if (!Number.isInteger(tabId)) return undefined;

  const pageUrl = validHttpUrl(sender.tab.url) || validHttpUrl(message.pageUrl);
  if (!pageUrl) return undefined;

  const mediaUrl = validHttpUrl(message.mediaUrl);
  const candidate = {
    pageUrl,
    mediaUrl,
    title: String(message.title || "").replace(/\s+/g, " ").slice(0, 180),
    observedAt: Date.now()
  };
  return browser.storage.local.set({ [candidateKey(tabId)]: candidate });
});

browser.tabs.onRemoved.addListener((tabId) => {
  browser.storage.local.remove(candidateKey(tabId)).catch(() => {});
});
