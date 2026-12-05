-- Ensure the auto-publication receipt trigger observes publication_state changes made by the BEFORE trigger.
BEGIN;

DROP TRIGGER IF EXISTS content_record_auto_publication ON content_item;
CREATE TRIGGER content_record_auto_publication
AFTER UPDATE ON content_item
FOR EACH ROW
WHEN (OLD.publication_state = 'draft' AND NEW.publication_state = 'published')
EXECUTE FUNCTION fluxhub_record_auto_published_asset();

COMMIT;
