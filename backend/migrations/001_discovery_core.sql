-- FluxHub PostgreSQL baseline: accounts, public catalogue and discovery persistence.
-- Apply once through the backend migration runner; do not execute from the Android app.
BEGIN;

CREATE TABLE IF NOT EXISTS fluxhub_account (
    account_id UUID PRIMARY KEY,
    username TEXT NOT NULL CHECK (username = lower(username)),
    account_status TEXT NOT NULL DEFAULT 'active'
        CHECK (account_status IN ('active','suspended','deleted')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS fluxhub_account_username_idx
    ON fluxhub_account (username);

CREATE TABLE IF NOT EXISTS content_item (
    content_id UUID PRIMARY KEY,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id),
    source_type TEXT NOT NULL DEFAULT 'catalogue_asset'
        CHECK (source_type IN ('social_post','catalogue_asset')),
    media_type TEXT NOT NULL CHECK (media_type IN ('text','image','video','audio','file')),
    mime_type TEXT,
    title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 300),
    body_text TEXT,
    language TEXT,
    duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (duration_ms >= 0),
    has_thumbnail BOOLEAN NOT NULL DEFAULT FALSE,
    view_count BIGINT NOT NULL DEFAULT 0 CHECK (view_count >= 0),
    content_quality_score DOUBLE PRECISION NOT NULL DEFAULT 0,
    playability_score DOUBLE PRECISION NOT NULL DEFAULT 0,
    is_short BOOLEAN NOT NULL DEFAULT FALSE,
    visibility TEXT NOT NULL DEFAULT 'private'
        CHECK (visibility IN ('public','unlisted','private')),
    publication_state TEXT NOT NULL DEFAULT 'draft'
        CHECK (publication_state IN ('draft','published','removed')),
    rights_state TEXT NOT NULL DEFAULT 'pending'
        CHECK (rights_state IN ('pending','cleared','restricted')),
    moderation_state TEXT NOT NULL DEFAULT 'pending'
        CHECK (moderation_state IN ('pending','approved','limited','removed')),
    safety_state TEXT NOT NULL DEFAULT 'pending'
        CHECK (safety_state IN ('pending','clean','quarantined','failed','stale')),
    availability_state TEXT NOT NULL DEFAULT 'unavailable'
        CHECK (availability_state IN ('available','unavailable','deleted')),
    published_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CHECK ((publication_state <> 'published') OR published_at IS NOT NULL)
);

CREATE INDEX IF NOT EXISTS content_public_feed_idx
    ON content_item (published_at DESC, content_id DESC)
    WHERE visibility = 'public'
      AND publication_state = 'published'
      AND rights_state = 'cleared'
      AND moderation_state = 'approved'
      AND safety_state = 'clean'
      AND availability_state = 'available'
      AND deleted_at IS NULL;

CREATE INDEX IF NOT EXISTS content_creator_feed_idx
    ON content_item (creator_account_id, published_at DESC, content_id DESC);

CREATE TABLE IF NOT EXISTS content_topic (
    topic_id UUID PRIMARY KEY,
    canonical_keyword TEXT NOT NULL UNIQUE,
    display_label TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS content_item_topic (
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    topic_id UUID NOT NULL REFERENCES content_topic(topic_id) ON DELETE CASCADE,
    PRIMARY KEY (content_id, topic_id)
);

CREATE INDEX IF NOT EXISTS content_topic_reverse_idx
    ON content_item_topic (topic_id, content_id);

CREATE TABLE IF NOT EXISTS account_follow (
    follower_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    followed_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (follower_account_id, followed_account_id),
    CHECK (follower_account_id <> followed_account_id)
);

CREATE INDEX IF NOT EXISTS account_follow_reverse_idx
    ON account_follow (followed_account_id, follower_account_id);

CREATE TABLE IF NOT EXISTS account_block (
    blocker_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    blocked_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (blocker_account_id, blocked_account_id),
    CHECK (blocker_account_id <> blocked_account_id)
);

CREATE TABLE IF NOT EXISTS feed_session (
    feed_session_id UUID PRIMARY KEY,
    account_id UUID REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    token_sha256 BYTEA NOT NULL UNIQUE CHECK (octet_length(token_sha256) = 32),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS feed_session_account_idx
    ON feed_session (account_id, expires_at DESC);

CREATE TABLE IF NOT EXISTS feed_session_item (
    feed_session_id UUID NOT NULL REFERENCES feed_session(feed_session_id) ON DELETE CASCADE,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    first_served_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_served_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    served_count INTEGER NOT NULL DEFAULT 1 CHECK (served_count > 0),
    PRIMARY KEY (feed_session_id, content_id)
);

CREATE INDEX IF NOT EXISTS feed_session_item_content_idx
    ON feed_session_item (content_id, last_served_at DESC);

CREATE TABLE IF NOT EXISTS feed_event (
    event_row_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    feed_session_id UUID NOT NULL REFERENCES feed_session(feed_session_id) ON DELETE CASCADE,
    event_id TEXT NOT NULL CHECK (length(event_id) BETWEEN 8 AND 128),
    account_id UUID REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    event_type TEXT NOT NULL CHECK (event_type IN (
        'impression','watch_start','watch_duration','watch_complete','replay',
        'like','unlike','dislike','undislike','save','unsave',
        'image_open','image_view_duration','image_zoom','image_close',
        'text_open','text_view_duration','text_expand',
        'swipe_away','not_interested','undo_not_interested','share','satisfied'
    )),
    occurred_at TIMESTAMPTZ NOT NULL,
    watched_duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (watched_duration_ms BETWEEN 0 AND 86400000),
    active_duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (active_duration_ms BETWEEN 0 AND 86400000),
    position INTEGER NOT NULL DEFAULT 0 CHECK (position BETWEEN 0 AND 10000),
    surface TEXT NOT NULL DEFAULT 'home' CHECK (surface IN ('home','topic','search','creator','shorts')),
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (feed_session_id, event_id)
);

CREATE INDEX IF NOT EXISTS feed_event_account_recent_idx
    ON feed_event (account_id, occurred_at DESC, event_row_id DESC);

CREATE INDEX IF NOT EXISTS feed_event_session_recent_idx
    ON feed_event (feed_session_id, occurred_at DESC, event_row_id DESC);

CREATE TABLE IF NOT EXISTS feed_item_feedback (
    account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    feedback_type TEXT NOT NULL CHECK (feedback_type IN ('like','dislike','save','not_interested')),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    last_event_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, content_id, feedback_type)
);

CREATE INDEX IF NOT EXISTS feed_feedback_exclusion_idx
    ON feed_item_feedback (account_id, content_id)
    WHERE is_active = TRUE AND feedback_type IN ('dislike','not_interested');

CREATE TABLE IF NOT EXISTS fluxhub_schema_migration (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO fluxhub_schema_migration(version) VALUES (1)
ON CONFLICT (version) DO NOTHING;

COMMIT;
