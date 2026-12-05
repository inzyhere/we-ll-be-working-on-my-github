# Mobster Intelligence: neuroscience-informed engagement and recommendation

Status: normative design baseline; local Home/Shorts recommendation and consent-gated model-sync source paths are partially implemented, while community-wide aggregate intelligence remains a later roadmap phase and is not production-validated.  
Scope: Home, Shorts, Search, subscriptions and notifications  
Principle: optimize for *satisfied return visits*, not compulsive time spent.

## 1. Scientific and product boundary

This is an engineering model informed by established behavioral-science concepts, not a medical or clinical neuroscience intervention. We do not claim to read brain states, infer vulnerability, or diagnose attention. We use observable, consented product interactions and explicit preferences.

Mobster must not use variable-ratio reward manipulation, artificial scarcity, anxiety-inducing streak loss, social-pressure notifications, deceptive autoplay, hidden stopping points, or deliberately frustrating exits. Do not optimize raw watch time as the primary objective.

The target is durable user value: a person finds something relevant, learns or enjoys something, feels in control, and has a clear reason to return later.

## 2. Behavioral principles translated into product rules

| Principle | Product implementation | Guardrail |
|---|---|---|
| Attention is limited | Fast first frame, readable controls, concise feed cards | No forced interaction or deceptive UI |
| Reward prediction / novelty | Mix familiar interests with genuinely new creators and topics | Novelty is bounded; no random junk to provoke endless swiping |
| Cognitive fluency | Stable navigation, consistent gestures, predictable playback | No dark patterns or hidden controls |
| Autonomy and competence | Clear feedback controls, adjustable personalization, useful search | User can reset, pause, or turn personalization down |
| Social connection | Follow creators, meaningful comments, creator updates | No public popularity pressure or fake counters |
| Memory and context | Resume history and topic continuity when enabled | Private by default; sync only with consent |
| Habituation / repetition | Reduce repeated items and overexposed creators | Do not permanently suppress a creator based on one skip |
| Goal completion | “Catch up”, “learn”, “explore” and “quick break” feed intents | Session goals are optional, never coercive |

## 3. Ranking objective

Rank each candidate by expected user value, not probability of keeping the user scrolling.

For candidate item i:

`score(i) = relevance + explicit_preference + predicted_satisfaction + freshness + novelty + quality + social_context - negative_preference - repetition - fatigue - safety_risk`

All features are normalized and bounded. Safety and policy eligibility are hard filters, not soft ranking bonuses.

### Signals and interpretation

**Positive, high-confidence**
- Explicit save, like, follow, “show me more like this”.
- Completion or replay, interpreted with duration and context.
- Search intent and intentional opening of a creator/channel.
- “Useful”, “helpful”, or “I learned something” feedback when explicitly supplied.

**Weak/ambiguous**
- Impression, autoplay start, watch duration, scroll dwell, pause.
- A long watch may mean interest, background playback, distraction, or autoplay. Never treat duration alone as proof of satisfaction.
- A swipe-away is a weak negative unless it happens early and repeatedly; it can also mean the user is finished.

**Strong negative**
- Dislike, “not interested”, hide creator, block, report.
- These are distinct labels. A report is a safety/moderation event, not merely a preference signal.
- Undo actions must reverse the corresponding preference state.

### Multi-objective training target

Train separate heads or calibrated labels for:
1. Relevance / intentional selection.
2. Satisfaction (explicit feedback, saves, voluntary return, completion with context).
3. Negative feedback and rapid rejection.
4. Diversity and novelty.
5. Playback quality (startup delay, rebuffering, failures).

Do not merge these into watch-time alone. Use pairwise ranking only for candidates compared within the same observed session. Keep session-level train/validation splits to prevent leakage.

## 3A. Social discovery and global multi-provider ranking

