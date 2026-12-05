-- Index the scan-completion gate used by metadata outbox claiming.
BEGIN;

CREATE INDEX IF NOT EXISTS fluxhub_upload_outbox_completed_scan_idx
    ON fluxhub_upload_outbox (upload_id)
    WHERE event_type = 'scan_file' AND state = 'completed';

COMMIT;
