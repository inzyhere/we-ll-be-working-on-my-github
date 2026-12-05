"""Server-side boundary for Mobster-compatible Mobster feed ranking.

This module is deliberately framework-neutral. The API layer must hydrate all
candidate/event metadata from trusted database records before calling it.
"""
import base64
from datetime import datetime, timezone

from . import engine


_EVENT_NAMES = {
    "share": "share_intent",
    "impression": "impression",
    "watch_start": "watch_start",
    "watch_duration": "watch_duration",
    "watch_complete": "watch_complete",
    "replay": "replay",
    "like": "like",
    "unlike": "unlike",
    "dislike": "dislike",
    "undislike": "undislike",
    "save": "save",
    "unsave": "unsave",
    "swipe_away": "swipe_away",
    "not_interested": "not_interested",
    "undo_not_interested": "undo_not_interested",
    "satisfied": "satisfied",
    "image_open": "image_open",
    "image_view_duration": "image_view_duration",
    "image_zoom": "image_zoom",
    "image_close": "image_close",
    "text_open": "text_open",
    "text_view_duration": "text_view_duration",
    "text_expand": "text_expand",
}


def stable_identity_key(content_id):
    """Return the same opaque, non-network identity used by the Android adapter."""
    value = str(content_id or "").strip()
    if not value:
        raise ValueError("content_id is required")
    encoded = base64.urlsafe_b64encode(value.encode("utf-8")).decode("ascii").rstrip("=")
    return "fluxhub-content:" + encoded