Mobster ranks one merged candidate pool across providers rather than ranking each provider independently and then forcing a round-robin sequence. This allows a relevant candidate from any eligible source to compete on the same user-value features. A constrained re-ranker then limits repeated platforms, creators and topics while preserving the strongest available candidates. Provider order is retained only as a deterministic tie-break when candidates otherwise score equally; it does not force a round-robin mix.

For signed-in users, the private `GET /v1/me/following` endpoint returns only the account owner's followed public handles. The Android client refreshes a bounded cache asynchronously (15-minute freshness window); feed startup never waits for this request. Followed creator names and the existing device-local provider follow keys contribute a modest explicit social-context boost when candidate creator metadata matches. A matching follow is counted once even if both name and channel ID match. Choosing to open the system share sheet records a bounded, low-weight local share-intent signal; it is weaker than a like or save and is not treated as proof of universal quality. Missing matches have no effect. Blocked relationships are excluded from the endpoint response. The endpoint is private and never exposes the user's following list publicly. The backend follow-graph signal becomes available only after the Mobster API is deployed; local provider follows and share feedback work independently.

The ranker also accepts optional, bounded candidate metadata for friend shares/likes, content quality, playability and language fit. These fields are neutral when absent; Mobster must not invent social proof or quality labels. Friend-level signals must be derived only from Mobster-native, permissioned interactions and only after an appropriate privacy design and disclosure. Do not import private activity from third-party platforms.

## 4. Candidate generation and ranking pipeline

1. **Eligibility:** public, permitted, non-DRM sources; apply block, privacy, age/safety and moderation rules before ranking.
2. **Candidate generation:** subscriptions, followed creators, recent topic interests, search intent, popular/trending, and exploratory sources. Provider failures are isolated.
3. **Deduplication:** canonical URL/video ID and near-duplicate title/creator checks.
4. **Feature building:** query match, creator/topic affinity, freshness, quality metadata, language, duration, prior exposure, user feedback and source reliability.
5. **Scoring:** blend a transparent cold-start baseline with a lightweight on-device learner. Use per-surface weights for Home and Shorts.
6. **Re-ranking:** enforce creator, topic and platform diversity without destroying relevance.
7. **Playback-aware ordering:** do not put a low-quality stream first solely because it is popular. Prefer candidates with known playable formats and good recent startup reliability.
8. **Feedback:** record bounded, privacy-aware events and learn incrementally. Keep user controls authoritative.

## 5. Personalization and exploration

- Keep the existing user-facing personalization strength (0–100) as the explicit control over the relevance/exploration blend.
- Default to a moderate setting; do not silently increase it.
- Maintain separate positive and negative interest vectors. A dislike must not become a positive topic match.
- Use recency decay for inferred interests; explicit “not interested” and block preferences persist until reversed.
- Explore new creators/topics with a small, bounded share of eligible feed slots. Increase exploration when confidence is low, not when a user appears vulnerable or tired.
- Never infer sensitive traits (health, religion, politics, sexuality, ethnicity) for ranking. Do not build sensitive-interest profiles.
- Do not use contact books, precise location, microphone, camera, or notification content to infer interests.

## 5A. Continual on-device learning lifecycle

The current implementation uses a bounded, per-surface pairwise learner:

1. Android stores a capped local event history and the latest accepted Home/Shorts weight snapshots in app-private preferences.
2. Home and Shorts feed requests pass their own bounded feedback window and saved model into the Python ranker. The same request ranks candidates using the current champion, then returns a candidate model snapshot for local persistence.
3. When new feedback arrives, the learner refits against the full bounded event window, combining new one-sided feedback with earlier examples instead of requiring every small batch to contain both likes and dislikes.
4. Event-time watermarks prevent refitting unchanged data on every refresh. Candidate weights are fitted from a transparent baseline and evaluated against the incumbent, avoiding cumulative gradient drift.
5. Explicit preference-state changes (like/dislike switches, unlike, unsave, not-interested undo and satisfaction undo) are replayed from event state. If a reversal leaves too little evidence, stale learned preferences are reset to the installed reference model or transparent baseline.
6. Home and Shorts have independent weights. Weight values, feature keys, event history and persisted model are bounded. Promotion requires at least four positive and four negative examples so both training and holdout partitions contain both labels.

