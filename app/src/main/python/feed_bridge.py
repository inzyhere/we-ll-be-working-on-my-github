import json
import os
import re
import hashlib
from collections import Counter, OrderedDict
import unicodedata
from concurrent.futures import ThreadPoolExecutor, wait, FIRST_COMPLETED
from html.parser import HTMLParser
from html import unescape
import time
from urllib.parse import urlparse, urlencode, urlunparse, parse_qs, quote
from xml.etree import ElementTree
from urllib.request import Request, urlopen
import threading
import yt_dlp
import recommendation_engine

_PIPED_INSTANCE_CACHE = {"expires_at": 0.0, "urls": []}
_PIPED_INSTANCE_LOCK = threading.Lock()
_PIPED_STATIC_INSTANCES = (
    "https://pipedapi.kavin.rocks",
    "https://api.piped.yt",
)

# Explicit discovery source registries. Keep provider failures isolated: a slow
# or unavailable index must never prevent healthy sources from returning results.
VIDEO_PLATFORM_SEARCHES = [
    ("ytsearch", "YouTube", None),
    ("ia_search", "Internet Archive", "archive.org"),
    ("peertube_search", "PeerTube", "sepiasearch.org"),
    ("commons_search", "Wikimedia Commons", "commons.wikimedia.org"),
    ("websearch", "Instagram", "instagram.com"),
    ("websearch", "TikTok", "tiktok.com"),
    ("websearch", "Facebook", "facebook.com"),
    ("websearch", "Vimeo", "vimeo.com"),
    ("websearch", "Dailymotion", "dailymotion.com"),
    ("websearch", "Reddit", "reddit.com"),
    ("websearch", "X", "x.com"),
    ("websearch", "Rumble", "rumble.com"),
    ("websearch", "Twitch", "twitch.tv"),
    ("websearch", "Kick", "kick.com"),
    ("websearch", "Odysee", "odysee.com"),
    ("websearch", "Bilibili", "bilibili.com"),
    ("websearch", "VK", "vk.com"),
    ("websearch", "BitChute", "bitchute.com"),
]

# Only providers whose discovery responses carry an explicit live-state field
# belong in the Live surface. Generic search-index matches cannot prove that a
# stream is currently broadcasting and are discarded by the live-state filter.
LIVE_PLATFORM_SEARCHES = [
    ("ytsearch", "YouTube", None),
    ("peertube_search", "PeerTube", "sepiasearch.org"),
]

PLATFORM_SEARCHES = VIDEO_PLATFORM_SEARCHES + [
    ("scsearch", "SoundCloud", "soundcloud.com"),
    ("websearch", "Bandcamp", "bandcamp.com"),
]

MUSIC_PLATFORM_SEARCHES = [
    ("ytsearch", "YouTube", None),
    ("scsearch", "SoundCloud", "soundcloud.com"),
    ("websearch", "Bandcamp", "bandcamp.com"),
]

# Bounded, per-provider circuit-breaker state. A half-open probe lease prevents
# every concurrent feed request from hitting a provider immediately after its
# cooldown expires. The lease expires even if a timed-out worker never reports.
_PROVIDER_LOCK = threading.RLock()
_PROVIDER_HEALTH = {}
_PROVIDER_PROBES = {}
_PROVIDER_FAILURE_THRESHOLD = 2
_PROVIDER_BASE_COOLDOWN_SECONDS = 15
_PROVIDER_MAX_COOLDOWN_SECONDS = 240
_PROVIDER_PROBE_LEASE_SECONDS = 20
_PROVIDER_MAX_STATES = 64

# Process-wide worker budgets prevent overlapping feed requests from creating
# unbounded nested ThreadPoolExecutors on low-memory Android devices.
_DISCOVERY_POOL = ThreadPoolExecutor(max_workers=12, thread_name_prefix="mobster-discovery")
_INDEX_POOL = ThreadPoolExecutor(max_workers=16, thread_name_prefix="mobster-index")
_YOUTUBE_SEARCH_POOL = ThreadPoolExecutor(max_workers=2, thread_name_prefix="mobster-yt-search")
_YOUTUBE_DISCOVERY_POOL = ThreadPoolExecutor(max_workers=2, thread_name_prefix="mobster-yt-discovery")
_THUMBNAIL_POOL = ThreadPoolExecutor(max_workers=2, thread_name_prefix="mobster-thumbnails")
_PIPED_POOL = ThreadPoolExecutor(max_workers=3, thread_name_prefix="mobster-piped")
_SHORTS_FALLBACK_POOL = ThreadPoolExecutor(max_workers=2, thread_name_prefix="mobster-shorts-fallback")
_DISCOVERY_ADMISSION = threading.BoundedSemaphore(2)

# Short-lived metadata cache accelerates repeat searches without storing media
# bytes or signed playback URLs. Profile digest is part of the key so cached
# ranking from one user cannot leak into another user's feed.
_SEARCH_RESULT_CACHE = OrderedDict()
_SEARCH_CACHE_LOCK = threading.RLock()
_SEARCH_CACHE_MAX_ENTRIES = 64
_SEARCH_CACHE_TTL_SECONDS = {
    "home": 20.0,
    "search": 45.0,
    "shorts": 15.0,
    # Live listings go stale quickly as streams end; keep their cache brief.
    "live": 10.0,
    "music": 30.0,
    "videos": 30.0,
}


def _search_cache_key(query, limit, page, profile_json, surface):
    normalized = unicodedata.normalize("NFKC", str(query or "")).casefold()
    normalized = " ".join(normalized.split())
    try:
        profile = json.dumps(json.loads(profile_json or "{}"), sort_keys=True, separators=(",", ":"))
    except Exception:
        profile = str(profile_json or "{}")
    profile_digest = hashlib.sha256(profile.encode("utf-8")).hexdigest()[:20]
    material = "%s|%s|%s|%s|%s" % (
        normalized, int(limit), int(page), str(surface or "home"), profile_digest
    )
    return hashlib.sha256(material.encode("utf-8")).hexdigest()


def _get_search_cache(key, now=None):
    now = time.monotonic() if now is None else now
    with _SEARCH_CACHE_LOCK:
        entry = _SEARCH_RESULT_CACHE.get(key)
        if not entry:
            return None
        created_at, expires_at, payload = entry
        if expires_at <= now:
            _SEARCH_RESULT_CACHE.pop(key, None)
            return None
        _SEARCH_RESULT_CACHE.move_to_end(key)
        try:
            result = json.loads(payload)
            result["cache_hit"] = True
            result["cache_age_ms"] = max(0, int((now - created_at) * 1000))
            return json.dumps(result)
        except Exception:
            _SEARCH_RESULT_CACHE.pop(key, None)
            return None


def _put_search_cache(key, payload, surface, now=None):
    now = time.monotonic() if now is None else now
    try:
        result = json.loads(payload)
        if not result.get("ok") or not result.get("videos"):
            return
        # Cache only successful non-empty metadata responses; never cache errors.
        ttl = _SEARCH_CACHE_TTL_SECONDS.get(str(surface or "home"), 20.0)
        with _SEARCH_CACHE_LOCK:
            _SEARCH_RESULT_CACHE[key] = (now, now + ttl, payload)
            _SEARCH_RESULT_CACHE.move_to_end(key)
            while len(_SEARCH_RESULT_CACHE) > _SEARCH_CACHE_MAX_ENTRIES:
                _SEARCH_RESULT_CACHE.popitem(last=False)
    except Exception:
        return


def _youtube_video_id(page_url):
    """Extract a public YouTube video ID without accepting non-YouTube hosts."""
    parsed = urlparse(page_url or "")
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host == "youtu.be":
        candidate = parsed.path.strip("/").split("/", 1)[0]
    elif host == "youtube.com" or host.endswith(".youtube.com"):
        query = parse_qs(parsed.query)
        candidate = (query.get("v") or [""])[0]
        if not candidate:
            match = re.match(r"^/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{6,20})", parsed.path)
            candidate = match.group(1) if match else ""
    else:
        return ""
    return candidate if re.fullmatch(r"[A-Za-z0-9_-]{6,20}", candidate or "") else ""


def _piped_instance_urls():
    """Read the maintained public-instance list, with a tiny offline fallback."""
    now = time.monotonic()
    with _PIPED_INSTANCE_LOCK:
        if _PIPED_INSTANCE_CACHE["expires_at"] > now:
            return list(_PIPED_INSTANCE_CACHE["urls"])
    urls = []
    source = "https://raw.githubusercontent.com/TeamPiped/documentation/main/content/docs/public-instances/index.md"
    try:
        request = Request(source, headers={"User-Agent": "Mobster/1.0", "Accept": "text/plain"})
        with urlopen(request, timeout=2.5) as response:
            document = response.read(512 * 1024).decode("utf-8", "replace")
        for line in document.splitlines():
            if "|" not in line:
                continue
            cells = [cell.strip().strip("`") for cell in line.strip().strip("|").split("|")]
            if len(cells) < 2 or not cells[1].startswith("https://"):
                continue
            candidate = cells[1].rstrip("/")
            parsed = urlparse(candidate)
            if (parsed.scheme == "https" and parsed.hostname and
                    not parsed.username and not parsed.password and
                    not parsed.query and not parsed.fragment and
                    candidate not in urls):
                urls.append(candidate)
    except Exception:
        pass
    for candidate in _PIPED_STATIC_INSTANCES:
        if candidate not in urls:
            urls.append(candidate)
    urls = urls[:8]
    with _PIPED_INSTANCE_LOCK:
        _PIPED_INSTANCE_CACHE["urls"] = list(urls)
        _PIPED_INSTANCE_CACHE["expires_at"] = now + 6 * 60 * 60
    return urls


def _piped_public_fallback(page_url):
    """Resolve public YouTube streams via a bounded race across public Piped instances."""
    video_id = _youtube_video_id(page_url)
    if not video_id:
        return None

    def fetch_instance(instance):
        request = Request(
            instance + "/streams/" + video_id,
            headers={"User-Agent": "Mobster/1.0", "Accept": "application/json"},
        )
        with urlopen(request, timeout=2.5) as response:
            if getattr(response, "status", 200) != 200:
                return None
            payload = json.loads(response.read(2 * 1024 * 1024).decode("utf-8", "replace"))
        if not isinstance(payload, dict) or payload.get("error"):
            return None

        piped_is_live = _explicit_true(payload.get("isLive")) or _explicit_true(payload.get("is_live"))
        live_fields = {
            "is_live": piped_is_live,
            "live_status": "is_live" if piped_is_live else "",
        }
        hls, dash = payload.get("hls"), payload.get("dash")
        manifest = hls or dash
        if isinstance(manifest, str) and manifest.startswith("https://"):
            return {
                "ok": True, "url": manifest, "video_url": "", "audio_url": "",
                "title": payload.get("title") or "", "description": payload.get("description") or "",
                "subtitles": payload.get("subtitles") or [], "http_headers": {},
                "mode": "manifest",
                "mime_type": "application/x-mpegURL" if hls else "application/dash+xml",
                "resolution_path": "piped_public_fallback",
                **live_fields
            }

        def safe_streams(key):
            rows = payload.get(key) or []
            return [row for row in rows if isinstance(row, dict) and
                    str(row.get("url") or "").startswith("https://")]

        video_streams = safe_streams("videoStreams")
        audio_streams = safe_streams("audioStreams")
        progressive = [
            row for row in video_streams
            if not row.get("videoOnly") and
            str(row.get("mimeType") or "").lower().startswith("video/")
        ]
        progressive.sort(key=lambda row: (
            "avc1" in str(row.get("codec") or "").lower(),
            int(row.get("height") or 0),
            int(row.get("bitrate") or 0)
        ), reverse=True)
        if progressive:
            stream = progressive[0]
            return {
                "ok": True, "url": stream["url"], "video_url": "", "audio_url": "",
                "title": payload.get("title") or "", "description": payload.get("description") or "",
                "subtitles": payload.get("subtitles") or [],
                "http_headers": {}, "mode": "direct",
                "mime_type": stream.get("mimeType") or "video/mp4",
                "resolution_path": "piped_public_fallback",
                **live_fields
            }

        video_only = [row for row in video_streams if row.get("videoOnly")]
        if video_only and audio_streams:
            video_only.sort(key=lambda row: (
                "avc1" in str(row.get("codec") or "").lower(),
                int(row.get("height") or 0),
                int(row.get("bitrate") or 0)
            ), reverse=True)
            audio_streams.sort(key=lambda row: int(row.get("bitrate") or 0), reverse=True)
            return {
                "ok": True, "url": "", "video_url": video_only[0]["url"],
                "audio_url": audio_streams[0]["url"],
                "title": payload.get("title") or "", "description": payload.get("description") or "",
                "subtitles": payload.get("subtitles") or [],
                "video_headers": {}, "audio_headers": {},
                "mode": "merged_tracks", "resolution_path": "piped_public_fallback",
                **live_fields
            }
        return None

    pool = _PIPED_POOL
    futures = {pool.submit(fetch_instance, instance): instance
               for instance in _piped_instance_urls()[:4]}
    pending = set(futures)
    deadline = time.monotonic() + 3.2
    try:
        while pending and time.monotonic() < deadline:
            done, pending = wait(
                pending, timeout=max(0.0, deadline - time.monotonic()),
                return_when=FIRST_COMPLETED
            )
            for future in done:
                try:
                    result = future.result()
                except Exception:
                    result = None
                if result:
                    return result
    finally:
        for future in pending:
            future.cancel()
    return None

def _provider_key(label, domain):
    return (str(label or "").lower(), str(domain or "native").lower())


def _provider_is_cooling_down(label, domain, now=None):
    now = time.monotonic() if now is None else now
    key = _provider_key(label, domain)
    with _PROVIDER_LOCK:
        state = _PROVIDER_HEALTH.get(key) or {}
        open_until = float(state.get("open_until", 0.0))
        if open_until > now:
            return True
        if int(state.get("failures", 0)) >= _PROVIDER_FAILURE_THRESHOLD:
            # Cooldown has elapsed: allow exactly one half-open health probe.
            probe_until = float(_PROVIDER_PROBES.get(key, 0.0))
            if probe_until > now:
                return True
            _PROVIDER_PROBES[key] = now + _PROVIDER_PROBE_LEASE_SECONDS
        return False


