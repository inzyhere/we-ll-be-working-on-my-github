"use strict";

function validHttpUrl(value) {
  if (typeof value !== "string") return "";
  try {
    const url = new URL(value);
    return (url.protocol === "http:" || url.protocol === "https:") ? url.href : "";
  } catch (_error) {
    return "";
  }
}

async function initialise() {
  const status = document.getElementById("status");
  const source = document.getElementById("source");
  const send = document.getElementById("send");

  try {
    const tabs = await browser.tabs.query({ active: true, currentWindow: true });
    const tab = tabs && tabs[0];
    const currentPage = validHttpUrl(tab && tab.url);
    if (!tab || !Number.isInteger(tab.id) || !currentPage) {
      status.textContent = "Open a normal web page first.";
      return;
    }

    const key = "mobster_candidate_" + String(tab.id);
    const stored = await browser.storage.local.get(key);
    const candidate = stored[key];
    const recent = candidate && Number.isFinite(candidate.observedAt) &&
      Date.now() - candidate.observedAt < 5 * 60 * 1000;
    const samePage = recent && candidate.pageUrl === currentPage;

    const pageUrl = samePage ? validHttpUrl(candidate.pageUrl) : currentPage;
    const mediaUrl = samePage ? validHttpUrl(candidate.mediaUrl) : "";
    const title = samePage && candidate.title ? candidate.title : (tab.title || "");

    status.textContent = samePage
      ? "A playing video was detected in this tab."
      : "No active player signal yet. You can still analyze this page.";
    source.textContent = title || new URL(pageUrl).hostname;

    const deepLink = new URL("mobster://capture");
    deepLink.searchParams.set("url", pageUrl);
    if (mediaUrl) deepLink.searchParams.set("media", mediaUrl);
    if (title) deepLink.searchParams.set("title", title.slice(0, 180));

    send.href = deepLink.toString();
    send.setAttribute("aria-disabled", "false");
  } catch (_error) {
    status.textContent = "Could not inspect this tab. Try reopening the extension.";
  }
}

document.getElementById("send").addEventListener("click", (event) => {
  const link = event.currentTarget;
  if (link.getAttribute("aria-disabled") === "true") event.preventDefault();
});

initialise();
