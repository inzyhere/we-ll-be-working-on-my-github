import json
import os
import re
import threading
import requests
from urllib.parse import unquote
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit
import yt_dlp
from yt_dlp import YoutubeDL


class DiagnosticLogger:
    def __init__(self):
        self.messages = []

    def debug(self, message):
        self._add("debug", message)

    def warning(self, message):
        self._add("warning", message)

    def error(self, message):
        self._add("error", message)

    def _add(self, level, message):
        message = str(message).strip()
        if not message:
            return
        # Keep useful extractor details without exposing signed URL query strings.
        message = re.sub(
            r"(https?://[^\s?]+)\?[^\s]+",
            r"\1?[query redacted]",
            message
        )
        self.messages.append(level.upper() + ": " + message)
        self.messages = self.messages[-12:]


def _js_runtime_options(qjs_path):
    # QuickJS is shipped in Android's nativeLibraryDir by the CI workflow.
    # yt-dlp invokes it as an executable to run its external-JS challenge solver.
    if qjs_path and os.path.isfile(qjs_path):
        return {"js_runtimes": {"quickjs": {"path": qjs_path}}}
    # Do not silently assume a desktop Deno/Node runtime exists on Android.
    return {"js_runtimes": {}}



def _parse_http_headers(headers_json):
    """Accept only a small set of headers explicitly supplied by Vidzap own WebView."""
    if not headers_json:
        return {}
    try:
        raw = json.loads(headers_json) if isinstance(headers_json, str) else headers_json
    except (TypeError, ValueError):
        return {}
    if not isinstance(raw, dict):
        return {}
    allowed = {"cookie", "referer", "user-agent", "accept-language", "origin"}
    headers = {}
    for key, value in raw.items():
        name = str(key).strip()
        text = str(value).strip()
        if name.lower() in allowed and text and "\r" not in text and "\n" not in text:
            headers[name] = text
    return headers


def _classify_access_error(error_text, diagnostic_text):
    """Classify access failures without claiming that every 403 is a paywall."""
    text = (str(error_text) + "\\n" + str(diagnostic_text)).lower()
    if any(term in text for term in (
        "http error 429", "429 too many requests", "too many requests",
        "http 429", "status code 429"
    )):
        return ("rate_limited",
                "This website is temporarily rate-limiting requests (HTTP 429). Wait a few minutes before retrying. Repeated attempts may extend the block.")
    if any(term in text for term in (
        "widevine", "playready", "fairplay", "drm-protected",
        "drm protected", "encrypted media extensions"
    )):
        return ("drm_protected",
                "This stream appears to be DRM-protected. Vidzap can identify it, but cannot decrypt or download DRM-protected media.")
    if any(term in text for term in (
        "login required", "authentication required", "please log in",
        "sign in to confirm", "you must be logged in", "cookies are required",
        "no suitable cookies", "account is required", "members only",
        "private video", "private content"
    )):
        return ("authentication_required",
                "This content requires an account or an authenticated session. Open the page in Vidzap's browser, sign in normally, then retry if the site permits downloading.")
    if any(term in text for term in (
        "subscription required", "subscribe to watch", "purchase required",
        "rent or buy", "paywall", "paid members", "premium members only"
    )):
        return ("restricted_access",
                "The site reports subscription, purchase, or other restricted access. Vidzap will not bypass that restriction; use only an official download option or content you are authorized to save.")
    if any(term in text for term in (
        "http error 403", "403 forbidden", "http error 401",
        "401 unauthorized", "status code 403", "status code 401"
    )):
        return ("access_denied",
                "The site denied this request (HTTP 401/403). That can mean login, expired access, anti-bot protection, or a site restriction; it does not by itself prove the content is paywalled.")
    if any(term in text for term in (
        "video unavailable", "this video is unavailable",
        "content is not available", "not available in your country",
        "geo restricted", "geo-restricted", "region blocked"
    )):
        return ("unavailable",
                "The site reports that this content is unavailable for this request or region.")
    return ("unknown", "")


