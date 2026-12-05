"""Personalized, feedback-trained ranking for Mobster's cross-platform feeds.

The runtime ranker combines transparent priors with a lightweight pairwise model
trained from local engagement.  A separate reference-distillation API can learn
surface-specific weights from ordered VidMate feed observations.  The latter is
black-box imitation: it does not claim to recover VidMate's private server code.
"""
import math
import re
import time
from collections import Counter, defaultdict
from datetime import datetime, timezone


FEATURE_VERSION = 2
STOP = {
    "the", "and", "for", "with", "from", "this", "that", "you", "your",
    "are", "was", "how", "what", "why", "video", "videos", "official",
    "short", "shorts", "reel", "reels", "new", "best", "top", "full",
}
BASE_WEIGHTS = {
    "query_overlap": 1.15,
    "history_overlap": 0.72,
    "negative_history_overlap": -0.95,
    "creator_affinity": 0.65,
    "topic_affinity": 0.55,
    "freshness": 0.20,
    "popularity": 0.12,
    "novelty": 0.18,
    "has_thumbnail": 0.08,
    "duration:short": 0.05,
}


def _tokens(value):
    return [token for token in re.findall(r"[a-z0-9]{3,}", str(value or "").lower())
            if token not in STOP]


def _safe_int(value, default=0):
    try:
        return int(float(value))
    except (TypeError, ValueError, OverflowError):
        return default


def _safe_float(value, default=0.0):
    try:
        result = float(value)
        return result if math.isfinite(result) else default
    except (TypeError, ValueError, OverflowError):
        return default


def _normalise_name(value):
    return "_".join(_tokens(value))[:80]


def _sigmoid(value):
    if value >= 30:
        return 1.0
    if value <= -30:
        return 0.0
    return 1.0 / (1.0 + math.exp(-value))


def _dot(left, right):
    if len(left) > len(right):
        left, right = right, left
    return sum(value * right.get(key, 0.0) for key, value in left.items())


def _feature_vector(item, profile=None, surface="home", query="", now=None):
    """Sparse, bounded feature representation shared by online and reference training."""
    profile = profile or {}
    now = now or datetime.now(timezone.utc)
    title_tokens = set(_tokens(item.get("title", "")))
    creator_tokens = set(_tokens(item.get("uploader", "")))
    query_tokens = set(_tokens(query))
    positive_interest_tokens = profile.get("_positive_interest_tokens")
    if not isinstance(positive_interest_tokens, set):
        positive_interest_tokens = set()
        for key in ("watched_titles", "searched_queries", "liked_titles",
                    "saved_titles", "youtube_liked_titles"):
            for value in profile.get(key, []) or []:
                positive_interest_tokens.update(_tokens(value))
    negative_interest_tokens = profile.get("_negative_interest_tokens")
    if not isinstance(negative_interest_tokens, set):
        negative_interest_tokens = set()
        for key in ("disliked_titles", "skipped_titles"):
            for value in profile.get(key, []) or []:
                negative_interest_tokens.update(_tokens(value))

    features = {"bias": 1.0, "surface:" + str(surface): 1.0}
    for token in title_tokens:
        features["word:" + token] = 1.0
    for token in creator_tokens:
        features["creator_word:" + token] = 1.0
    creator = _normalise_name(item.get("uploader", ""))
    if creator:
        features["creator:" + creator] = 1.0
    platform = _normalise_name(item.get("platform", "web"))
    if platform:
        features["platform:" + platform] = 1.0

    duration = max(0, _safe_int(item.get("duration")))
    duration_bucket = ("unknown" if duration <= 0 else
                       "short" if duration <= 180 else
                       "medium" if duration <= 1200 else "long")
    features["duration:" + duration_bucket] = 1.0
    media_type = str(item.get("media_type") or "video").strip().lower()
    if media_type not in {"text", "image", "video", "audio", "file"}:
        media_type = "video"
    features["media_type:" + media_type] = 1.0
    features["has_thumbnail"] = 1.0 if item.get("thumbnail") else 0.0
    features["query_overlap"] = (
        len(title_tokens & query_tokens) / float(max(1, len(query_tokens)))
    )
    features["history_overlap"] = (
        len(title_tokens & positive_interest_tokens) / float(max(1, len(title_tokens)))
    )
    features["negative_history_overlap"] = (
        len(title_tokens & negative_interest_tokens) / float(max(1, len(title_tokens)))
    )

    creator_affinity = profile.get("creator_affinity", {}) or {}
    topic_affinity = profile.get("topic_affinity", {}) or {}
    creator_key = str(item.get("uploader") or "")
    topic_key = str(item.get("category") or item.get("topic") or "")
    features["creator_affinity"] = max(-1.0, min(1.0,
        _safe_float(creator_affinity.get(creator_key, 0)) / 8.0))
    features["topic_affinity"] = max(-1.0, min(1.0,
        _safe_float(topic_affinity.get(topic_key, 0)) / 8.0))

    freshness = 0.0
    date_value = str(item.get("upload_date") or "")
    if date_value:
        try:
            uploaded = datetime.strptime(date_value, "%Y%m%d").replace(tzinfo=timezone.utc)
            age_days = max(0.0, (now - uploaded).total_seconds() / 86400.0)
            freshness = math.exp(-age_days / 30.0)
        except (TypeError, ValueError):
            pass
    features["freshness"] = freshness
    views = max(0, _safe_int(item.get("view_count")))
    features["popularity"] = min(1.0, math.log1p(views) / 32.0)
    seen = set(profile.get("seen_urls", []) or [])
    features["novelty"] = 0.0 if str(item.get("url") or "") in seen else 1.0

    # Social and content-understanding signals are optional and evidence-based.
    # Missing provider or Mobster social metadata contributes exactly zero.
    followed_names = profile.get("_followed_creator_name_set")
    if not isinstance(followed_names, set):
        followed_names = {
            _normalise_name(value) for value in (profile.get("followed_creators") or [])
            if str(value or "").strip()
        }
    followed_ids = profile.get("_followed_creator_id_set")
    if not isinstance(followed_ids, set):
        followed_ids = {
            str(value).strip() for value in (profile.get("followed_creator_ids") or [])
            if str(value or "").strip()
        }
    followed_keys = profile.get("_followed_creator_key_set")
    if not isinstance(followed_keys, set):
        followed_keys = {
            str(value).strip() for value in (profile.get("followed_creator_keys") or [])
            if str(value or "").strip()
        }
    channel_id = str(item.get("channel_id") or item.get("creator_id") or "").strip()
    channel_url = str(item.get("channel_url") or "").strip()
    creator_key = str(item.get("platform") or "Web video") + ":" + (
        channel_id or channel_url or str(item.get("uploader") or "")
    )
    features["followed_creator"] = 1.0 if (
        (creator and creator in followed_names) or
        (channel_id and channel_id in followed_ids) or
        creator_key in followed_keys
    ) else 0.0
    features["friend_share_signal"] = min(1.0, max(0.0,
        math.log1p(_safe_int(item.get("friend_share_count"))) / math.log(11.0)))
    features["friend_like_signal"] = min(1.0, max(0.0,
        math.log1p(_safe_int(item.get("friend_like_count"))) / math.log(11.0)))
    features["content_quality"] = max(0.0, min(1.0,
        _safe_float(item.get("content_quality_score"), 0.0)))
    features["playability"] = max(0.0, min(1.0,
        _safe_float(item.get("playability_score"), 0.0)))
    preferred_languages = {
        str(value).strip().lower().split("-", 1)[0]
        for value in (profile.get("preferred_languages") or []) if str(value or "").strip()
    }
    item_language = str(item.get("language") or item.get("audio_language") or "").strip().lower().split("-", 1)[0]
    features["language_match"] = 1.0 if (
        item_language and preferred_languages and item_language in preferred_languages
    ) else 0.0
    return features


