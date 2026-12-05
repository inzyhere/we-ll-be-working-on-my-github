"""Pure yt-dlp extractor registry matching helpers; no network dependencies."""


def locate_extractor(url, extractor_classes):
    """Match a URL against dedicated extractor classes, excluding GenericIE."""
    matched = []
    classes = tuple(extractor_classes or ())
    for extractor in classes:
        try:
            key = str(extractor.ie_key())
            if key.lower() == "generic" or not extractor.suitable(url):
                continue
            matched.append({
                "key": key,
                "name": str(getattr(extractor, "IE_NAME", "") or key),
                "description": str(getattr(extractor, "IE_DESC", "") or "")[:160],
            })
        except Exception:
            continue
    primary = matched[0] if matched else None
    return {
        "supported_extractor_count": sum(
            1 for extractor in classes
            if str(getattr(extractor, "IE_NAME", "") or "").lower() != "generic"
        ),
        "matched_extractor_count": len(matched),
        "matched_extractors": matched[:8],
        "primary_extractor": primary,
        "generic_fallback_available": True,
        "matched": bool(matched),
    }