def _platform_profile(url, source_package=None, source_kind=None):
    """Describe the public URL extractor path; never infer private app traffic."""
    parsed = urlsplit(url or "")
    host = (parsed.hostname or "").lower().removeprefix("www.")
    path = (parsed.path or "").lower()
    source_apps = {
        "com.google.android.youtube": "YouTube",
        "com.instagram.android": "Instagram",
        "com.facebook.katana": "Facebook",
        "com.facebook.lite": "Facebook Lite",
        "com.snapchat.android": "Snapchat",
        "com.whatsapp": "WhatsApp",
        "com.whatsapp.w4b": "WhatsApp Business",
        "com.zhiliaoapp.musically": "TikTok",
        "com.ss.android.ugc.trill": "TikTok",
        "com.twitter.android": "X",
        "com.reddit.frontpage": "Reddit",
        "com.pinterest": "Pinterest",
        "tv.twitch.android.app": "Twitch",
        "org.telegram.messenger": "Telegram",
        "com.android.chrome": "Chrome",
        "com.sec.android.app.sbrowser": "Samsung Internet",
        "com.brave.browser": "Brave",
        "com.microsoft.emmx": "Microsoft Edge",
        "com.opera.browser": "Opera",
        "com.vivaldi.browser": "Vivaldi",
        "com.kiwibrowser.browser": "Kiwi Browser",
        "com.yandex.browser": "Yandex Browser",
        "org.mozilla.firefox": "Firefox",
    }
    source_app = source_apps.get(source_package or "", "Browser or shared link")

    profiles = [
        (("youtube.com", "youtu.be"), "YouTube Shorts" if path.startswith("/shorts/") else "YouTube",
         "youtube_shorts" if path.startswith("/shorts/") else "youtube", "native_extractor"),
        (("instagram.com",), "Instagram Reels" if "/reel/" in path else ("Instagram Story" if path.startswith("/stories/") else "Instagram"),
         "instagram_reels" if "/reel/" in path else ("instagram_story" if path.startswith("/stories/") else "instagram"), "native_extractor"),
        (("facebook.com", "fb.watch"), "Facebook Reels" if "/reel" in path or path.startswith("/share/r/") else "Facebook Video",
         "facebook_reels" if "/reel" in path or path.startswith("/share/r/") else "facebook_video", "native_extractor"),
        (("tiktok.com",), "TikTok", "tiktok", "native_extractor"),
        (("x.com", "twitter.com"), "X", "x", "native_extractor"),
        (("reddit.com",), "Reddit", "reddit", "native_extractor"),
        (("twitch.tv",), "Twitch", "twitch", "native_extractor"),
        (("vimeo.com",), "Vimeo", "vimeo", "native_extractor"),
        (("dailymotion.com",), "Dailymotion", "dailymotion", "native_extractor"),
        (("pinterest.com", "pinterest.ca"), "Pinterest", "pinterest", "native_extractor"),
        (("whatsapp.com",), "WhatsApp link", "whatsapp_link", "share_only"),
        (("bilibili.com",), "Bilibili", "bilibili", "native_extractor"),
        (("vk.com",), "VK Video", "vk", "native_extractor"),
        (("rumble.com",), "Rumble", "rumble", "native_extractor"),
        (("bsky.app",), "Bluesky", "bluesky", "native_extractor"),
        (("kick.com",), "Kick", "kick", "native_extractor"),
        (("soundcloud.com",), "SoundCloud", "soundcloud", "native_extractor"),
        (("vkvideo.ru",), "VK Video", "vk", "native_extractor"),
    ]
    if (host == "snapchat.com" or host.endswith(".snapchat.com")) and (
        "/spotlight/" in path or path.startswith("/t/")
    ):
        return {
            "platform": "Snapchat Spotlight",
            "platform_key": "snapchat_spotlight",
            "content_type": "short_video",
            "extractor_support": "native_extractor",
            "source_app": source_app,
            "source_kind": source_kind or "unknown",
        }

    for domains, label, key, support in profiles:
        if any(host == domain or host.endswith("." + domain) for domain in domains):
            return {
                "platform": label,
                "platform_key": key,
                "content_type": (
                    "short_video" if key in ("youtube_shorts", "instagram_reels", "instagram_story", "facebook_reels", "snapchat_spotlight")
                    else "video"
                ),
                "extractor_support": support,
                "source_app": source_app,
                "source_kind": source_kind or "unknown",
            }
    return {
        "platform": "Generic web media",
        "platform_key": "generic",
        "content_type": "unknown",
        "extractor_support": "generic_fallback",
        "source_app": source_app,
        "source_kind": source_kind or "unknown",
    }