def _recent_exposure_state(profile, surface, now_ms=None, window_hours=6):
    """Summarise recent impressions/rejections for repetition and fatigue control."""
    now_ms = now_ms or int(time.time() * 1000)
    window_ms = max(1, int(window_hours * 60 * 60 * 1000))
    urls, creators, topics, creator_rejections = Counter(), Counter(), Counter(), Counter()
    active_negative_feedback = {}
    for event in (profile.get("feedback_events", []) or [])[-500:]:
        if not isinstance(event, dict) or str(event.get("surface") or "home") != surface:
            continue
        at = _safe_int(event.get("at"))
        if at and at < 10_000_000_000:
            at *= 1000
        if not at or now_ms - at > window_ms or at > now_ms + 60_000:
            continue
        kind = str(event.get("type") or "")
        url = str(event.get("url") or "")
        creator = _normalise_name(event.get("creator") or "")
        if kind == "impression":
            if url:
                urls[url] += 1
            if creator:
                creators[creator] += 1
            # FeedEngagement currently stores the active search query in
            # its topic slot. Use the actual video title here so generic
            # queries such as "popular videos" do not fatigue every candidate.
            for token in _tokens(event.get("title")):
                topics[token] += 1
        elif kind == "swipe_away":
            if creator:
                creator_rejections[creator] += 1
        elif kind in ("dislike", "not_interested") and url:
            active_negative_feedback[(url, kind)] = creator
        elif kind == "undislike" and url:
            active_negative_feedback.pop((url, "dislike"), None)
        elif kind == "undo_not_interested" and url:
            active_negative_feedback.pop((url, "not_interested"), None)
    for creator in active_negative_feedback.values():
        if creator:
            creator_rejections[creator] += 1
    return {
        "urls": urls,
        "creators": creators,
        "topics": topics,
        "creator_rejections": creator_rejections,
    }