def _epoch_millis(value):
    if isinstance(value, (int, float)):
        return int(value)
    raw = str(value or "").strip()
    if not raw:
        return 0
    try:
        parsed = datetime.fromisoformat(raw.replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return int(parsed.timestamp() * 1000)
    except (TypeError, ValueError, OverflowError):
        return 0


def adapt_candidate(record):
    """Map trusted catalogue metadata; never accept a delivery URL as identity."""
    if not isinstance(record, dict):
        raise ValueError("candidate must be an object")
    content_id = str(record.get("contentId") or record.get("content_id") or "").strip()
    creator_id = str(record.get("creatorId") or record.get("creator_id") or "").strip()
    title = str(record.get("title") or "").strip()
    if not content_id or not creator_id or not title:
        raise ValueError("candidate requires content ID, creator ID and title")
    media_type = str(record.get("mediaType") or record.get("media_type") or "video").lower()
    if media_type not in {"text", "image", "video", "audio", "file"}:
        raise ValueError("unsupported media type")
    topics = record.get("topicNames") or record.get("topic_names") or []
    if not isinstance(topics, list):
        topics = []
    item = {
        "url": stable_identity_key(content_id),
        "content_id": content_id,
        "title": title,
        "uploader": str(record.get("creatorName") or record.get("creator_name") or ""),
        "creator_id": creator_id,
        "platform": "Mobster",
        "category": " ".join(str(topic).strip() for topic in topics if str(topic).strip()),
        "topic": " ".join(str(topic).strip() for topic in topics if str(topic).strip()),
        "duration": max(0, int(record.get("durationMs") or record.get("duration_ms") or 0) // 1000),
        "thumbnail": "present" if record.get("hasThumbnail") or record.get("has_thumbnail") else "",
        "view_count": max(0, int(record.get("viewCount") or record.get("view_count") or 0)),
        "content_quality_score": record.get("contentQualityScore", record.get("content_quality_score", 0.0)),
        "playability_score": record.get("playabilityScore", record.get("playability_score", 0.0)),
        "media_type": media_type,
    }
    published = _epoch_millis(record.get("publishedAt") or record.get("published_at"))
    if published > 0:
        item["upload_date"] = datetime.fromtimestamp(
            published / 1000.0, timezone.utc
        ).strftime("%Y%m%d")
    language = str(record.get("language") or "").strip()
    if language:
        item["language"] = language
    return item


def adapt_profile(profile, interaction_catalogue=None):
    """Translate verified events using server-hydrated content metadata.

    Client event payloads provide IDs and interaction measurements only. Titles,
    creator identity, media type and topics come from the canonical catalogue.
    """
    interaction_catalogue = interaction_catalogue or {}
    source = profile if isinstance(profile, dict) else {}
    result = {
        key: source.get(key, default)
        for key, default in (
            ("personalization_strength", 0.65),
            ("followed_creators", []),
            ("followed_creator_ids", []),
            ("followed_creator_keys", []),
            ("watched_titles", []),
            ("searched_queries", []),
            ("liked_titles", []),
            ("disliked_titles", []),
            ("skipped_titles", []),
            ("saved_titles", []),
            ("creator_affinity", {}),
            ("topic_affinity", {}),
            ("preferred_languages", []),
            ("active_query", ""),
            ("reference_ranker", {}),
            ("adaptive_ranker", {}),
        )
    }
    events = []
    seen = []
    blocked_state = {}
    raw_events = source.get("feedback_events") or source.get("events") or []
    seen_event_ids = set()
    for event in raw_events[-500:]:
        if not isinstance(event, dict):
            continue
        event_id = str(event.get("eventId") or event.get("event_id") or "").strip()
        content_id = str(event.get("contentId") or event.get("content_id") or "").strip()
        if not event_id or event_id in seen_event_ids:
            continue
        trusted = interaction_catalogue.get(content_id)
        if not isinstance(trusted, dict):
            continue
        seen_event_ids.add(event_id)
        event_type = str(event.get("eventType") or event.get("event_type") or event.get("type") or "").lower()
        mapped_type = _EVENT_NAMES.get(event_type)
        if not content_id or not mapped_type:
            continue
        identity = stable_identity_key(content_id)
        at = _epoch_millis(event.get("occurredAt") or event.get("occurred_at") or event.get("at"))
        if at <= 0:
            continue
        media_type = str(trusted.get("mediaType") or trusted.get("media_type") or "video").lower()
        duration_ms = max(0, int(trusted.get("durationMs") or trusted.get("duration_ms") or 0))
        active_ms = min(86_400_000, max(0, int(event.get("activeDurationMs") or event.get("active_duration_ms") or 0)))
        watched_ms = min(86_400_000, max(0, int(event.get("watchedDurationMs") or event.get("watched_duration_ms") or 0)))
        topics = trusted.get("topicNames") or trusted.get("topic_names") or []
        trusted_topic = " ".join(str(topic).strip() for topic in topics if str(topic).strip()) if isinstance(topics, list) else ""
        value = watched_ms // 1000 if mapped_type == "watch_duration" else (
            active_ms // 1000 if mapped_type in {"image_view_duration", "text_view_duration"} else 0
        )
        row = {
            "url": identity,
            "content_id": content_id,
            "type": mapped_type,
            "title": str(trusted.get("title") or ""),
            "creator": str(trusted.get("creatorName") or trusted.get("creator_name") or ""),
            "creator_id": str(trusted.get("creatorId") or trusted.get("creator_id") or ""),
            "platform": "Mobster",
            "topic": trusted_topic,
            "query": "",
            "media_type": media_type,
            "value": value,
            "duration": duration_ms // 1000,
            "at": at,
            "surface": str(event.get("surface") or "home"),
            "position": min(10000, max(0, int(event.get("position", 0)))),
        }
        events.append(row)
        if mapped_type == "impression":
            seen.append(identity)
        elif mapped_type in {"not_interested", "undo_not_interested"}:
            blocked_state[identity] = mapped_type == "not_interested"
    result["feedback_events"] = events[-500:]
    result["seen_urls"] = list(dict.fromkeys(seen))[-1000:]
    result["blocked_urls"] = [key for key, blocked in blocked_state.items() if blocked]
    return result


def rank_feed_candidates(candidates, profile=None, surface="home", *, eligibility_filtered=False, interaction_catalogue=None):
    """Rank a pre-filtered catalogue page; eligibility must be asserted by the caller.

    The database query/API layer must exclude unpublished, private, blocked,
    rights-restricted, quarantined, stale-scan and otherwise ineligible records
    before calling this function. Ranking is never an eligibility decision.
    """
    if eligibility_filtered is not True:
        raise ValueError("candidate eligibility must be enforced before ranking")
    if surface not in {"home", "shorts", "topic", "search", "creator"}:
        raise ValueError("unsupported feed surface")
    prepared = []
    originals = {}
    for record in candidates or []:
        item = adapt_candidate(record)
        identity = item["url"]
        if identity in originals:
            continue
        prepared.append(item)
        originals[identity] = record
    ranked = engine.rank_candidates(prepared, adapt_profile(profile, interaction_catalogue), surface=surface)
    return [originals[item["url"]] for item in ranked if item.get("url") in originals]