def _probe_direct_media(url, headers=None):
    """Return a verified single-file media format only when the server confirms media."""
    parsed = urlsplit(url)
    ext = os.path.splitext(parsed.path)[1].lower()
    supported = {".mp4", ".m4v", ".mov", ".webm", ".mkv", ".mp3", ".m4a", ".aac", ".ogg"}
    if ext not in supported:
        return None
    request_headers = {
        "User-Agent": "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36",
        "Range": "bytes=0-0",
    }
    if headers:
        request_headers.update(headers)
    try:
        response = requests.get(
            url, headers=request_headers, stream=True,
            allow_redirects=True, timeout=(8, 12)
        )
    except requests.RequestException:
        return None
    try:
        if response.status_code not in (200, 206):
            return None
        mime = (response.headers.get("Content-Type") or "").split(";", 1)[0].strip().lower()
        if mime == "text/html" or not (
            mime.startswith("video/") or mime.startswith("audio/") or
            mime in ("application/octet-stream", "application/mp4", "application/ogg")
        ):
            return None
        size = 0
        content_range = response.headers.get("Content-Range", "")
        match = re.search(r"/(\d+)$", content_range)
        if match:
            size = int(match.group(1))
        elif response.headers.get("Content-Length", "").isdigit():
            size = int(response.headers["Content-Length"])
        title = os.path.basename(parsed.path) or "Direct media"
        return {
            "ok": True,
            "title": unquote(title),
            "extractor": "DirectMedia",
            "formats": [{
                "format_id": "best",
                "ext": ext.lstrip("."),
                "resolution": "Original quality",
                "height": 0,
                "filesize": size,
                "format_note": mime,
                "separate": False,
            }],
            "default_format_id": "best",
            "direct_media": True,
            "mime_type": mime,
        }
    finally:
        response.close()


