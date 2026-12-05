import json
import hashlib
import os
import re
import shutil
import stat
import threading
import time
import zipfile
from pathlib import PurePosixPath
import requests
from urllib.parse import unquote
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit
import yt_dlp
from yt_dlp import YoutubeDL
from download_format_selection import dedupe_download_formats
from download_range_policy import is_retryable_range_status, select_range_validator, parse_content_range


_EXTRACTOR_CLASSES = None
_EXTRACTOR_INVENTORY_LOCK = threading.Lock()
_CONFIGURED_PLUGIN_DIR = None
_PLUGIN_LIFECYCLE_LOCK = threading.RLock()
_PLUGIN_LOAD_ERROR = None


def _merge_container_for_formats(video, audio):
    """Choose a container that can carry both selected elementary streams."""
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


def _plugin_restart_marker(plugin_dir):
    return os.path.join(os.path.abspath(plugin_dir), ".mobster-plugin-restart.json")


def _mark_plugin_restart_required(plugin_dir, action, plugin_name):
    marker = _plugin_restart_marker(plugin_dir)
    temporary = marker + ".tmp"
    payload = {"action": str(action), "plugin": str(plugin_name), "created_at": int(time.time())}
    with open(temporary, "w", encoding="utf-8") as stream:
        json.dump(payload, stream, sort_keys=True)
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(temporary, marker)


def _version_tuple(value):
    parts = re.findall(r"\d+", str(value or ""))
    if not parts:
        return ()
    # Normalize omitted patch/build components so 2026.1 and 2026.1.0
    # compare as the same release rather than ordering by tuple length.
    return tuple(int(part) for part in (parts[:4] + ["0"] * max(0, 4 - len(parts[:4]))))