def _event_examples(profile, surface, now_ms=None):
    """Collapse noisy playback ticks into one weakly-labelled example per video."""
    now_ms = now_ms or int(time.time() * 1000)
    if isinstance(now_ms, datetime):
        now_ms = int(now_ms.timestamp() * 1000)
    else:
        now_ms = _safe_int(now_ms, int(time.time() * 1000))
    events = profile.get("feedback_events", []) or []
    grouped = {}
    for event in events[-600:]:
        if not isinstance(event, dict):
            continue
        event_surface = str(event.get("surface") or "home")
        if event_surface != surface:
            continue
        url = str(event.get("url") or "")
        if not url:
            continue
        row = grouped.setdefault(url, {
            "item": {
                "url": url,
                "title": str(event.get("title") or ""),
                "uploader": str(event.get("creator") or ""),
                "platform": str(event.get("platform") or "Web video"),
                "duration": max(0, _safe_int(event.get("duration"))),
                "media_type": str(event.get("media_type") or "video").strip().lower(),
                "topic": str(event.get("query") or event.get("topic") or ""),
                "context_query": str(event.get("query") or event.get("topic") or ""),
            },
            "positive": 0.0, "negative": 0.0, "max_watch": 0,
            "image_active_seconds": 0, "image_opened": False,
            "image_zoomed": False, "image_closed": False,
            "text_opened": False, "text_expanded": False,
            "text_active_seconds": 0,
            "duration": 0, "at": 0, "position": -1,
            "reaction": None, "saved": False, "not_interested": False, "satisfaction": None,
        })
        item = row["item"]
        if event.get("title"):
            item["title"] = str(event["title"])
        if event.get("creator"):
            item["uploader"] = str(event["creator"])
        if event.get("platform"):
            item["platform"] = str(event["platform"])
        if event.get("media_type"):
            item["media_type"] = str(event["media_type"]).strip().lower()
        row["duration"] = max(row["duration"], max(0, _safe_int(event.get("duration"))))
        row["max_watch"] = max(row["max_watch"], max(0, _safe_int(event.get("value")))
                               if event.get("type") == "watch_duration" else 0)
        row["at"] = max(row["at"], _safe_int(event.get("at")))
        if _safe_int(event.get("position"), -1) >= 0:
            row["position"] = _safe_int(event.get("position"), -1)

        kind = str(event.get("type") or "")
        if kind == "like":
            row["reaction"] = "like"
        elif kind == "unlike" and row["reaction"] == "like":
            row["reaction"] = None
        elif kind == "dislike":
            row["reaction"] = "dislike"
        elif kind == "undislike" and row["reaction"] == "dislike":
            row["reaction"] = None
        elif kind == "save":
            row["saved"] = True
        elif kind == "unsave":
            row["saved"] = False
        elif kind == "not_interested":
            row["not_interested"] = True
        elif kind == "undo_not_interested":
            row["not_interested"] = False
        elif kind == "satisfied":
            row["satisfaction"] = "positive"
        elif kind == "not_satisfied":
            row["satisfaction"] = "negative"
        elif kind == "undo_satisfaction":
            row["satisfaction"] = None
        elif kind in ("watch_complete", "replay"):
            row["positive"] += 2.2
            row["max_watch"] = max(row["max_watch"], _safe_int(event.get("value")))
        elif kind == "watch_start":
            row["positive"] += 0.12
        elif kind == "share_intent":
            # Sharing is a high-intent action, but weaker than an explicit like/save.
            row["positive"] += 0.8
        elif kind == "swipe_away":
            # An early swipe is a meaningful negative preference signal. The
            # duration ratio below softens it for clips the user mostly watched.
            row["negative"] += 1.45
        elif kind == "watch_duration":
            # The player emits periodic seconds; the maximum is interpreted after
            # all events have been collapsed, not counted as hundreds of labels.
            pass
        elif kind == "image_open":
            row["image_opened"] = True
        elif kind == "image_view_duration":
            row["image_active_seconds"] = max(
                row["image_active_seconds"], max(0, _safe_int(event.get("value")))
            )
        elif kind == "image_zoom":
            row["image_zoomed"] = True
        elif kind == "image_close":
            row["image_closed"] = True
        elif kind == "text_open":
            row["text_opened"] = True
        elif kind == "text_view_duration":
            row["text_active_seconds"] = max(
                row["text_active_seconds"], max(0, _safe_int(event.get("value")))
            )
        elif kind == "text_expand":
            row["text_expanded"] = True

    examples = []
    # The pairwise trainer uses a chronological holdout. Sort collapsed
    # per-video outcomes by their final event time, not first-seen dict order.
    for row in sorted(grouped.values(), key=lambda value: value["at"]):
        if row["not_interested"]:
            row["negative"] += 4.0
        if row["reaction"] == "like":
            row["positive"] += 3.0
        elif row["reaction"] == "dislike":
            row["negative"] += 3.0
        if row["saved"]:
            row["positive"] += 2.0
        # Explicit satisfaction feedback outranks ambiguous passive signals.
        # It is reversible and never inferred from session length.
        if row["satisfaction"] == "positive":
            row["positive"] += 3.5
        elif row["satisfaction"] == "negative":
            row["negative"] += 3.5
        if row["item"].get("media_type") == "text":
            # Reading/expansion are distinct from media playback duration.
            active_seconds = row["text_active_seconds"]
            if row["text_opened"]:
                row["positive"] += 0.05
            if active_seconds >= 20:
                row["positive"] += 0.75
            elif active_seconds >= 10:
                row["positive"] += 0.50
            elif active_seconds >= 5:
                row["positive"] += 0.25
            if row["text_expanded"]:
                row["positive"] += 0.50
        if row["item"].get("media_type") == "image":
            # Image engagement is evaluated independently of video watch time.
            # A visible, active view is stronger than merely opening the viewer;
            # zoom is a modest high-intent signal, not proof of satisfaction.
            active_seconds = row["image_active_seconds"]
            if row["image_opened"]:
                row["positive"] += 0.12
            if active_seconds >= 20:
                row["positive"] += 1.0
            elif active_seconds >= 10:
                row["positive"] += 0.65
            elif active_seconds >= 5:
                row["positive"] += 0.35
            elif active_seconds >= 2:
                row["positive"] += 0.15
            if row["image_zoomed"]:
                row["positive"] += 0.65
            if row["image_closed"] and active_seconds < 2 and not row["image_zoomed"]:
                row["negative"] += 0.25
        duration = row["duration"]
        watched = row["max_watch"]
        ratio = min(1.0, watched / float(duration)) if duration > 0 else 0.0
        if watched >= 8 and ratio >= 0.80:
            row["positive"] += 2.0
        elif watched >= 8 and ratio >= 0.50:
            row["positive"] += 1.0
        elif watched >= 8 and ratio >= 0.30:
            row["positive"] += 0.35
        if row["negative"] > 0 and ratio >= 0.65 and row["satisfaction"] != "negative":
            # A long-consumed item should not be treated as a negative merely
            # because the user eventually swiped to the next clip.
            row["negative"] *= 0.2
        # Explicit satisfaction is the user's direct judgement and must
        # outrank passive watch-completion, replay, and swipe signals.
        if row["satisfaction"] == "positive":
            label = max(3.5, row["positive"] - row["negative"])
            target = 1
        elif row["satisfaction"] == "negative":
            label = -max(3.5, row["negative"] - row["positive"])
            target = -1
        else:
            label = row["positive"] - row["negative"]
            if label >= 0.65:
                target = 1
            elif label <= -0.65:
                target = -1
            else:
                continue
        at = row["at"]
        if at and at < 10_000_000_000:
            at *= 1000
        age_days = max(0.0, (now_ms - at) / 86_400_000.0) if at else 0.0
        recency = math.exp(-age_days / 45.0)
        position = row["position"]
        exposure = 1.0 / math.sqrt(1.0 + max(0, position) * 0.12)
        weight = min(4.0, abs(label)) * recency * exposure
        if weight < 0.04:
            continue
        examples.append((row["item"], target, weight))
    return examples[-180:]