def analyze(url, qjs_path=None, source_package=None, source_kind=None, headers_json=None):
    url = (url or "").strip()
    platform_profile = _platform_profile(url, source_package, source_kind)

    if not url.startswith(("https://", "http://")):
        return json.dumps({
            "ok": False,
            "error": "Enter a valid http or https URL.",
            "diagnostics": "The supplied text is not an HTTP or HTTPS URL.",
            "yt_dlp_version": yt_dlp.version.__version__,
            "platform_profile": platform_profile,
        })

    logger = DiagnosticLogger()
    try:
        request_headers = _parse_http_headers(headers_json)
        direct = _probe_direct_media(url, request_headers)
        if direct:
            direct["yt_dlp_version"] = yt_dlp.version.__version__
            direct["platform_profile"] = platform_profile
            return json.dumps(direct)

        options = {
            "quiet": True,
            "no_warnings": False,
            "skip_download": True,
            "noplaylist": True,
            "verbose": True,
            "logger": logger,
        }
        options.update(_js_runtime_options(qjs_path))
        if request_headers:
            options["http_headers"] = request_headers
        with YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=False)

        formats = []
        raw_formats = info.get("formats", [])

        # Keep native combined formats when the site provides them.
        for item in raw_formats:
            if item.get("vcodec") in (None, "none") or item.get("acodec") in (None, "none"):
                continue
            if not item.get("format_id"):
                continue
            size = item.get("filesize") or item.get("filesize_approx") or 0
            formats.append({
                "format_id": str(item["format_id"]),
                "ext": item.get("ext") or "video",
                "resolution": item.get("resolution") or (
                    str(item.get("height")) + "p" if item.get("height") else "Unknown"
                ),
                "height": item.get("height") or 0,
                "filesize": size,
                "format_note": item.get("format_note") or "",
                "separate": False,
            })

        if info.get("has_drm") or info.get("is_drm") or any(
            item.get("has_drm") or item.get("drm_family") for item in raw_formats
        ):
            return json.dumps({
                "ok": False,
                "error": "This stream is DRM-protected. Vidzap cannot download DRM-protected media.",
                "diagnostics": "The extractor identified a DRM-protected stream.",
                "host": urlsplit(url).hostname or "unknown host",
                "yt_dlp_version": yt_dlp.version.__version__,
            })

        # Adaptive services publish video-only and audio-only renditions.
        # Pair each video rendition with the highest-quality audio track that
        # produces a sensible output container; FFmpeg performs a stream-copy mux.
        audio_only = [
            item for item in raw_formats
            if item.get("vcodec") in (None, "none")
            and item.get("acodec") not in (None, "none")
            and item.get("format_id")
        ]
        video_only = [
            item for item in raw_formats
            if item.get("vcodec") not in (None, "none")
            and item.get("acodec") in (None, "none")
            and item.get("format_id")
        ]

        def merge_container(video, audio):
            video_codec = str(video.get("vcodec") or "").lower()
            audio_codec = str(audio.get("acodec") or "").lower()
            video_ext = str(video.get("ext") or "").lower()
            audio_ext = str(audio.get("ext") or "").lower()
            mp4_video = video_codec.startswith(("avc", "h264", "hev", "hvc", "av01")) or video_ext in ("mp4", "m4v", "mov")
            aac_audio = audio_codec.startswith(("mp4a", "aac")) or audio_ext in ("m4a", "mp4")
            webm_video = video_codec.startswith(("vp8", "vp9", "av01")) or video_ext == "webm"
            webm_audio = audio_codec.startswith(("opus", "vorbis")) or audio_ext == "webm"
            if mp4_video and aac_audio:
                return "mp4"
            if webm_video and webm_audio:
                return "webm"
            return "mkv"

        separate_formats = []
        if audio_only:
            for video in video_only:
                audio = max(
                    audio_only,
                    key=lambda item: (
                        merge_container(video, item) != "mkv",
                        item.get("abr") or 0,
                        item.get("asr") or 0,
                        item.get("filesize") or item.get("filesize_approx") or 0,
                    ),
                )
                video_size = video.get("filesize") or video.get("filesize_approx") or 0
                audio_size = audio.get("filesize") or audio.get("filesize_approx") or 0
                height = video.get("height") or 0
                output_ext = merge_container(video, audio)
                separate_formats.append({
                    "format_id": str(video["format_id"]) + "::" + str(audio["format_id"]) + "::" + output_ext,
                    "video_format_id": str(video["format_id"]),
                    "audio_format_id": str(audio["format_id"]),
                    "ext": output_ext,
                    "resolution": video.get("resolution") or (
                        str(height) + "p" if height else "Unknown"
                    ),
                    "height": height,
                    "filesize": video_size + audio_size,
                    "format_note": "Best compatible audio + video · merged to " + output_ext.upper(),
                    "separate": True,
                })
        formats.extend(separate_formats)

        # Offer audio-only formats as ordinary playable audio files too.
        for item in raw_formats:
            if item.get("vcodec") not in (None, "none"):
                continue
            if item.get("acodec") in (None, "none") or not item.get("format_id"):
                continue
            size = item.get("filesize") or item.get("filesize_approx") or 0
            bitrate = item.get("abr") or 0
            formats.append({
                "format_id": str(item["format_id"]),
                "ext": item.get("ext") or "m4a",
                "resolution": "Audio only" + (f" · {int(bitrate)} kbps" if bitrate else ""),
                "height": 0,
                "filesize": size,
                "format_note": "Audio only",
                "separate": False,
            })

        # Prefer higher resolutions while keeping combined, merged and audio-only
        # entries in one quality list.
        formats.sort(key=lambda f: (f["height"], f["filesize"]), reverse=True)
        # Prefer a native progressive file (audio + video in one download)
        # whenever the source offers one. Only require a separate-stream merge
        # when no combined video format exists.
        combined_video_formats = [
            item for item in formats
            if not item.get("separate") and item["height"] > 0
        ]
        default_candidate = max(
            combined_video_formats,
            key=lambda item: (item["height"], item["filesize"]),
            default=None,
        )
        if default_candidate is None:
            default_candidate = max(
                separate_formats,
                key=lambda item: (item["height"], item["filesize"]),
                default=(formats[0] if formats else None),
            )
        subtitle_languages = sorted(
            set((info.get("subtitles") or {}).keys()) |
            set((info.get("automatic_captions") or {}).keys())
        )
        chapters = []
        for chapter in info.get("chapters") or []:
            chapters.append({
                "start_time": chapter.get("start_time") or 0,
                "title": chapter.get("title") or "Chapter",
            })

        return json.dumps({
            "ok": True,
            "title": info.get("title") or "Video",
            "thumbnail": info.get("thumbnail") or "",
            "duration": info.get("duration") or 0,
            "uploader": info.get("uploader") or info.get("channel") or "",
            "extractor": info.get("extractor_key") or info.get("extractor") or "yt-dlp",
            "subtitle_languages": subtitle_languages,
            "chapters": chapters,
            "formats": formats,
            "default_format_id": default_candidate.get("format_id") if default_candidate else "",
            "yt_dlp_version": yt_dlp.version.__version__,
            "platform_profile": platform_profile,
        })
    except Exception as exc:
        try:
            host = urlsplit(url).hostname or "unknown host"
        except Exception:
            host = "unknown host"
        details = logger.messages[-8:]
        if not details:
            details = ["yt-dlp did not provide additional extractor log details."]
        error_text = str(exc) or exc.__class__.__name__
        diagnostic_text = "\n".join(details)
        lower_error = (error_text + "\n" + diagnostic_text).lower()
        access_state, access_message = _classify_access_error(error_text, diagnostic_text)
        if access_state != "unknown":
            error_text = access_message
        elif any(term in lower_error for term in ("po token", "potoken", "proof of origin")):
            error_text = "YouTube requires a Proof-of-Origin token for this request. Vidzap's automatic PO-token provider is not configured yet; try another public video or retry later."
        elif platform_profile.get("extractor_support") == "share_only":
            error_text = "WhatsApp chat media is not exposed as a public video URL. Use Android Share > Vidzap on the media file, or share its original public video link."
        elif platform_profile.get("extractor_support") == "generic_fallback" and any(
            term in lower_error for term in ("unsupported url", "no suitable extractor", "unable to download webpage")
        ):
            error_text = (
                platform_profile.get("platform", "This platform") +
                " has no dedicated extractor in the bundled yt-dlp build. "
                "The generic web extractor was tried, but this link did not expose a downloadable public media source."
            )
        return json.dumps({
            "ok": False,
            "error": error_text,
            "access_state": access_state,
            "diagnostics": diagnostic_text,
            "host": host,
            "yt_dlp_version": yt_dlp.version.__version__,
            "platform_profile": platform_profile,
        })