This is continual model learning, **not self-modifying application code**. The learner cannot rewrite its own source, change permissions, or ship itself. It adjusts ranking weights only. The runtime performs a conservative local champion/challenger check: it partitions the bounded examples by label into earlier training data and a later holdout, fits the challenger only on training data, and compares weighted pairwise logistic loss and accuracy on held-out examples. Promotion requires at least a 0.005 absolute reduction in held-out logistic loss without reducing held-out pairwise accuracy. Otherwise the incumbent remains active and rejected candidate weights are discarded; an explicit preference reversal can reset stale weights to the installed reference model or baseline. Bounded evaluation counters and event watermarks may be retained.

This is a small-sample guardrail, not a statistically powered experiment or a guarantee of real-world quality. There is no randomized online A/B assignment, confidence-interval-based promotion, or cross-device aggregation of raw events; those remain future work. Optional cross-device champion sharing is a separate explicit-consent feature described below. Do not claim clinical, neuroscientific, or statistically proven optimization. Explicit “Helpful” / “Not helpful” controls exist on Home and Shorts, and tapping the active choice again records an undo. These signals are local and reversible.


## 5B. Cross-device model sync (explicit opt-in)

Cross-device sync is disabled by default and is available only to a signed-in Mobster account after the user enables it in Me → Personalization. Consent is account-level and bound to the current Mobster UID. A newly signed-in device refreshes that account-level choice and imports the model only when consent is enabled. Revocation is represented by a model-free server tombstone so other devices do not mistake an opt-out for first-time setup. Signing out or switching accounts makes the local consent flag inapplicable to the other account.

Only bounded weights for non-identifying aggregate features and aggregate training/evaluation counters are uploaded. Lexical feature keys derived from titles, creators, platforms or individual interests are stripped before upload and remain device-local; imported aggregate weights merge without replacing each device's private lexical weights. Raw watch events, searches, URLs, titles, creator names, and history are not sent by this sync path. The backend validates the model schema and numeric bounds, stores it in a server-only Firestore collection, and returns it only to the authenticated owner. Disabling sync immediately stops local uploads, records a local revocation block, and requests deletion of the cloud snapshot. If offline, the app retains a pending deletion and retries it on a later connected app session. A model-free server tombstone propagates the account-level opt-out to other devices.

A device imports a newer cloud champion as its local incumbent and resets device-specific event watermarks. It then evaluates any local challenger against that imported incumbent before replacing it. The optional network sync runs outside the feed's critical loading path and is throttled; feed discovery and playback continue locally if the API is unavailable. Sync is model-snapshot sharing, not federated learning or raw-event aggregation.

## 6. Session intent and healthy stopping

Offer optional intents such as:
- Quick break
- Catch up with followed creators
- Learn about a topic
- Explore something new

A session intent changes ranking and layout, not access or permissions. If the user sets a time reminder or session limit, respect it and provide a calm stopping point. No guilt copy, streak loss or repeated “are you sure?” prompts. Autoplay must be user-controllable and off where platform or user settings require it.

## 7. Notifications

