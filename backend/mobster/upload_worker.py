"""Worker-side operations for upload verification and file-safety assessment.

Workers run in a trusted backend environment. Untrusted files must never be executed
on the application host. Scanner failures and stale hash bindings are never clean.
"""
import json
import re
import uuid
from datetime import timedelta


_SHA256 = re.compile(r"^[0-9a-f]{64}$")


class UploadWorkError(Exception):
    pass


class PostgresUploadWorker:
    def __init__(self, connection):
        self.connection = connection

    def claim_ready(self, worker_id, *, limit=10, lease_seconds=120):
        if not isinstance(worker_id, str) or not 1 <= len(worker_id) <= 128:
            raise ValueError("worker_id must be 1 to 128 characters")
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 50:
            raise ValueError("limit must be between 1 and 50")
        if not isinstance(lease_seconds, int) or isinstance(lease_seconds, bool) or not 15 <= lease_seconds <= 900:
            raise ValueError("lease_seconds must be between 15 and 900")
        with self.connection.cursor() as cur:
            cur.execute(
                """WITH ready AS (
                       SELECT outbox_id
                       FROM fluxhub_upload_outbox
                       WHERE (
                           (state IN ('pending','failed') AND available_at <= now())
                           OR (state = 'processing' AND lease_until < now())
                       )
                       ORDER BY available_at ASC, created_at ASC
                       FOR UPDATE SKIP LOCKED
                       LIMIT %s
                   )
                   UPDATE fluxhub_upload_outbox o
                   SET state = 'processing', attempts = attempts + 1,
                       lease_owner = %s,
                       lease_until = now() + (%s * interval '1 second')
                   FROM ready
                   WHERE o.outbox_id = ready.outbox_id
                   RETURNING o.outbox_id, o.upload_id, o.content_id,
                             o.event_type, o.payload, o.attempts, o.lease_until""",
                (limit, worker_id, lease_seconds),
            )
            rows = cur.fetchall()
        return {
            "items": [
                {
                    "outboxId": str(row[0]),
                    "uploadId": str(row[1]),
                    "contentId": str(row[2]),
                    "eventType": row[3],
                    "payload": row[4] if isinstance(row[4], dict) else json.loads(row[4]),
                    "attempts": row[5],
                    "leaseUntil": row[6].isoformat(),
                }
                for row in rows
            ]
        }

    def renew_lease(self, outbox_id, worker_id, *, lease_seconds=120):
        try:
            outbox_id = str(uuid.UUID(str(outbox_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid outbox ID is required")
        if not isinstance(worker_id, str) or not 1 <= len(worker_id) <= 128:
            raise ValueError("worker_id is required")
        if not isinstance(lease_seconds, int) or isinstance(lease_seconds, bool) or not 15 <= lease_seconds <= 900:
            raise ValueError("lease_seconds must be between 15 and 900")
        with self.connection.cursor() as cur:
            cur.execute(
                """UPDATE fluxhub_upload_outbox
                   SET lease_until = now() + (%s * interval '1 second')
                   WHERE outbox_id = %s AND state = 'processing'
                     AND lease_owner = %s AND lease_until > now()
                   RETURNING lease_until""",
                (lease_seconds, outbox_id, worker_id),
            )
            row = cur.fetchone()
        if not row:
            raise UploadWorkError("worker does not own an active lease")
        return {"outboxId": outbox_id, "leaseUntil": row[0].isoformat()}

    def complete_metadata(self, outbox_id, worker_id, *, duration_ms=0,
                           language=None, has_thumbnail=False):
        try:
            outbox_id = str(uuid.UUID(str(outbox_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid outbox ID is required")
        if not isinstance(worker_id, str) or not 1 <= len(worker_id) <= 128:
            raise ValueError("worker_id is required")
        if not isinstance(duration_ms, int) or isinstance(duration_ms, bool) or not 0 <= duration_ms <= 604800000:
            raise ValueError("duration_ms must be between 0 and seven days")
        if language is not None and (
            not isinstance(language, str) or len(language) > 32
        ):
            raise ValueError("language must be at most 32 characters")
        if not isinstance(has_thumbnail, bool):
            raise ValueError("has_thumbnail must be boolean")
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT o.content_id, o.event_type, o.state, o.lease_owner,
                          o.lease_until, u.content_id
                   FROM fluxhub_upload_outbox o
                   JOIN fluxhub_upload_session u
                     ON u.upload_id = o.upload_id AND u.content_id = o.content_id
                   WHERE o.outbox_id = %s
                   FOR UPDATE OF o, u""",
                (outbox_id,),
            )
            row = cur.fetchone()
            if not row:
                raise UploadWorkError("upload work item not found")
            content_id, event_type, state, lease_owner, lease_until, session_content_id = row
            if event_type != "extract_metadata":
                raise UploadWorkError("work item is not metadata extraction")
            if state != "processing" or lease_owner != worker_id or lease_until is None:
                raise UploadWorkError("worker does not own the active work lease")
            from datetime import datetime, timezone
            if lease_until <= datetime.now(timezone.utc):
                raise UploadWorkError("worker lease has expired")
            if session_content_id != content_id:
                raise UploadWorkError("metadata work is not bound to its verified asset")
            cur.execute(
                """UPDATE content_item
                   SET duration_ms = %s, language = %s, has_thumbnail = %s,
                       updated_at = now()
                   WHERE content_id = %s AND publication_state = 'draft'""",
                (duration_ms, language, has_thumbnail, content_id),
            )
            if cur.rowcount != 1:
                raise UploadWorkError("draft asset is missing or no longer editable")
            cur.execute(
                """UPDATE fluxhub_upload_outbox
                   SET state = 'completed', completed_at = now(),
                       lease_owner = NULL, lease_until = NULL, last_error_code = NULL
                   WHERE outbox_id = %s""",
                (outbox_id,),
            )
        return {"outboxId": outbox_id, "contentId": str(content_id), "state": "completed"}

    def complete_scan(self, outbox_id, worker_id, *, scanner_name, scanner_version,
                      verdict, findings, sha256):
        try:
            outbox_id = str(uuid.UUID(str(outbox_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid outbox ID is required")
        if not isinstance(worker_id, str) or not 1 <= len(worker_id) <= 128:
            raise ValueError("worker_id is required")
        if not isinstance(scanner_name, str) or not 1 <= len(scanner_name) <= 100:
            raise ValueError("scanner_name is required")
        if not isinstance(scanner_version, str) or not 1 <= len(scanner_version) <= 100:
            raise ValueError("scanner_version is required")
        if verdict not in {"clean", "suspicious", "malicious", "error"}:
            raise ValueError("unsupported scanner verdict")
        if not isinstance(findings, dict) or len(json.dumps(findings)) > 16000:
            raise ValueError("findings must be a JSON object no larger than 16 KB")
        if not isinstance(sha256, str) or not _SHA256.fullmatch(sha256.lower()):
            raise ValueError("sha256 must contain 64 hexadecimal characters")
        sha256 = sha256.lower()

        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT o.upload_id, o.content_id, o.event_type,
                          u.verified_sha256, o.state, o.lease_owner,
                          o.lease_until, u.content_id
                   FROM fluxhub_upload_outbox o
                   JOIN fluxhub_upload_session u
                     ON u.upload_id = o.upload_id AND u.content_id = o.content_id
                   WHERE o.outbox_id = %s
                   FOR UPDATE OF o, u""",
                (outbox_id,),
            )
            row = cur.fetchone()
            if not row:
                raise UploadWorkError("upload work item not found")
            upload_id, content_id, event_type, expected_hash, state, lease_owner, lease_until, session_content_id = row
            if event_type != "scan_file":
                raise UploadWorkError("work item is not a file-safety scan")
            if state != "processing" or lease_owner != worker_id or lease_until is None:
                raise UploadWorkError("worker does not own the active work lease")
            if session_content_id != content_id:
                raise UploadWorkError("upload work is not bound to its verified asset")
            from datetime import datetime, timezone
            if lease_until <= datetime.now(timezone.utc):
                raise UploadWorkError("worker lease has expired")
            if not expected_hash or expected_hash.strip().lower() != sha256:
                cur.execute(
                    """UPDATE content_item SET safety_state = 'stale', updated_at = now()
                       WHERE content_id = %s""",
                    (content_id,),
                )
                cur.execute(
                    """UPDATE fluxhub_upload_outbox
                       SET state = 'failed', lease_owner = NULL, lease_until = NULL,
                           available_at = now() + interval '5 minutes',
                           last_error_code = 'scan_hash_mismatch'
                       WHERE outbox_id = %s""",
                    (outbox_id,),
                )
                return {"outboxId": outbox_id, "safetyState": "stale", "retryScheduled": True}

            assessment_id = str(uuid.uuid4())
            cur.execute(
                """INSERT INTO content_safety_assessment
                   (assessment_id, content_id, sha256, scanner_name, scanner_version,
                    verdict, findings)
                   VALUES (%s,%s,%s,%s,%s,%s,%s::jsonb)""",
                (assessment_id, content_id, sha256, scanner_name, scanner_version,
                 verdict, json.dumps(findings)),
            )
            if verdict == "clean":
                safety_state = "clean"
            elif verdict in {"suspicious", "malicious"}:
                safety_state = "quarantined"
            else:
                safety_state = "failed"
            cur.execute(
                """UPDATE content_item SET safety_state = %s, updated_at = now()
                   WHERE content_id = %s""",
                (safety_state, content_id),
            )
            if verdict == "error":
                cur.execute(
                    """UPDATE fluxhub_upload_outbox
                       SET state = 'failed', lease_owner = NULL, lease_until = NULL,
                           available_at = now() + interval '5 minutes',
                           last_error_code = 'scanner_error'
                       WHERE outbox_id = %s""",
                    (outbox_id,),
                )
            else:
                cur.execute(
                    """UPDATE fluxhub_upload_outbox
                       SET state = 'completed', completed_at = now(),
                           lease_owner = NULL, lease_until = NULL, last_error_code = NULL
                       WHERE outbox_id = %s""",
                    (outbox_id,),
                )
        return {
            "outboxId": outbox_id,
            "contentId": str(content_id),
            "assessmentId": assessment_id,
            "safetyState": safety_state,
            "retryScheduled": verdict == "error",
        }