def _record_provider_result(label, domain, success, now=None):
    now = time.monotonic() if now is None else now
    key = _provider_key(label, domain)
    with _PROVIDER_LOCK:
        _PROVIDER_PROBES.pop(key, None)
        state = _PROVIDER_HEALTH.setdefault(key, {"failures": 0, "open_until": 0.0})
        if success:
            state["failures"] = 0
            state["open_until"] = 0.0
        else:
            failures = int(state.get("failures", 0)) + 1
            state["failures"] = failures
            if failures >= _PROVIDER_FAILURE_THRESHOLD:
                exponent = min(4, failures - _PROVIDER_FAILURE_THRESHOLD)
                cooldown = min(_PROVIDER_MAX_COOLDOWN_SECONDS,
                               _PROVIDER_BASE_COOLDOWN_SECONDS * (2 ** exponent))
                state["open_until"] = now + cooldown
        # Fixed provider registries should stay small, but cap state defensively.
        if len(_PROVIDER_HEALTH) > _PROVIDER_MAX_STATES:
            stale = sorted(
                _PROVIDER_HEALTH.items(),
                key=lambda item: float(item[1].get("open_until", 0.0))
            )
            for stale_key, _ in stale[:len(_PROVIDER_HEALTH) - _PROVIDER_MAX_STATES]:
                _PROVIDER_HEALTH.pop(stale_key, None)
                _PROVIDER_PROBES.pop(stale_key, None)


def _platform_name(url, extractor="", fallback=""):
    host = (urlparse(url).hostname or "").lower()
    if host.startswith("www."):
        host = host[4:]
    domains = [
        (("youtube.com", "youtu.be"), "YouTube"),
        (("instagram.com",), "Instagram"),
        (("facebook.com", "fb.watch"), "Facebook"),
        (("tiktok.com",), "TikTok"),
        (("vimeo.com",), "Vimeo"),
        (("dailymotion.com", "dai.ly"), "Dailymotion"),
        (("reddit.com", "redd.it"), "Reddit"),
        (("x.com", "twitter.com"), "X"),
        (("rumble.com",), "Rumble"),
        (("twitch.tv",), "Twitch"),
        (("kick.com",), "Kick"),
        (("odysee.com",), "Odysee"),
        (("bilibili.com", "b23.tv"), "Bilibili"),
        (("vk.com",), "VK"),
        (("bitchute.com",), "BitChute"),
        (("soundcloud.com",), "SoundCloud"),
        (("bandcamp.com",), "Bandcamp"),
        (("wikimedia.org",), "Wikimedia Commons"),
    ]
    for hosts, label in domains:
        if any(host == domain or host.endswith("." + domain) for domain in hosts):
            return label
    name = str(extractor or "").lower()
    if "youtube" in name:
        return "YouTube"
    return fallback or "Web video"


def _creator_identity(entry):
    """Expose source-provided creator identity without inventing profile data."""
    entry = entry if isinstance(entry, dict) else {}
    channel_id = str(entry.get("channel_id") or entry.get("uploader_id") or "").strip()
    channel_url = str(
        entry.get("channel_url") or entry.get("uploader_url") or ""
    ).strip()
    avatar = str(
        entry.get("channel_thumbnail") or entry.get("uploader_thumbnail") or
        entry.get("channel_avatar") or ""
    ).strip()
    if not channel_url.startswith(("https://", "http://")):
        channel_url = ""
    if not avatar.startswith(("https://", "http://")):
        avatar = ""
    return {
        "channel_id": channel_id,
        "channel_url": channel_url,
        "creator_avatar": avatar,
    }


def _entry_thumbnail(entry, video_id, extractor):
    thumbnail = entry.get("thumbnail") or ""
    if not thumbnail:
        thumbnails = entry.get("thumbnails") or []
        if thumbnails:
            thumbnail = thumbnails[-1].get("url") or thumbnails[0].get("url") or ""
    if not thumbnail and "youtube" in str(extractor or "").lower() and video_id:
        thumbnail = "https://i.ytimg.com/vi/%s/hqdefault.jpg" % video_id
    return thumbnail



def _is_short_candidate(item):
    """Accept explicit Shorts/Reels routes or clips with a verified short duration.

    A generic /watch URL with missing duration is ambiguous, not evidence that
    the item is a Short. Keep it out of the Shorts surface until metadata can
    confirm that it is at most three minutes.
    """
    url = str(item.get("url") or "").lower()
    try:
        duration = int(float(item.get("duration") or 0))
    except (TypeError, ValueError, OverflowError):
        duration = 0
    host = (urlparse(url).hostname or "").lower()
    explicit_short_route = (
        "/shorts/" in url
        or "/reel/" in url
        or (host.endswith("twitch.tv") and ("/clip/" in url or host.startswith("clips.")))
        or (host.endswith("kick.com") and ("/clip/" in url or "/clips/" in url))
    )
    if duration > 180:
        return False
    if explicit_short_route:
        return True
    # Unknown duration is not proof of short-form content. Reject it unless
    # the provider URL explicitly identifies a Shorts/Reels route.
    return 0 < duration <= 180



class _PublicSearchParser(HTMLParser):
    """Collect video result links and any real preview image nested in the result."""
    def __init__(self):
        super().__init__()
        self.links = []
        self._href = None
        self._text = []
        self._thumbnail = ""

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "a":
            self._href = attrs.get("href")
            self._text = []
            self._thumbnail = ""
        elif tag == "img" and self._href is not None and not self._thumbnail:
            candidate = (attrs.get("data-src") or attrs.get("data-original") or
                         attrs.get("data-lazy-src") or attrs.get("src") or "")
            if not candidate and attrs.get("srcset"):
                candidate = attrs["srcset"].split(",")[0].strip().split(" ")[0]
            if candidate.startswith("//"):
                candidate = "https:" + candidate
            if candidate.startswith(("https://", "http://")):
                self._thumbnail = candidate

    def handle_data(self, data):
        if self._href is not None:
            self._text.append(data)

    def handle_endtag(self, tag):
        if tag == "a" and self._href is not None:
            self.links.append((self._href, " ".join(" ".join(self._text).split()), self._thumbnail))
            self._href = None
            self._text = []
            self._thumbnail = ""


def _unwrap_search_url(candidate):
    """Unwrap common search-engine redirect URLs without trusting their host."""
    parsed = urlparse(candidate)
    query = parse_qs(parsed.query)
    for key in ("uddg", "q", "url"):
        target = query.get(key, [])
        if target and target[0].startswith(("http://", "https://")):
            return target[0]
    # Bing RSS sometimes encodes the destination as base64 after a1.
    encoded = query.get("u", [""])[0]
    if encoded.startswith("a1"):
        try:
            import base64
            decoded = base64.b64decode(encoded[2:] + "===").decode("utf-8", "ignore")
            if decoded.startswith(("http://", "https://")):
                return decoded
        except Exception:
            pass
    return candidate


def _is_video_page_url(label, domain, candidate):
    """Accept concrete public video/post routes only; reject channels and landing pages."""
    try:
        parsed = urlparse(candidate)
    except Exception:
        return False
    if parsed.scheme not in ("http", "https"):
        return False
    host = (parsed.hostname or "").lower()
    if host.startswith("www."):
        host = host[4:]
    allowed_hosts = {
        "youtube.com": ("youtube.com", "youtu.be"),
        "facebook.com": ("facebook.com", "fb.watch"),
        "instagram.com": ("instagram.com",),
        "tiktok.com": ("tiktok.com",),
        "vimeo.com": ("vimeo.com",),
        "dailymotion.com": ("dailymotion.com", "dai.ly"),
        "reddit.com": ("reddit.com", "redd.it"),
        "x.com": ("x.com", "twitter.com"),
        "rumble.com": ("rumble.com",),
        "twitch.tv": ("twitch.tv",),
        "kick.com": ("kick.com",),
        "odysee.com": ("odysee.com",),
        "bilibili.com": ("bilibili.com", "b23.tv"),
        "vk.com": ("vk.com",),
        "bitchute.com": ("bitchute.com",),
    }.get(domain, (domain,))
    if not any(host == item or host.endswith("." + item) for item in allowed_hosts):
        return False
    path = parsed.path.rstrip("/").lower()
    segments = [part for part in path.split("/") if part]
    query = parse_qs(parsed.query)
    if domain == "youtube.com":
        return ((path == "/watch" and bool(query.get("v"))) or
                (len(segments) == 2 and segments[0] in ("shorts", "live") and bool(segments[1])) or
                (host == "youtu.be" and len(segments) == 1))
    if domain == "facebook.com":
        return (host == "fb.watch" and len(segments) >= 1) or (
            (path == "/watch" and bool(query.get("v"))) or any(
                len(segments) >= count and segments[0] == prefix
                for prefix, count in (("reel", 2), ("videos", 2))
            ) or (len(segments) >= 2 and segments[0] == "watch")
        )
    if domain == "instagram.com":
        return len(segments) >= 2 and segments[0] in ("reel", "tv")
    if domain == "tiktok.com":
        return len(segments) >= 3 and segments[0].startswith("@") and segments[1] == "video" and segments[2].isdigit()
    if domain == "vimeo.com":
        return bool(segments) and segments[-1].isdigit()
    if domain == "dailymotion.com":
        return (host == "dai.ly" and len(segments) == 1) or (
            len(segments) >= 2 and segments[0] == "video"
        )
    if domain == "reddit.com":
        return len(segments) >= 3 and segments[0] in ("r", "user") and segments[1] and segments[2] == "comments"
    if domain == "x.com":
        return "status" in segments and segments[-1].isdigit()
    if domain == "rumble.com":
        return (len(segments) >= 1 and
                (segments[0] in ("v", "embed") and len(segments) >= 2 or
                 (segments[0].startswith("v") and len(segments[0]) > 1)))
    if domain == "twitch.tv":
        reserved = {"directory", "downloads", "jobs", "p", "turbo", "settings", "inventory",
                    "wallet", "subscriptions", "videos", "clips", "search", "login", "signup"}
        return (
            len(segments) >= 2 and segments[0] == "videos" and segments[1].isdigit()
        ) or (len(segments) >= 2 and segments[0] == "clip") or (
            host == "clips.twitch.tv" and len(segments) == 1
        )
    if domain == "kick.com":
        reserved = {"categories", "browse", "clips", "video", "videos", "search", "login", "signup"}
        return (len(segments) == 1 and segments[0] not in reserved) or (
            len(segments) >= 2 and segments[0] in ("video", "videos", "clip", "clips")
        )
    if domain == "odysee.com":
        return len(segments) >= 2 and segments[0].startswith("@")
    if domain == "bilibili.com":
        return (host == "b23.tv" and len(segments) >= 1) or (len(segments) >= 2 and segments[0] == "video")
    if domain == "vk.com":
        return any(segment.startswith("video") for segment in segments)
    if domain == "bitchute.com":
        return len(segments) >= 2 and segments[0] in ("video", "embed")
    return False


def _parse_public_search_results(html, label, domain, limit):
    parser = _PublicSearchParser()
    parser.feed(html or "")
    rows, seen = [], set()
    for href, title, thumbnail in parser.links:
        if not href:
            continue
        candidate = href
        if candidate.startswith("/") and domain == "youtube.com":
            candidate = "https://www.youtube.com" + candidate
        candidate = _unwrap_search_url(candidate)
        parsed = urlparse(candidate)
        host = (parsed.hostname or "").lower()
        if host.startswith("www."):
            host = host[4:]
        if parsed.scheme not in ("http", "https"):
            continue
        aliases = {
            "youtube.com": {"youtu.be"},
            "facebook.com": {"fb.watch"},
            "dailymotion.com": {"dai.ly"},
            "bilibili.com": {"b23.tv"},
        }
        if not (host == domain or host.endswith("." + domain) or host in aliases.get(domain, set())):
            continue
        if not _is_video_page_url(label, domain, candidate):
            continue
        candidate = candidate.split("#", 1)[0]
        if candidate in seen:
            continue
        seen.add(candidate)
        digest = hashlib.sha256(candidate.encode("utf-8")).hexdigest()[:20]
        rows.append({
            "id": digest,
            "webpage_url": candidate,
            "title": title or (label + " video"),
            "extractor_key": label,
            "thumbnail": thumbnail,
            "_indexed_result": True,
            "duration": 0,
        })
        if len(rows) >= limit:
            break
    return rows


def _parse_bing_rss_results(xml_text, label, domain, limit):
    rows, seen = [], set()
    try:
        root = ElementTree.fromstring(xml_text or "")
    except (ElementTree.ParseError, ValueError):
        return rows
    for item in root.findall(".//item"):
        link = item.findtext("link") or ""
        title = item.findtext("title") or (label + " video")
        image_node = item.find("{http://search.yahoo.com/mrss/}thumbnail")
        thumbnail = (image_node.get("url") if image_node is not None else "") or ""
        if not thumbnail:
            enclosure = item.find("enclosure")
            thumbnail = (enclosure.get("url") if enclosure is not None else "") or ""
        candidate = _unwrap_search_url(link)
        if not _is_video_page_url(label, domain, candidate):
            continue
        candidate = candidate.split("#", 1)[0]
        if candidate in seen:
            continue
        seen.add(candidate)
        rows.append({
            "id": hashlib.sha256(candidate.encode("utf-8")).hexdigest()[:20],
            "webpage_url": candidate,
            "title": title,
            "extractor_key": label,
            "thumbnail": thumbnail,
            "_indexed_result": True,
            "duration": 0,
        })
        if len(rows) >= limit:
            break
    return rows


class _OpenGraphImageParser(HTMLParser):
    def __init__(self):
        super().__init__()
        self.image = ""

    def handle_starttag(self, tag, attrs):
        if tag != "meta" or self.image:
            return
        values = {str(k).lower(): str(v or "") for k, v in attrs}
        key = (values.get("property") or values.get("name") or "").lower()
        candidate = values.get("content", "").strip()
        if key in ("og:image", "og:image:secure_url", "twitter:image", "twitter:image:src") and candidate.startswith(("https://", "http://")):
            self.image = candidate