def _progress_hook(progress_path, control_path, stream_name=None, shared_state=None, shared_lock=None):
    def hook(data):
        if os.path.isfile(control_path):
            try:
                with open(control_path, 'r', encoding='utf-8') as control:
                    command = control.read().strip().lower()
                    if command == 'pause':
                        raise yt_dlp.utils.DownloadError('VIDZAP_PAUSE_REQUESTED')
                    if command == 'cancel':
                        raise yt_dlp.utils.DownloadError('VIDZAP_CANCEL_REQUESTED')
            except OSError:
                pass
        if data.get('status') in ('downloading', 'finished'):
            total = data.get('total_bytes') or data.get('total_bytes_estimate') or 0
            downloaded = data.get('downloaded_bytes') or 0
            percent = 100 if data.get('status') == 'finished' else (int(downloaded * 100 / total) if total else 0)
            speed = data.get('speed') or 0
            lock = shared_lock or threading.Lock()
            try:
                with lock:
                    if shared_state is not None and stream_name:
                        shared_state[stream_name] = (max(0, min(percent, 100)), speed)
                        values = list(shared_state.values())
                        combined_percent = int(sum(item[0] for item in values) / 2)
                        combined_speed = sum(item[1] for item in values)
                        payload = {'percent': combined_percent, 'speed': ('%.1f MB/s' % (combined_speed / 1048576)) if combined_speed else '', 'status': 'Downloading video + audio', 'filename': data.get('filename') or ''}
                    else:
                        payload = {'percent': max(0, min(percent, 99)), 'speed': ('%.1f MB/s' % (speed / 1048576)) if speed else '', 'status': 'Downloading', 'filename': data.get('filename') or ''}
                    with open(progress_path + '.tmp', 'w', encoding='utf-8') as stream:
                        json.dump(payload, stream)
                    os.replace(progress_path + '.tmp', progress_path)
            except OSError:
                pass
    return hook

