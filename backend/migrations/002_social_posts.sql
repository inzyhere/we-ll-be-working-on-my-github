-- Social publishing records. A feed projection lives in content_item with
-- source_type='social_post'; attachment_content_id points to the verified asset.
BEGIN;

CREATE TABLE IF NOT EXISTS social_post (
    post_id UUID PRIMARY KEY REFERENCES content_item(content_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    post_type TEXT NOT NULL CHECK (post_type IN ('text','image','video','audio')),
    body_text TEXT NOT NULL DEFAULT '' CHECK (length(body_text) <= 10000),
    attachment_content_id UUID REFERENCES content_item(content_id) ON DELETE RESTRICT,
    visibility TEXT NOT NULL CHECK (visibility IN ('public','followers','private')),
    publication_state TEXT NOT NULL DEFAULT 'published'
        CHECK (publication_state IN ('published','withdrawn')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    withdrawn_at TIMESTAMPTZ,
    CHECK (
        (post_type = 'text' AND attachment_content_id IS NULL
         AND length(trim(body_text)) > 0)
        OR
        (post_type IN ('image','video','audio') AND attachment_content_id IS NOT NULL)
    ),
    CHECK ((publication_state = 'withdrawn') = (withdrawn_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS social_post_creator_recent_idx
    ON social_post (creator_account_id, created_at DESC, post_id DESC);

CREATE INDEX IF NOT EXISTS social_post_public_recent_idx
    ON social_post (created_at DESC, post_id DESC)
    WHERE visibility = 'public' AND publication_state = 'published';

COMMIT;
