# Mobster platform engagement

## YouTube

When the user explicitly connects YouTube in Me, Mobster requests `youtube.readonly` for account data and the write-capable `youtube.force-ssl` scope for supported subscription and rating actions through Google authorization. The write-capable scope is requested only after the user chooses to connect/manage YouTube.

With an in-memory access token, Mobster can:

- Read the account's channel, subscriptions, playlists and liked-video playlist.
- Refresh public like counts for up to 50 YouTube video IDs in one `videos.list` request and subscriber counts for up to 50 channel IDs in one `channels.list` request when a feed page is loaded.
- Subscribe and unsubscribe through `subscriptions.insert` / `subscriptions.delete`.
- Like, dislike and clear a rating through `videos.rate`.

Access tokens are held in process memory only and are not written to SharedPreferences or feed caches. The app stores only derived channel/video IDs and recommendation signals. A successful API response is required before Mobster updates the cached YouTube subscription/rating state.

The displayed like count is the latest value returned by the source metadata or the YouTube Data API at page load. It is not a continuously pushed live counter; YouTube does not provide a feed-wide real-time likes stream through this integration. Some videos hide like counts and some channels hide subscriber counts or are unavailable to the API.

## Other platforms

Mobster's generic Follow control is an app-local creator follow. It does not subscribe to or follow the creator inside Instagram, Facebook, TikTok, Vimeo, or other third-party platforms. Those platforms do not expose a common public follow API, and many restrict write actions to approved apps or first-party clients.

Likewise, Mobster's local like/dislike feedback is a recommendation signal, not a platform reaction, unless an explicitly supported authenticated platform API action is performed.

## User-facing truthfulness

- Never report a platform subscription or rating as successful before the platform API confirms it.
- If the user has not connected YouTube, a feed like remains a Mobster-local preference.
- Non-YouTube Follow remains Mobster-local.
- Missing channel IDs, hidden statistics, revoked permissions, quota errors and expired tokens must remain visible as action failures or unavailable metadata; never invent follower or like counts.