def _download_single_format(url, format_id, output_dir, suffix, progress_path=None, control_path=None, qjs_path=None, progress_label=None, progress_state=None, progress_lock=None, http_headers=None):
    options = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "format": str(format_id),
        "outtmpl": os.path.join(
            output_dir, "%(title).100s [%(id)s] - " + suffix + ".%(ext)s"
        ),
        "restrictfilenames": True,
        "overwrites": True,
        "continuedl": True,
        "nopart": False,
        "retries": 5,
        "fragment_retries": 5,
        "file_access_retries": 3,
        "concurrent_fragment_downloads": 3,
        "progress_hooks": [_progress_hook(progress_path, control_path, progress_label, progress_state, progress_lock)] if progress_path and control_path else [],
    }
    options.update(_js_runtime_options(qjs_path))
    if http_headers:
        options["http_headers"] = http_headers
    try:
        with YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=True)
            path = ydl.prepare_filename(info)
    except yt_dlp.utils.DownloadError as exc:
        state, message = _classify_access_error(str(exc), "")
        if state == "rate_limited":
            raise RuntimeError(message) from exc
        raise
    if not os.path.isfile(path):
        base, _ = os.path.splitext(path)
        candidates = [
            base + "." + (info.get("ext") or "mp4"),
            path,
        ]
        path = next((candidate for candidate in candidates if os.path.isfile(candidate)), path)
    if not os.path.isfile(path):
        raise RuntimeError("A selected media stream downloaded but its file could not be located.")
    return path



