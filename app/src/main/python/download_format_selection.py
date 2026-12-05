"""Canonical download-option selection shared by the Python extractor bridge.

Extractor formats often contain multiple codecs, containers and stream layouts
for the same displayed resolution. Keep one best downloadable rendition per
resolution while preserving the selected format ID used by the download worker.
"""

import re


_IMAGE_EXTENSIONS = {"webp", "jpg", "jpeg", "png", "avif", "gif", "bmp", "tif", "tiff"}


def _number(value):
    try:
        return float(value or 0)
    except (TypeError, ValueError):
        return 0.0


def _container_rank(ext):
    return {
        "mp4": 5,
        "m4v": 4,
        "mov": 3,
        "webm": 3,
        "mkv": 2,
    }.get(str(ext or "").lower(), 1)


def _rank(item):
    """Higher is better; bitrate is more meaningful than a larger file alone."""
    return (
        _number(item.get("tbr") or item.get("bitrate")),
        _number(item.get("filesize")),
        1 if not item.get("separate") else 0,
        _container_rank(item.get("ext")),
    )


def dedupe_download_formats(formats):
    """Return one best option per video height and one best audio-only option.

    Unknown-height formats are grouped only when their normalized display label
    and container match, avoiding accidental removal of distinct source files.
    """
    selected = {}
    for raw in formats or []:
        if not isinstance(raw, dict) or not raw.get("format_id"):
            continue
        item = dict(raw)
        try:
            height = int(item.get("height") or 0)
        except (TypeError, ValueError):
            height = 0
        if height <= 0 and str(item.get("ext") or "").lower() not in _IMAGE_EXTENSIONS:
            resolution_text = str(item.get("resolution") or "")
            match = re.search(r"(?<!\d)(\d{3,4})p(?!\d)", resolution_text, re.IGNORECASE)
            if match is None:
                match = re.search(r"\d{2,5}\s*[x×]\s*(\d{2,5})", resolution_text, re.IGNORECASE)
            if match is not None:
                height = int(match.group(1))
            elif resolution_text.strip().isdigit():
                candidate = int(resolution_text.strip())
                if 144 <= candidate <= 4320:
                    height = candidate

        if height > 0:
            key = ("video", height)
            item["height"] = height
            item["resolution"] = str(height) + "p"
        elif str(item.get("resolution") or "").lower().startswith("audio only"):
            key = ("audio",)
            item["resolution"] = "Audio only"
        else:
            label = " ".join(str(item.get("resolution") or "Original quality").casefold().split())
            ext = str(item.get("ext") or "media").lower()
            key = ("other", label, ext)

        previous = selected.get(key)
        if previous is None or _rank(item) > _rank(previous):
            selected[key] = item

    return list(selected.values())
