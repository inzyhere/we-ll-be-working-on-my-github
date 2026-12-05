-- Independent moderator decisions for social-post content safety.
BEGIN;

CREATE TABLE IF NOT EXISTS social_post_moderation_review (
    review_id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES social_post(post_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    reviewer_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id),
    decision TEXT NOT NULL CHECK (decision IN ('approved','limited','removed')),
    review_note TEXT NOT NULL DEFAULT '' CHECK (length(review_note) <= 2000),
    reviewed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS social_post_moderation_review_recent_idx
    ON social_post_moderation_review (post_id, reviewed_at DESC);

CREATE INDEX IF NOT EXISTS social_post_moderation_pending_idx
    ON content_item (created_at ASC, content_id ASC)
    WHERE source_type = 'social_post'
      AND moderation_state = 'pending'
      AND publication_state = 'published'
      AND deleted_at IS NULL;

COMMIT;