def _fetch_open_graph_thumbnail(page_url):
    """Best-effort poster lookup for indexed results whose search snippet has no image."""
    try:
        request = Request(page_url, headers={
            "User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Accept": "text/html,application/xhtml+xml",
            "Accept-Language": "en-US,en;q=0.8",
        })
        with urlopen(request, timeout=1.6) as response:
            body = response.read(512 * 1024).decode("utf-8", "replace")
        parser = _OpenGraphImageParser()
        parser.feed(body)
        return parser.image
    except Exception:
        return ""


def _enrich_missing_thumbnails(items, maximum=12):
    """Resolve missing public poster metadata concurrently without holding up the whole feed."""
    targets = [item for item in items if item.get("_indexed_result") and not item.get("thumbnail")][:maximum]
    if not targets:
        return items
    pool = _THUMBNAIL_POOL
    futures = {pool.submit(_fetch_open_graph_thumbnail, item["url"]): item for item in targets}
    try:
        done, _pending = wait(set(futures), timeout=0.35)
        for future in done:
            item = futures[future]
            try:
                thumbnail = future.result()
                if thumbnail:
                    item["thumbnail"] = thumbnail
            except Exception:
                pass
    finally:
        for future in futures:
            future.cancel()
    return items

def _fetch_youtube_html_page(query, per_source):
    """Fallback discovery when yt-dlp's search endpoint is blocked or empty."""
    endpoint = "https://www.youtube.com/results?" + urlencode({"search_query": query})
    request = Request(endpoint, headers={
        "User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                      "(KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36",
        "Accept": "text/html,application/xhtml+xml",
        "Accept-Language": "en-US,en;q=0.8",
    })
    with urlopen(request, timeout=4.0) as response:
        html = response.read(3 * 1024 * 1024).decode("utf-8", "replace")
    rows = _parse_public_search_results(html, "YouTube", "youtube.com", per_source)
    if rows:
        return rows
    ids = list(dict.fromkeys(re.findall(r'"videoId"\s*:\s*"([A-Za-z0-9_-]{11})"', html)))
    return [{
        "id": video_id,
        "webpage_url": "https://www.youtube.com/watch?v=" + video_id,
        "title": "YouTube video · " + query,
        "extractor_key": "Youtube",
        "duration": 0,
    } for video_id in ids[:per_source]]


def _fetch_youtube_discovery(query, per_source, offset=0):
    """Try public YouTube HTML and indexed results without serial timeout stacking."""
    pool = _YOUTUBE_DISCOVERY_POOL
    futures = {
        pool.submit(_fetch_youtube_html_page, query, per_source),
        pool.submit(_fetch_indexed_platform_page, "YouTube", "youtube.com", query, per_source, offset),
    }
    results = []
    deadline = time.monotonic() + 3.8
    first_result_at = None
    try:
        while futures and time.monotonic() < deadline:
            remaining = deadline - time.monotonic()
            if first_result_at is not None:
                remaining = min(remaining, max(0.0, first_result_at + 0.35 - time.monotonic()))
            if remaining <= 0:
                break
            done, futures = wait(futures, timeout=remaining, return_when=FIRST_COMPLETED)
            for future in done:
                try:
                    rows = future.result()
                    if rows:
                        results.extend(rows)
                        if first_result_at is None:
                            first_result_at = time.monotonic()
                except Exception:
                    pass
    finally:
        for future in futures:
            future.cancel()
    unique, seen = [], set()
    for row in results:
        url = row.get("webpage_url") or row.get("url") or row.get("id")
        if url and url not in seen:
            seen.add(url)
            unique.append(row)
    return unique[:per_source]


def _fetch_indexed_platform_page(label, domain, query, per_source, offset=0):
    """Query public indexes concurrently, returning concrete video routes only."""
    search_query = "site:%s %s" % (domain, query)
    # Search engines expose different page-offset parameters. Without these,
    # every indexed platform returned its first page forever, even while the
    # app advanced its feed page counter.
    offset = max(0, int(offset or 0))
    endpoints = (
        ("rss", "https://www.bing.com/search?" + urlencode({"format": "rss", "q": search_query, "first": offset + 1})),
        ("html", "https://html.duckduckgo.com/html/?" + urlencode({"q": search_query, "s": offset})),
        ("html", "https://www.google.com/search?" + urlencode({"tbm": "vid", "q": search_query, "start": offset})),
    )

    def fetch(kind, endpoint):
        request = Request(endpoint, headers={
            "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                          "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept": "application/rss+xml,application/xml,text/html;q=0.9,*/*;q=0.8",
            "Accept-Language": "en-US,en;q=0.8",
        })
        with urlopen(request, timeout=3.2) as response:
            body = response.read(2 * 1024 * 1024).decode("utf-8", "replace")
        return (_parse_bing_rss_results(body, label, domain, per_source)
                if kind == "rss"
                else _parse_public_search_results(body, label, domain, per_source))

    pool = _INDEX_POOL
    futures = {pool.submit(fetch, kind, endpoint) for kind, endpoint in endpoints}
    failures, results = [], []
    deadline = time.monotonic() + 3.2
    first_result_at = None
    try:
        while futures and time.monotonic() < deadline:
            remaining = deadline - time.monotonic()
            if first_result_at is not None:
                # Let independent indexes contribute before finalizing this
                # platform's batch. A 300 ms cutoff was too eager: the first
                # engine often won and slower but useful index results vanished.
                remaining = min(remaining, max(0.0, first_result_at + 0.45 - time.monotonic()))
            if remaining <= 0:
                break
            done, futures = wait(futures, timeout=remaining, return_when=FIRST_COMPLETED)
            for future in done:
                try:
                    rows = future.result()
                    if rows:
                        results.extend(rows)
                        if first_result_at is None:
                            first_result_at = time.monotonic()
                except Exception as exc:
                    failures.append(str(exc)[:90])
    finally:
        for future in futures:
            future.cancel()
    unique, seen = [], set()
    for row in results:
        url = row.get("webpage_url") or row.get("url") or row.get("id")
        if url and url not in seen:
            seen.add(url)
            unique.append(row)
            if len(unique) >= per_source:
                break
    if unique:
        return unique
    if failures:
        raise RuntimeError("public indexes unavailable: " + "; ".join(failures[:2]))
    return []


def _discovery_entry_url(entry, prefix):
    """Return a real destination URL; only native YouTube search may synthesize one."""
    url = (entry.get("webpage_url") or entry.get("original_url") or entry.get("url") or "")
    video_id = str(entry.get("id") or "")
    if not url.startswith(("https://", "http://")) and video_id and prefix == "ytsearch":
        return "https://www.youtube.com/watch?v=" + video_id
    return url if url.startswith(("https://", "http://")) else ""


def _safe_nonnegative_int(value):
    try:
        return max(0, int(float(str(value or "0").replace(",", "").strip())))
    except (TypeError, ValueError, OverflowError):
        return 0


def _archive_runtime_seconds(value):
    """Normalize Internet Archive runtime metadata to seconds."""
    value = str(value or "").strip()
    if not value:
        return 0
    try:
        if ":" in value:
            parts = [float(part) for part in value.split(":")]
            total = 0.0
            for part in parts:
                total = total * 60.0 + part
            return max(0, int(total))
        return max(0, int(float(value)))
    except (TypeError, ValueError, OverflowError):
        return 0


def _fetch_internet_archive_videos(query, per_source, offset=0):
    """Search Internet Archive's public Advanced Search API for movie items."""
    query = str(query or "").strip()
    if not query:
        return []
    # Quote a phrase and escape Lucene syntax so user input cannot alter the
    # media-type restriction or inject arbitrary query operators.
    phrase = re.sub(r'([+\-&|!(){}\[\]^"~*?:\\/])', r'\\\1', query)
    archive_query = 'mediatype:movies AND (title:"%s" OR description:"%s")' % (
        phrase, phrase
    )
    params = [
        ("q", archive_query),
        ("fl[]", "identifier"),
        ("fl[]", "title"),
        ("fl[]", "description"),
        ("fl[]", "creator"),
        ("fl[]", "date"),
        ("fl[]", "year"),
        ("fl[]", "runtime"),
        ("fl[]", "downloads"),
        ("fl[]", "licenseurl"),
        ("fl[]", "collection"),
        ("rows", str(max(1, min(50, int(per_source or 8))))),
        ("page", str(max(1, int(offset or 0) // max(1, int(per_source or 8)) + 1))),
        ("output", "json"),
    ]
    endpoint = "https://archive.org/advancedsearch.php?" + urlencode(params)
    request = Request(endpoint, headers={
        "User-Agent": "Mobster/1.0 (public media discovery)",
        "Accept": "application/json",
    })
    with urlopen(request, timeout=3.0) as response:
        payload = json.loads(response.read(1024 * 1024).decode("utf-8", "replace"))
    docs = ((payload or {}).get("response") or {}).get("docs") or []
    rows, seen = [], set()
    for item in docs:
        if not isinstance(item, dict):
            continue
        identifier = str(item.get("identifier") or "").strip()
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,120}", identifier) or identifier in seen:
            continue
        seen.add(identifier)
        creator = item.get("creator") or ""
        if isinstance(creator, list):
            creator = ", ".join(str(value) for value in creator[:3])
        title = str(item.get("title") or identifier).strip()
        rows.append({
            "id": identifier,
            "webpage_url": "https://archive.org/details/" + identifier,
            "title": title,
            "description": str(item.get("description") or "")[:1200],
            "extractor_key": "InternetArchive",
            "thumbnail": "https://archive.org/services/img/" + identifier,
            "uploader": str(creator),
            "duration": _archive_runtime_seconds(item.get("runtime")),
            "upload_date": str(item.get("date") or item.get("year") or ""),
            # Archive downloads are not video views; keep the metric separate.
            "download_count": _safe_nonnegative_int(item.get("downloads")),
            "license_url": str(item.get("licenseurl") or ""),
            "collection": item.get("collection") or [],
            "category": "Public archive",
            "_indexed_result": True,
        })
        if len(rows) >= per_source:
            break
    return rows


def _commons_plain_text(value, limit=1200):
    """Convert Commons HTML metadata fragments into short plain text."""
    text_value = unescape(re.sub(r"<[^>]*>", " ", str(value or "")))
    return " ".join(text_value.split())[:limit]


def _commons_https_media_url(value):
    value = str(value or "").strip()
    parsed = urlparse(value)
    try:
        port = parsed.port
    except ValueError:
        return ""
    host = (parsed.hostname or "").lower()
    if (parsed.scheme != "https" or host not in ("upload.wikimedia.org", "commons.wikimedia.org")
            or parsed.username or parsed.password or port not in (None, 443)):
        return ""
    return value


def _fetch_wikimedia_commons_videos(query, per_source, offset=0):
    """Search Commons file pages, then resolve only actual video files via videoinfo."""
    query = str(query or "").strip()
    if not query:
        return []
    count = max(1, min(16, int(per_source or 8)))
    search_params = urlencode({
        "action": "query",
        "list": "search",
        "srsearch": query,
        "srnamespace": 6,
        "srlimit": min(20, max(count * 2, count)),
        "sroffset": max(0, int(offset or 0)),
        "srprop": "timestamp",
        "format": "json",
        "formatversion": 2,
    })
    search_request = Request(
        "https://commons.wikimedia.org/w/api.php?" + search_params,
        headers={
            "User-Agent": "Mobster/1.0 (Android public video discovery)",
            "Accept": "application/json",
        },
    )
    with urlopen(search_request, timeout=1.5) as response:
        search_payload = json.loads(response.read(1024 * 1024).decode("utf-8", "replace"))
    search_rows = ((search_payload or {}).get("query") or {}).get("search") or []
    titles = []
    timestamps = {}
    for row in search_rows:
        if not isinstance(row, dict):
            continue
        title = str(row.get("title") or "").strip()
        if title.startswith("File:") and title not in timestamps:
            titles.append(title)
            timestamps[title] = str(row.get("timestamp") or "")
    if not titles:
        return []

    info_params = urlencode({
        "action": "query",
        "prop": "videoinfo",
        "titles": "|".join(titles[:min(20, count * 2)]),
        "viprop": "url|size|mime|mediatype|extmetadata|derivatives|thumburls",
        "viextmetadatalanguage": "en",
        "viextmetadatafilter": "LicenseShortName|LicenseUrl|Artist|Credit|ImageDescription|UsageTerms|ObjectName",
        "viurlwidth": 640,
        "format": "json",
        "formatversion": 2,
    })
    info_request = Request(
        "https://commons.wikimedia.org/w/api.php?" + info_params,
        headers={
            "User-Agent": "Mobster/1.0 (Android public video discovery)",
            "Accept": "application/json",
        },
    )
    with urlopen(info_request, timeout=1.8) as response:
        info_payload = json.loads(response.read(2 * 1024 * 1024).decode("utf-8", "replace"))
    pages = ((info_payload or {}).get("query") or {}).get("pages") or []
    if isinstance(pages, dict):
        pages = list(pages.values())
    rows = []
    extension_rank = {
        ".mp4": 0, ".m4v": 0, ".mov": 1, ".webm": 2,
        ".m3u8": 4, ".mpd": 4,
    }
    for page in pages:
        if not isinstance(page, dict):
            continue
        title = str(page.get("title") or "")
        video_infos = page.get("videoinfo") or []
        if not isinstance(video_infos, list) or not video_infos or not isinstance(video_infos[0], dict):
            continue
        info = video_infos[0]
        mime = str(info.get("mime") or "").lower()
        media_type = str(info.get("mediatype") or "").upper()
        if not (mime.startswith("video/") or media_type == "VIDEO"):
            continue
        derivatives = info.get("derivatives") or []
        candidates = []
        if isinstance(derivatives, list):
            for derivative in derivatives:
                if not isinstance(derivative, dict):
                    continue
                media_url = _commons_https_media_url(derivative.get("src"))
                if not media_url:
                    continue
                derivative_type = str(derivative.get("type") or "").lower()
                extension = os.path.splitext(urlparse(media_url).path.lower())[1]
                if extension not in extension_rank:
                    continue
                if not (derivative_type.startswith("video/") or
                        derivative_type in ("application/dash+xml", "application/vnd.apple.mpegurl",
                                            "application/x-mpegurl")):
                    continue
                try:
                    height = int(derivative.get("height") or 0)
                except (TypeError, ValueError, OverflowError):
                    height = 0
                try:
                    width = int(derivative.get("width") or 0)
                except (TypeError, ValueError, OverflowError):
                    width = 0
                try:
                    bandwidth = int(derivative.get("bandwidth") or 0)
                except (TypeError, ValueError, OverflowError):
                    bandwidth = 0
                codec_text = (derivative_type + " " + str(derivative.get("transcodekey") or "")).lower()
                codec_rank = (0 if any(codec in codec_text for codec in ("avc", "h264")) else
                              1 if any(codec in codec_text for codec in ("mpeg4", "mp4v")) else
                              3 if any(codec in codec_text for codec in ("vp9", "vp8")) else 2)
                is_manifest = extension in (".m3u8", ".mpd")
                candidates.append((
                    1 if is_manifest else 0,
                    1 if height > 1080 else 0,
                    codec_rank,
                    -height,
                    -bandwidth,
                    media_url,
                    derivative_type,
                    height,
                    width,
                ))
        original_url = _commons_https_media_url(info.get("url"))
        if original_url:
            extension = os.path.splitext(urlparse(original_url).path.lower())[1]
            if extension in extension_rank and mime.startswith("video/"):
                # Keep the original as a last-resort known-public file,
                # but prefer an explicit H.264/MPEG4 transcode over VP9.
                candidates.append((
                    0, 0, 2, 0, 0, original_url, mime, 0, 0
                ))
        if not candidates:
            continue
        candidates.sort()
        _, _, _, _, _, media_url, selected_mime, height, width = candidates[0]
        extmetadata = info.get("extmetadata") or {}
        if not isinstance(extmetadata, dict):
            extmetadata = {}
        def meta_value(key):
            value = extmetadata.get(key) or {}
            return value.get("value", "") if isinstance(value, dict) else value
        page_url = "https://commons.wikimedia.org/wiki/" + quote(title.replace(" ", "_"), safe="")
        license_url = str(meta_value("LicenseUrl") or "").strip()
        license_parts = urlparse(license_url)
        if license_parts.scheme != "https" or not license_parts.hostname:
            license_url = ""
        thumbnail = ""
        thumburls = info.get("thumburls") or []
        if isinstance(thumburls, list):
            thumbnail = next((
                _commons_https_media_url(item.get("thumburl") or item.get("url"))
                for item in thumburls if isinstance(item, dict)
                if _commons_https_media_url(item.get("thumburl") or item.get("url"))
            ), "")
        rows.append({
            "id": str(page.get("pageid") or title),
            # Use the validated derivative URL for instant direct playback;
            # retain the Commons file page separately for attribution/source.
            "webpage_url": media_url,
            "source_url": page_url,
            "title": _commons_plain_text(meta_value("ObjectName"), 180) or title.removeprefix("File:"),
            "description": _commons_plain_text(meta_value("ImageDescription"), 1200),
            "extractor_key": "WikimediaCommons",
            "thumbnail": thumbnail,
            "uploader": _commons_plain_text(meta_value("Artist"), 180),
            "duration": _safe_nonnegative_int(info.get("duration")),
            "upload_date": timestamps.get(title, ""),
            "view_count": 0,
            "license": _commons_plain_text(meta_value("LicenseShortName"), 100),
            "license_url": license_url,
            "category": "Wikimedia Commons",
            "mime_type": selected_mime,
            "width": width,
            "height": height,
            "_indexed_result": True,
        })
        if len(rows) >= count:
            break
    return rows


def _fetch_sepia_search_videos(query, per_source, offset=0):
    """Search the public federated PeerTube index through its documented API."""
    query = str(query or "").strip()
    if not query:
        return []
    count = max(1, min(30, int(per_source or 8)))
    params = urlencode({
        "search": query,
        "start": max(0, int(offset or 0)),
        "count": count,
        "sort": "-match",
        "nsfw": "false",
    })
    endpoint = "https://sepiasearch.org/api/v1/search/videos?" + params
    request = Request(endpoint, headers={
        "User-Agent": "Mobster/1.0 (federated public video discovery)",
        "Accept": "application/json",
    })
    with urlopen(request, timeout=3.0) as response:
        payload = json.loads(response.read(2 * 1024 * 1024).decode("utf-8", "replace"))
    data = (payload or {}).get("data") or []
    rows, seen = [], set()
    for item in data:
        if not isinstance(item, dict):
            continue
        video_url = str(item.get("url") or "").strip()
        account = item.get("account") or {}
        if not isinstance(account, dict):
            account = {}
        host = str(item.get("host") or account.get("host") or "").strip().lower()
        uuid = str(item.get("uuid") or "").strip()
        if not video_url and host and uuid and re.fullmatch(r"[a-z0-9.-]{1,253}", host):
            video_url = "https://" + host + "/videos/watch/" + uuid
        parsed = urlparse(video_url)
        try:
            port = parsed.port
        except ValueError:
            continue
        if (parsed.scheme != "https" or not parsed.hostname or
                parsed.username or parsed.password or port not in (None, 443)):
            continue
        if video_url in seen:
            continue
        seen.add(video_url)
        thumbnail = str(item.get("thumbnailUrl") or item.get("thumbnail") or "")
        if not thumbnail:
            thumbnail_path = str(item.get("thumbnailPath") or item.get("previewPath") or "")
            if thumbnail_path.startswith("https://"):
                thumbnail = thumbnail_path
            elif thumbnail_path.startswith("/") and parsed.hostname:
                thumbnail = "https://" + parsed.hostname + thumbnail_path
        channel = item.get("channel") or {}
        licence = item.get("licence") or item.get("license") or {}
        language = item.get("language") or {}
        category = item.get("category") or {}
        if not isinstance(channel, dict):
            channel = {}
        if not isinstance(licence, dict):
            licence = {}
        if not isinstance(language, dict):
            language = {}
        if not isinstance(category, dict):
            category = {}
        live_status = str(item.get("liveStatus") or item.get("live_status") or "").strip().lower()
        is_live = _explicit_true(item.get("isLive")) or _explicit_true(item.get("is_live")) or live_status == "is_live"
        rows.append({
            "id": uuid or video_url,
            "webpage_url": video_url,
            "title": str(item.get("name") or item.get("title") or "PeerTube video"),
            "description": str(item.get("description") or "")[:1200],
            "extractor_key": "PeerTube",
            "thumbnail": thumbnail,
            "uploader": str(account.get("displayName") or account.get("name") or
                            channel.get("displayName") or channel.get("name") or ""),
            "duration": _safe_nonnegative_int(item.get("duration")),
            "width": _safe_nonnegative_int(item.get("width")),
            "height": _safe_nonnegative_int(item.get("height")),
            "is_live": is_live,
            "live_status": live_status or ("is_live" if is_live else "not_live"),
            "upload_date": str(item.get("publishedAt") or item.get("createdAt") or ""),
            "view_count": _safe_nonnegative_int(item.get("views")),
            "like_count": _safe_nonnegative_int(item.get("likes")),
            "license": str(licence.get("label") or ""),
            "language": str(language.get("id") or ""),
            "category": str(category.get("label") or ""),
            "_indexed_result": True,
        })
        if len(rows) >= count:
            break
    return rows


def _fetch_youtube_live_page(query, per_source, offset=0):
    """Search YouTube's Live filter and keep only entries explicitly marked live."""
    search_url = "https://www.youtube.com/results?" + urlencode({
        "search_query": (str(query or "").strip() + " live").strip(),
        # YouTube's native Live search filter; unlike a text-only query this
        # asks the provider to scope results to live broadcasts.
        "sp": "EgJAAQ==",
    })
    options = {
        "quiet": True, "no_warnings": True, "skip_download": True,
        "extract_flat": "in_playlist", "noplaylist": False,
        "playliststart": max(0, int(offset or 0)) + 1,
        "playlistend": max(0, int(offset or 0)) + max(1, int(per_source or 8)),
        "socket_timeout": 4.0, "retries": 0, "extractor_retries": 0,
    }
    with yt_dlp.YoutubeDL(options) as ydl:
        result = ydl.extract_info(search_url, download=False)
    rows = []
    for entry in (result or {}).get("entries") or []:
        if not isinstance(entry, dict):
            continue
        live_status = str(entry.get("live_status") or "").strip().lower()
        is_live = _explicit_true(entry.get("is_live")) or live_status == "is_live"
        # A Live-filtered search may still contain scheduled or ended items.
        # Never infer current-live state from the filter or title alone.
        if not is_live:
            continue
        row = dict(entry)
        candidate = _discovery_entry_url(row, "ytsearch")
        if not candidate or _youtube_video_id(candidate) == "":
            continue
        row["webpage_url"] = candidate
        row["is_live"] = True
        row["live_status"] = "is_live"
        rows.append(row)
        if len(rows) >= max(1, int(per_source or 8)):
            break
    return rows


def _fetch_platform_page(prefix, label, domain, query, surface, offset, per_source):
    if prefix == "ytsearch" and surface == "live":
        return _fetch_youtube_live_page(query, per_source, offset)
    if prefix == "peertube_search":
        return _fetch_sepia_search_videos(query, per_source, offset)
    if prefix == "commons_search":
        return _fetch_wikimedia_commons_videos(query, per_source, offset)
    if prefix == "ia_search":
        return _fetch_internet_archive_videos(query, per_source, offset)
    if prefix == "websearch" and domain:
        is_short_query = surface == "shorts" or (surface == "home" and re.search(r"\b(short|shorts|reels)\b", query, re.I))
        search_query = (query + " short video").strip() if is_short_query else query
        return _fetch_indexed_platform_page(label, domain, search_query, per_source, offset)

    search_query = query if not domain or prefix == "scsearch" else "%s site:%s" % (query, domain)
    if surface == "shorts" or (surface == "home" and re.search(r"\b(short|shorts|reels)\b", query, re.I)):
        search_query = (search_query + (" #shorts" if prefix == "ytsearch" else " short video")).strip()
    search_term = "%s%d:%s" % (prefix, offset + per_source, search_query)

    def native_search():
        options = {
            "quiet": True, "no_warnings": True, "skip_download": True,
            "extract_flat": "in_playlist", "noplaylist": False,
            "playliststart": offset + 1,
            "playlistend": offset + per_source,
            # SoundCloud's search endpoint is slower than native YouTube
            # search on some mobile networks. Give it a bounded independent
            # request budget while keeping retries disabled.
            "socket_timeout": 3.2 if prefix == "scsearch" else 4.0,
            "retries": 0,
            "extractor_retries": 0,
        }
        with yt_dlp.YoutubeDL(options) as ydl:
            result = ydl.extract_info(search_term, download=False)
        return (result or {}).get("entries") or []

    if label == "YouTube" and domain is None:
        # Race native yt-dlp search against the public HTML/index fallbacks.
        # The old serial chain could take 14+ seconds, longer than either
        # Home's or Shorts' overall discovery deadline, yielding false empty feeds.
        pool = _YOUTUBE_SEARCH_POOL
        futures = {pool.submit(native_search), pool.submit(_fetch_youtube_discovery, query, per_source, offset)}
        results = []
        deadline = time.monotonic() + 3.4
        first_result_at = None
        try:
            while futures and time.monotonic() < deadline:
                remaining = deadline - time.monotonic()
                if first_result_at is not None:
                    remaining = min(remaining, max(0.0, first_result_at + 0.35 - time.monotonic()))
                if remaining <= 0:
                    break
                done, futures = wait(futures, timeout=remaining, return_when=FIRST_COMPLETED)
                for future in done:
                    try:
                        rows = future.result()
                        if rows:
                            results.extend(rows)
                            if first_result_at is None:
                                first_result_at = time.monotonic()
                    except Exception:
                        pass
        finally:
            for future in futures:
                future.cancel()
        unique, seen = [], set()
        for row in results:
            url = row.get("webpage_url") or row.get("original_url") or row.get("url") or row.get("id")
            if url and url not in seen:
                seen.add(url)
                unique.append(row)
        return unique[:per_source]

    return native_search()



def _youtube_renderer_text(value):
    """Read YouTube's simpleText/runs representation without depending on its page layout."""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, dict):
        if isinstance(value.get("simpleText"), str):
            return value["simpleText"].strip()
        runs = value.get("runs") or []
        return "".join(str(run.get("text") or "") for run in runs if isinstance(run, dict)).strip()
    return ""


def _parse_youtube_playlist_html(html_text, limit=8):
    """Fallback parser for playlistRenderer records in YouTube's embedded initial data."""
    body = html_text or ""
    rows, seen = [], set()
    cursor = 0
    while len(rows) < max(1, min(int(limit or 8), 16)):
        found = re.search(r'"playlistRenderer"\s*:\s*', body[cursor:])
        if found is None:
            break
        cursor += found.end()
        object_start = body.find("{", cursor)
        if object_start < 0:
            break
        depth, in_string, escaped, end = 0, False, False, -1
        for index in range(object_start, min(len(body), object_start + 24000)):
            char = body[index]
            if in_string:
                if escaped:
                    escaped = False
                elif char == "\\":
                    escaped = True
                elif char == '"':
                    in_string = False
                continue
            if char == '"':
                in_string = True
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    end = index + 1
                    break
        if end < 0:
            continue
        try:
            item = json.loads(body[object_start:end])
        except (TypeError, ValueError):
            continue
        playlist_id = str(item.get("playlistId") or "").strip()
        if not playlist_id or playlist_id in seen:
            continue
        seen.add(playlist_id)
        title = _youtube_renderer_text(item.get("title")) or "YouTube playlist"
        owner = _youtube_renderer_text(item.get("shortBylineText") or item.get("longBylineText"))
        count_text = _youtube_renderer_text(item.get("videoCountText") or item.get("videoCountShortText"))
        raw_count = item.get("videoCount") or ""
        count_source = str(raw_count) if raw_count else count_text
        match = re.search(r"(\d[\d,]*(?:\.\d+)?)\s*([KMB]?)", count_source, re.IGNORECASE)
        if match:
            numeric = float(match.group(1).replace(",", ""))
            multiplier = {"K": 1_000, "M": 1_000_000, "B": 1_000_000_000}.get(match.group(2).upper(), 1)
            count = int(numeric * multiplier)
        else:
            count = 0
        thumbnails = ((item.get("thumbnail") or {}).get("thumbnails") or [])
        thumbnail = next((str(row.get("url") or "") for row in reversed(thumbnails)
                          if isinstance(row, dict) and str(row.get("url") or "").startswith(("https://", "http://"))), "")
        rows.append({
            "id": playlist_id,
            "url": "https://www.youtube.com/playlist?list=" + playlist_id,
            "title": title,
            "thumbnail": thumbnail,
            "uploader": owner,
            "playlist_count": count,
            "platform": "YouTube",
        })
    return rows


def _fetch_youtube_playlists(query, limit=8, offset=0):
    """Discover public YouTube playlist pages separately from video search."""
    query = (query or "").strip() or "popular videos"
    limit = max(1, min(int(limit or 8), 16))
    offset = max(0, int(offset or 0))
    options = {
        "quiet": True, "no_warnings": True, "skip_download": True,
        "extract_flat": "in_playlist", "noplaylist": False,
        "playliststart": offset + 1, "playlistend": offset + limit,
        "socket_timeout": 5.0, "retries": 0, "extractor_retries": 0,
    }
    rows = []
    try:
        # YouTube's search extractor defaults to videos only. Use the
        # native playlist filter (sp=EgIQAw==) instead of ytsearch, which
        # cannot discover playlist entities.
        search_url = "https://www.youtube.com/results?" + urlencode({
            "search_query": query,
            "sp": "EgIQAw==",
        })
        with yt_dlp.YoutubeDL(options) as ydl:
            result = ydl.extract_info(search_url, download=False)
        for entry in (result or {}).get("entries") or []:
            if not isinstance(entry, dict):
                continue
            candidate = (entry.get("webpage_url") or entry.get("url") or "")
            playlist_id = str(entry.get("id") or "")
            if not candidate.startswith(("https://", "http://")) and playlist_id:
                candidate = "https://www.youtube.com/playlist?list=" + playlist_id
            parsed = urlparse(candidate)
            query_values = parse_qs(parsed.query)
            if not (parsed.hostname or "").lower().endswith("youtube.com"):
                continue
            if not (parsed.path.rstrip("/") == "/playlist" and query_values.get("list")):
                continue
            playlist_id = query_values["list"][0]
            count = entry.get("playlist_count") or entry.get("n_entries") or 0
            try:
                count = max(0, int(count))
            except (TypeError, ValueError):
                count = 0
            thumbnail = entry.get("thumbnail") or ""
            thumbnails = entry.get("thumbnails") or []
            if not thumbnail and thumbnails:
                thumbnail = thumbnails[-1].get("url") or thumbnails[0].get("url") or ""
            rows.append({
                "id": playlist_id, "url": candidate, "title": entry.get("title") or "YouTube playlist",
                "thumbnail": thumbnail, "uploader": entry.get("uploader") or entry.get("channel") or "",
                "playlist_count": count, "platform": "YouTube",
            })
            if len(rows) >= limit:
                break
    except Exception:
        # YouTube frequently changes the HTML renderer around search results.
        # Fall back to its embedded playlistRenderer objects rather than silently
        # dropping every playlist when yt-dlp's page extractor stops matching.
        try:
            request = Request(
                "https://www.youtube.com/results?" + urlencode({"search_query": query, "sp": "EgIQAw=="}),
                headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
                         "Accept-Language": "en-US,en;q=0.8"},
            )
            with urlopen(request, timeout=4.0) as response:
                html_text = response.read(3 * 1024 * 1024).decode("utf-8", "replace")
            rows = _parse_youtube_playlist_html(html_text, limit)
        except Exception:
            rows = []
    if not rows:
        # yt-dlp can return an empty result without raising when its renderer
        # parser becomes stale; run the same independent HTML fallback.
        try:
            request = Request(
                "https://www.youtube.com/results?" + urlencode({"search_query": query, "sp": "EgIQAw=="}),
                headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"},
            )
            with urlopen(request, timeout=4.0) as response:
                rows = _parse_youtube_playlist_html(response.read(3 * 1024 * 1024).decode("utf-8", "replace"), limit)
        except Exception:
            rows = []
    unique, seen = [], set()
    for row in rows:
        if row["url"] not in seen:
            seen.add(row["url"])
            unique.append(row)
    return unique


def _candidate_was_seen(url, request_seen, persistent_seen):
    """Apply the same cross-session deduplication rule on every feed page."""
    return bool(url) and (url in request_seen or url in persistent_seen)


def _discovery_has_more(source_has_more, generic_discovery):
    """Keep bounded generic discovery moving past empty/deduplicated pages."""
    return bool(source_has_more or generic_discovery)


def _personalized_discovery_lanes(profile, surface, fallback_lanes):
    """Use coarse, approved topic affinity to guide provider candidate retrieval.

    Personal watch titles, searches and creator identities stay local. The full
    profile is still used by the local ranker after candidates return; only
    whitelisted topic categories are included in public provider search terms.
    """
    profile = profile if isinstance(profile, dict) else {}
    suffix = "shorts" if surface == "shorts" else "videos"
    allowed_topics = {
        "gaming", "sports", "music", "comedy", "technology", "movies",
        "dance", "food", "travel", "science", "news", "education",
        "animation", "fitness", "animals", "fashion", "documentary",
        "cooking", "history", "automotive", "business", "art",
    }
    weighted = Counter()
    topic_affinity = profile.get("topic_affinity") or {}
    if isinstance(topic_affinity, dict):
        for topic, score in topic_affinity.items():
            value = recommendation_engine._safe_float(score)
            if value <= 0:
                continue
            for category in dict.fromkeys(recommendation_engine._tokens(topic)):
                if category in allowed_topics:
                    weighted[category] += min(12.0, value)

    topics = []
    for category, _score in weighted.most_common(8):
        phrase = "%s %s" % (category, suffix)
        if phrase not in topics:
            topics.append(phrase)

    # Keep exploration alive for cold starts and blend it with learned topics.
    for lane in fallback_lanes:
        if len(topics) >= 10:
            break
        if lane not in topics:
            topics.append(lane)
    return topics or list(fallback_lanes)


def _search_videos_impl(query, limit=24, page=0, profile_json='{}', surface='home'):
    """Build one mixed feed from provider candidates, then rank the combined pool."""
    query = (query or "").strip()
    limit = max(1, min(int(limit or 24), 32))
    page = max(0, int(page or 0))
    if surface == "live":
        search_sources = LIVE_PLATFORM_SEARCHES
    elif surface == "music":
        search_sources = MUSIC_PLATFORM_SEARCHES
    elif surface in ("videos", "home"):
        search_sources = VIDEO_PLATFORM_SEARCHES
    else:
        search_sources = PLATFORM_SEARCHES
    videos, errors, source_has_more = [], [], False
    seen = set()
    try:
        profile = json.loads(profile_json or "{}")
    except (TypeError, ValueError):
        profile = {}
    if not isinstance(profile, dict):
        profile = {}
    # Search intent is a first-class context feature for the same ranker used
    # by Home and Shorts, not a fabricated engagement metric.
    if query:
        profile["active_query"] = query
    else:
        profile.pop("active_query", None)
    seen_urls = set(profile.get("seen_urls", []) or [])
    normalized_query = query.lower()
    home_region = ""
    for regional_prefix in ("trending videos in ", "popular entertainment videos in "):
        if normalized_query.startswith(regional_prefix):
            home_region = query[len(regional_prefix):].strip()
            break
    generic_home = (surface == "home" and not normalized_query) or (
        surface != "live" and normalized_query in {"popular videos", "trending videos", "for you"}
    ) or (surface != "live" and bool(home_region))
    generic_shorts = surface == "shorts" and (
        not normalized_query or normalized_query in {
            "popular short videos reels shorts", "popular shorts", "trending shorts"
        }
    )
    home_lanes = (
        "music performances", "gaming highlights", "sports highlights",
        "comedy clips", "technology videos", "movie trailers",
        "dance videos", "viral creator videos", "documentary clips",
        "food and travel videos", "live streams", "live sports streams",
        "live music streams", "live news streams", "animation videos",
        "viral short videos #shorts", "trending reels short videos",
        "creator shorts and vertical clips", "gaming shorts and highlights",
    )
    shorts_lanes = (
        "viral dance shorts", "funny comedy shorts", "gaming shorts",
        "sports moments shorts", "music shorts", "creator reels",
        "food shorts", "satisfying videos shorts", "pet videos shorts",
        "movie scene shorts", "travel shorts", "tech shorts",
    )
    home_lanes = _personalized_discovery_lanes(profile, "home", home_lanes)
    shorts_lanes = _personalized_discovery_lanes(profile, "shorts", shorts_lanes)
    # Home discovery fans out across independent video platforms. YouTube uses
    # yt-dlp's native search; other providers use domain-targeted public-index
    # searches. Unavailable providers are allowed to fail independently.
    if generic_home:
        search_sources = VIDEO_PLATFORM_SEARCHES
    elif generic_shorts:
        # Home and Shorts share the exact same provider registry. Discovery is
        # surface-specific only in ranking/query policy; provider coverage must
        # never silently diverge between feed surfaces.
        search_sources = VIDEO_PLATFORM_SEARCHES
    per_source = max(
        12 if surface == "music" else (3 if surface in ("home", "shorts") else 8),
        (limit + max(1, len(search_sources)) - 1) // max(1, len(search_sources))
    )
    offset = page * per_source
    rotation_epoch = int(time.time() // 1800)

    # Return a useful first batch on a bounded deadline. The previous
    # executor context manager waited for every provider (up to 9 seconds),
    # so one slow Google-indexed source held the entire Home feed hostage.
    pool = _DISCOVERY_POOL
    futures = {}
    playlist_future = None
    playlists = []
    cooling_providers = []
    for source_index, (prefix, label, domain) in enumerate(search_sources):
        if _provider_is_cooling_down(label, domain):
            cooling_providers.append(label)
            continue
        effective_query = query
        effective_offset = offset
        if surface == "live":
            effective_query = (query + " live stream").strip()
        if generic_home:
            # Three pages rotate through all 12 topic lanes before advancing
            # the per-lane offset, so a sparse provider cannot strand Home at
            # its first eight results.
            lane_index = (rotation_epoch + (page % 3) * 4 + source_index * 3) % len(home_lanes)
            effective_query = home_lanes[lane_index] + ((" in " + home_region) if home_region else "")
            effective_offset = (page // 3) * per_source
        elif generic_shorts:
            # Rotate each platform through distinct short-form topics. Web
            # providers use public-index results; YouTube uses its own Shorts
            # search plus the HTML/index fallback when yt-dlp returns empty.
            lane_index = (rotation_epoch + (page % len(shorts_lanes))
                          + source_index * 5) % len(shorts_lanes)
            effective_query = shorts_lanes[lane_index]
            effective_offset = (page // len(shorts_lanes)) * per_source
        futures[pool.submit(
            _fetch_platform_page, prefix, label, domain, effective_query,
            surface, effective_offset, per_source
        )] = (label, domain, prefix, False)
    # Home gets a separate, provider-confirmed live discovery lane. These
    # entries are merged into the same ranked feed, but only if the source
    # explicitly marks them as currently live.
    if generic_home:
        for live_prefix, live_label, live_domain in LIVE_PLATFORM_SEARCHES:
            if _provider_is_cooling_down(live_label, live_domain):
                continue
            live_future = pool.submit(
                _fetch_platform_page, live_prefix, live_label, live_domain,
                "live streams", "live", offset, max(2, per_source // 2)
            )
            futures[live_future] = (live_label, live_domain, live_prefix, True)
    if surface in ("search", "videos") and page == 0:
        playlist_future = pool.submit(_fetch_youtube_playlists, query, min(8, limit), 0)
    pending = set(futures)
    if playlist_future is not None:
        pending.add(playlist_future)
    # Cold-start discovery is deliberately bounded; cached results render
    # immediately while this request replenishes the next batch.
    # Keep first paint inside a mobile-friendly budget. Slow providers are
    # abandoned for this batch and can compete again on the next page.
    deadline = time.monotonic() + (
        4.2 if surface == "music" else
        (5.8 if surface == "home" else (4.8 if surface == "shorts" else (3.0 if surface == "search" else 3.0)))
    )
    # Music search gets a slightly longer aggregation window so SoundCloud can
    # contribute alongside faster sources without delaying the first results
    # by the full provider timeout.
    aggregation_window = 0.75 if surface == "music" else (4.5 if surface == "home" else (3.2 if surface == "shorts" else 0.9))
    first_result_at = None
    try:
        # Once the first source responds, allow a short aggregation window for
        # other providers. Breaking on the first non-empty result made the feed
        # effectively single-platform even though all providers were queried.
        while pending and time.monotonic() < deadline:
            remaining = deadline - time.monotonic()
            if first_result_at is not None:
                # Keep a brief aggregation window after the first source returns.
                # Long waits here delayed the first visible Home/Shorts cards even
                # when one provider had already produced usable candidates.
                remaining = min(remaining, max(0.0, first_result_at + aggregation_window - time.monotonic()))
            if remaining <= 0:
                break
            done, pending = wait(
                pending,
                timeout=min(remaining, 0.6 if first_result_at is not None else remaining),
                return_when=FIRST_COMPLETED,
            )
            if not done:
                continue
            for future in done:
                if future is playlist_future:
                    try:
                        playlists.extend(future.result() or [])
                    except Exception as exc:
                        errors.append("YouTube playlists: %s" % str(exc)[:120])
                    continue
                label, domain, prefix, is_live_lane = futures[future]
                try:
                    entries = future.result()
                    _record_provider_result(label, domain, True)
                    if len(entries) >= per_source:
                        source_has_more = True
                    for entry in entries:
                        if not entry:
                            continue
                        video_id = str(entry.get("id") or "")
                        url = _discovery_entry_url(entry, prefix)
                        if not url:
                            continue
                        entry_is_live = _explicit_true(entry.get("is_live")) or str(entry.get("live_status") or "").lower() == "is_live"
                        if is_live_lane and not entry_is_live:
                            continue
                        host_platform = _platform_name(url, entry.get("extractor_key") or entry.get("extractor"), label)
                        if domain and host_platform != label:
                            continue
                        if _candidate_was_seen(url, seen, seen_urls):
                            continue
                        seen.add(url)
                        extractor = entry.get("extractor_key") or entry.get("extractor") or label
                        videos.append({
                            "id": video_id or url,
                            "title": entry.get("title") or "Untitled video",
                            "url": url,
                            "thumbnail": _entry_thumbnail(entry, video_id, extractor),
                            "_indexed_result": bool(entry.get("_indexed_result")),
                            "uploader": entry.get("uploader") or entry.get("channel") or "",
                            "duration": _safe_nonnegative_int(entry.get("duration")),
                            "width": _safe_nonnegative_int(entry.get("width")),
                            "height": _safe_nonnegative_int(entry.get("height")),
                            "is_live": _explicit_true(entry.get("is_live")) or str(entry.get("live_status") or "").lower() == "is_live",
                            "live_status": str(entry.get("live_status") or ""),
                            "is_short": _is_short_candidate({"url": url, "duration": entry.get("duration")}),
                            "upload_date": entry.get("upload_date") or "",
                            "category": entry.get("category") or (
                                (entry.get("categories") or [""])[0]
                                if isinstance(entry.get("categories"), list) else ""
                            ),
                            "language": entry.get("language") or entry.get("audio_language") or entry.get("original_language") or "",
                            "view_count": _safe_nonnegative_int(entry.get("view_count")),
                            "download_count": _safe_nonnegative_int(entry.get("download_count")),
                            "license_url": str(entry.get("license_url") or ""),
                            "license": str(entry.get("license") or ""),
                            "source_url": str(entry.get("source_url") or url),
                            "like_count": _safe_nonnegative_int(entry.get("like_count")),
                            "channel_follower_count": _safe_nonnegative_int(
                                entry.get("channel_follower_count") or entry.get("follower_count")
                            ),
                            **_creator_identity(entry),
                            "platform": host_platform,
                        })
                except Exception as exc:
                    _record_provider_result(label, domain, False)
                    errors.append("%s: %s" % (label, str(exc)[:140]))
            if videos and first_result_at is None:
                first_result_at = time.monotonic()
    finally:
        # Do not block this request while slow providers finish in the background.
        for future in pending:
            future.cancel()
    if playlist_future is not None and playlist_future in pending:
        # Playlist discovery is best-effort and must never hold up video results.
        pending.discard(playlist_future)
    if pending:
        # A timed-out provider is not evidence that another page exists.
        # Keep the timeout visible, but only a full result page or a rotating
        # generic discovery lane should advertise more results.
        # Preserve which providers missed the feed deadline. Returning only a
        # generic "no public video" message hid the actual failure mode.
        for future in pending:
            label, domain, _prefix, _is_live_lane = futures[future]
            # A single feed deadline miss is not proof that a provider is
            # unhealthy. Do not trip its circuit breaker: slower public search
            # indexes must get another chance on the next page/refresh.
            errors.append("%s: search timed out before returning results" % label)
    if cooling_providers:
        errors.extend("%s: temporarily cooling down after repeated failures" % label
                      for label in cooling_providers)

    if surface == "live":
        # Only provider-confirmed live broadcasts belong in this tab. Upcoming
        # and ended streams are deliberately excluded rather than mislabeled.
        videos = [item for item in videos if _live_search_priority(item) == 0]
        videos.sort(key=_live_search_priority)
    if surface == "shorts":
        videos = [item for item in videos if _is_short_candidate(item)]
        # Refill sparse Shorts pages as well as completely empty ones. A single
        # fast provider must not monopolize the surface while other platforms
        # have not yet contributed. Eight items is the minimum useful first batch.
        if len(videos) < min(8, limit):
            fallback_queries = ("viral short videos", "trending reels",
                                "popular creator clips")
            # Refill Shorts from every eligible video platform, not just YouTube.
            # Each platform gets a short-form query and competes on the same deadline.
            fallback_sources = [
                source for source in search_sources
                if not _provider_is_cooling_down(source[1], source[2])
            ]
            fallback_pool = _SHORTS_FALLBACK_POOL
            fallback_futures = {
                fallback_pool.submit(
                    _fetch_platform_page, prefix, label, domain,
                    fallback_queries[index % len(fallback_queries)],
                    "shorts", offset, per_source
                ): (label, domain, prefix)
                for index, (prefix, label, domain) in enumerate(fallback_sources)
            }
            fallback_pending = set(fallback_futures)
            fallback_deadline = time.monotonic() + 1.4
            try:
                # Collect the full short deadline rather than stopping after
                # the first platform supplies eight clips. Otherwise one fast
                # provider can monopolize Shorts instead of keeping it mixed.
                while fallback_pending and time.monotonic() < fallback_deadline:
                    remaining = fallback_deadline - time.monotonic()
                    if remaining <= 0:
                        break
                    done, fallback_pending = wait(
                        fallback_pending, timeout=remaining, return_when=FIRST_COMPLETED
                    )
                    if not done:
                        break
                    for future in done:
                        fallback_label, fallback_domain, fallback_prefix = fallback_futures[future]
                        try:
                            fallback_entries = future.result()
                            _record_provider_result(fallback_label, fallback_domain, True)
                            if len(fallback_entries) >= per_source:
                                source_has_more = True
                            for entry in fallback_entries:
                                if not entry:
                                    continue
                                video_id = str(entry.get("id") or "")
                                url = _discovery_entry_url(entry, fallback_prefix)
                                if not url:
                                    continue
                                detected_platform = _platform_name(
                                    url, entry.get("extractor_key") or entry.get("extractor"), fallback_label
                                )
                                if fallback_domain and detected_platform != fallback_label:
                                    continue
                                item = {
                                    "id": video_id or url,
                                    "title": entry.get("title") or "Short video",
                                    "url": url,
                                    "thumbnail": _entry_thumbnail(entry, video_id,
                                        entry.get("extractor_key") or entry.get("extractor")),
                                    "_indexed_result": bool(entry.get("_indexed_result")),
                                    "uploader": entry.get("uploader") or entry.get("channel") or "",
                                    "duration": int(entry.get("duration") or 0),
                                    "upload_date": entry.get("upload_date") or "",
                                    "view_count": int(entry.get("view_count") or 0),
                                    "like_count": int(entry.get("like_count") or 0),
                                    "channel_follower_count": int(entry.get("channel_follower_count") or entry.get("follower_count") or 0),
                                    **_creator_identity(entry),
                                    "platform": detected_platform,
                                }
                                if _is_short_candidate(item) and not _candidate_was_seen(url, seen, seen_urls):
                                    videos.append(item)
                                    seen.add(url)
                        except Exception as exc:
                            _record_provider_result(fallback_label, fallback_domain, False)
                            errors.append("%s Shorts fallback: %s" % (fallback_label, str(exc)[:100]))
            finally:
                # Slow fallback searches must not hold up an already usable feed.
                for future in fallback_pending:
                    future.cancel()

    # Rank within each platform, then round-robin the ranked queues. Ranking
    # the combined list after mixing used to undo the platform balance: a single
    # high-scoring provider could occupy nearly every visible feed slot.
    source_counts = {}
    for item in videos:
        source_counts[item["platform"]] = source_counts.get(item["platform"], 0) + 1

    # Normalize only the tie-break input order. Every candidate still competes
    # in one global ranking call; this prevents provider completion races from
    # changing the order of otherwise equal-scoring candidates.
    configured_platform_order = [label for _prefix, label, _domain in search_sources]
    platform_priority = {label: index for index, label in enumerate(configured_platform_order)}
    videos.sort(key=lambda item: platform_priority.get(
        item.get("platform", ""), len(platform_priority)
    ))

    # Rank the complete candidate pool together. Per-provider ranking followed
    # by round-robin interleaving destroys cross-platform comparisons: a weak
    # candidate from one source can be forced above a much better candidate
    # from another. The ranker now scores globally and applies platform,
    # creator and topic diversity as a final constrained re-rank.
    mixed = recommendation_engine.rank_candidates(videos, profile, surface)
    if surface == "home":
        # Keep Home genuinely mixed when providers return these content types.
        # Preserve the ranker order within each type, but prevent all Shorts or
        # confirmed live streams from being pushed below the first page.
        for predicate, slot in (
            (lambda item: _explicit_true(item.get("is_short")) or _is_short_candidate(item), 2),
            (lambda item: _live_search_priority(item) == 0, 5),
        ):
            visible = mixed[:limit]
            candidate = next((item for item in mixed if predicate(item) and item not in visible), None)
            if candidate is not None:
                mixed.remove(candidate)
                mixed.insert(min(slot, len(mixed)), candidate)
    # A query explicitly asking for live streams should not bury confirmed live
    # broadcasts under popular VOD results. Keep the adaptive ranker order within
    # each state bucket; upcoming streams remain visible but never labelled LIVE.
    live_intent = bool(re.search(r"\b(live|streaming|streams?)\b", normalized_query))
    if live_intent:
        mixed.sort(key=_live_search_priority)
    # Resolve public poster metadata concurrently when search indexes omit images.
    mixed = _enrich_missing_thumbnails(mixed, maximum=min(16, limit))

    if not mixed and not playlists:
        detail = " | ".join(errors[:3]) if errors else "No source returned a playable public video."
        return json.dumps({"ok": False, "query": query,
                           "error": "Video sources are temporarily unavailable. " + detail,
                           "videos": [], "has_more": _discovery_has_more(
                               source_has_more, generic_home or generic_shorts
                           )})
    return json.dumps({
        "ok": True, "query": query, "videos": mixed[:limit],
        "playlists": playlists[:8],
        "sources": sorted(source_counts),
        "source_counts": source_counts,
        # Keep provider failures visible when some platforms returned results.
        # This lets the app explain a YouTube-only response instead of silently
        # presenting it as a complete cross-platform result set.
        "provider_errors": errors[:6],
        # The client persists this bounded, per-user model locally. No history
        # or learned weights are uploaded to Mobster's backend.
        "adaptive_ranker": recommendation_engine.build_adaptive_model(profile),
        "has_more": _discovery_has_more(
            source_has_more, generic_home or generic_shorts
        ),
    })



def search_videos(query="", limit=24, page=0, profile_json='{}', surface='home'):
    """Serve warm metadata instantly, then bound cold discovery under load."""
    cache_key = _search_cache_key(query, limit, page, profile_json, surface)
    cached = _get_search_cache(cache_key)
    if cached is not None:
        return cached
    if not _DISCOVERY_ADMISSION.acquire(timeout=0.12):
        return json.dumps({
            "ok": False,
            "query": (query or "").strip(),
            "error": "Discovery is busy refreshing other sources. Please retry shortly.",
            "retryable": True,
            "videos": [],
            "has_more": True,
        })
    try:
        # Recheck after admission: another in-flight request may have populated
        # the same key while this caller waited for a worker slot.
        cached = _get_search_cache(cache_key)
        if cached is not None:
            return cached
        payload = _search_videos_impl(query, limit, page, profile_json, surface)
        _put_search_cache(cache_key, payload, surface)
        return payload
    finally:
        _DISCOVERY_ADMISSION.release()


def _explicit_true(value):
    """Interpret provider boolean fields without treating the string 'false' as true."""
    if value is True:
        return True
    if isinstance(value, (int, float)):
        return value == 1
    return str(value or "").strip().lower() in ("1", "true", "yes", "live")


def _live_playback_metadata(info):
    """Normalize yt-dlp live state without guessing from URL extensions or duration."""
    if not isinstance(info, dict):
        return {"is_live": False, "live_status": ""}
    status = str(info.get("live_status") or "").strip().lower()
    is_live = _explicit_true(info.get("is_live")) or status == "is_live"
    return {"is_live": is_live, "live_status": status}


def _live_search_priority(item):
    """Order confirmed live streams, upcoming streams, then ordinary VOD."""
    if not isinstance(item, dict):
        return 2
    if _explicit_true(item.get("is_live")) or str(item.get("live_status") or "").lower() == "is_live":
        return 0
    if str(item.get("live_status") or "").lower() == "is_upcoming":
        return 1
    return 2


def _subtitle_language_code(value):
    """Normalize a provider language tag for matching caption and audio languages."""
    value = str(value or "").strip().lower().replace("_", "-")
    if not value or value in ("und", "unknown", "none"):
        return ""
    return value.split("-", 1)[0]


def _subtitle_tracks(info):
    """Expose caption tracks and default only one matching the source audio language."""
    # Prefer the actual selected audio format. Metadata fields such as
    # audio_languages can list alternate dubs, so treating every listed language
    # as a default candidate can select a translation unrelated to the soundtrack.
    audio_languages = []
    for media_format in info.get("requested_formats") or []:
        if not isinstance(media_format, dict):
            continue
        audio_codec = str(media_format.get("acodec") or "").lower()
        value = media_format.get("language")
        if audio_codec not in ("", "none") and isinstance(value, str) and value.strip():
            audio_languages.append(value)
    if not audio_languages:
        value = info.get("original_language") or info.get("language") or info.get("audio_language")
        if isinstance(value, str) and value.strip():
            audio_languages.append(value)
    if not audio_languages:
        declared_audio = info.get("audio_languages") or []
        if isinstance(declared_audio, str):
            audio_languages.append(declared_audio)
        elif isinstance(declared_audio, (list, tuple, set)) and len(declared_audio) == 1:
            audio_languages.extend(value for value in declared_audio if isinstance(value, str))
    source_languages = {
        code for code in (_subtitle_language_code(value) for value in audio_languages) if code
    }

    tracks = []
    seen_urls = set()
    sources = (
        ("manual", info.get("subtitles") or {}),
        ("automatic", info.get("automatic_captions") or {}),
    )
    for source_kind, source in sources:
        if not isinstance(source, dict):
            continue
        for language, entries in source.items():
            normalized_language = _subtitle_language_code(language)
            for entry in entries or []:
                if not isinstance(entry, dict):
                    continue
                url = entry.get("url")
                ext = str(entry.get("ext") or "").lower()
                if not url or ext not in ("vtt", "ttml", "srt", "ass", "ssa"):
                    continue
                if url in seen_urls:
                    continue
                seen_urls.add(url)
                tracks.append({
                    "url": url,
                    "language": str(language),
                    "ext": ext,
                    "name": str(entry.get("name") or language),
                    "_matches_audio": bool(normalized_language and normalized_language in source_languages),
                    "_manual": source_kind == "manual",
                })

    # Prefer an exact source-language caption and manual captions over translated
    # or auto-generated alternatives. Never default an unrelated language.
    tracks.sort(key=lambda track: (not track["_matches_audio"], not track["_manual"]))
    default_assigned = False
    for track in tracks:
        track["is_default"] = bool(track["_matches_audio"] and not default_assigned)
        if track["is_default"]:
            default_assigned = True
        track.pop("_matches_audio", None)
        track.pop("_manual", None)
    return tracks[:12]

def _safe_context_headers(headers_json):
    """Parse browser request context locally; cookies are never logged or cloud-synced."""
    allowed = {
        "user-agent": "User-Agent",
        "referer": "Referer",
        "origin": "Origin",
        "accept": "Accept",
        "accept-language": "Accept-Language",
        "cookie": "Cookie",
    }
    try:
        raw = json.loads(headers_json) if isinstance(headers_json, str) else headers_json
    except (TypeError, ValueError):
        return {}
    if not isinstance(raw, dict):
        return {}
    safe = {}
    for key, value in raw.items():
        name = allowed.get(str(key).strip().lower())
        text = str(value).strip()
        if name and text and len(text) <= 4096 and "\r" not in text and "\n" not in text:
            safe[name] = text
    return safe


def _media_headers(media_format, info, context_headers=None):
    """Forward only ordinary playback headers needed by the native HTTP data source."""
    allowed = {"user-agent", "referer", "origin", "accept", "accept-language", "cookie"}
    merged = {}
    sources = (
        info.get("http_headers") or {},
        (media_format or {}).get("http_headers") or {},
        context_headers or {},
    )
    for source in sources:
        for key, value in source.items():
            name = str(key).strip()
            text = str(value).strip()
            if name.lower() in allowed and text and len(text) <= 4096 and "\r" not in text and "\n" not in text:
                merged[name] = text
    return merged


def _direct_media_playback(page_url, request_headers):
    """Fast path for links that already point to a playable media resource."""
    parsed = urlparse(page_url or "")
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        return None
    extension = os.path.splitext(parsed.path.lower())[1]
    query = parse_qs(parsed.query)
    manifest_hints = [
        str(value).lower().strip()
        for key in ("format", "type", "mime", "protocol", "manifest_type")
        for value in query.get(key, [])
    ]
    is_hls = extension == ".m3u8" or any(
        value == "hls" or "m3u8" in value or "mpegurl" in value
        for value in manifest_hints
    )
    is_dash = extension == ".mpd" or any(
        value == "mpd" or "dash" in value for value in manifest_hints
    )
    if extension not in (".mp4", ".m4v", ".webm", ".mov", ".mkv", ".m3u8", ".mpd") and not (is_hls or is_dash):
        return None
    title = os.path.basename(parsed.path) or "Video"
    return {
        "ok": True,
        "url": page_url,
        "video_url": "",
        "audio_url": "",
        "title": title,
        "description": "",
        "subtitles": [],
        "http_headers": request_headers,
        "mode": "manifest" if is_hls or is_dash else "direct",
        "mime_type": ("application/x-mpegURL" if is_hls else
                      "application/dash+xml" if is_dash else
                      "video/mp4" if extension in (".mp4", ".m4v") else
                      "video/webm" if extension == ".webm" else
                      "video/quicktime" if extension == ".mov" else
                      "video/x-matroska" if extension == ".mkv" else ""),
        "resolution_path": "direct_url_fast_path",
    }


def _internet_archive_direct_playback(page_url, request_headers):
    """Resolve a public Internet Archive details page to a supported video file.

    This reads only public item metadata and returns a source-hosted file URL.
    It does not download the media, infer access rights, or bypass private items.
    """
    parsed = urlparse(page_url or "")
    host = (parsed.hostname or "").lower().removeprefix("www.")
    match = re.fullmatch(r"/details/([A-Za-z0-9._-]{1,120})/?", parsed.path or "")
    if parsed.scheme != "https" or host != "archive.org" or not match:
        return None
    identifier = match.group(1)
    endpoint = "https://archive.org/metadata/" + quote(identifier, safe="")
    request = Request(endpoint, headers={
        "User-Agent": "Mobster/1.0 (public media playback metadata)",
        "Accept": "application/json",
    })
    with urlopen(request, timeout=3.0) as response:
        payload = json.loads(response.read(2 * 1024 * 1024).decode("utf-8", "replace"))
    if (not isinstance(payload, dict) or
            payload.get("is_dark") in (True, "true", "1", 1) or
            payload.get("is_private") in (True, "true", "1", 1)):
        return None
    files = payload.get("files") or []
    if not isinstance(files, list):
        return None
    supported = []
    extension_rank = {".mp4": 0, ".m4v": 1, ".webm": 2}
    for item in files:
        if not isinstance(item, dict) or item.get("private") in (True, "true", "1", 1):
            continue
        name = str(item.get("name") or "").strip()
        if (not name or name in (".", "..") or "/" in name or "\\" in name or
                os.path.basename(name) != name or name.startswith(".") or
                len(name) > 240 or any(ord(char) < 32 for char in name)):
            continue
        extension = os.path.splitext(name.lower())[1]
        if extension not in extension_rank:
            continue
        # Prefer actual video derivatives, not metadata, thumbnails or source archives.
        file_format = str(item.get("format") or "").lower()
        if any(term in file_format for term in ("thumbnail", "metadata", "text", "zip", "torrent")):
            continue
        try:
            size = int(str(item.get("size") or "0").replace(",", ""))
        except (TypeError, ValueError, OverflowError):
            size = 0
        if size <= 0:
            continue
        supported.append((extension_rank[extension], -size, name, size))
    if not supported:
        return None
    supported.sort()
    _, _, filename, size = supported[0]
    media_url = (
        "https://archive.org/download/" + quote(identifier, safe="") +
        "/" + quote(filename, safe="")
    )
    metadata = payload.get("metadata") or {}
    if not isinstance(metadata, dict):
        metadata = {}
    return {
        "ok": True,
        "url": media_url,
        "video_url": "",
        "audio_url": "",
        "title": str(metadata.get("title") or filename),
        "description": str(metadata.get("description") or "")[:1200],
        "subtitles": [],
        "http_headers": {"User-Agent": request_headers.get("User-Agent", "Mobster/1.0")},
        "mode": "direct",
        "mime_type": ("video/mp4" if os.path.splitext(filename.lower())[1] in (".mp4", ".m4v")
                      else "video/webm"),
        "resolution_path": "internet_archive_public_file_metadata",
        "content_length": size,
        "license_url": str(metadata.get("licenseurl") or ""),
        "rights": str(metadata.get("rights") or "")[:500],
    }


def _peertube_direct_playback(page_url, request_headers):
    """Resolve a public PeerTube video through its instance's official REST API."""
    parsed = urlparse(page_url or "")
    if parsed.scheme != "https" or not parsed.hostname:
        return None
    match = re.search(r"/videos/watch/([A-Za-z0-9_-]{6,64})/?$", parsed.path or "")
    if not match:
        return None
    video_id = match.group(1)
    host = parsed.hostname.lower()
    try:
        port = parsed.port
    except ValueError:
        return None
    if parsed.username or parsed.password or port not in (None, 443):
        return None
    endpoint = "https://" + host + "/api/v1/videos/" + quote(video_id, safe="")
    request = Request(endpoint, headers={
        "User-Agent": "Mobster/1.0 (public PeerTube playback)",
        "Accept": "application/json",
    })
    try:
        with urlopen(request, timeout=3.0) as response:
            payload = json.loads(response.read(2 * 1024 * 1024).decode("utf-8", "replace"))
    except Exception:
        # A missing/blocked API must not prevent the normal public yt-dlp path.
        return None
    if not isinstance(payload, dict):
        return None
    privacy = payload.get("privacy")
    if isinstance(privacy, dict):
        privacy_label = str(privacy.get("label") or "").strip().lower()
        if privacy.get("id") != 1 and privacy_label != "public":
            return None
    elif privacy != 1:
        # Fail closed: only explicitly public videos are eligible for native
        # playback. Internal, unlisted, private and password-protected items
        # are not assumed to be public if an instance omits the label.
        return None
    state = payload.get("state") or {}
    if isinstance(state, dict) and state.get("id") not in (None, 1):
        return None

    def safe_media_url(value):
        value = str(value or "").strip()
        media = urlparse(value)
        try:
            media_port = media.port
        except ValueError:
            return ""
        if (media.scheme != "https" or not media.hostname or media.username or
                media.password or media_port not in (None, 443)):
            return ""
        return value

    title = str(payload.get("name") or payload.get("title") or "")
    description = str(payload.get("description") or "")[:1200]
    live_status = str(payload.get("liveStatus") or payload.get("live_status") or "").strip().lower()
    is_live = _explicit_true(payload.get("isLive")) or _explicit_true(payload.get("is_live")) or live_status == "is_live"
    live_fields = {
        "is_live": is_live,
        "live_status": live_status or ("is_live" if is_live else "not_live"),
    }
    playlists = payload.get("streamingPlaylists") or []
    if isinstance(playlists, list):
        for playlist in playlists:
            if not isinstance(playlist, dict):
                continue
            manifest_url = safe_media_url(playlist.get("playlistUrl"))
            if manifest_url:
                return {
                    "ok": True, "url": manifest_url, "video_url": "", "audio_url": "",
                    "title": title, "description": description, "subtitles": [],
                    "http_headers": {"User-Agent": request_headers.get("User-Agent", "Mobster/1.0")},
                    "mode": "manifest", "mime_type": "application/x-mpegURL",
                    "resolution_path": "peertube_official_api_hls",
                    **live_fields
                }

    files = payload.get("files") or []
    candidates = []
    if isinstance(files, list):
        for item in files:
            if not isinstance(item, dict) or item.get("hasVideo") is False:
                continue
            media_url = safe_media_url(item.get("fileUrl"))
            if not media_url:
                continue
            extension = os.path.splitext(urlparse(media_url).path.lower())[1]
            if extension not in (".mp4", ".m4v", ".webm"):
                continue
            resolution = item.get("resolution") or {}
            try:
                height = int(item.get("height") or
                             (resolution.get("id") if isinstance(resolution, dict) else 0) or 0)
            except (TypeError, ValueError, OverflowError):
                height = 0
            try:
                size = int(item.get("size") or 0)
            except (TypeError, ValueError, OverflowError):
                size = 0
            candidates.append((0 if 0 < height <= 1080 else 1, height or 0, -size, media_url, item))
    if not candidates:
        return None
    candidates.sort(key=lambda entry: (entry[0], -entry[1], entry[2]))
    _, height, _, media_url, selected = candidates[0]
    return {
        "ok": True, "url": media_url, "video_url": "", "audio_url": "",
        "title": title, "description": description, "subtitles": [],
        "http_headers": {"User-Agent": request_headers.get("User-Agent", "Mobster/1.0")},
        "mode": "direct",
        "mime_type": ("video/webm" if urlparse(media_url).path.lower().endswith(".webm")
                      else "video/mp4"),
        "resolution_path": "peertube_official_api_file",
        "height": height,
        "content_length": selected.get("size") or 0,
        **live_fields
    }


def _playback_format_selector(height_limit=0, force_avc=False, fallback=False):
    """Build a bounded yt-dlp selector without ever widening a requested ceiling."""
    try:
        limit = int(height_limit or 0)
    except (TypeError, ValueError):
        limit = 0
    selector = "[height<=%d]" % (max(144, min(1080, limit)) if limit else 1080)
    if force_avc:
        return "best" + selector + "[vcodec^=avc1]/bestvideo" + selector + "[vcodec^=avc1]+bestaudio"
    if fallback:
        return "best" + selector + "/bestvideo" + selector + "+bestaudio/best" + selector
    return (
        "best" + selector + "[vcodec^=avc1]/bestvideo" + selector +
        "[vcodec^=avc1]+bestaudio/best" + selector +
        "/bestvideo" + selector + "+bestaudio/best" + selector
    )


def resolve_playback_url(page_url, qjs_path=None, headers_json=None, preferred_video_codec=None,
                        max_video_height=None):
    """Resolve permitted media, optionally limiting fallback to a lower progressive rendition."""
    try:
        try:
            height_limit = int(max_video_height or 0)
        except (TypeError, ValueError):
            height_limit = 0
        if height_limit:
            height_limit = max(144, min(1080, height_limit))
        request_headers = _safe_context_headers(headers_json)
        # Preserve browser-supplied context and apply the same conservative
        # defaults to direct-file fast paths and extractor-backed pages.
        parsed_page = urlparse(page_url)
        if parsed_page.scheme in ("http", "https"):
            request_headers.setdefault("Referer", page_url)
            request_headers.setdefault("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        preferred_codec = str(preferred_video_codec or "").strip().lower()
        force_avc = preferred_codec in ("avc1", "avc", "h264")
        # Lower-rendition recovery must inspect alternate formats rather than
        # returning the same direct file or provider-native first-choice stream.
        direct_media = None if force_avc or height_limit else _direct_media_playback(page_url, request_headers)
        if direct_media:
            return json.dumps(direct_media)
        if not force_avc and not height_limit:
            archive_media = _internet_archive_direct_playback(page_url, request_headers)
            if archive_media:
                return json.dumps(archive_media)
            peertube_media = _peertube_direct_playback(page_url, request_headers)
            if peertube_media:
                return json.dumps(peertube_media)
        height_selector = "[height<=%d]" % (height_limit or 1080)
        options = {
            "quiet": True, "no_warnings": True, "skip_download": True,
            "noplaylist": True,
            "cachedir": False,
            # Prefer broadly hardware-decodable AVC. A recovery request may lower
            # the ceiling to another real rendition exposed by the provider.
            "format": _playback_format_selector(height_limit),
            "socket_timeout": 12,
            "retries": 1,
            "extractor_retries": 1,
            "fragment_retries": 1,
            "file_access_retries": 1,
        }
        if force_avc:
            # Decoder recovery is allowed to request a strict AVC-only stream.
            # If the source has no compatible rendition, fail clearly instead
            # of selecting the same VP9 stream that just failed in Media3.
            options["format"] = _playback_format_selector(height_limit, force_avc=True)
            options["socket_timeout"] = 8
            options["retries"] = 0
            options["extractor_retries"] = 0
            options["fragment_retries"] = 0
        if qjs_path and os.path.isfile(qjs_path):
            options["js_runtimes"] = {"quickjs": {"path": qjs_path}}
        if request_headers:
            options["http_headers"] = request_headers

        # Some public extractors intermittently fail while resolving a format
        # or while a CDN request is being established. Retry only those
        # recoverable cases, and use a conservative second format selector.
        # Explicit access denials, login walls, DRM and anti-bot challenges are
        # returned immediately; a fallback must never become an access bypass.
        fallback_options = dict(options)
        if not force_avc:
            fallback_options["format"] = _playback_format_selector(height_limit, fallback=True)
        info = None
        last_error = None
        attempt_options_list = (options,) if force_avc else (options, fallback_options)
        for attempt_index, attempt_options in enumerate(attempt_options_list):
            try:
                with yt_dlp.YoutubeDL(attempt_options) as ydl:
                    info = ydl.extract_info(page_url, download=False)
                break
            except Exception as attempt_error:
                last_error = attempt_error
                error_text = str(attempt_error).lower()
                denied = any(term in error_text for term in (
                    "http error 401", "http error 403", "http error 429",
                    "unauthorized", "forbidden", "too many requests",
                    "confirm you're not a bot", "verify you're human",
                    "captcha", "proof of origin", "po token", "widevine",
                    "playready", "fairplay", "drm"
                ))
                recoverable = any(term in error_text for term in (
                    "timed out", "timeout", "connection reset", "connection aborted",
                    "temporary failure", "network is unreachable", "http error 500",
                    "http error 502", "http error 503", "http error 504",
                    "requested format is not available", "requested format not available",
                    "no video formats found", "requested formats are incompatible"
                ))
                if attempt_index == 0 and recoverable and not denied:
                    continue
                raise
        if info is None:
            raise last_error or RuntimeError("The source did not return media metadata.")
        if info.get("_type") == "playlist" or info.get("entries") is not None:
            return json.dumps({"ok": False, "url": "", "video_url": "", "audio_url": "",
                               "error": "This link points to a channel or playlist, not a single video."})
        formats = info.get("formats") or []
        manifests = [
            f for f in formats
            if f.get("url") and f.get("url") != page_url and
            ("m3u8" in str(f.get("protocol", "")).lower() or
             "dash" in str(f.get("protocol", "")).lower()) and
            (not force_avc or str(f.get("vcodec") or "").lower().startswith("avc1")) and
            (not height_limit or (f.get("height") and int(f.get("height") or 0) <= height_limit))
        ]
        try:
            duration = float(info.get("duration") or 0)
        except (TypeError, ValueError):
            duration = 0
        # Prefer adaptive manifests for long-form and live playback, while
        # keeping short clips on direct progressive URLs for faster first frame.
        # Adaptive manifests avoid binding long-form playback to one fixed bitrate.
        # Short clips keep progressive delivery for a quicker first frame.
        prefer_adaptive = bool(info.get("is_live")) or duration > 180
        if manifests and prefer_adaptive:
            manifests.sort(key=lambda f: (f.get("height") or 0, f.get("tbr") or 0), reverse=True)
            manifest = manifests[0]
            # When a lower ceiling is requested, use the selected variant URL
            # rather than a top-level master URL that could re-expose higher tracks.
            manifest_url = (
                manifest.get("url") if height_limit else None
            ) or info.get("manifest_url") or manifest.get("manifest_url") or manifest["url"]
            manifest_protocol = str(manifest.get("protocol") or "").lower()
            manifest_mime = (
                "application/dash+xml" if "dash" in manifest_protocol or
                urlparse(manifest_url).path.lower().endswith(".mpd")
                else "application/x-mpegURL"
            )
            return json.dumps({
                "ok": True, "url": manifest_url, "video_url": "", "audio_url": "",
                "title": info.get("title") or "", "description": info.get("description") or "",
                "subtitles": _subtitle_tracks(info),
                "http_headers": _media_headers(manifest, info, request_headers),
                "mode": "manifest", "mime_type": manifest_mime,
                "height": manifest.get("height") or info.get("height") or 0,
                **_live_playback_metadata(info)
            })
        requested = info.get("requested_formats") or []
        if len(requested) >= 2:
            video = next((f for f in requested if f.get("vcodec") not in (None, "none")
                          and (not force_avc or str(f.get("vcodec") or "").lower().startswith("avc1"))), None)
            audio = next((f for f in requested if f.get("acodec") not in (None, "none")), None)
            if (video and audio and video.get("url") and audio.get("url")
                    and video.get("url") != page_url and audio.get("url") != page_url
                    and (not height_limit or (video.get("height") and int(video.get("height") or 0) <= height_limit))):
                return json.dumps({
                    "ok": True, "url": "", "video_url": video["url"], "audio_url": audio["url"],
                    "title": info.get("title") or "", "description": info.get("description") or "",
                    "subtitles": _subtitle_tracks(info),
                    "video_headers": _media_headers(video, info, request_headers),
                    "audio_headers": _media_headers(audio, info, request_headers),
                    "mode": "merged_tracks",
                    "height": video.get("height") or info.get("height") or 0,
                    **_live_playback_metadata(info)
                })

        # Some extractors expose separate audio/video formats but omit yt-dlp's
        # requested_formats metadata. Pair them explicitly instead of returning
        # info.url when that URL is only a silent video track.
        video_only = [
            f for f in formats if f.get("url")
            and f.get("vcodec") not in (None, "none")
            and f.get("acodec") in (None, "none")
            and (not force_avc or str(f.get("vcodec") or "").lower().startswith("avc1"))
            and (not height_limit or (f.get("height") and int(f.get("height") or 0) <= height_limit))
        ]
        audio_only = [
            f for f in formats if f.get("url")
            and f.get("acodec") not in (None, "none")
            and f.get("vcodec") in (None, "none")
        ]
        if video_only and audio_only:
            video_only.sort(key=lambda f: (
                str(f.get("vcodec") or "").startswith("avc1"),
                f.get("height") or 0, f.get("tbr") or 0
            ), reverse=True)
            audio_only.sort(key=lambda f: (f.get("abr") or 0, f.get("tbr") or 0), reverse=True)
            video, audio = video_only[0], audio_only[0]
            return json.dumps({
                "ok": True, "url": "", "video_url": video["url"], "audio_url": audio["url"],
                "title": info.get("title") or "", "description": info.get("description") or "",
                "subtitles": _subtitle_tracks(info),
                "video_headers": _media_headers(video, info, request_headers),
                "audio_headers": _media_headers(audio, info, request_headers),
                "mode": "merged_tracks",
                "height": video.get("height") or info.get("height") or 0,
                **_live_playback_metadata(info)
            })

        candidates = [
            f for f in formats if f.get("url")
            and f.get("url") != page_url
            and f.get("vcodec") not in (None, "none")
            and f.get("acodec") not in (None, "none")
            and (not force_avc or str(f.get("vcodec") or "").lower().startswith("avc1"))
            and (not height_limit or (f.get("height") and int(f.get("height") or 0) <= height_limit))
            # A manifest may advertise a higher resolution than a progressive
            # file, but short clips should prefer the direct file for fast start.
            and "m3u8" not in str(f.get("protocol") or "").lower()
            and "dash" not in str(f.get("protocol") or "").lower()
            and not urlparse(str(f.get("url") or "")).path.lower().endswith((".m3u8", ".mpd"))
        ]
        if candidates:
            candidates.sort(key=lambda f: (
                str(f.get("vcodec") or "").startswith("avc1"),
                f.get("height") or 0, f.get("tbr") or 0
            ), reverse=True)
            direct = candidates[0]["url"]
            return json.dumps({"ok": True, "url": direct, "video_url": "", "audio_url": "",
                               "title": info.get("title") or "", "description": info.get("description") or "",
                               "subtitles": _subtitle_tracks(info),
                               "http_headers": _media_headers(candidates[0], info, request_headers),
                                "mode": "combined", "height": candidates[0].get("height") or info.get("height") or 0,
                **_live_playback_metadata(info)})

        if manifests:
            manifests.sort(key=lambda f: (f.get("height") or 0, f.get("tbr") or 0), reverse=True)
            manifest = manifests[0]
            manifest_url = info.get("manifest_url") or manifest.get("manifest_url") or manifest["url"]
            manifest_protocol = str(manifest.get("protocol") or "").lower()
            manifest_mime = (
                "application/dash+xml" if "dash" in manifest_protocol or
                urlparse(manifest_url).path.lower().endswith(".mpd")
                else "application/x-mpegURL"
            )
            return json.dumps({
                "ok": True, "url": manifest_url, "video_url": "", "audio_url": "",
                "title": info.get("title") or "", "description": info.get("description") or "",
                "subtitles": _subtitle_tracks(info),
                "http_headers": _media_headers(manifest, info, request_headers),
                "mode": "manifest", "mime_type": manifest_mime,
                "height": manifest.get("height") or info.get("height") or 0,
                **_live_playback_metadata(info)
            })
        if (info.get("url") and info.get("url") != page_url
                and info.get("vcodec") != "none" and info.get("acodec") != "none"
                and (not force_avc or str(info.get("vcodec") or "").lower().startswith("avc1"))
                and (not height_limit or (info.get("height") and int(info.get("height") or 0) <= height_limit))):
            return json.dumps({"ok": True, "url": info["url"], "video_url": "", "audio_url": "",
                               "title": info.get("title") or "", "description": info.get("description") or "",
                               "subtitles": _subtitle_tracks(info),
                               "http_headers": _media_headers(info, info, request_headers), "mode": "direct",
                                "height": info.get("height") or 0,
                **_live_playback_metadata(info)})
        if not force_avc and not height_limit:
            piped_result = _piped_public_fallback(page_url)
            if piped_result:
                return json.dumps(piped_result)
        return json.dumps({"ok": False, "url": "", "video_url": "", "audio_url": "",
                           "error": "This source did not expose a compatible stream.",
                           "error_code": "compatible_stream_unavailable", "retryable": False})
    except Exception as exc:
        detail = str(exc)
        lowered = detail.lower()
        host = (urlparse(page_url).hostname or "").lower()
        if any(term in lowered for term in (
            "confirm you're not a bot", "confirm you’re not a bot",
            "confirm you are not a bot", "verify you're human",
            "verify you are human", "automated queries", "unusual traffic",
            "complete the captcha", "captcha required", "not a robot"
        )):
            detail = (
                "YouTube is asking for anti-bot verification, not simply a Google sign-in. "
                "Open this video in Mobster's built-in browser; if YouTube permits verification "
                "in that session, complete it there and retry. Mobster cannot import the "
                "official YouTube app's private cookies or bypass the challenge."
            )
        elif any(term in lowered for term in ("po token", "potoken", "proof of origin")):
            detail = (
                "YouTube requires a Proof-of-Origin token for this playback request. "
                "Mobster does not have a valid token provider for this session. "
                "Try the official YouTube app/browser or another public source."
            )
        # Classify failures before selecting any fallback. Authentication and
        # provider access denials are terminal: another extractor must not be
        # used as a way to get around the same restriction.
        auth_required = any(term in lowered for term in (
            "account authentication is required", "only works when logged-in",
            "only works when logged in", "login required", "log in to",
            "sign in to", "requires authentication", "authentication required",
            "password-protected", "private video", "private or deleted",
            "members-only", "members only"
        ))
        access_denied = auth_required or any(term in lowered for term in (
            "http error 401", "http error 403", "http error 429", "unauthorized",
            "forbidden", "too many requests", "confirm you're not a bot",
            "verify you're human", "captcha", "proof of origin", "po token",
            "widevine", "playready", "fairplay", "drm"
        ))
        if not access_denied and not force_avc and _youtube_video_id(page_url):
            piped_result = _piped_public_fallback(page_url)
            if piped_result:
                return json.dumps(piped_result)

        if "vimeo.com" in host and any(term in lowered for term in (
            "http error 401", "http error 403", "unauthorized", "forbidden"
        )):
            detail = (
                "Vimeo denied access to this video (HTTP authorization failure). "
                "It may be private, password-protected, or restricted by its owner. "
                "If you have permission, open the original Vimeo page; some private "
                "links require a privacy hash that must remain in the original URL."
            )
            error_code = "authentication_required"
        elif auth_required and ("reddit.com" in host or "redd.it" in host):
            detail = (
                "Reddit did not expose this post as public media. Open the original "
                "post in Reddit if it requires an account. Mobster will not bypass "
                "an account or access restriction."
            )
            error_code = "authentication_required"
        elif auth_required:
            detail = "This provider requires an authorized account for this media. Mobster cannot bypass that restriction."
            error_code = "authentication_required"
        elif any(term in lowered for term in ("http error 401", "http error 403", "unauthorized", "forbidden")):
            detail = "The provider denied public access to this media."
            error_code = "access_denied"
        elif any(term in lowered for term in ("http error 429", "too many requests")):
            detail = "The provider is rate-limiting requests. Try again after its cooldown."
            error_code = "rate_limited"
        elif any(term in lowered for term in ("confirm you're not a bot", "verify you're human",
                                               "captcha", "proof of origin", "po token")):
            detail = "The provider requires an access verification step that Mobster cannot bypass."
            error_code = "provider_verification_required"
        elif any(term in lowered for term in ("widevine", "playready", "fairplay", "drm")):
            detail = "This media is DRM-protected and is not supported by Mobster's public-media player."
            error_code = "drm_protected"
        elif force_avc and any(term in lowered for term in (
            "requested format is not available", "requested format not available",
            "no video formats found", "requested formats are incompatible"
        )):
            detail = (
                "This source does not offer a compatible H.264/AVC stream. "
                "Try another source or use the original provider player."
            )
            error_code = "compatible_codec_unavailable"
        elif any(term in lowered for term in ("timed out", "timeout", "connection reset",
                                               "connection aborted", "temporary failure",
                                               "network is unreachable", "http error 500",
                                               "http error 502", "http error 503", "http error 504")):
            detail = "The provider or network timed out. Mobster can retry this public source."
            error_code = "provider_temporary_failure"
        else:
            error_code = "extraction_failed"
        retryable = error_code == "provider_temporary_failure"
        return json.dumps({"ok": False, "url": "", "video_url": "", "audio_url": "",
                           "error": detail[:600], "error_code": error_code,
                           "retryable": retryable})