def _try_segmented_http_download(url, output_dir, progress_path, control_path, http_headers=None):
    """Resumable three-connection downloader for ordinary direct media files."""
    parsed = urlsplit(url)
    ext = os.path.splitext(parsed.path)[1].lower()
    if ext not in (".mp4", ".m4v", ".mov", ".webm", ".mkv", ".mp3", ".m4a", ".aac", ".ogg"):
        return None
    headers = {"User-Agent": "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"}
    if http_headers:
        headers.update(http_headers)
    try:
        probe = requests.get(url, headers={**headers, "Range": "bytes=0-0"}, stream=True, allow_redirects=True, timeout=(12, 20))
    except requests.RequestException:
        return None
    try:
        if probe.status_code != 206:
            return None
        match = re.match(r"bytes\s+0-0/(\d+)$", probe.headers.get("Content-Range", ""), re.I)
        if not match:
            return None
        total = int(match.group(1))
        if total < 3:
            return None
        etag = probe.headers.get("ETag", "")
        modified = probe.headers.get("Last-Modified", "")
        disposition = probe.headers.get("Content-Disposition", "")
        name_match = re.search(r'filename\*?=(?:UTF-8\'\')?["\']?([^"\';]+)', disposition, re.I)
        filename = unquote(name_match.group(1)) if name_match else (os.path.basename(parsed.path) or "Vidzap_download" + ext)
    finally:
        probe.close()
    filename = re.sub(r'[\\/:*?"<>|]+', "_", filename).strip(" .") or ("Vidzap_download" + ext)
    count = 3
    chunk = (total + count - 1) // count
    manifest_path = os.path.join(output_dir, "range_manifest.json")
    manifest = {"url": url, "total": total, "etag": etag, "modified": modified, "count": count}
    try:
        with open(manifest_path, "r", encoding="utf-8") as stream:
            old = json.load(stream)
    except Exception:
        old = None
    if old != manifest:
        for i in range(count):
            part = os.path.join(output_dir, "range_%d.part" % i)
            if os.path.exists(part):
                os.remove(part)
        with open(manifest_path, "w", encoding="utf-8") as stream:
            json.dump(manifest, stream)
    lock = threading.Lock()
    completed = [0] * count
    for i in range(count):
        start, end = i * chunk, min(total - 1, (i + 1) * chunk - 1)
        part = os.path.join(output_dir, "range_%d.part" % i)
        if os.path.isfile(part):
            completed[i] = min(os.path.getsize(part), end - start + 1)

    def write_progress():
        with lock:
            payload = {"percent": min(99, int(sum(completed) * 100 / total)), "speed": "",
                       "status": "Downloading in 3 connections", "filename": filename}
            with open(progress_path + ".tmp", "w", encoding="utf-8") as stream:
                json.dump(payload, stream)
            os.replace(progress_path + ".tmp", progress_path)

    def transfer(index):
        start, end = index * chunk, min(total - 1, (index + 1) * chunk - 1)
        expected = end - start + 1
        part = os.path.join(output_dir, "range_%d.part" % index)
        offset = os.path.getsize(part) if os.path.isfile(part) else 0
        if offset > expected:
            os.remove(part)
            offset = 0
        if offset == expected:
            return
        request_start = start + offset
        request_headers = {**headers, "Range": "bytes=%d-%d" % (request_start, end)}
        validator = etag or modified
        if validator:
            request_headers["If-Range"] = validator
        with requests.get(url, headers=request_headers, stream=True, allow_redirects=True, timeout=(15, 30)) as response:
            if response.status_code != 206:
                raise RuntimeError("Server does not support stable byte ranges; use the standard downloader.")
            if not response.headers.get("Content-Range", "").lower().startswith("bytes %d-" % request_start):
                raise RuntimeError("Server returned an unexpected byte range.")
            with open(part, "ab" if offset else "wb") as output:
                for data in response.iter_content(chunk_size=256 * 1024):
                    if not data:
                        continue
                    if os.path.isfile(control_path):
                        with open(control_path, "r", encoding="utf-8") as control:
                            command = control.read().strip().lower()
                        if command == "pause":
                            raise RuntimeError("VIDZAP_PAUSE_REQUESTED")
                        if command == "cancel":
                            raise RuntimeError("VIDZAP_CANCEL_REQUESTED")
                    output.write(data)
                    with lock:
                        completed[index] += len(data)
                    write_progress()
        if os.path.getsize(part) != expected:
            raise RuntimeError("A segment ended early; retry to resume it.")

    with ThreadPoolExecutor(max_workers=count) as pool:
        futures = [pool.submit(transfer, i) for i in range(count)]
        for future in futures:
            future.result()
    output_path = os.path.join(output_dir, filename)
    temporary = output_path + ".assembling"
    with open(temporary, "wb") as output:
        for i in range(count):
            with open(os.path.join(output_dir, "range_%d.part" % i), "rb") as part:
                while True:
                    data = part.read(1024 * 1024)
                    if not data:
                        break
                    output.write(data)
    if os.path.getsize(temporary) != total:
        os.remove(temporary)
        raise RuntimeError("Assembled file size does not match the server's file size.")
    os.replace(temporary, output_path)
    for i in range(count):
        os.remove(os.path.join(output_dir, "range_%d.part" % i))
    if os.path.exists(manifest_path):
        os.remove(manifest_path)
    with open(progress_path, "w", encoding="utf-8") as stream:
        json.dump({"percent": 100, "speed": "", "status": "Completed", "filename": filename}, stream)
    return output_path



