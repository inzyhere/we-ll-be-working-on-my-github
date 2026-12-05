-- Enforce one unresolved rights declaration per catalogue asset.
BEGIN;

CREATE UNIQUE INDEX IF NOT EXISTS content_asset_one_pending_rights_idx
    ON content_asset_rights_declaration (content_id)
    WHERE review_state = 'pending';

COMMIT;