def _train_pairwise(examples, initial_weights=None, epochs=3, learning_rate=0.035):
    """Small deterministic pairwise logistic ranker (BPR-style SGD)."""
    weights = dict(BASE_WEIGHTS)
    if isinstance(initial_weights, dict):
        for key, value in initial_weights.items():
            if isinstance(key, str):
                weights[key] = max(-4.0, min(4.0, _safe_float(value)))
    positives = [sample for sample in examples if sample[1] > 0]
    negatives = [sample for sample in examples if sample[1] < 0]
    if not positives or not negatives:
        return weights, 0

    pairs = []
    # Most recent, strongest examples are already at the tail of event order.
    positives = positives[-48:]
    negatives = negatives[-48:]
    for positive in positives:
        for negative in negatives:
            pair_weight = min(positive[2], negative[2])
            if pair_weight > 0:
                pairs.append((positive[3], negative[3], pair_weight))
    pairs = pairs[-1800:]
    if not pairs:
        return weights, 0

    for _ in range(max(1, min(6, int(epochs)))):
        for positive_features, negative_features, pair_weight in pairs:
            keys = set(positive_features) | set(negative_features)
            difference = {
                key: positive_features.get(key, 0.0) - negative_features.get(key, 0.0)
                for key in keys
            }
            probability = _sigmoid(_dot(weights, difference))
            gradient = learning_rate * pair_weight * (1.0 - probability)
            for key, value in difference.items():
                weights[key] = max(-5.0, min(5.0,
                    weights.get(key, 0.0) + gradient * value
                    - learning_rate * 0.002 * weights.get(key, 0.0)))
    return weights, len(pairs)


def fit_reference_model(sessions, epochs=5, learning_rate=0.04):
    """Distil ordered black-box reference feeds into a portable Mobster ranker.

    Each session has: surface, query, candidates (metadata dicts), and
    reference_order (ordered candidate URLs as actually displayed by VidMate).
    Pairwise comparisons are created only within each captured session; ranks
    from different sessions are never compared with one another.
    """
    by_surface = defaultdict(list)
    session_count = 0
    now = datetime.now(timezone.utc)
    for session in sessions or []:
        if not isinstance(session, dict):
            continue
        surface = str(session.get("surface") or "home")
        query = str(session.get("query") or "")
        reference_profile = session.get("profile") or {}
        if not isinstance(reference_profile, dict):
            reference_profile = {}
        candidates = session.get("candidates") or []
        reference_order = session.get("reference_order") or []
        if not isinstance(candidates, list) or not isinstance(reference_order, list):
            continue
        by_url = {}
        for item in candidates:
            if isinstance(item, dict) and item.get("url"):
                by_url[str(item["url"])] = item
        ranked = []
        for rank, url in enumerate(reference_order):
            item = by_url.get(str(url))
            if item is not None:
                ranked.append((rank, _feature_vector(item, reference_profile, surface, query, now)))
        if len(ranked) < 2:
            continue
        session_pairs = []
        for i, (rank_a, features_a) in enumerate(ranked):
            for rank_b, features_b in ranked[i + 1:]:
                if rank_a == rank_b:
                    continue
                preferred, other = ((features_a, features_b) if rank_a < rank_b
                                    else (features_b, features_a))
                session_pairs.append((preferred, other, 1.0))
        if session_pairs:
            by_surface[surface].extend(session_pairs[-1200:])
            session_count += 1

    model_weights = {}
    pair_count = 0
    for surface, pairs in by_surface.items():
        pairs = pairs[-5000:]
        weights = dict(BASE_WEIGHTS)
        for _ in range(max(1, min(8, int(epochs)))):
            for preferred, other, pair_weight in pairs:
                difference = {
                    key: preferred.get(key, 0.0) - other.get(key, 0.0)
                    for key in (set(preferred) | set(other))
                }
                probability = _sigmoid(_dot(weights, difference))
                gradient = learning_rate * pair_weight * (1.0 - probability)
                for key, value in difference.items():
                    weights[key] = max(-5.0, min(5.0,
                        weights.get(key, 0.0) + gradient * value
                        - learning_rate * 0.001 * weights.get(key, 0.0)))
        model_weights[surface] = weights
        pair_count += len(pairs)

    return {
        "version": FEATURE_VERSION,
        "source": "vidmate_black_box_observations",
        "trained_at": datetime.now(timezone.utc).isoformat(),
        "sessions": session_count,
        "pairs": pair_count,
        "weights": model_weights,
    }

def evaluate_reference_model(sessions, model):
    """Evaluate a distilled model against held-out ordered reference sessions.

    Returns pairwise accuracy over comparable items only. A tie receives half
    credit; missing or malformed candidates are ignored rather than marked wrong.
    """
    weights_by_surface = (model or {}).get("weights") or {}
    correct = 0.0
    comparisons = 0
    evaluated_sessions = 0
    now = datetime.now(timezone.utc)
    for session in sessions or []:
        if not isinstance(session, dict):
            continue
        surface = str(session.get("surface") or "home")
        weights = weights_by_surface.get(surface) or weights_by_surface.get("home") or {}
        if not isinstance(weights, dict) or not weights:
            continue
        query = str(session.get("query") or "")
        reference_profile = session.get("profile") or {}
        if not isinstance(reference_profile, dict):
            reference_profile = {}
        candidates = session.get("candidates") or []
        order = session.get("reference_order") or []
        by_url = {
            str(item.get("url")): item for item in candidates
            if isinstance(item, dict) and item.get("url")
        }
        ranked = []
        for rank, url in enumerate(order):
            item = by_url.get(str(url))
            if item is None:
                continue
            score = _dot(weights, _feature_vector(item, reference_profile, surface, query, now))
            ranked.append((rank, score))
        session_compared = 0
        for i, (rank_a, score_a) in enumerate(ranked):
            for rank_b, score_b in ranked[i + 1:]:
                if rank_a == rank_b:
                    continue
                earlier_score, later_score = (
                    (score_a, score_b) if rank_a < rank_b else (score_b, score_a)
                )
                correct += 1.0 if earlier_score > later_score else (
                    0.5 if earlier_score == later_score else 0.0
                )
                comparisons += 1
                session_compared += 1
        if session_compared:
            evaluated_sessions += 1
    return {
        "sessions": evaluated_sessions,
        "comparisons": comparisons,
        "pairwise_accuracy": (correct / comparisons) if comparisons else None,
    }