def download(url, format_id, output_dir, progress_path=None, control_path=None, qjs_path=None, headers_json=None):
    os.makedirs(output_dir, exist_ok=True)
    selected = str(format_id)
    request_headers = _parse_http_headers(headers_json)

    # Segment only ordinary direct media files; keep extractor/adaptive URLs on yt-dlp.
    if "::" not in selected:
        try:
            segmented_path = _try_segmented_http_download(url, output_dir, progress_path, control_path, request_headers)
            if segmented_path:
                return json.dumps({"path": segmented_path, "title": os.path.basename(segmented_path)})
        except RuntimeError as exc:
            if "VIDZAP_PAUSE_REQUESTED" in str(exc):
                return json.dumps({"ok": True, "paused": True})
            if "VIDZAP_CANCEL_REQUESTED" in str(exc):
                return json.dumps({"ok": True, "cancelled": True})
            raise

    # A virtual format ID represents compatible video/audio renditions plus
    # the output container chosen during analysis.
    if "::" in selected:
        parts = selected.split("::", 2)
        if len(parts) < 2 or not parts[0] or not parts[1]:
            raise RuntimeError("The selected separate-stream format is invalid.")
        video_id, audio_id = parts[0], parts[1]
        output_ext = parts[2] if len(parts) > 2 and parts[2] in ("mp4", "webm", "mkv") else "mp4"
        progress_state = {}
        progress_lock = threading.Lock()
        with ThreadPoolExecutor(max_workers=2) as pool:
            video_future = pool.submit(
                _download_single_format, url, video_id, output_dir, "video",
                progress_path, control_path, qjs_path, "video", progress_state, progress_lock, request_headers
            )
            audio_future = pool.submit(
                _download_single_format, url, audio_id, output_dir, "audio",
                progress_path, control_path, qjs_path, "audio", progress_state, progress_lock, request_headers
            )
            video_path = video_future.result()
            audio_path = audio_future.result()
        return json.dumps({
            "needs_merge": True,
            "video_path": video_path,
            "audio_path": audio_path,
            "output_ext": output_ext,
            "title": os.path.basename(video_path),
        })

    options = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "format": selected,
        "outtmpl": os.path.join(output_dir, "%(title).120s [%(id)s].%(ext)s"),
        "restrictfilenames": True,
        "overwrites": True,
        "continuedl": True,
        "nopart": False,
        "retries": 5,
        "fragment_retries": 5,
        "file_access_retries": 3,
        "concurrent_fragment_downloads": 3,
        "progress_hooks": [_progress_hook(progress_path, control_path)] if progress_path and control_path else [],
    }
    options.update(_js_runtime_options(qjs_path))
    if request_headers:
        options["http_headers"] = request_headers
    try:
        with YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=True)
            path = ydl.prepare_filename(info)
    except yt_dlp.utils.DownloadError as exc:
        if "VIDZAP_PAUSE_REQUESTED" in str(exc):
            return json.dumps({"ok": True, "paused": True})
        if "VIDZAP_CANCEL_REQUESTED" in str(exc):
            return json.dumps({"ok": True, "cancelled": True})
        state, message = _classify_access_error(str(exc), "")
        if state == "rate_limited":
            raise RuntimeError(message) from exc
        raise
    if not os.path.isfile(path):
        base, _ = os.path.splitext(path)
        candidates = [base + "." + (info.get("ext") or "mp4")]
        path = next((p for p in candidates if os.path.isfile(p)), path)
    if not os.path.isfile(path):
        raise RuntimeError("Download finished but the output file could not be located.")
    return json.dumps({"path": path, "title": info.get("title") or "Video"})
