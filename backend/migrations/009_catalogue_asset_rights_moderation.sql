-- Generic rights and moderation lifecycle for uploaded catalogue assets.
BEGIN;

CREATE TABLE IF NOT EXISTS content_asset_rights_declaration (
    declaration_id UUID PRIMARY KEY,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    declaration_version INTEGER NOT NULL CHECK (declaration_version > 0),
    rights_basis TEXT NOT NULL CHECK (rights_basis IN (
        'owns','authorized','licensed','public_domain','permission','disputed','unknown','other'
    )),
    rights_detail TEXT NOT NULL DEFAULT '' CHECK (length(rights_detail) <= 2000),
    statement_version TEXT NOT NULL CHECK (length(statement_version) BETWEEN 1 AND 64),
    attested BOOLEAN NOT NULL CHECK (attested = TRUE),
    idempotency_key TEXT NOT NULL CHECK (length(idempotency_key) BETWEEN 16 AND 128),
    request_sha256 BYTEA NOT NULL CHECK (octet_length(request_sha256) = 32),
    review_state TEXT NOT NULL DEFAULT 'pending'
        CHECK (review_state IN ('pending','accepted','rejected','superseded')),
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ,
    reviewer_account_id UUID REFERENCES fluxhub_account(account_id),
    review_note TEXT NOT NULL DEFAULT '' CHECK (length(review_note) <= 2000),
    UNIQUE (content_id, declaration_version),
    UNIQUE (creator_account_id, idempotency_key),
    CHECK ((review_state = 'pending' AND reviewed_at IS NULL AND reviewer_account_id IS NULL)
        OR (review_state <> 'pending' AND reviewed_at IS NOT NULL AND reviewer_account_id IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS content_asset_rights_pending_idx
    ON content_asset_rights_declaration (submitted_at, declaration_id)
    WHERE review_state = 'pending';

CREATE INDEX IF NOT EXISTS content_asset_rights_creator_idx
    ON content_asset_rights_declaration (creator_account_id, submitted_at DESC);

CREATE TABLE IF NOT EXISTS content_asset_moderation_review (
    review_id UUID PRIMARY KEY,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    reviewer_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id),
    decision TEXT NOT NULL CHECK (decision IN ('approved','limited','removed')),
    review_note TEXT NOT NULL DEFAULT '' CHECK (length(review_note) <= 2000),
    reviewed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS content_asset_moderation_recent_idx
    ON content_asset_moderation_review (content_id, reviewed_at DESC);

CREATE INDEX IF NOT EXISTS content_asset_moderation_pending_idx
    ON content_item (created_at, content_id)
    WHERE source_type = 'catalogue_asset'
      AND publication_state = 'draft'
      AND moderation_state = 'pending'
      AND safety_state = 'clean'
      AND deleted_at IS NULL;

COMMIT;