Send notifications only for user-selected categories and meaningful events (e.g. followed creator posted, reply to the user's comment). Batch low-priority updates. Respect quiet hours, per-category controls, OS permission, and unsubscribe. No “you are missing out”, fabricated urgency, bait, or engagement-prediction push notifications.

## 8. Measurement: quality over compulsion

Primary metrics:
- User-reported satisfaction / usefulness.
- Saves, intentional opens and creator follows per eligible impression.
- Search success and time-to-find (lower is better).
- First-frame latency, playback failure rate and rebuffer ratio.
- Repeat visits on a voluntary basis, with cohort retention as a secondary outcome.
- Diversity: distinct creators/topics/platforms consumed without sacrificing relevance.
- Negative feedback, hide/report rates, and notification opt-outs.

Guardrail metrics:
- Excessive session length without explicit user intent.
- Rapid-swipe sequences, repeated accidental autoplay, late-night notification complaints.
- Hide/dislike/report rates, creator concentration, content duplication.
- Battery, data consumption, crash rate, startup latency and memory pressure.

A change ships only if it improves satisfaction or task success without materially worsening guardrails. Run randomized experiments with consent, minimum sample sizes, pre-registered metrics and holdout cohorts. Do not experiment on sensitive groups or target vulnerable users.

## 9. Privacy, explainability and user controls

- Local-first learning by default. Cloud sync of history/engagement only with explicit consent.
- Provide “Why am I seeing this?”, “Not interested”, “Hide creator”, “Reset recommendations”, and personalization-strength controls.
- Keep raw event logs bounded; minimize retention and avoid storing unnecessary full URLs where a stable content ID suffices.
- Do not send provider cookies, auth tokens or private browsing data into the ranker.
- Provide an option to browse chronologically or by subscriptions without personalization.
- User actions override inferred model predictions.

## 10. Rollout plan

**Phase A — instrumentation audit**
- Validate impression deduplication, watch checkpoints, explicit feedback, undo semantics and Home/Shorts separation.
- Add playback-quality events and explicit satisfaction feedback without increasing data collection unnecessarily.

**Phase B — offline evaluation**
- Build time-ordered, session-separated datasets.
- Compare baseline, current pairwise learner and diversity-aware re-ranker.
- Report NDCG@K / pairwise accuracy alongside satisfaction proxies, diversity, negative feedback and playback metrics.

**Phase C — guarded online evaluation**
- Small opt-in cohort; retain a control group and rollback switch.
- Evaluate satisfaction, search success and quality guardrails.
- No optimization against raw session length.

**Phase D — cross-device learning**
- Only after consent, API contract, deletion/export controls, security review and retention policy are in place.

## 11. Current implementation truth

The repository already contains an on-device pairwise ranker, separate Home/Shorts surfaces, explicit like/dislike/save/not-interested signals, a personalization-strength control, exposure decay, creator/topic fatigue and diversity re-ranking. It also has a reference-model distillation path for *actual observed* VidMate ordering.

This document is the target design and evaluation contract. It does not claim that every feature above is implemented, clinically validated, or experimentally proven. The VidMate private ranking formula is not known; Mobster must not claim to have recovered it.

## 12. Continual learning and safe model updates

Mobster's on-device learner uses an incremental feedback loop:

1. The Android client stores bounded feedback events locally.
2. Home and Shorts build separate training examples from their own events.
3. The Python ranker updates a sparse pairwise model only when a surface has at least two positive and two negative examples.
4. Each surface stores an event-time watermark. Already-consumed events are not trained repeatedly on every refresh; an undersized batch is retained for reconsideration when more feedback arrives.
5. Updated weights are clamped, size-limited and persisted in Android SharedPreferences on that device.
6. The next feed request supplies those weights as the learner's starting point. New local feedback incrementally adjusts them.
7. If evidence is insufficient, the last model or transparent baseline remains active.

The local model retains bounded lexical feature weights and per-device training watermarks. With explicit account-level consent only, a filtered snapshot of non-identifying aggregate feature weights and aggregate evaluation counters can be shared through the versioned Mobster API. Lexical keys derived from titles, creators, platforms or individual interests are stripped before upload; the backend independently rejects those keys. Raw feedback remains in the local event store and is never uploaded. Imported aggregate weights merge with device-local lexical weights.

This is bounded continual learning, not autonomous source-code modification or unrestricted self-training. The current local holdout evaluator is a conservative small-sample guardrail, not a statistically powered production evaluation. Randomized online experiments, confidence intervals and cross-device event aggregation remain future work. Updates are bounded and reversible through preference-state changes and model rollback.
