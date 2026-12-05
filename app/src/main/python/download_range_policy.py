"""Small, dependency-free HTTP range retry policy shared by Mobster downloads."""

RETRYABLE_RANGE_HTTP_STATUSES = frozenset({408, 425, 429})


def is_retryable_range_status(status_code):
    """Return True for temporary HTTP failures where verified partial bytes remain useful."""
    try:
        status = int(status_code)
    except (TypeError, ValueError):
        return False
    return status in RETRYABLE_RANGE_HTTP_STATUSES or 500 <= status <= 599



def select_range_validator(etag, last_modified):
    """Choose a validator that HTTP If-Range can legally use."""
    strong_etag = str(etag or "").strip()
    if strong_etag and not strong_etag.lower().startswith("w/"):
        return "ETag", strong_etag
    modified = str(last_modified or "").strip()
    if modified:
        return "Last-Modified", modified
    return None, None


def parse_content_range(value):
    """Parse an inclusive HTTP byte Content-Range, rejecting invalid bounds."""
    import re

    match = re.fullmatch(r"bytes\s+(\d+)-(\d+)/(\d+)", str(value or "").strip(), re.I)
    if not match:
        return None
    start, end, total = map(int, match.groups())
    if start > end or total <= 0 or end >= total:
        return None
    return start, end, total