def _plugin_manifest(archive):
    """Read optional Mobster metadata; legacy yt-dlp plugin ZIPs remain supported."""
    try:
        raw = archive.read("mobster-plugin.json")
    except KeyError:
        return None
    if len(raw) > 16 * 1024:
        raise ValueError("Plugin manifest exceeds the 16 KB limit.")
    try:
        manifest = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError) as error:
        raise ValueError("Plugin manifest must be valid UTF-8 JSON.") from error
    if not isinstance(manifest, dict):
        raise ValueError("Plugin manifest must be a JSON object.")
    plugin_id = manifest.get("id")
    if not isinstance(plugin_id, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{1,63}", plugin_id):
        raise ValueError("Plugin manifest requires a valid id.")
    for key in ("name", "version"):
        if key in manifest and (not isinstance(manifest[key], str) or not manifest[key].strip() or len(manifest[key]) > 120):
            raise ValueError("Plugin manifest field '" + key + "' is invalid.")
    for key in ("min_ytdlp_version", "max_ytdlp_version"):
        if key in manifest:
            if not isinstance(manifest[key], str) or not _version_tuple(manifest[key]):
                raise ValueError("Plugin manifest field '" + key + "' must contain a version.")
    for key in ("author", "license"):
        if key in manifest and (not isinstance(manifest[key], str) or len(manifest[key]) > 120):
            raise ValueError("Plugin manifest field '" + key + "' is invalid.")
    capabilities = manifest.get("capabilities", [])
    if not isinstance(capabilities, list) or len(capabilities) > 32 or any(
            not isinstance(value, str) or len(value) > 64 for value in capabilities):
        raise ValueError("Plugin manifest capabilities must be a short list of strings.")
    minimum = _version_tuple(manifest.get("min_ytdlp_version"))
    maximum = _version_tuple(manifest.get("max_ytdlp_version"))
    current = _version_tuple(getattr(getattr(yt_dlp, "version", None), "__version__", ""))
    compatible = True
    reason = None
    if (minimum or maximum) and not current:
        compatible, reason = False, "Cannot verify compatibility because the yt-dlp version is unavailable."
    elif minimum and current < minimum:
        compatible, reason = False, "Requires yt-dlp " + str(manifest["min_ytdlp_version"]) + " or newer."
    elif maximum and current > maximum:
        compatible, reason = False, "Supports yt-dlp up to " + str(manifest["max_ytdlp_version"]) + "."
    if minimum and maximum and minimum > maximum:
        raise ValueError("Plugin manifest minimum yt-dlp version exceeds its maximum.")
    return {
        "id": plugin_id,
        "name": manifest.get("name", plugin_id),
        "version": manifest.get("version", "unspecified"),
        "author": manifest.get("author", ""),
        "license": manifest.get("license", ""),
        "capabilities": manifest.get("capabilities", []),
        "min_ytdlp_version": manifest.get("min_ytdlp_version"),
        "max_ytdlp_version": manifest.get("max_ytdlp_version"),
        "compatible": compatible,
        "compatibility_error": reason,
    }


def _inspect_plugin_archive(archive_path):
    """Validate a user-selected yt-dlp plugin ZIP before enabling executable code."""
    if not os.path.isfile(archive_path):
        raise ValueError("Plugin archive was not found.")
    compressed_size = os.path.getsize(archive_path)
    if compressed_size <= 0 or compressed_size > 25 * 1024 * 1024:
        raise ValueError("Plugin archive must be between 1 byte and 25 MB.")
    try:
        with zipfile.ZipFile(archive_path) as archive:
            entries = archive.infolist()
            if not entries or len(entries) > 500:
                raise ValueError("Plugin archive must contain between 1 and 500 entries.")
            total_size = 0
            has_plugin_module = False
            seen_paths = set()
            manifest = _plugin_manifest(archive)
            for entry in entries:
                normalized = entry.filename.replace("\\", "/")
                path = PurePosixPath(normalized)
                folded = normalized.casefold()
                if (path.is_absolute() or ".." in path.parts or not path.parts or
                        "\\x00" in normalized or ":" in path.parts[0] or
                        normalized.startswith("//")):
                    raise ValueError("Plugin archive contains an unsafe file path.")
                if folded in seen_paths:
                    raise ValueError("Plugin archive contains duplicate or case-conflicting paths.")
                seen_paths.add(folded)
                if entry.flag_bits & 0x1:
                    raise ValueError("Encrypted ZIP entries are not supported.")
                mode = entry.external_attr >> 16
                if stat.S_ISLNK(mode):
                    raise ValueError("Plugin archive may not contain symbolic links.")
                file_type = stat.S_IFMT(mode)
                if file_type not in (0, stat.S_IFREG, stat.S_IFDIR):
                    raise ValueError("Plugin archive contains an unsupported special file.")
                file_size = int(entry.file_size or 0)
                compressed_entry_size = int(entry.compress_size or 0)
                total_size += file_size
                if total_size > 50 * 1024 * 1024:
                    raise ValueError("Plugin archive expands beyond the 50 MB limit.")
                if file_size > 0 and compressed_entry_size == 0:
                    raise ValueError("Plugin archive contains an invalid compressed entry.")
                if compressed_entry_size > 0 and file_size / compressed_entry_size > 200:
                    raise ValueError("Plugin archive contains an excessive compression ratio.")
                if normalized.lower().endswith((".so", ".dll", ".dylib", ".pyd", ".pyc", ".class", ".jar")):
                    raise ValueError("Native binaries and compiled bytecode are not accepted as extractor plugins.")
                if (normalized.startswith("yt_dlp_plugins/extractor/") or
                        normalized.startswith("yt_dlp_plugins/postprocessor/")) and normalized.endswith(".py"):
                    has_plugin_module = True
            if not has_plugin_module:
                raise ValueError("ZIP must contain yt_dlp_plugins/extractor/*.py or yt_dlp_plugins/postprocessor/*.py.")
            bad_entry = archive.testzip()
            if bad_entry:
                raise ValueError("Plugin archive failed its ZIP integrity check.")
    except zipfile.BadZipFile as exc:
        raise ValueError("Selected file is not a valid ZIP archive.") from exc
    return {"entries": len(entries), "uncompressed_bytes": total_size,
            "compressed_bytes": compressed_size, "manifest": manifest}


def configure_plugin_directory(plugin_dir, force_reload=False):
    """Register Mobster's app-private plugin directory with yt-dlp."""
    global _CONFIGURED_PLUGIN_DIR, _EXTRACTOR_CLASSES, _PLUGIN_LOAD_ERROR
    plugin_dir = os.path.abspath(plugin_dir)
    os.makedirs(plugin_dir, exist_ok=True)
    # Serialize startup registration with install/enable/disable/remove so
    # yt-dlp never scans an archive while its lifecycle transition is in flight.
    with _PLUGIN_LIFECYCLE_LOCK:
        if (not force_reload and _CONFIGURED_PLUGIN_DIR == plugin_dir and
                _PLUGIN_LOAD_ERROR is None and not os.path.isfile(_plugin_restart_marker(plugin_dir))):
            return json.dumps({"ok": True, "plugin_directory": plugin_dir,
                               "runtime_configured": True, "load_error": None})
        from yt_dlp.globals import all_plugins_loaded, plugin_dirs
        from yt_dlp.plugins import load_all_plugins
        import yt_dlp.extractor  # registers yt-dlp's extractor plugin namespace
        current = list(plugin_dirs.value or [])
        plugin_dirs.value = [plugin_dir] + [item for item in current if item != plugin_dir]
        if "default" not in plugin_dirs.value:
            plugin_dirs.value.append("default")
        all_plugins_loaded.value = False
        try:
            load_all_plugins()
            _PLUGIN_LOAD_ERROR = None
        except Exception as error:
            _PLUGIN_LOAD_ERROR = str(error)[:500]
            raise
        _CONFIGURED_PLUGIN_DIR = plugin_dir
        _EXTRACTOR_CLASSES = None
        marker = _plugin_restart_marker(plugin_dir)
        if os.path.isfile(marker):
            os.remove(marker)
        return json.dumps({"ok": True, "plugin_directory": plugin_dir,
                           "runtime_configured": True, "load_error": None})


def plugin_inventory(plugin_dir):
    plugin_dir = os.path.abspath(plugin_dir)
    os.makedirs(plugin_dir, exist_ok=True)
    disabled_dir = os.path.join(plugin_dir, "disabled")
    enabled, disabled = [], []
    for directory, target in ((plugin_dir, enabled), (disabled_dir, disabled)):
        if not os.path.isdir(directory):
            continue
        for name in sorted(os.listdir(directory)):
            path = os.path.join(directory, name)
            if not os.path.isfile(path) or not name.lower().endswith(".zip"):
                continue
            item = {"name": name, "size_bytes": os.path.getsize(path), "valid": False}
            try:
                item["validation"] = _inspect_plugin_archive(path)
                item["valid"] = True
                manifest = item["validation"].get("manifest")
                item["compatible"] = manifest is None or manifest.get("compatible", True)
                if manifest and manifest.get("compatibility_error"):
                    item["compatibility_error"] = manifest["compatibility_error"]
            except Exception as error:
                item["validation_error"] = str(error)[:240]
            target.append(item)
    try:
        from yt_dlp.globals import plugin_ies
        loaded = sorted(plugin_ies.value.keys())
    except Exception:
        loaded = []
    try:
        yt_dlp_version = yt_dlp.version.__version__
    except Exception:
        yt_dlp_version = "unknown"
    marker = _plugin_restart_marker(plugin_dir)
    pending = None
    if os.path.isfile(marker):
        try:
            with open(marker, "r", encoding="utf-8") as stream:
                pending = json.load(stream)
        except (OSError, ValueError):
            pending = {"action": "unknown", "plugin": "", "error": "Pending change marker is unreadable."}
    return json.dumps({
        "ok": True, "enabled": enabled, "disabled": disabled,
        "loaded_extractor_plugins": loaded,
        "loaded_extractor_plugin_count": len(loaded),
        "yt_dlp_version": yt_dlp_version,
        "runtime_configured": _CONFIGURED_PLUGIN_DIR == plugin_dir and _PLUGIN_LOAD_ERROR is None,
        "load_error": _PLUGIN_LOAD_ERROR,
        "restart_required": pending is not None,
        "pending_change": pending,
    })

def install_plugin_archive(source_path, plugin_dir, display_name=None):
    """Install a validated archive atomically; activation occurs on next app startup."""
    plugin_dir = os.path.abspath(plugin_dir)
    os.makedirs(plugin_dir, exist_ok=True)
    archive_info = _inspect_plugin_archive(source_path)
    manifest = archive_info.get("manifest")
    if manifest and not manifest.get("compatible", True):
        raise ValueError(manifest.get("compatibility_error") or "Plugin is incompatible with this yt-dlp version.")
    raw_name = display_name or os.path.basename(source_path)
    name = re.sub(r"[^A-Za-z0-9._-]+", "_", os.path.basename(str(raw_name))).strip("._")
    if not name:
        raise ValueError("Plugin archive needs a valid file name.")
    if not name.lower().endswith(".zip"):
        name += ".zip"
    if len(name) > 100:
        name = name[:96] + ".zip"
    target = os.path.join(plugin_dir, name)
    temporary = target + ".installing"
    disabled_target = os.path.join(plugin_dir, "disabled", name)
    with _PLUGIN_LIFECYCLE_LOCK:
        if os.path.isfile(disabled_target):
            raise ValueError("A disabled plugin with this name already exists. Enable or remove it before reinstalling.")
        try:
            shutil.copyfile(source_path, temporary)
            copied_info = _inspect_plugin_archive(temporary)
            copied_manifest = copied_info.get("manifest")
            if copied_manifest and not copied_manifest.get("compatible", True):
                raise ValueError(copied_manifest.get("compatibility_error") or "Plugin is incompatible with this yt-dlp version.")
            backup = target + ".previous"
            had_previous = os.path.isfile(target)
            if had_previous:
                os.replace(target, backup)
            try:
                os.replace(temporary, target)
                _mark_plugin_restart_required(plugin_dir, "install", name)
            except Exception:
                if os.path.isfile(target):
                    os.remove(target)
                if had_previous and os.path.isfile(backup):
                    os.replace(backup, target)
                raise
            if os.path.isfile(backup):
                os.remove(backup)
        finally:
            if os.path.exists(temporary):
                os.remove(temporary)
    return json.dumps({
        "ok": True, "name": name, "archive": archive_info,
        "restart_required": True, "activation": "next_start",
        "message": "Plugin installed and validated. Restart Mobster to activate it."
    })


def set_plugin_enabled(plugin_name, enabled, plugin_dir):
    plugin_dir = os.path.abspath(plugin_dir)
    name = os.path.basename(str(plugin_name))
    if not name.lower().endswith(".zip") or name != str(plugin_name):
        raise ValueError("Invalid plugin archive name.")
    disabled_dir = os.path.join(plugin_dir, "disabled")
    os.makedirs(disabled_dir, exist_ok=True)
    source = os.path.join(disabled_dir if enabled else plugin_dir, name)
    target = os.path.join(plugin_dir if enabled else disabled_dir, name)
    if not os.path.isfile(source):
        raise ValueError("Plugin archive was not found.")
    with _PLUGIN_LIFECYCLE_LOCK:
        if os.path.exists(target):
            raise ValueError("A plugin archive with this name already exists in the destination.")
        os.replace(source, target)
        try:
            _mark_plugin_restart_required(plugin_dir, "enable" if enabled else "disable", name)
        except Exception:
            os.replace(target, source)
            raise
    return json.dumps({"ok": True, "name": name, "enabled": bool(enabled), "restart_required": True})


def remove_plugin_archive(plugin_name, plugin_dir):
    plugin_dir = os.path.abspath(plugin_dir)
    name = os.path.basename(str(plugin_name))
    if not name.lower().endswith(".zip") or name != str(plugin_name):
        raise ValueError("Invalid plugin archive name.")
    with _PLUGIN_LIFECYCLE_LOCK:
        target = None
        for directory in (plugin_dir, os.path.join(plugin_dir, "disabled")):
            candidate = os.path.join(directory, name)
            if os.path.isfile(candidate):
                target = candidate
                break
        if target is None:
            raise ValueError("Plugin archive was not found.")
        staged = target + ".removing"
        os.replace(target, staged)
        try:
            _mark_plugin_restart_required(plugin_dir, "remove", name)
        except Exception:
            os.replace(staged, target)
            raise
        try:
            os.remove(staged)
        except OSError:
            # The plugin is no longer in an enabled/disabled ZIP location, so
            # it cannot be loaded; leave cleanup for a later app maintenance pass.
            pass
    return json.dumps({"ok": True, "name": name, "restart_required": True})

def _extractor_classes():
    """Load yt-dlp's actual supported extractor registry once per process."""
    global _EXTRACTOR_CLASSES
    if _EXTRACTOR_CLASSES is None:
        with _EXTRACTOR_INVENTORY_LOCK:
            if _EXTRACTOR_CLASSES is None:
                try:
                    from yt_dlp.extractor import gen_extractor_classes
                    _EXTRACTOR_CLASSES = tuple(gen_extractor_classes())
                except Exception:
                    _EXTRACTOR_CLASSES = tuple()
    return _EXTRACTOR_CLASSES


def _locate_extractor(url):
    """Match the URL against the bundled yt-dlp registry."""
    from extractor_locator import locate_extractor
    return locate_extractor(url, _extractor_classes())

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
        message = re.sub(r"(?im)^(\s*cookie\s*:\s*).*$", r"\1[redacted]", message)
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
    """Accept local browser request context; cookies are not logged or cloud-synced."""
    if not headers_json:
        return {}
    try:
        raw = json.loads(headers_json) if isinstance(headers_json, str) else headers_json
    except (TypeError, ValueError):
        return {}
    if not isinstance(raw, dict):
        return {}
    allowed = {
        "user-agent": "User-Agent",
        "referer": "Referer",
        "origin": "Origin",
        "accept": "Accept",
        "accept-language": "Accept-Language",
        "cookie": "Cookie",
    }
    headers = {}
    for key, value in raw.items():
        name = allowed.get(str(key).strip().lower())
        text = str(value).strip()
        if name and text and len(text) <= 4096 and "\r" not in text and "\n" not in text:
            headers[name] = text
    return headers

def _classify_access_error(error_text, diagnostic_text):
    """Classify access failures without claiming that every 403 is a paywall."""
    text = (str(error_text) + "\\n" + str(diagnostic_text)).lower()
    # YouTube's "Sign in to confirm you're not a bot" page is an anti-abuse
    # verification challenge, not proof that the video itself requires a login.
    if any(term in text for term in (
        "confirm you're not a bot", "confirm you’re not a bot",
        "confirm you are not a bot", "verify you're human", "verify you are human",
        "automated queries", "unusual traffic", "complete the captcha",
        "captcha required", "not a robot"
    )):
        return ("verification_required",
                "YouTube is asking for anti-bot verification. This is not a normal sign-in error. Open the video in Mobster's built-in browser; if YouTube permits verification in that session, complete it there and retry. Mobster cannot import the official YouTube app's private cookies or bypass the challenge.")
    if any(term in text for term in (
        "po token", "potoken", "proof of origin"
    )):
        return ("verification_required",
                "YouTube requires a Proof-of-Origin token for this request. Mobster does not have a valid token provider for this session. Try the official YouTube app/browser or another public source; Mobster will not bypass the challenge.")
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
    source_locator = _locate_extractor(url) if url.startswith(("https://", "http://")) else {
        "supported_extractor_count": len(_extractor_classes()),
        "matched_extractor_count": 0,
        "matched_extractors": [],
        "primary_extractor": None,
        "generic_fallback_available": True,
        "matched": False,
    }

    if not url.startswith(("https://", "http://")):
        return json.dumps({
            "ok": False,
            "error": "Enter a valid http or https URL.",
            "diagnostics": "The supplied text is not an HTTP or HTTPS URL.",
            "yt_dlp_version": yt_dlp.version.__version__,
            "platform_profile": platform_profile,
            "source_locator": source_locator,
        })

    logger = DiagnosticLogger()
    try:
        request_headers = _parse_http_headers(headers_json)
        direct = _probe_direct_media(url, request_headers)
        if direct:
            direct["yt_dlp_version"] = yt_dlp.version.__version__
            direct["platform_profile"] = platform_profile
            direct["source_locator"] = source_locator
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
                "tbr": item.get("tbr") or item.get("vbr") or 0,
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

        separate_formats = []
        if audio_only:
            for video in video_only:
                audio = max(
                    audio_only,
                    key=lambda item: (
                        _merge_container_for_formats(video, item) != "mkv",
                        item.get("abr") or 0,
                        item.get("asr") or 0,
                        item.get("filesize") or item.get("filesize_approx") or 0,
                    ),
                )
                video_size = video.get("filesize") or video.get("filesize_approx") or 0
                audio_size = audio.get("filesize") or audio.get("filesize_approx") or 0
                height = video.get("height") or 0
                output_ext = _merge_container_for_formats(video, audio)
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
                    "tbr": (video.get("tbr") or video.get("vbr") or 0) + (audio.get("abr") or 0),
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
                "tbr": bitrate,
                "separate": False,
            })

        # Collapse extractor-level variants into one canonical option per
        # resolution. The selector keeps the best valid rendition internally,
        # preferring higher bitrate/size and a compatible output container.
        formats = dedupe_download_formats(formats)
        formats.sort(key=lambda f: (f["height"], f["filesize"]), reverse=True)
        # Prefer a native progressive file (audio + video in one download)
        # whenever the source offers one. Only require a separate-stream merge
        # when no combined video format exists.
        video_formats = [item for item in formats if item.get("height", 0) > 0]
        default_candidate = max(
            video_formats,
            key=lambda item: (
                item["height"],
                item.get("tbr") or 0,
                item["filesize"],
                not item.get("separate", False),
            ),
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
            "source_locator": source_locator,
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
            "source_locator": source_locator,
        })



