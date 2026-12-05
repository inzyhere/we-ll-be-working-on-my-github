#!/usr/bin/env python3
"""Train and evaluate Mobster's black-box VidMate feed-order approximation.

Input is UTF-8 JSONL: one observed VidMate feed session per line.
The script deliberately whitelists fields; cookies, request headers, account
IDs and unrelated personal data are never copied into the model artifact.
"""
import argparse
import hashlib
import json
import random
import sys
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "app" / "src" / "main" / "python"))

import recommendation_engine


PROFILE_LIST_FIELDS = {
    "watched_titles", "searched_queries", "liked_titles", "disliked_titles",
    "skipped_titles", "saved_titles", "youtube_liked_titles",
    "youtube_subscribed_channels", "youtube_liked_channels",
}
PROFILE_MAP_FIELDS = {"creator_affinity", "topic_affinity"}
CANDIDATE_FIELDS = {
    "url", "title", "uploader", "platform", "duration", "view_count",
    "upload_date", "thumbnail", "category", "topic",
}


def _http_url(value):
    try:
        parsed = urlparse(str(value or ""))
        return parsed.scheme in ("http", "https") and bool(parsed.netloc)
    except ValueError:
        return False


def _safe_profile(value):
    if not isinstance(value, dict):
        return {}
    result = {}
    for key in PROFILE_LIST_FIELDS:
        entries = value.get(key)
        if isinstance(entries, list):
            result[key] = [str(item)[:160] for item in entries[:100]
                           if isinstance(item, (str, int, float))]
    for key in PROFILE_MAP_FIELDS:
        values = value.get(key)
        if isinstance(values, dict):
            result[key] = {
                str(name)[:120]: max(-8.0, min(8.0, float(weight)))
                for name, weight in list(values.items())[:100]
                if isinstance(weight, (int, float)) and abs(float(weight)) < 1e6
            }
    return result


def normalize_session(raw):
    if not isinstance(raw, dict):
        return None
    surface = str(raw.get("surface") or "").strip().lower()
    if surface not in ("home", "shorts"):
        return None
    query = str(raw.get("query") or "")[:200]
    raw_candidates = raw.get("candidates")
    raw_order = raw.get("reference_order")
    if not isinstance(raw_candidates, list) or not isinstance(raw_order, list):
        return None

    candidates = []
    seen = set()
    for row in raw_candidates[:500]:
        if not isinstance(row, dict) or not _http_url(row.get("url")):
            continue
        url = str(row["url"])[:2048]
        if url in seen:
            continue
        seen.add(url)
        item = {"url": url}
        for key, limit in (("title", 300), ("uploader", 160), ("platform", 80),
                           ("upload_date", 16), ("thumbnail", 2048),
                           ("category", 100), ("topic", 100)):
            value = row.get(key)
            if isinstance(value, (str, int, float)):
                item[key] = str(value)[:limit]
        for key in ("duration", "view_count"):
            try:
                item[key] = max(0, min(2**63 - 1, int(float(row.get(key) or 0))))
            except (TypeError, ValueError, OverflowError):
                item[key] = 0
        candidates.append(item)

    candidate_urls = {item["url"] for item in candidates}
    order = []
    seen_order = set()
    for url in raw_order[:500]:
        url = str(url)[:2048]
        if url in candidate_urls and url not in seen_order:
            order.append(url)
            seen_order.add(url)
    if len(order) < 2:
        return None

    return {
        "surface": surface,
        "query": query,
        "profile": _safe_profile(raw.get("profile")),
        "candidates": candidates,
        "reference_order": order,
    }


def load_sessions(path):
    data = Path(path).read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    sessions = []
    invalid = 0
    for line in data.decode("utf-8-sig").splitlines():
        if not line.strip():
            continue
        try:
            session = normalize_session(json.loads(line))
        except (json.JSONDecodeError, TypeError, ValueError):
            session = None
        if session is None:
            invalid += 1
        else:
            sessions.append(session)
    return sessions, invalid, digest


def split_by_surface(sessions, holdout_fraction=0.2, seed=17):
    """Split whole sessions, never individual items, to prevent leakage."""
    grouped = defaultdict(list)
    for session in sessions:
        grouped[session["surface"]].append(session)
    train, holdout, details = [], [], {}
    rng = random.Random(seed)
    for surface in sorted(grouped):
        rows = list(grouped[surface])
        rng.shuffle(rows)
        holdout_count = 0
        if len(rows) >= 5:
            holdout_count = max(1, int(round(len(rows) * holdout_fraction)))
            holdout_count = min(holdout_count, len(rows) - 2)
        train.extend(rows[holdout_count:])
        holdout.extend(rows[:holdout_count])
        details[surface] = {
            "sessions": len(rows),
            "train": len(rows) - holdout_count,
            "holdout": holdout_count,
        }
    return train, holdout, details


def train_dataset(input_path, output_path, holdout_fraction=0.2, seed=17):
    sessions, invalid, dataset_sha256 = load_sessions(input_path)
    if not sessions:
        raise ValueError("No valid VidMate feed sessions found in the JSONL input.")
    train, holdout, split = split_by_surface(sessions, holdout_fraction, seed)
    model = recommendation_engine.fit_reference_model(train)
    if not model.get("weights"):
        raise ValueError(
            "No within-session ranking pairs were available. Each session needs "
            "at least two candidate videos in the exact displayed VidMate order."
        )

    evaluations = {}
    for surface in ("home", "shorts"):
        surface_holdout = [row for row in holdout if row["surface"] == surface]
        if surface_holdout:
            evaluations[surface] = recommendation_engine.evaluate_reference_model(
                surface_holdout, model
            )
        else:
            evaluations[surface] = {
                "sessions": 0, "comparisons": 0, "pairwise_accuracy": None,
                "note": "Not enough sessions for a held-out split on this surface.",
            }

    model["training"] = {
        "dataset_sha256": dataset_sha256,
        "valid_sessions": len(sessions),
        "invalid_sessions": invalid,
        "split": split,
        "seed": seed,
        "holdout_fraction": holdout_fraction,
        "evaluation": evaluations,
        "disclaimer": "Behavioural approximation distilled from observed feed order; not VidMate source code or private model weights.",
    }
    output = Path(output_path)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(model, ensure_ascii=False, indent=2) + "\n",
                      encoding="utf-8")
    return model


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, help="VidMate observed feed sessions (JSONL)")
    parser.add_argument("--output", required=True, help="Versioned model JSON output path")
    parser.add_argument("--holdout-fraction", type=float, default=0.2)
    parser.add_argument("--seed", type=int, default=17)
    args = parser.parse_args()
    if not 0.05 <= args.holdout_fraction <= 0.4:
        parser.error("--holdout-fraction must be between 0.05 and 0.4")
    try:
        model = train_dataset(args.input, args.output, args.holdout_fraction, args.seed)
    except (OSError, UnicodeError, ValueError) as error:
        parser.exit(2, "Training failed: " + str(error) + "\n")
    summary = {
        "output": str(Path(args.output)),
        "source": model.get("source"),
        "sessions": model.get("sessions"),
        "pairs": model.get("pairs"),
        "evaluation": model.get("training", {}).get("evaluation"),
    }
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
