# VidMate recommendation reconstruction

## Finding: the private ranker is not in the APK

The analysed VidMate 6.0302 package exposes client-side service operations and feed models, including:

- Home recommendation routes: `/api/entry/reco/home`, `/api/entry/reco/videos`, `/api/entry/reco/detail`, and `/api/entry/reco/similar_by_page`.
- Shorts operations: `shorts.list`, `shorts.detailInfo`, `shorts.playerInfo`, and `shorts.reelWatch`.
- Search/trending operations: `search.list` and `explore.trending`.

The client converts and orders heterogeneous feed cards, but the server supplies the general recommendation feed and card payloads. Static analysis does not reveal the production scoring formula, trained model weights, user/item embeddings, training corpus, or live feature values. Copying the operation names or request wrapper would not reproduce the service.

VidMate's published privacy information describes collecting viewed/selected/liked content and activity duration/frequency for personalized features. That establishes plausible feedback signals, not the scoring formula:
- https://id.vidmate.com/privacy.html
- https://in.vidmate.com/

## Practical solution: black-box distillation + local online learning

Mobster now has two complementary ranking paths.

### 1. Learn from Mobster usage

`FeedEngagement` now records the feed surface, exposure position, item duration, query context, playback progress, completion, likes, dislikes, saves, skips and explicit "not interested" actions. Home and Shorts are kept separate.

The event log is bounded. Repeated visibility callbacks are deduplicated only within a short window, so a later session can create a new impression. Periodic playback ticks are collapsed to the latest checkpoint per item rather than consuming the whole history.

`recommendation_engine.py` builds sparse item features (title terms, creator, platform, duration bucket, query overlap, user-interest overlap, freshness, popularity and novelty). It trains a lightweight pairwise logistic ranker from positive and negative outcomes, with recency decay and exposure-position down-weighting. The explainable cold-start score remains active when there is not enough feedback to learn.

This is Mobster's own learned model. It is not labelled as VidMate's private algorithm.

The runtime also applies short-term impression decay, creator fatigue from repeated exposures/rejections, and light creator/topic rotation within each feed. These independent controls reduce feed repetition without permanently banning a creator or dropping candidates. Positive creator affinity softens the fatigue penalty for channels the user repeatedly chooses. Positive and negative topic histories are represented separately so a dislike cannot accidentally become a positive interest match.

## Existing open-source reference evaluated

The Flow Android client publishes a mature local recommendation system called FlowNeuro, with interest vectors, topic/category clustering, channel memory, impression tracking, co-watch signals, exploration and Shorts-specific ranking. Its source is GPL-3.0 and carries an explicit attribution requirement:
- https://github.com/Flow-Tube/Flow
- https://github.com/Flow-Tube/Flow/blob/main/License

Mobster's repository does not declare an open-source licence. The FlowNeuro source was therefore not copied or transplanted into Mobster. Its high-level engineering concepts were evaluated, and compatible behaviours (feedback learning, exposure decay, creator fatigue, topic rotation and distinct Shorts ranking) are implemented independently in Mobster's own code. A future decision to adopt GPL code would require an explicit licensing decision for Mobster and compliance with GPL-3.0.

### 2. Distil VidMate's observed order

The same module exposes:

- `fit_reference_model(sessions)`: learns separate Home and Shorts ranking weights from actual ordered VidMate outputs.
- `evaluate_reference_model(holdout_sessions, model)`: measures pairwise ranking accuracy on held-out sessions.
- `FeedEngagement.installReferenceRankerModel(context, modelJson)`: validates and stores a versioned reference model locally. The ranking pipeline reads it as a surface-specific prior.

A capture session uses this schema:

```json
{
  "surface": "home",
  "query": "popular videos",
  "candidates": [
    {
      "url": "https://example.com/video-a",
      "title": "Example video A",
      "uploader": "Example creator",
      "platform": "YouTube",
      "duration": 95,
      "view_count": 12000,
      "upload_date": "20261119",
      "thumbnail": "https://example.com/thumb-a.jpg"
    },
    {
      "url": "https://example.com/video-b",
      "title": "Example video B",
      "uploader": "Another creator",
      "platform": "Instagram",
      "duration": 30
    }
  ],
  "reference_order": [
    "https://example.com/video-b",
    "https://example.com/video-a"
  ],
  "profile": {
    "watched_titles": ["space exploration"],
    "searched_queries": ["rocket launch"],
    "liked_titles": ["space documentary"],
    "creator_affinity": {"Orbital Lab": 2},
    "topic_affinity": {"science": 3}
  }
}
```

The candidate metadata and ordered URLs must come from the same observation. Only comparable items actually present in the reference order become training pairs. Unknown/omitted candidates are not automatically labelled negative. Comparisons are generated within one captured session only; ranks from different sessions are never mixed.

For credible calibration, capture separate Home and Shorts sessions across multiple search intents and user-interest states. Keep a session-level train/holdout split; do not randomly split individual items from the same feed across both sets. A useful initial data target is at least 100 sessions per surface and 1,000+ within-session item comparisons, then increase it when holdout accuracy is unstable. These are data-collection targets, not claims that this number guarantees parity.

## What is still required to claim a VidMate-matched model

No actual VidMate feed-order dataset was present in the repository or supplied with the APK. Therefore no VidMate-derived weights have been trained or installed. Synthetic tests only verify that the learner can reproduce an explicitly supplied ranking; they are not evidence of parity with VidMate.

To fit the genuine black-box approximation, Mobster needs observed feed outputs from the same VidMate build and controlled sessions. The APK's static strings alone are insufficient. If VidMate's service responses can be legitimately observed on a test device, preserve the exact displayed order and the candidate metadata together. Avoid using private account data or collecting other users' activity.

Before adopting a distilled model, evaluate it on unseen sessions and compare it with Mobster's baseline. Report pairwise accuracy per surface, and retain the baseline if the holdout result is not better. Keep any model versioned with its source dataset hash, build version, surface coverage and evaluation report.

## Honest boundary

This approach can produce a measured behavioural approximation of VidMate's ranking from real outputs. It cannot recover VidMate's original server source code, production weights or proprietary training data. Exact replication would require access to those server-side assets or an authorised model/API from the operator. Mobster must not present a black-box approximation as the original proprietary algorithm.