def analyze_playlist(url, qjs_path=None, headers_json=None, limit=30, start=1):
    """Return one bounded playlist page without downloading its media."""
    try:
        limit = max(1, min(int(limit or 30), 50))
        start = max(1, min(int(start or 1), 1_000_000))
        request_headers = _parse_http_headers(headers_json)
        options = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "extract_flat": "in_playlist",
            "noplaylist": False,
            "playliststart": start,
            "playlistend": start + limit - 1,
            "ignoreerrors": True,
            "socket_timeout": 18,
            "retries": 1,
            "extractor_retries": 1,
            "cachedir": False,
        }
        options.update(_js_runtime_options(qjs_path))
        if request_headers:
            options["http_headers"] = request_headers
        # YouTube playlist URLs can be routed through YoutubeTabIE, whose
        # page-layout parser occasionally breaks even when the playlist ID is
        # valid. Retry through yt-dlp's dedicated playlist-ID extractor, and
        # once without browser headers (some YouTube responses vary by UA).
        attempts = [(url, request_headers)]
        parsed_url = urlsplit(url)
        host = (parsed_url.hostname or "").lower()
        playlist_id = ""
        if host == "youtube.com" or host.endswith(".youtube.com") or host == "youtu.be":
            match = re.search(r"(?:[?&]list=)([A-Za-z0-9_-]{10,80})", url)
            if match:
                playlist_id = match.group(1)
                attempts.extend([
                    ("https://www.youtube.com/playlist?list=" + playlist_id, {}),
                    (playlist_id, {}),
                ])

        info = None
        last_error = None
        for candidate_url, candidate_headers in attempts:
            candidate_options = dict(options)
            if candidate_headers:
                candidate_options["http_headers"] = candidate_headers
            else:
                candidate_options.pop("http_headers", None)
            try:
                with YoutubeDL(candidate_options) as ydl:
                    info = ydl.extract_info(candidate_url, download=False)
                if isinstance(info, dict) and info.get("entries") is not None:
                    break
            except Exception as error:
                last_error = error
                message = str(error).lower()
                if not any(marker in message for marker in (
                    "unable to recognize tab page",
                    "unable to extract yt initial data",
                    "incomplete yt initial data",
                    "unable to find selected tab",
                )):
                    raise

        if (not isinstance(info, dict) or info.get("entries") is None) and last_error:
            raise last_error

        raw_entries = (info or {}).get("entries")
        if raw_entries is None:
            return json.dumps({"ok": True, "is_playlist": False, "entries": []})

        raw_entries = list(raw_entries)
        raw_page_count = len(raw_entries)
        entries = []
        for entry in raw_entries:
            if not isinstance(entry, dict):
                continue
            video_id = str(entry.get("id") or "")
            extractor = str(entry.get("ie_key") or entry.get("extractor_key") or
                            entry.get("extractor") or "").lower()
            candidate = (entry.get("webpage_url") or entry.get("original_url") or
                         entry.get("url") or "")
            if not str(candidate).startswith(("https://", "http://")):
                if "youtube" in extractor and video_id:
                    candidate = "https://www.youtube.com/watch?v=" + video_id
                elif "youtube" in extractor and candidate:
                    candidate = "https://www.youtube.com/watch?v=" + str(candidate)
                else:
                    continue
            parsed = urlsplit(str(candidate))
            if parsed.scheme not in ("http", "https") or not parsed.hostname:
                continue
            thumbnails = entry.get("thumbnails") or []
            thumbnail = entry.get("thumbnail") or ""
            if not thumbnail and thumbnails:
                thumbnail = thumbnails[-1].get("url") or thumbnails[0].get("url") or ""
            entries.append({
                "id": video_id or str(candidate),
                "url": str(candidate),
                "title": str(entry.get("title") or "Untitled video"),
                "thumbnail": str(thumbnail),
                "duration": int(entry.get("duration") or 0),
                "extractor": extractor,
            })
            if len(entries) >= limit:
                break

        if not entries:
            return json.dumps({"ok": True, "is_playlist": False, "entries": []})
        try:
            playlist_count = int((info or {}).get("playlist_count") or 0)
        except (TypeError, ValueError):
            playlist_count = 0
        if playlist_count < 0:
            playlist_count = 0
        # Keep unknown total counts unknown. Guessing the total from the current
        # page would disable pagination after the first 30 entries.
        next_start = start + raw_page_count
        has_more = (next_start <= playlist_count) if playlist_count > 0 else (raw_page_count >= limit)
        return json.dumps({
            "ok": True,
            "is_playlist": True,
            "title": (info or {}).get("title") or "Playlist",
            "playlist_id": str((info or {}).get("id") or ""),
            "playlist_count": playlist_count,
            "playlist_start": start,
            "next_start": next_start,
            "has_more": has_more,
            "entries": entries,
        })
    except Exception as exc:
        return json.dumps({
            "ok": False,
            "is_playlist": False,
            "entries": [],
            "error": str(exc)[:240],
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
        if state != "unknown":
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



class _RangeUnsupported(RuntimeError):
    """The server cannot safely serve the requested byte ranges."""


def _parse_content_range(value):
    # Keep the existing private call site while sharing a pure, unit-tested parser.
    return parse_content_range(value)


def _clear_segmented_http_state(output_dir):
    """Discard every byte-range fragment and its manifest before a single-stream fallback."""
    for name in os.listdir(output_dir):
        if re.fullmatch(r"range_\d+\.part", name):
            path = os.path.join(output_dir, name)
            if os.path.isfile(path):
                os.remove(path)
    manifest = os.path.join(output_dir, "range_manifest.json")
    if os.path.isfile(manifest):
        os.remove(manifest)


def _try_segmented_http_download(url, output_dir, progress_path, control_path, http_headers=None):
    """Resumable adaptive multi-connection downloader for ordinary direct media files."""
    parsed = urlsplit(url)
    ext = os.path.splitext(parsed.path)[1].lower()
    if ext not in (".mp4", ".m4v", ".mov", ".webm", ".mkv", ".mp3", ".m4a", ".aac", ".ogg"):
        return None
    headers = {"User-Agent": "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"}
    if http_headers:
        headers.update(http_headers)
    # Byte offsets are defined over the identity representation. A server that
    # transparently gzip-encodes a range can otherwise produce corrupt output.
    headers["Accept-Encoding"] = "identity"
    try:
        probe = requests.get(url, headers={**headers, "Range": "bytes=0-0"}, stream=True, allow_redirects=True, timeout=(12, 20))
    except requests.RequestException as exc:
        # A temporary outage is not evidence that the origin lacks range support.
        # Keep the existing manifest/fragments and let WorkManager retry this
        # same segmented transfer after connectivity returns.
        raise RuntimeError(
            "Network interrupted while checking download ranges. Partial data was retained for resume."
        ) from exc
    try:
        if probe.status_code != 206:
            if is_retryable_range_status(probe.status_code):
                raise RuntimeError(
                    "Temporary HTTP %d while checking download ranges. Existing partial data was retained for resume."
                    % probe.status_code
                )
            return None
        match = re.match(r"bytes\s+0-0/(\d+)$", probe.headers.get("Content-Range", ""), re.I)
        if not match:
            return None
        total = int(match.group(1))
        if total < 3:
            return None
        etag = probe.headers.get("ETag", "")
        modified = probe.headers.get("Last-Modified", "")
        validator_name, validator = select_range_validator(etag, modified)
        # If-Range only accepts a strong ETag or an HTTP date. Weak ETags
        # cannot safely resume a representation; prefer Last-Modified when
        # the origin supplies one, otherwise use yt-dlp's standard downloader.
        if not validator:
            return None
        disposition = probe.headers.get("Content-Disposition", "")
        name_match = re.search(r'filename\*?=(?:UTF-8\'\')?["\']?([^"\';]+)', disposition, re.I)
        filename = unquote(name_match.group(1)) if name_match else (os.path.basename(parsed.path) or "Vidzap_download" + ext)
    finally:
        probe.close()
    filename = re.sub(r'[\\/:*?"<>|]+', "_", filename).strip(" .") or ("Vidzap_download" + ext)
    # Scale parallelism with object size: avoid spawning four workers for a tiny clip.
    count = min(4, max(2, (total + (8 * 1024 * 1024) - 1) // (8 * 1024 * 1024)))
    chunk = (total + count - 1) // count
    manifest_path = os.path.join(output_dir, "range_manifest.json")
    # Signed media URLs can contain expiring credentials in their query string.
    # Keep only a one-way identity fingerprint in the durable resume manifest.
    # A refreshed URL safely starts a new segmented transfer instead of leaking
    # its token into a plaintext JSON file in the job directory.
    url_fingerprint = hashlib.sha256(url.encode("utf-8")).hexdigest()
    manifest = {
        "version": 3,
        "url_fingerprint": url_fingerprint,
        "total": total,
        "etag": etag,
        "modified": modified,
        "validator_name": validator_name,
        "validator": validator,
        "count": count,
    }
    try:
        with open(manifest_path, "r", encoding="utf-8") as stream:
            old = json.load(stream)
    except Exception:
        old = None
    if old != manifest:
        # Remove every fragment, including indexes left by an older manifest
        # that used a larger connection count.
        for name in os.listdir(output_dir):
            if re.fullmatch(r"range_\d+\.part", name):
                part = os.path.join(output_dir, name)
                if os.path.isfile(part):
                    os.remove(part)
        # Commit the resume identity atomically. A process death during a
        # direct write must not leave truncated JSON that causes valid partial
        # segments to be discarded on the next retry.
        temporary_manifest = manifest_path + ".tmp"
        with open(temporary_manifest, "w", encoding="utf-8") as stream:
            json.dump(manifest, stream)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary_manifest, manifest_path)
    lock = threading.Lock()
    completed = [0] * count
    last_sample_at = time.monotonic()
    last_sample_bytes = 0
    for i in range(count):
        start, end = i * chunk, min(total - 1, (i + 1) * chunk - 1)
        part = os.path.join(output_dir, "range_%d.part" % i)
        if os.path.isfile(part):
            completed[i] = min(os.path.getsize(part), end - start + 1)
    # The probe above guarantees a validator, so existing fragments can
    # only be resumed under the same ETag or Last-Modified identity.
    last_sample_at = time.monotonic()
    last_sample_bytes = sum(completed)

    def write_progress():
        nonlocal last_sample_at, last_sample_bytes
        with lock:
            now = time.monotonic()
            downloaded = min(total, sum(completed))
            elapsed = max(0.001, now - last_sample_at)
            speed = max(0, downloaded - last_sample_bytes) / elapsed
            last_sample_at = now
            last_sample_bytes = downloaded
            payload = {
                "percent": min(99, int(downloaded * 100 / total)),
                "downloaded_bytes": downloaded,
                "total_bytes": total,
                "speed": ("%.1f MB/s" % (speed / 1048576)) if speed else "",
                "status": "Downloading in %d connections" % count,
                "filename": filename
            }
            with open(progress_path + ".tmp", "w", encoding="utf-8") as stream:
                json.dump(payload, stream)
            os.replace(progress_path + ".tmp", progress_path)

    def transfer(index):
        start, end = index * chunk, min(total - 1, (index + 1) * chunk - 1)
        expected = end - start + 1
        part = os.path.join(output_dir, "range_%d.part" % index)
        for attempt in range(4):
            offset = os.path.getsize(part) if os.path.isfile(part) else 0
            if offset > expected:
                os.remove(part)
                offset = 0
            if offset == expected:
                return
            request_start = start + offset
            request_headers = {**headers, "Range": "bytes=%d-%d" % (request_start, end)}
            request_headers["If-Range"] = validator
            try:
                with requests.get(
                    url, headers=request_headers, stream=True,
                    allow_redirects=True, timeout=(12, 30)
                ) as response:
                    if response.status_code != 206:
                        if is_retryable_range_status(response.status_code):
                            raise RuntimeError(
                                "Temporary HTTP %d while downloading a range. Verified partial data was retained for resume."
                                % response.status_code
                            )
                        raise _RangeUnsupported(
                            "Server does not support stable byte ranges; use the standard downloader."
                        )
                    content_encoding = response.headers.get("Content-Encoding", "identity").lower()
                    if content_encoding not in ("", "identity"):
                        raise _RangeUnsupported(
                            "Server encoded a byte-range response; use the standard downloader."
                        )
                    content_range = response.headers.get("Content-Range", "")
                    parsed_range = _parse_content_range(content_range)
                    if parsed_range is None:
                        raise _RangeUnsupported("Server omitted a valid Content-Range response.")
                    range_start, range_end, remote_total = parsed_range
                    if range_start != request_start or range_end > end or remote_total != total:
                        raise _RangeUnsupported("Server returned a mismatched byte range or changed file size.")
                    # A range response must repeat the validator observed by the
                    # probe. Missing validators are not proof that If-Range was
                    # honoured, so fail closed rather than risk joining bytes from
                    # two different representations.
                    response_validator = response.headers.get(validator_name)
                    if response_validator != validator:
                        raise _RangeUnsupported("The remote file validator changed or disappeared during the multi-connection download.")
                    response_bytes_expected = range_end - range_start + 1
                    content_length = response.headers.get("Content-Length")
                    if content_length is not None:
                        normalized_length = str(content_length).strip()
                        if not normalized_length.isdigit() or int(normalized_length) != response_bytes_expected:
                            raise _RangeUnsupported("The server's Content-Length disagrees with Content-Range.")
                    received_bytes = 0
                    try:
                        with open(part, "ab" if offset else "wb") as output:
                            for data in response.iter_content(chunk_size=256 * 1024):
                                if not data:
                                    continue
                                if received_bytes + len(data) > response_bytes_expected:
                                    raise _RangeUnsupported("A range response contained more bytes than declared.")
                                if os.path.isfile(control_path):
                                    with open(control_path, "r", encoding="utf-8") as control:
                                        command = control.read().strip().lower()
                                    if command == "pause":
                                        raise RuntimeError("VIDZAP_PAUSE_REQUESTED")
                                    if command == "cancel":
                                        raise RuntimeError("VIDZAP_CANCEL_REQUESTED")
                                output.write(data)
                                received_bytes += len(data)
                                with lock:
                                    completed[index] += len(data)
                                write_progress()
                    except _RangeUnsupported:
                        # Do not retain bytes from a response whose framing is invalid.
                        with open(part, "r+b") as output:
                            output.truncate(offset)
                        with lock:
                            completed[index] = offset
                        write_progress()
                        raise
                    if received_bytes != response_bytes_expected:
                        # A truncated transport response is resumable: the next
                        # request starts at the exact number of bytes persisted.
                        pass
                if os.path.getsize(part) == expected:
                    return
                if os.path.getsize(part) > expected:
                    raise _RangeUnsupported("A range response exceeded its assigned segment.")
                # Some servers close a range early without raising an HTTP error.
                # Keep the verified partial bytes and request only the remainder.
            except _RangeUnsupported:
                raise
            except RuntimeError:
                raise
            except (requests.RequestException, OSError) as exc:
                if attempt >= 3:
                    raise RuntimeError(
                        "Network interrupted while downloading a segment. Partial data was retained for resume."
                    ) from exc
            if attempt < 3:
                time.sleep(min(2 ** attempt, 4))
        if os.path.getsize(part) != expected:
            raise RuntimeError(
                "A segment could not be completed after retries. Partial data was retained for resume."
            )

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
        json.dump({"percent": 100, "downloaded_bytes": total, "total_bytes": total, "speed": "", "status": "Completed", "filename": filename}, stream)
    return output_path



def download(url, format_id, output_dir, progress_path=None, control_path=None, qjs_path=None, headers_json=None):
    os.makedirs(output_dir, exist_ok=True)
    selected = str(format_id)
    request_headers = _parse_http_headers(headers_json)

    # Segment only ordinary direct media files; keep extractor/adaptive URLs on yt-dlp.
    if "::" not in selected and progress_path and control_path:
        try:
            segmented_path = _try_segmented_http_download(url, output_dir, progress_path, control_path, request_headers)
            if segmented_path:
                return json.dumps({"path": segmented_path, "title": os.path.basename(segmented_path)})
        except _RangeUnsupported:
            # A server can advertise ranges during the probe and then ignore or
            # alter them on a worker request. Discard partial segments and let
            # yt-dlp retry the URL using its normal single-stream strategy.
            _clear_segmented_http_state(output_dir)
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
        if state != "unknown":
            # Do not let WorkManager blindly retry verification, login, DRM,
            # unavailable or rate-limit responses as if they were network drops.
            raise RuntimeError(message) from exc
        raise
    if not os.path.isfile(path):
        base, _ = os.path.splitext(path)
        candidates = [base + "." + (info.get("ext") or "mp4")]
        path = next((p for p in candidates if os.path.isfile(p)), path)
    if not os.path.isfile(path):
        raise RuntimeError("Download finished but the output file could not be located.")
    return json.dumps({"path": path, "title": info.get("title") or "Video"})


def _playlist_url_identity(value):
    """Return a stable URL identity without persisting short-lived credentials."""
    raw = str(value or "").strip()
    try:
        parsed = urlsplit(raw)
        sensitive = {
            "token", "access_token", "auth", "authorization", "signature",
            "sig", "expires", "expiry", "policy", "key", "session",
            "sessionid", "download_token", "jwt", "hdnea",
        }
        query = []
        for key, item in parse_qsl(parsed.query, keep_blank_values=True):
            lowered = key.lower()
            if lowered in sensitive or lowered.startswith(("x-amz-", "x-goog-", "x-ms-")):
                continue
            query.append((key, item))
        return urlunsplit((
            parsed.scheme.lower(),
            (parsed.netloc or "").lower(),
            parsed.path,
            urlencode(query, doseq=True),
            "",
        ))
    except Exception:
        return raw


def _playlist_fingerprint(value):
    identity = _playlist_url_identity(value)
    return hashlib.sha256(identity.encode("utf-8", errors="replace")).hexdigest()


def _playlist_entry_fingerprint(entry):
    identity = _playlist_url_identity(entry.get("url"))
    stable_id = str(entry.get("id") or "")
    extractor = str(entry.get("extractor") or "")
    material = extractor + "|" + stable_id + "|" + identity
    return hashlib.sha256(material.encode("utf-8", errors="replace")).hexdigest()


def _playlist_control_command(control_path):
    if not control_path or not os.path.isfile(control_path):
        return ""
    try:
        with open(control_path, "r", encoding="utf-8") as stream:
            command = stream.read().strip().lower()
        return command if command in ("pause", "cancel") else ""
    except OSError:
        return ""


def _write_playlist_manifest(output_dir, manifest):
    manifest_path = os.path.join(output_dir, "playlist_manifest.json")
    temporary_path = manifest_path + ".tmp"
    with open(temporary_path, "w", encoding="utf-8") as stream:
        json.dump(manifest, stream, ensure_ascii=False, sort_keys=True)
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(temporary_path, manifest_path)


def _playlist_path_is_valid(item_dir, path):
    if not isinstance(path, str) or not path.strip():
        return False
    try:
        root = os.path.realpath(item_dir)
        target = os.path.realpath(path)
        return (
            os.path.commonpath((root, target)) == root
            and os.path.isfile(target)
            and os.path.getsize(target) > 0
        )
    except (OSError, ValueError):
        return False


def _playlist_completed_record_is_valid(output_dir, index, record):
    if not isinstance(record, dict):
        return False
    item_dir = os.path.join(output_dir, "item_%05d" % index)
    if record.get("needs_merge"):
        return (
            _playlist_path_is_valid(item_dir, record.get("video_path"))
            and _playlist_path_is_valid(item_dir, record.get("audio_path"))
        )
    return _playlist_path_is_valid(item_dir, record.get("path"))


def _playlist_progress(progress_path, percent, status, index, total):
    if not progress_path:
        return
    payload = {
        "percent": max(0, min(int(percent), 100)),
        "downloaded_bytes": 0,
        "total_bytes": 0,
        "speed": "",
        "status": str(status or "Preparing playlist"),
        "playlist_index": max(0, int(index)),
        "playlist_count": max(0, int(total)),
    }
    try:
        temporary_path = progress_path + ".tmp"
        with open(temporary_path, "w", encoding="utf-8") as stream:
            json.dump(payload, stream)
        os.replace(temporary_path, progress_path)
    except OSError:
        pass


def _playlist_result_item(index, analysis_record, completed_record, fingerprint=""):
    completed_record = completed_record if isinstance(completed_record, dict) else {}
    analysis_record = analysis_record if isinstance(analysis_record, dict) else {}
    return {
        "index": index,
        "fingerprint": str(fingerprint or ""),
        "title": str(completed_record.get("title") or analysis_record.get("title") or ("Video %d" % index)),
        "format_id": str(completed_record.get("format_id") or analysis_record.get("selected_format_id") or ""),
        "height": int(completed_record.get("height") or analysis_record.get("selected_height") or 0),
        "path": str(completed_record.get("path") or ""),
        "needs_merge": bool(completed_record.get("needs_merge")),
        "video_path": str(completed_record.get("video_path") or ""),
        "audio_path": str(completed_record.get("audio_path") or ""),
        "output_ext": str(completed_record.get("output_ext") or "mp4"),
    }


def download_playlist(url, quality, output_dir, progress_path=None, control_path=None,
                      qjs_path=None, headers_json=None):
    """Download a complete playlist into resumable, ordered source files.

    Android normalizes the downloaded items to a common MP4 profile and
    concatenates them. The manifest stores only one-way URL fingerprints,
    selected format metadata and app-owned local paths; request URLs and
    browser headers are never persisted.
    """
    parsed_playlist = urlsplit(str(url or "").strip())
    if parsed_playlist.scheme not in ("http", "https") or not parsed_playlist.hostname:
        raise RuntimeError("Enter a valid public http or https playlist URL.")
    os.makedirs(output_dir, exist_ok=True)
    quality_label = str(quality or "Best available").strip() or "Best available"
    requested_match = re.search(r"(\d{3,4})\s*p?", quality_label, re.IGNORECASE)
    requested_height = int(requested_match.group(1)) if requested_match else 0
    if requested_height and not 144 <= requested_height <= 4320:
        raise RuntimeError("Choose a supported playlist quality between 144p and 4320p.")

    entries = []
    expected_count = 0
    playlist_title = "Complete playlist"
    playlist_id = ""
    start = 1
    while True:
        command = _playlist_control_command(control_path)
        if command == "pause":
            return json.dumps({"ok": True, "paused": True, "items": []})
        if command == "cancel":
            return json.dumps({"ok": True, "cancelled": True, "items": []})

        page_raw = analyze_playlist(url, qjs_path, headers_json, 50, start)
        try:
            page = json.loads(page_raw)
        except (TypeError, ValueError) as error:
            raise RuntimeError("Playlist analysis returned an invalid response.") from error
        if not page.get("ok") or not page.get("is_playlist"):
            raise RuntimeError(page.get("error") or "The link is not a supported playlist.")

        playlist_title = str(page.get("title") or playlist_title)
        playlist_id = str(page.get("playlist_id") or playlist_id)
        try:
            page_count = int(page.get("playlist_count") or 0)
        except (TypeError, ValueError):
            page_count = 0
        expected_count = max(expected_count, page_count)
        if expected_count > 1000:
            raise RuntimeError("Single-file playlist downloads are limited to 1,000 videos.")

        page_entries = page.get("entries") or []
        if not isinstance(page_entries, list):
            raise RuntimeError("Playlist analysis returned an invalid entry list.")
        if not page_entries:
            if page.get("has_more"):
                raise RuntimeError("Playlist pagination stopped before all entries could be resolved.")
            break

        for entry in page_entries:
            if not isinstance(entry, dict):
                raise RuntimeError("A playlist entry could not be resolved; Mobster stopped rather than creating an incomplete video.")
            entry_url = str(entry.get("url") or "").strip()
            parsed_entry = urlsplit(entry_url)
            if parsed_entry.scheme not in ("http", "https") or not parsed_entry.hostname:
                raise RuntimeError("A playlist entry has no valid public media URL; Mobster stopped rather than creating an incomplete video.")
            entries.append({
                "url": entry_url,
                "title": str(entry.get("title") or ("Video %d" % (len(entries) + 1))),
                "id": str(entry.get("id") or ""),
                "extractor": str(entry.get("extractor") or ""),
            })
            if len(entries) > 1000:
                raise RuntimeError("Single-file playlist downloads are limited to 1,000 videos.")

        if not page.get("has_more"):
            break
        try:
            next_start = int(page.get("next_start") or (start + len(page_entries)))
        except (TypeError, ValueError):
            next_start = start
        if next_start <= start:
            raise RuntimeError("Playlist pagination stopped making progress.")
        start = next_start

    if not entries:
        raise RuntimeError("No downloadable videos were found in this playlist.")
    if expected_count > 0 and len(entries) < expected_count:
        raise RuntimeError(
            "Only %d of %d playlist entries could be resolved; Mobster stopped rather than creating an incomplete video."
            % (len(entries), expected_count)
        )
    if expected_count > 0 and len(entries) != expected_count:
        raise RuntimeError("The resolved playlist count changed; Mobster stopped rather than creating an incomplete video.")

    playlist_identity = _playlist_url_identity(url)
    if playlist_id:
        host = (urlsplit(url).hostname or "").lower()
        playlist_identity = host + "|" + playlist_id
    playlist_key = hashlib.sha256(playlist_identity.encode("utf-8", errors="replace")).hexdigest()
    entry_fingerprints = [_playlist_entry_fingerprint(entry) for entry in entries]

    manifest_path = os.path.join(output_dir, "playlist_manifest.json")
    manifest = None
    try:
        with open(manifest_path, "r", encoding="utf-8") as stream:
            previous = json.load(stream)
        if (
            isinstance(previous, dict)
            and previous.get("version") == 1
            and previous.get("playlist_fingerprint") == playlist_key
            and previous.get("quality") == quality_label
            and previous.get("entry_fingerprints") == entry_fingerprints
        ):
            manifest = previous
    except (OSError, ValueError, TypeError):
        manifest = None

    if manifest is None:
        manifest = {
            "version": 1,
            "playlist_fingerprint": playlist_key,
            "quality": quality_label,
            "entry_fingerprints": entry_fingerprints,
            "target_height": None,
            "analysis": {},
            "completed": {},
        }
    if not isinstance(manifest.get("analysis"), dict):
        manifest["analysis"] = {}
    if not isinstance(manifest.get("completed"), dict):
        manifest["completed"] = {}

    def completed_items():
        results = []
        for item_index, fingerprint in enumerate(entry_fingerprints, 1):
            completion_key = "%d:%s" % (item_index, fingerprint)
            record = manifest["completed"].get(completion_key)
            if _playlist_completed_record_is_valid(output_dir, item_index, record):
                results.append(_playlist_result_item(
                    item_index, manifest["analysis"].get(fingerprint), record, fingerprint
                ))
        return results

    _write_playlist_manifest(output_dir, manifest)

    # Analyze the full list before downloading so every item can share one
    # achievable output height. Completed analysis is reused after a pause.
    for item_index, (entry, fingerprint) in enumerate(zip(entries, entry_fingerprints), 1):
        if fingerprint in manifest["analysis"]:
            continue
        command = _playlist_control_command(control_path)
        if command == "pause":
            _write_playlist_manifest(output_dir, manifest)
            return json.dumps({
                "ok": True, "paused": True, "title": playlist_title,
                "count": len(entries), "items": completed_items(),
            })
        if command == "cancel":
            _write_playlist_manifest(output_dir, manifest)
            return json.dumps({
                "ok": True, "cancelled": True, "title": playlist_title,
                "count": len(entries), "items": completed_items(),
            })

        analysis_raw = analyze(
            entry["url"], qjs_path, None, "playlist_single_file", headers_json
        )
        try:
            analysis = json.loads(analysis_raw)
        except (TypeError, ValueError) as error:
            raise RuntimeError("Video %d of %d returned invalid analysis." % (item_index, len(entries))) from error
        if not analysis.get("ok", False):
            raise RuntimeError(
                "Video %d of %d could not be analyzed: %s"
                % (item_index, len(entries), analysis.get("error") or "unknown extraction error")
            )

        raw_formats = dedupe_download_formats(analysis.get("formats") or [])
        direct_media = (
            bool(analysis.get("direct_media"))
            and str(analysis.get("mime_type") or "").lower().startswith("video/")
        )
        safe_formats = []
        for raw_format in raw_formats:
            if not isinstance(raw_format, dict) or not raw_format.get("format_id"):
                continue
            try:
                height = max(0, int(raw_format.get("height") or 0))
            except (TypeError, ValueError):
                height = 0
            resolution = str(raw_format.get("resolution") or "")
            if height <= 0 and (
                not direct_media or resolution.lower().startswith("audio only")
            ):
                continue
            try:
                bitrate = max(0.0, float(raw_format.get("tbr") or 0))
            except (TypeError, ValueError):
                bitrate = 0.0
            try:
                size = max(0, int(raw_format.get("filesize") or 0))
            except (TypeError, ValueError):
                size = 0
            safe_formats.append({
                "format_id": str(raw_format.get("format_id")),
                "height": height,
                "tbr": bitrate,
                "filesize": size,
                "ext": str(raw_format.get("ext") or ""),
                "separate": bool(raw_format.get("separate")),
                "resolution": resolution,
            })
        if not safe_formats:
            raise RuntimeError("Video %d of %d has no downloadable video format." % (item_index, len(entries)))

        manifest["analysis"][fingerprint] = {
            "title": str(analysis.get("title") or entry.get("title") or ("Video %d" % item_index)),
            "formats": safe_formats,
            "default_format_id": str(analysis.get("default_format_id") or ""),
            "direct_media": direct_media,
            "max_height": max((item["height"] for item in safe_formats), default=0),
        }
        _write_playlist_manifest(output_dir, manifest)

    available_heights = [
        int(manifest["analysis"][fingerprint].get("max_height") or 0)
        for fingerprint in entry_fingerprints
        if int(manifest["analysis"][fingerprint].get("max_height") or 0) > 0
    ]
    if requested_height:
        target_height = min([requested_height] + available_heights) if available_heights else requested_height
    else:
        target_height = min(available_heights) if available_heights else 0

    for fingerprint in entry_fingerprints:
        record = manifest["analysis"][fingerprint]
        formats = record.get("formats") or []
        video_formats = [item for item in formats if int(item.get("height") or 0) > 0]
        if video_formats:
            eligible = [
                item for item in video_formats
                if target_height <= 0 or int(item.get("height") or 0) <= target_height
            ]
            candidates = eligible or video_formats
            selected = max(candidates, key=lambda item: (
                int(item.get("height") or 0),
                float(item.get("tbr") or 0),
                int(item.get("filesize") or 0),
                not bool(item.get("separate")),
                str(item.get("ext") or "").lower() == "mp4",
            ))
        else:
            default_id = record.get("default_format_id")
            selected = next(
                (item for item in formats if str(item.get("format_id")) == str(default_id)),
                formats[0] if formats else None,
            )
        if selected is None:
            raise RuntimeError("A playlist video has no compatible downloadable format.")
        record["selected_format_id"] = str(selected.get("format_id") or "")
        record["selected_height"] = int(selected.get("height") or 0)
    manifest["target_height"] = target_height
    _write_playlist_manifest(output_dir, manifest)

    results = []
    total = len(entries)
    for item_index, (entry, fingerprint) in enumerate(zip(entries, entry_fingerprints), 1):
        analysis_record = manifest["analysis"][fingerprint]
        completion_key = "%d:%s" % (item_index, fingerprint)
        cached = manifest["completed"].get(completion_key)
        if _playlist_completed_record_is_valid(output_dir, item_index, cached):
            result_item = _playlist_result_item(item_index, analysis_record, cached, fingerprint)
            results.append(result_item)
            _playlist_progress(
                progress_path, int(item_index * 100 / total),
                "Downloaded video %d of %d" % (item_index, total), item_index, total
            )
            continue
        if cached is not None:
            manifest["completed"].pop(completion_key, None)
            _write_playlist_manifest(output_dir, manifest)

        command = _playlist_control_command(control_path)
        if command == "pause":
            return json.dumps({
                "ok": True, "paused": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })
        if command == "cancel":
            return json.dumps({
                "ok": True, "cancelled": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })

        item_dir = os.path.join(output_dir, "item_%05d" % item_index)
        os.makedirs(item_dir, exist_ok=True)
        try:
            download_raw = download(
                entry["url"],
                analysis_record["selected_format_id"],
                item_dir,
                progress_path,
                control_path,
                qjs_path,
                headers_json,
            )
            download_result = json.loads(download_raw)
        except Exception:
            command = _playlist_control_command(control_path)
            if command == "pause":
                return json.dumps({
                    "ok": True, "paused": True, "title": playlist_title,
                    "count": total, "target_height": target_height, "items": results,
                })
            if command == "cancel":
                return json.dumps({
                    "ok": True, "cancelled": True, "title": playlist_title,
                    "count": total, "target_height": target_height, "items": results,
                })
            raise

        if download_result.get("paused"):
            return json.dumps({
                "ok": True, "paused": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })
        if download_result.get("cancelled"):
            return json.dumps({
                "ok": True, "cancelled": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })
        if download_result.get("ok") is False:
            raise RuntimeError(download_result.get("error") or "A playlist video download failed.")

        completed_record = {
            "index": item_index,
            "fingerprint": fingerprint,
            "title": str(analysis_record.get("title") or entry.get("title") or ("Video %d" % item_index)),
            "format_id": analysis_record["selected_format_id"],
            "height": int(analysis_record.get("selected_height") or 0),
            "needs_merge": bool(download_result.get("needs_merge")),
            "output_ext": str(download_result.get("output_ext") or "mp4"),
        }
        if completed_record["needs_merge"]:
            video_path = download_result.get("video_path")
            audio_path = download_result.get("audio_path")
            if not _playlist_path_is_valid(item_dir, video_path) or not _playlist_path_is_valid(item_dir, audio_path):
                raise RuntimeError("A playlist video is missing one of its downloaded streams.")
            completed_record["video_path"] = video_path
            completed_record["audio_path"] = audio_path
        else:
            media_path = download_result.get("path")
            if not _playlist_path_is_valid(item_dir, media_path):
                raise RuntimeError("A playlist video did not produce a valid media file.")
            completed_record["path"] = media_path

        manifest["completed"][completion_key] = completed_record
        _write_playlist_manifest(output_dir, manifest)
        result_item = _playlist_result_item(item_index, analysis_record, completed_record, fingerprint)
        results.append(result_item)
        _playlist_progress(
            progress_path, int(item_index * 100 / total),
            "Downloaded video %d of %d" % (item_index, total), item_index, total
        )

        command = _playlist_control_command(control_path)
        if command == "pause":
            return json.dumps({
                "ok": True, "paused": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })
        if command == "cancel":
            return json.dumps({
                "ok": True, "cancelled": True, "title": playlist_title,
                "count": total, "target_height": target_height, "items": results,
            })

    manifest["status"] = "downloaded"
    _write_playlist_manifest(output_dir, manifest)
    return json.dumps({
        "ok": True,
        "title": playlist_title,
        "count": total,
        "target_height": target_height,
        "items": results,
    })