def _surface_training_examples(profile, surface, now=None):
    """Build bounded features for one feed surface from consented local events."""
    now = now or datetime.now(timezone.utc)
    query = str((profile or {}).get("active_query") or "")
    # Do not let the target feedback label leak into its own feature vector.
    # These aggregates are derived from the same event window being evaluated.
    training_profile = dict(profile or {})
    for key in ("watched_titles", "searched_queries", "liked_titles",
                "saved_titles", "disliked_titles", "skipped_titles"):
        training_profile[key] = []
    training_profile["creator_affinity"] = {}
    training_profile["topic_affinity"] = {}
    rows = []
    for item, label, weight in _event_examples(profile or {}, surface):
        features = _feature_vector(
            item, training_profile, surface,
            str(item.get("context_query") or query), now
        )
        rows.append((item, label, weight, features))
    return rows



def _events_since_watermark(profile, surface, model=None):
    """Return only not-yet-trained events for an incremental learner update."""
    profile = profile if isinstance(profile, dict) else {}
    model = model if isinstance(model, dict) else (profile.get("adaptive_ranker") or {})
    training = model.get("training") if isinstance(model, dict) else {}
    row = training.get(surface) if isinstance(training, dict) else {}
    watermark = max(0, _safe_int((row or {}).get("last_event_at")))
    delta = dict(profile)
    delta["feedback_events"] = [
        event for event in (profile.get("feedback_events", []) or [])
        if isinstance(event, dict)
        and str(event.get("surface") or "home") == surface
        and _safe_int(event.get("at")) > watermark
    ]
    return delta



def _pairwise_accuracy(examples, weights):
    """Weighted held-out accuracy for positive-vs-negative feedback pairs."""
    positives = [row for row in examples if row[1] > 0]
    negatives = [row for row in examples if row[1] < 0]
    correct = 0.0
    total_weight = 0.0
    comparisons = 0
    for positive in positives:
        for negative in negatives:
            weight = min(positive[2], negative[2])
            if weight <= 0:
                continue
            margin = _dot(weights, positive[3]) - _dot(weights, negative[3])
            correct += weight * (1.0 if margin > 1e-9 else 0.5 if margin >= -1e-9 else 0.0)
            total_weight += weight
            comparisons += 1
    return (correct / total_weight if total_weight else None), comparisons



def _pairwise_log_loss(examples, weights):
    """Weighted held-out logistic loss; unlike accuracy it detects margin gains."""
    positives = [row for row in examples if row[1] > 0]
    negatives = [row for row in examples if row[1] < 0]
    total = 0.0
    total_weight = 0.0
    comparisons = 0
    for positive in positives:
        for negative in negatives:
            weight = min(positive[2], negative[2])
            if weight <= 0:
                continue
            margin = _dot(weights, positive[3]) - _dot(weights, negative[3])
            # Stable softplus(-margin).
            loss = max(0.0, -margin) + math.log1p(math.exp(-abs(margin)))
            total += weight * loss
            total_weight += weight
            comparisons += 1
    return (total / total_weight if total_weight else None), comparisons


