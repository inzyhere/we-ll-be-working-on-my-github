-- Automatically publish public catalogue assets when every independent gate is satisfied.
-- Rights declarations and moderation reviews remain explicit; this trigger only removes
-- the separate manual publish action after those gates have passed.
BEGIN;

CREATE OR REPLACE FUNCTION fluxhub_auto_publish_ready_catalogue_asset()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.source_type = 'catalogue_asset'
       AND NEW.publication_state = 'draft'
       AND NEW.visibility = 'public'
       AND NEW.deleted_at IS NULL
       AND NEW.rights_state = 'cleared'
       AND NEW.moderation_state = 'approved'
       AND NEW.safety_state = 'clean'
       AND NEW.availability_state = 'available' THEN
        NEW.publication_state := 'published';
        NEW.published_at := COALESCE(NEW.published_at, now());
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS content_auto_publish_ready_asset ON content_item;
CREATE TRIGGER content_auto_publish_ready_asset
BEFORE UPDATE OF rights_state, moderation_state, safety_state, availability_state
ON content_item
FOR EACH ROW
EXECUTE FUNCTION fluxhub_auto_publish_ready_catalogue_asset();

CREATE OR REPLACE FUNCTION fluxhub_record_auto_published_asset()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.source_type = 'catalogue_asset'
       AND OLD.publication_state = 'draft'
       AND NEW.publication_state = 'published'
       AND NEW.visibility = 'public'
       AND NEW.deleted_at IS NULL
       AND NEW.rights_state = 'cleared'
       AND NEW.moderation_state = 'approved'
       AND NEW.safety_state = 'clean'
       AND NEW.availability_state = 'available'
       AND (
           OLD.rights_state <> 'cleared'
           OR OLD.moderation_state <> 'approved'
           OR OLD.safety_state <> 'clean'
           OR OLD.availability_state <> 'available'
       ) THEN
        INSERT INTO content_asset_publication
            (content_id, creator_account_id, idempotency_key, request_sha256, published_at)
        VALUES (
            NEW.content_id,
            NEW.creator_account_id,
            'auto:' || NEW.content_id::text,
            decode(
                md5(NEW.content_id::text) ||
                md5('udm-auto-publish:' || NEW.content_id::text),
                'hex'
            ),
            COALESCE(NEW.published_at, now())
        )
        ON CONFLICT DO NOTHING;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS content_record_auto_publication ON content_item;
CREATE TRIGGER content_record_auto_publication
AFTER UPDATE OF publication_state ON content_item
FOR EACH ROW
EXECUTE FUNCTION fluxhub_record_auto_published_asset();

COMMIT;
