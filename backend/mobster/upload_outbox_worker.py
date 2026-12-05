"""Fail-closed processor for durable upload safety jobs.

This module deliberately does not provide a fake scanner. A production scanner
must implement scan(storage, object_key, expected_sha256) and return independently
verified hash-bound evidence before an asset can become safety-clean.
"""
from __future__ import annotations

import json
import logging
import re
import uuid
from datetime import timedelta


_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_VERDICTS = {"clean", "suspicious", "malicious", "error"}


class ScannerUnavailable(RuntimeError):
    pass


class InvalidScanEvidence(RuntimeError):
    pass


class UploadOutboxWorker:
    def __init__(self, connection_factory, storage, scanner=None, metadata_extractor=None, *,
                 worker_id=None, lease_seconds=120, max_backoff_seconds=3600, max_attempts=8):
        if not callable(connection_factory):
            raise ValueError("connection_factory is required")
        if storage is None:
            raise ValueError("storage adapter is required")
        self.connection_factory = connection_factory
        self.storage = storage
        self.scanner = scanner
        self.metadata_extractor = metadata_extractor
        self.worker_id = str(worker_id or uuid.uuid4())
        self.lease_seconds = max(30, min(int(lease_seconds), 900))
        self.max_backoff_seconds = max(60, int(max_backoff_seconds))
        self.max_attempts = max(1, min(int(max_attempts), 50))

    def _promotion_available(self):
        return all(callable(getattr(self.storage, name, None)) for name in (
            "promote_object", "get_object_version", "delete_object",
        ))

    def _claim(self, connection, event_type='scan_file'):
        with connection.cursor() as cur:
            cur.execute(
                """WITH candidate AS (
                       SELECT outbox_id
                       FROM fluxhub_upload_outbox
                       WHERE event_type = %s
                         AND attempts < %s
                         AND available_at <= now()
                         AND (event_type <> 'extract_metadata' OR EXISTS (
                               SELECT 1
                               FROM fluxhub_upload_outbox scan
                               JOIN content_item scanned ON scanned.content_id = scan.content_id
                               WHERE scan.upload_id = fluxhub_upload_outbox.upload_id
                                 AND scan.event_type = 'scan_file'
                                 AND scan.state = 'completed'
                                 AND scanned.safety_state = 'clean'
                         ))
                         AND (state IN ('pending','failed')
                              OR (state = 'processing' AND (lease_until IS NULL OR lease_until < now())))
                       ORDER BY available_at, created_at
                       FOR UPDATE SKIP LOCKED
                       LIMIT 1
                   )
                   UPDATE fluxhub_upload_outbox o
                   SET state = 'processing', attempts = attempts + 1,
                       lease_owner = %s,
                       lease_until = now() + (%s * interval '1 second'),
                       last_error_code = NULL
                   FROM candidate c
                   WHERE o.outbox_id = c.outbox_id
                   RETURNING o.outbox_id, o.upload_id, o.content_id,
                             o.payload, o.attempts""",
                (event_type, self.max_attempts, self.worker_id, self.lease_seconds),
            )
            return cur.fetchone()

    @staticmethod
    def _retry_delay(attempts, cap):
        return min(cap, 30 * (2 ** min(max(0, attempts - 1), 10)))

    def _defer(self, connection, job, error_code):
        attempts = int(job[4])
        terminal = attempts >= self.max_attempts
        delay = self._retry_delay(attempts, self.max_backoff_seconds)
        with connection.cursor() as cur:
            cur.execute(
                """UPDATE fluxhub_upload_outbox
                   SET state = 'failed',
                       available_at = CASE WHEN %s THEN 'infinity'::timestamptz
                                            ELSE now() + (%s * interval '1 second') END,
                       lease_owner = NULL, lease_until = NULL, last_error_code = %s
                   WHERE outbox_id = %s AND state = 'processing' AND lease_owner = %s""",
                (terminal, delay, error_code[:100], job[0], self.worker_id),
            )
        connection.commit()
        result = {"processed": True, "state": "terminal" if terminal else "deferred",
                  "reason": error_code}
        if not terminal:
            result["retryAfterSeconds"] = delay
        return result

    @staticmethod
    def _validate_evidence(evidence, expected_hash):
        if not isinstance(evidence, dict):
            raise InvalidScanEvidence("scanner_result_invalid")
        digest = evidence.get("sha256")
        name = evidence.get("scannerName")
        version = evidence.get("scannerVersion")
        verdict = evidence.get("verdict")
        if not isinstance(digest, str) or not _SHA256.fullmatch(digest):
            raise InvalidScanEvidence("scanner_hash_missing")
        if digest != expected_hash:
            raise InvalidScanEvidence("scanner_hash_mismatch")
        if not isinstance(name, str) or not name.strip() or len(name) > 100:
            raise InvalidScanEvidence("scanner_name_invalid")
        if not isinstance(version, str) or not version.strip() or len(version) > 100:
            raise InvalidScanEvidence("scanner_version_invalid")
        if verdict not in _VERDICTS:
            raise InvalidScanEvidence("scanner_verdict_invalid")
        findings = evidence.get("findings", {})
        try:
            encoded_findings = json.dumps(findings, separators=(",", ":"))
        except (TypeError, ValueError):
            raise InvalidScanEvidence("scanner_findings_invalid")
        if len(encoded_findings) > 16000:
            raise InvalidScanEvidence("scanner_findings_too_large")
        return digest, name.strip(), version.strip(), verdict, encoded_findings


    @staticmethod
    def _validate_metadata_result(result, expected_hash):
        if not isinstance(result, dict):
            raise InvalidScanEvidence("metadata_result_invalid")
        digest = result.get("sha256")
        if not isinstance(digest, str) or not _SHA256.fullmatch(digest):
            raise InvalidScanEvidence("metadata_hash_missing")
        if digest != expected_hash:
            raise InvalidScanEvidence("metadata_hash_mismatch")
        duration_ms = result.get("durationMs")
        if (not isinstance(duration_ms, int) or isinstance(duration_ms, bool)
                or duration_ms < 0 or duration_ms > 86_400_000):
            raise InvalidScanEvidence("metadata_duration_invalid")
        return duration_ms

    def process_metadata_one(self):
        """Process one metadata job using an explicitly configured trusted extractor.

        Extractors may return durationMs only. This intentionally avoids trusting
        client metadata or writing dimensions/codecs without schema-backed fields.
        """
        if self.metadata_extractor is None:
            return {"processed": False, "state": "unavailable",
                    "reason": "metadata_extractor_unavailable"}
        preflight = getattr(self.metadata_extractor, "preflight", None)
        if callable(preflight) and not preflight():
            return {"processed": False, "state": "unavailable",
                    "reason": "metadata_extractor_unavailable"}
        if not callable(getattr(self.storage, "get_object_version", None)):
            return {"processed": False, "state": "unavailable",
                    "reason": "storage_version_check_unavailable"}
        connection = self.connection_factory()
        try:
            job = self._claim(connection, event_type="extract_metadata")
            if not job:
                connection.commit()
                return {"processed": False, "state": "idle"}
            connection.commit()
            try:
                payload = job[3] if isinstance(job[3], dict) else json.loads(job[3] or "{}")
                payload_object_key = payload.get("objectKey")
                expected_hash = payload.get("sha256")
                if (not isinstance(payload_object_key, str)
                        or not payload_object_key.startswith("private/fluxhub/immutable/")
                        or not isinstance(expected_hash, str)
                        or not _SHA256.fullmatch(expected_hash)):
                    raise InvalidScanEvidence("metadata_job_invalid")
                with connection.cursor() as cur:
                    cur.execute(
                        """SELECT storage_object_key, object_version, verified_sha256
                           FROM fluxhub_upload_session
                           WHERE upload_id = %s AND content_id = %s AND state = 'verified'""",
                        (job[1], job[2]),
                    )
                    promoted = cur.fetchone()
                if not promoted:
                    raise InvalidScanEvidence("metadata_promoted_upload_missing")
                object_key, stored_version, stored_hash = promoted
                if (object_key != payload_object_key or stored_hash != expected_hash
                        or not isinstance(stored_version, str)
                        or payload.get("objectVersion") != stored_version):
                    raise InvalidScanEvidence("metadata_promoted_reference_mismatch")
                current_version = self.storage.get_object_version(object_key, expected_hash)
                if current_version != stored_version:
                    raise InvalidScanEvidence("metadata_object_version_changed")
                extractor = self.metadata_extractor
                if extractor is None:
                    raise ScannerUnavailable("metadata_extractor_unavailable")
                result = extractor.extract(
                    storage=self.storage, object_key=object_key,
                    expected_sha256=expected_hash, mime_type=payload.get("mimeType"),
                )
                # Passing expected_sha256 into an adapter is not proof that it
                # inspected the correct object; require its independently observed hash.
                duration_ms = self._validate_metadata_result(result, expected_hash)
                with connection.cursor() as cur:
                    cur.execute(
                        """UPDATE content_item
                           SET duration_ms = %s, updated_at = now()
                           WHERE content_id = %s AND source_type = 'catalogue_asset'
                             AND deleted_at IS NULL""",
                        (duration_ms, job[2]),
                    )
                    if cur.rowcount != 1:
                        raise InvalidScanEvidence("metadata_content_missing")
                    cur.execute(
                        """UPDATE fluxhub_upload_outbox
                           SET state = 'completed', completed_at = now(),
                               lease_owner = NULL, lease_until = NULL,
                               last_error_code = NULL
                           WHERE outbox_id = %s AND state = 'processing'
                             AND lease_owner = %s""",
                        (job[0], self.worker_id),
                    )
                connection.commit()
                return {"processed": True, "state": "completed",
                        "durationMs": duration_ms}
            except ScannerUnavailable:
                return self._defer(connection, job, "metadata_extractor_unavailable")
            except InvalidScanEvidence as exc:
                return self._defer(connection, job, str(exc))
            except Exception:
                connection.rollback()
                return self._defer(connection, job, "metadata_extraction_error")
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    def run_once(self):
        """Process at most one scan job and one metadata job.

        The worker remains fail-closed: absent adapters defer their jobs and
        never mark assets clean or fabricate metadata.
        """
        scan_result = self.process_one()
        metadata_result = self.process_metadata_one()
        return {"scan": scan_result, "metadata": metadata_result}

    def process_one(self):
        if self.scanner is None:
            return {"processed": False, "state": "unavailable",
                    "reason": "scanner_unavailable"}
        preflight = getattr(self.scanner, "preflight", None)
        if callable(preflight) and not preflight():
            return {"processed": False, "state": "unavailable",
                    "reason": "scanner_unavailable"}
        if not self._promotion_available():
            return {"processed": False, "state": "unavailable",
                    "reason": "storage_promotion_unavailable"}
        connection = self.connection_factory()
        try:
            job = self._claim(connection)
            if not job:
                connection.commit()
                return {"processed": False, "state": "idle"}
            connection.commit()
            try:
                payload = job[3] if isinstance(job[3], dict) else json.loads(job[3] or "{}")
                expected_hash = payload.get("sha256")
                object_key = payload.get("objectKey")
                if not isinstance(expected_hash, str) or not _SHA256.fullmatch(expected_hash):
                    raise InvalidScanEvidence("job_hash_invalid")
                if (not isinstance(object_key, str)
                        or not object_key.startswith("private/fluxhub/")
                        or object_key.startswith("private/fluxhub/immutable/")):
                    raise InvalidScanEvidence("job_object_key_invalid")
                source_version = payload.get("objectVersion")
                if not isinstance(source_version, str) or not source_version.startswith("sha256:" + expected_hash + ":"):
                    raise InvalidScanEvidence("job_object_version_invalid")
                if self.scanner is None:
                    raise ScannerUnavailable("scanner_unavailable")
                if not self._promotion_available():
                    raise ScannerUnavailable("storage_promotion_unavailable")
                promoted_key, promoted_version = self.storage.promote_object(
                    object_key, job[2], expected_hash, source_version,
                )
                if (not isinstance(promoted_key, str)
                        or not promoted_key.startswith("private/fluxhub/immutable/")
                        or not isinstance(promoted_version, str)
                        or not promoted_version.startswith("sha256:" + expected_hash + ":")):
                    raise InvalidScanEvidence("promoted_object_reference_invalid")
                evidence = self.scanner.scan(
                    storage=self.storage, object_key=promoted_key,
                    expected_sha256=expected_hash,
                )
                digest, name, version, verdict, findings = self._validate_evidence(
                    evidence, expected_hash
                )
                if verdict == "error":
                    delay = self._retry_delay(int(job[4]), self.max_backoff_seconds)
                    with connection.cursor() as cur:
                        cur.execute(
                            """INSERT INTO content_safety_assessment
                               (assessment_id, content_id, sha256, scanner_name,
                                scanner_version, verdict, findings)
                               VALUES (%s,%s,%s,%s,%s,'error',%s::jsonb)""",
                            (str(uuid.uuid4()), job[2], digest, name, version, findings),
                        )
                        terminal = int(job[4]) >= self.max_attempts
                        cur.execute(
                            """UPDATE fluxhub_upload_outbox
                               SET state = 'failed',
                                   available_at = CASE WHEN %s THEN 'infinity'::timestamptz
                                                        ELSE now() + (%s * interval '1 second') END,
                                   lease_owner = NULL, lease_until = NULL,
                                   last_error_code = 'scanner_reported_error'
                               WHERE outbox_id = %s AND state = 'processing'
                                 AND lease_owner = %s""",
                            (terminal, delay, job[0], self.worker_id),
                        )
                    connection.commit()
                    result = {"processed": True,
                              "state": "terminal" if terminal else "deferred",
                              "reason": "scanner_reported_error"}
                    if not terminal:
                        result["retryAfterSeconds"] = delay
                    return result
                safety_state = "clean" if verdict == "clean" else "quarantined"
                with connection.cursor() as cur:
                    cur.execute(
                        """UPDATE fluxhub_upload_session
                           SET storage_object_key = %s, object_version = %s,
                               updated_at = now()
                           WHERE upload_id = %s AND content_id = %s
                             AND state = 'verified' AND verified_sha256 = %s
                             AND storage_object_key = %s""",
                        (promoted_key, promoted_version, job[1], job[2],
                         expected_hash, object_key),
                    )
                    if cur.rowcount != 1:
                        raise InvalidScanEvidence("upload_promotion_state_changed")
                    cur.execute(
                        """UPDATE fluxhub_upload_outbox
                           SET payload = jsonb_set(
                                 jsonb_set(payload, '{objectKey}', to_jsonb(%s::text), true),
                                 '{objectVersion}', to_jsonb(%s::text), true)
                           WHERE upload_id = %s AND event_type IN ('scan_file','extract_metadata')""",
                        (promoted_key, promoted_version, job[1]),
                    )
                    cur.execute(
                        """INSERT INTO content_safety_assessment
                           (assessment_id, content_id, sha256, scanner_name,
                            scanner_version, verdict, findings)
                           VALUES (%s,%s,%s,%s,%s,%s,%s::jsonb)""",
                        (str(uuid.uuid4()), job[2], digest, name, version,
                         verdict, findings),
                    )
                    cur.execute(
                        """UPDATE content_item
                           SET safety_state = %s, updated_at = now()
                           WHERE content_id = %s AND safety_state IN ('pending','stale')""",
                        (safety_state, job[2]),
                    )
                    if safety_state != "clean":
                        cur.execute(
                            """UPDATE fluxhub_upload_outbox
                               SET state = 'failed', available_at = 'infinity'::timestamptz,
                                   last_error_code = 'asset_quarantined'
                               WHERE upload_id = %s AND event_type = 'extract_metadata'
                                 AND state IN ('pending','failed')""",
                            (job[1],),
                        )
                    cur.execute(
                        """UPDATE fluxhub_upload_outbox
                           SET state = 'completed', completed_at = now(),
                               lease_owner = NULL, lease_until = NULL,
                               last_error_code = NULL
                           WHERE outbox_id = %s AND state = 'processing'
                             AND lease_owner = %s""",
                        (job[0], self.worker_id),
                    )
                connection.commit()
                if object_key != promoted_key:
                    try:
                        self.storage.delete_object(object_key)
                    except Exception:
                        logging.getLogger(__name__).warning(
                            "Could not delete private staging object after promotion",
                            exc_info=True,
                        )
                return {"processed": True, "state": "completed",
                        "verdict": verdict, "safetyState": safety_state,
                        "promotedObject": True}
            except ScannerUnavailable:
                return self._defer(connection, job, "scanner_unavailable")
            except InvalidScanEvidence as exc:
                return self._defer(connection, job, str(exc))
            except Exception:
                connection.rollback()
                # Re-open the lease row in a clean transaction before deferring.
                return self._defer(connection, job, "scanner_or_storage_error")
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()