def _temporal_holdout(examples):
    """Stratified deterministic split; keeps both labels in train and holdout."""
    positives = [row for row in examples if row[1] > 0]
    negatives = [row for row in examples if row[1] < 0]
    if len(positives) < 4 or len(negatives) < 4:
        return None, None
    # Use the earlier half for fitting and the later half for validation.
    # Requiring two examples of each class on both sides avoids a single
    # accidental event deciding whether a model is promoted.
    split_positive = max(2, len(positives) // 2)
    split_negative = max(2, len(negatives) // 2)
    train = positives[:split_positive] + negatives[:split_negative]
    holdout = positives[split_positive:] + negatives[split_negative:]
    if len([r for r in train if r[1] > 0]) < 2 or len([r for r in train if r[1] < 0]) < 2:
        return None, None
    if len([r for r in holdout if r[1] > 0]) < 2 or len([r for r in holdout if r[1] < 0]) < 2:
        return None, None
    return train, holdout



def _has_preference_reversal(new_events, all_events, surface):
    """Detect explicit removal or a positive/negative state switch per item."""
    removals = {
        "unlike", "undislike", "unsave",
        "undo_not_interested", "undo_satisfaction",
    }
    for event in sorted(new_events, key=lambda row: _safe_int(row.get("at"))):
        event_type = str(event.get("type") or "")
        if event_type in removals:
            return True
        url = str(event.get("url") or "")
        if not url:
            continue
        event_at = _safe_int(event.get("at"))
        earlier = [
            row for row in all_events
            if str(row.get("url") or "") == url
            and str(row.get("surface") or "home") == surface
            and _safe_int(row.get("at")) < event_at
        ]
        earlier.sort(key=lambda row: _safe_int(row.get("at")))
        if event_type in {"like", "dislike"}:
            previous_reaction = next((
                str(row.get("type") or "") for row in reversed(earlier)
                if str(row.get("type") or "") in {"like", "unlike", "dislike", "undislike"}
            ), "")
            if (event_type == "like" and previous_reaction == "dislike") or (
                    event_type == "dislike" and previous_reaction == "like"):
                return True
        elif event_type in {"satisfied", "not_satisfied"}:
            previous_satisfaction = next((
                str(row.get("type") or "") for row in reversed(earlier)
                if str(row.get("type") or "") in {"satisfied", "not_satisfied", "undo_satisfaction"}
            ), "")
            if (event_type == "satisfied" and previous_satisfaction == "not_satisfied") or (
                    event_type == "not_satisfied" and previous_satisfaction == "satisfied"):
                return True
        elif event_type == "not_interested":
            previous_positive = next((
                str(row.get("type") or "") for row in reversed(earlier)
                if str(row.get("type") or "") in {
                    "like", "dislike", "unlike", "undislike", "save", "unsave",
                    "satisfied", "not_satisfied", "undo_satisfaction",
                }
            ), "")
            if previous_positive in {"like", "save", "satisfied"}:
                return True
    return False


def build_adaptive_model(profile):
    """Learn bounded local weights and promote only on held-out improvement."""
    profile = profile if isinstance(profile, dict) else {}
    previous = profile.get("adaptive_ranker") or {}
    if not isinstance(previous, dict):
        previous = {}
    previous_weights = previous.get("weights") or {}
    previous_training = previous.get("training") if isinstance(previous, dict) else {}
    if not isinstance(previous_weights, dict):
        previous_weights = {}
    if not isinstance(previous_training, dict):
        previous_training = {}

    reference = profile.get("reference_ranker") or {}
    reference_weights = {}
    if isinstance(reference, dict) and _safe_int(reference.get("version")) == FEATURE_VERSION:
        candidate_reference = reference.get("weights") or {}
        if isinstance(candidate_reference, dict):
            reference_weights = candidate_reference

    all_events = [
        event for event in (profile.get("feedback_events", []) or [])
        if isinstance(event, dict)
    ]
    output_weights = {}
    stats = {}

    for surface in ("home", "shorts"):
        prior = previous_weights.get(surface) or {}
        if not isinstance(prior, dict):
            prior = {}
        reference_prior = reference_weights.get(surface) or reference_weights.get("home") or {}
        if not isinstance(reference_prior, dict):
            reference_prior = {}
        incumbent = dict(prior or reference_prior or BASE_WEIGHTS)
        old_stats = previous_training.get(surface) or {}
        watermark = max(0, _safe_int(old_stats.get("last_event_at")))
        delta_profile = _events_since_watermark(profile, surface, previous)
        surface_events = delta_profile.get("feedback_events", []) or []

        if not surface_events:
            # Do not persist baseline-only weights: doing so would shadow an
            # installed reference ranker before the user has supplied feedback.
            if prior:
                output_weights[surface] = dict(prior)
            idle = dict(old_stats) if isinstance(old_stats, dict) else {}
            idle.update({"updated": False, "promoted": False, "rebuilt": False})
            stats[surface] = idle
            continue

        examples = _surface_training_examples(profile, surface)
        positives = sum(1 for row in examples if row[1] > 0)
        negatives = sum(1 for row in examples if row[1] < 0)
        preference_reversed = _has_preference_reversal(
            surface_events, all_events, surface
        )
        learned = dict(incumbent)
        pair_count = 0
        promoted = False
        rejected = False
        reset = False
        candidate_accuracy = None
        incumbent_accuracy = None
        candidate_loss = None
        incumbent_loss = None
        holdout_pairs = 0
        next_watermark = watermark

        split = _temporal_holdout(examples)
        if split[0] is not None and split[1] is not None:
            train_examples, holdout_examples = split
            candidate, pair_count = _train_pairwise(
                train_examples, initial_weights=BASE_WEIGHTS,
                epochs=4, learning_rate=0.025
            )
            candidate_accuracy, candidate_pairs = _pairwise_accuracy(
                holdout_examples, candidate
            )
            incumbent_accuracy, incumbent_pairs = _pairwise_accuracy(
                holdout_examples, incumbent
            )
            candidate_loss, candidate_loss_pairs = _pairwise_log_loss(
                holdout_examples, candidate
            )
            incumbent_loss, incumbent_loss_pairs = _pairwise_log_loss(
                holdout_examples, incumbent
            )
            holdout_pairs = min(incumbent_pairs, candidate_pairs,
                                candidate_loss_pairs, incumbent_loss_pairs)
            # Require a meaningful held-out loss reduction, not just lower
            # training loss. Accuracy is a non-regression guardrail.
            if (pair_count > 0 and candidate_loss is not None and
                    incumbent_loss is not None and
                    candidate_loss <= incumbent_loss - 0.005 and
                    candidate_accuracy is not None and
                    incumbent_accuracy is not None and
                    candidate_accuracy >= incumbent_accuracy):
                learned = {
                    key: max(-5.0, min(5.0, _safe_float(candidate[key])))
                    for key in sorted(candidate)
                    if isinstance(key, str) and 1 <= len(key) <= 120
                }
                # Stable feature-key ordering and a strict cap keep the model
                # portable across devices and safely below the API payload limit.
                learned = dict(list(learned.items())[:400])
                promoted = True
            else:
                rejected = True
                if preference_reversed:
                    # A rejected challenger cannot justify retaining weights
                    # learned from a preference the user has explicitly reversed.
                    learned = dict(reference_prior or BASE_WEIGHTS)
                    reset = bool(prior) and learned != prior
            next_watermark = max(
                [_safe_int(event.get("at")) for event in all_events
                 if str(event.get("surface") or "home") == surface] + [watermark]
            )
        elif preference_reversed:
            # A preference reversal must not leave stale adaptive weights active
            # when there is too little data for a safe challenger evaluation.
            learned = dict(reference_prior or BASE_WEIGHTS)
            reset = bool(prior) and learned != prior
            next_watermark = max(
                [_safe_int(event.get("at")) for event in all_events
                 if str(event.get("surface") or "home") == surface] + [watermark]
            )
        else:
            # Retain the incumbent until enough examples exist for a holdout.
            next_watermark = max(
                [_safe_int(event.get("at")) for event in surface_events] + [watermark]
            )

        # Never create an adaptive snapshot from baseline alone. A rejected
        # first challenger leaves any installed reference ranker untouched.
        if prior or promoted or reset:
            output_weights[surface] = learned
        stats[surface] = {
            "examples": len(examples), "positive": positives,
            "negative": negatives, "pairs": pair_count,
            "updated": promoted or reset, "promoted": promoted,
            "rejected": rejected, "rebuilt": promoted or reset or preference_reversed,
            "candidate_accuracy": candidate_accuracy,
            "incumbent_accuracy": incumbent_accuracy,
            "candidate_loss": candidate_loss,
            "incumbent_loss": incumbent_loss,
            "holdout_pairs": holdout_pairs,
            "last_event_at": next_watermark,
        }

    model_changed = any(
        bool(row.get("updated")) for row in stats.values() if isinstance(row, dict)
    )
    trained_at = (
        datetime.now(timezone.utc).isoformat() if model_changed
        else str(previous.get("trained_at") or datetime.now(timezone.utc).isoformat())
    )
    return {
        "version": FEATURE_VERSION,
        "algorithm": "mobster_local_pairwise_v1",
        "trained_at": trained_at,
        "weights": output_weights,
        "training": stats,
    }


def rank_candidates(videos, profile=None, surface="home"):
    """Rank candidates using local feedback plus optional VidMate reference weights.

    The runtime learns from recent impressions and outcomes. If a calibrated
    reference model is installed in profile['reference_ranker'], its
    surface-specific weights are used as the prior for that surface.
    """
    profile = profile or {}
    watched = Counter(t for title in profile.get("watched_titles", []) for t in _tokens(title))
    searched = Counter(t for query in profile.get("searched_queries", []) for t in _tokens(query))
    liked = Counter(t for title in profile.get("liked_titles", []) for t in _tokens(title))
    saved = Counter(t for title in profile.get("saved_titles", []) for t in _tokens(title))
    disliked = Counter(t for title in profile.get("disliked_titles", []) for t in _tokens(title))
    skipped = Counter(t for title in profile.get("skipped_titles", []) for t in _tokens(title))
    youtube_liked = Counter(t for title in profile.get("youtube_liked_titles", []) for t in _tokens(title))
    youtube_subscribed = [set(_tokens(name)) for name in profile.get("youtube_subscribed_channels", [])]
    youtube_liked_channels = [set(_tokens(name)) for name in profile.get("youtube_liked_channels", [])]
    creator_affinity = profile.get("creator_affinity", {}) or {}
    topic_affinity = profile.get("topic_affinity", {}) or {}
    followed_creator_names = {
        _normalise_name(value) for value in (profile.get("followed_creators") or [])
        if str(value or "").strip()
    }
    followed_creator_ids = {
        str(value).strip() for value in (profile.get("followed_creator_ids") or [])
        if str(value or "").strip()
    }
    followed_creator_keys = {
        str(value).strip() for value in (profile.get("followed_creator_keys") or [])
        if str(value or "").strip()
    }
    seen_urls = set(profile.get("seen_urls", []) or [])
    blocked_urls = set(profile.get("blocked_urls", []) or [])
    query = str(profile.get("active_query") or "")
    # Users control the trade-off between broad discovery and personal relevance.
    # Default to a moderately personalized feed while learning signals accumulate.
    personalization_strength = max(0.0, min(1.0,
        _safe_float(profile.get("personalization_strength", 0.65), 0.65)))
    now = datetime.now(timezone.utc)
    # Build reusable feature context once per request instead of rescanning
    # the user's interest and follow lists for every candidate.
    feature_profile = dict(profile)
    positive_interest_tokens = set()
    for key in ("watched_titles", "searched_queries", "liked_titles",
                "saved_titles", "youtube_liked_titles"):
        for value in profile.get(key, []) or []:
            positive_interest_tokens.update(_tokens(value))
    negative_interest_tokens = set()
    for key in ("disliked_titles", "skipped_titles"):
        for value in profile.get(key, []) or []:
            negative_interest_tokens.update(_tokens(value))
    feature_profile["_positive_interest_tokens"] = positive_interest_tokens
    feature_profile["_negative_interest_tokens"] = negative_interest_tokens
    feature_profile["_followed_creator_name_set"] = followed_creator_names
    feature_profile["_followed_creator_id_set"] = followed_creator_ids
    feature_profile["_followed_creator_key_set"] = followed_creator_keys
    exposure_state = _recent_exposure_state(profile, surface)

    # Explicit feedback should affect the next ranking immediately, without
    # fitting or applying an unvalidated challenger model in the scoring path.
    event_positive = Counter()
    event_negative = Counter()
    creator_positive = Counter()
    creator_negative = Counter()
    for feedback_item, label, weight in _event_examples(profile, surface, now):
        title_terms = _tokens(feedback_item.get("title"))
        creator_terms = _tokens(feedback_item.get("uploader"))
        bounded_signal = min(4.0, max(0.0, _safe_float(weight)))
        if label > 0:
            for token in title_terms:
                event_positive[token] += bounded_signal
            for token in creator_terms:
                creator_positive[token] += bounded_signal
        else:
            for token in title_terms:
                event_negative[token] += bounded_signal
            for token in creator_terms:
                creator_negative[token] += bounded_signal

    reference = profile.get("reference_ranker") or {}
    reference_weights = {}
    if isinstance(reference, dict) and _safe_int(reference.get("version")) == FEATURE_VERSION:
        all_weights = reference.get("weights") or {}
        if isinstance(all_weights, dict):
            reference_weights = all_weights.get(surface) or all_weights.get("home") or {}
    adaptive = profile.get("adaptive_ranker") or {}
    adaptive_weights = {}
    if isinstance(adaptive, dict) and _safe_int(adaptive.get("version")) == FEATURE_VERSION:
        all_adaptive_weights = adaptive.get("weights") or {}
        if isinstance(all_adaptive_weights, dict):
            adaptive_weights = all_adaptive_weights.get(surface) or {}
    has_adaptive_model = (
        isinstance(adaptive, dict) and
        _safe_int(adaptive.get("version")) == FEATURE_VERSION and
        isinstance(adaptive_weights, dict) and bool(adaptive_weights)
    )
    # Ranking uses only an accepted champion. Challenger fitting and holdout
    # evaluation happen separately in build_adaptive_model after discovery.
    # This prevents unvalidated online gradients from bypassing promotion gates.
    learned_weights = (
        adaptive_weights if has_adaptive_model
        else reference_weights if isinstance(reference_weights, dict) and reference_weights
        else dict(BASE_WEIGHTS)
    )

    scored = []
    for index, item in enumerate(videos):
        url = str(item.get("url") or "")
        if url in blocked_urls:
            continue
        title_tokens = set(_tokens(item.get("title", "")))
        creator_tokens = set(_tokens(item.get("uploader", "")))
        creator = str(item.get("uploader") or "")
        topic = str(item.get("category") or item.get("topic") or "")
        positive = sum(watched[t] * 0.9 + searched[t] * 0.45 + liked[t] * 2.2
                       for t in title_tokens)
        positive += sum(event_positive[t] * 1.4 for t in title_tokens)
        positive += sum(creator_positive[t] * 0.7 for t in creator_tokens)
        positive += sum(youtube_liked[t] * 2.6 for t in title_tokens)
        positive += sum(saved[t] * 1.5 for t in title_tokens)
        if creator_tokens:
            if any(creator_tokens & channel_tokens for channel_tokens in youtube_subscribed):
                positive += 3.2
            if any(creator_tokens & channel_tokens for channel_tokens in youtube_liked_channels):
                positive += 2.0
        positive += max(-5, min(8, _safe_int(creator_affinity.get(creator, 0))))
        positive += max(-5, min(8, _safe_int(topic_affinity.get(topic, 0))))
        # Explicit follows are stronger than inferred creator similarity.
        channel_id = str(item.get("channel_id") or item.get("creator_id") or "")
        candidate_creator_key = str(item.get("platform") or "Web video") + ":" + (
            str(item.get("channel_id") or item.get("creator_id") or
                item.get("channel_url") or creator)
        )
        if (
            (creator and _normalise_name(creator) in followed_creator_names) or
            (channel_id and channel_id in followed_creator_ids) or
            candidate_creator_key in followed_creator_keys
        ):
            # One follow relationship earns one boost even if name and ID both match.
            positive += 3.5
        positive += sum(max(-3, min(4, _safe_int(weight))) for name, weight in topic_affinity.items()
                        if set(_tokens(name)) & title_tokens)
        negative = sum(disliked[t] * 2.8 + skipped[t] * 1.1
                       for t in title_tokens)
        negative += sum(event_negative[t] * 1.4 for t in title_tokens)
        negative += sum(creator_negative[t] * 0.7 for t in creator_tokens)

        features = _feature_vector(item, feature_profile, surface, query, now)
        learned_score = _dot(learned_weights, features)
        novelty = 0.0 if url in seen_urls else 0.65
        popularity = features.get("popularity", 0.0) * 0.8
        freshness = features.get("freshness", 0.0) * 0.35
        exploration = 0.35 / (
            1.0 + max(0.0, positive) * personalization_strength
        )
        surface_bias = 0.2 if surface == "shorts" and 0 < _safe_int(item.get("duration")) <= 180 else 0.0

        # Repetition suppression decays over six hours. Channel fatigue is
        # softened for creators the user has repeatedly chosen, while topic
        # fatigue nudges the feed away from a single narrow subject.
        recent_url_count = exposure_state["urls"].get(url, 0)
        repeat_penalty = min(0.75, 0.32 * math.log1p(recent_url_count))
        creator_key = _normalise_name(creator)
        creator_exposure = exposure_state["creators"].get(creator_key, 0)
        creator_rejections = exposure_state["creator_rejections"].get(creator_key, 0)
        affinity_strength = max(0.0, _safe_float(creator_affinity.get(creator, 0)))
        creator_fatigue = min(0.5, creator_exposure * 0.055 + creator_rejections * 0.16)
        creator_fatigue /= (1.0 + affinity_strength / 4.0)
        topic_tokens = _tokens(topic) or list(title_tokens)
        topic_pressure = sum(exposure_state["topics"].get(token, 0) for token in topic_tokens)
        topic_fatigue = min(0.35, topic_pressure * 0.025)

        # Keep the transparent baseline useful on cold start; accepted model weights
        # receive a little more influence only after a champion/reference exists.
        learned_scale = 0.55 if has_adaptive_model or reference_weights else 0.35
        # Metadata quality, language fit and social proof are small bounded
        # tie-breakers, never substitutes for personal relevance or eligibility.
        content_quality = features.get("content_quality", 0.0)
        playability = features.get("playability", 0.0)
        social_context = (
            0.22 * features.get("friend_share_signal", 0.0)
            + 0.12 * features.get("friend_like_signal", 0.0)
        )
        language_fit = 0.18 * features.get("language_match", 0.0)
        score = ((positive - negative) * personalization_strength
                 + novelty + freshness + popularity + exploration + surface_bias
                 + learned_score * learned_scale * personalization_strength
                 + 0.18 * content_quality + 0.22 * playability
                 + social_context + language_fit
                 - repeat_penalty - creator_fatigue - topic_fatigue)
        scored.append((score, index, item))

    # Prefer genuinely fresh candidates over recently exposed items whenever
    # the provider returned enough alternatives. Keep a controlled fallback so
    # small or exhausted result pools do not produce an empty feed.
    recently_exposed = set(exposure_state["urls"])
    fresh_scored = [row for row in scored if row[2].get("url") not in recently_exposed]
    if len(fresh_scored) >= min(5, len(scored)):
        scored = fresh_scored

    remaining = sorted(scored, key=lambda row: row[0], reverse=True)
    ranked, platform_counts, creator_counts, topic_counts = [], Counter(), Counter(), Counter()
    while remaining:
        best_position, best_value = 0, float("-inf")
        for position, (score, _, item) in enumerate(remaining[:12]):
            platform = item.get("platform", "Web video")
            creator_key = _normalise_name(item.get("uploader") or "")
            topic_key = _normalise_name(item.get("category") or item.get("topic") or "")
            creator_affinity_score = max(
                0.0, _safe_float(creator_affinity.get(str(item.get("uploader") or ""), 0))
            )
            creator_repeat_penalty = creator_counts[creator_key] * (
                0.22 / (1.0 + creator_affinity_score / 4.0)
            ) if creator_key else 0.0
            topic_repeat_penalty = topic_counts[topic_key] * 0.12 if topic_key else 0.0
            adjusted = (score - platform_counts[platform] * 0.55
                        - creator_repeat_penalty - topic_repeat_penalty)
            if adjusted > best_value:
                best_position, best_value = position, adjusted
        _, _, chosen = remaining.pop(best_position)
        ranked.append(chosen)
        platform_counts[chosen.get("platform", "Web video")] += 1
        chosen_creator = _normalise_name(chosen.get("uploader") or "")
        chosen_topic = _normalise_name(chosen.get("category") or chosen.get("topic") or "")
        if chosen_creator:
            creator_counts[chosen_creator] += 1
        if chosen_topic:
            topic_counts[chosen_topic] += 1
    return ranked
