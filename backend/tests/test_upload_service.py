import hashlib
import unittest
from datetime import datetime, timedelta, timezone

from backend.mobster.upload_service import (
    PostgresUploadCoordinator, UploadIdempotencyConflict, UploadTooLarge,
)


ACCOUNT = "11111111-1111-4111-8111-111111111111"
UPLOAD = "22222222-2222-4222-8222-222222222222"
NOW = datetime.now(timezone.utc)


class FakeCursor:
    def __init__(self, connection):
        self.connection = connection
        self.one = None

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def execute(self, query, params=None):
        self.connection.calls.append((query, params))
        if "SELECT upload_id, request_digest" in query:
            self.one = self.connection.prior_session
        elif "SELECT display_name, declared_mime_type" in query:
            self.one = self.connection.finalize_session
        elif "INSERT INTO content_item" in query:
            self.connection.content_inserted = True
        elif "INSERT INTO fluxhub_upload_outbox" in query:
            self.connection.outbox_events.append(params[3])

    def fetchone(self):
        return self.one


class FakeConnection:
    def __init__(self):
        self.calls = []
        self.prior_session = None
        self.finalize_session = None
        self.content_inserted = False
        self.outbox_events = []

    def cursor(self):
        return FakeCursor(self)


class FakeStorage:
    def __init__(self):
        self.created = []
        self.completed = {
            "actual_size_bytes": 1024,
            "sha256": hashlib.sha256(b"x" * 1024).hexdigest(),
            "detected_mime_type": "image/png",
            "object_version": "version-1",
        }

    def create_resumable_upload(self, **kwargs):
        self.created.append(kwargs)
        return {
            "provider": "test-provider",
            "storage_upload_id": "storage-upload-1",
            "object_key": kwargs["object_key"],
            "transfer": {"protocol": "resumable", "sessionToken": "short-lived-test-token", "expiresInSeconds": 3600},
        }

    def get_upload_instructions(self, upload_id, storage_upload_id, object_key):
        return {"protocol": "resumable", "resume": True, "expiresInSeconds": 3600}

    def inspect_completed_upload(self, **kwargs):
        return self.completed

    def abort_upload(self, **kwargs):
        return None


class UploadCoordinatorTests(unittest.TestCase):
    def setUp(self):
        self.connection = FakeConnection()
        self.storage = FakeStorage()
        self.service = PostgresUploadCoordinator(self.connection, self.storage)

    def test_create_resumable_session_uses_private_object_key(self):
        result = self.service.create_session(
            ACCOUNT, idempotency_key="create-upload-key-0001",
            display_name="photo.png", declared_mime_type="image/png",
            size_bytes=1024, visibility="public",
        )
        self.assertEqual(result["state"], "uploading")
        self.assertEqual(result["transfer"]["protocol"], "resumable")
        self.assertIn("private/mobster/" + ACCOUNT + "/", self.storage.created[0]["object_key"])

    def test_upload_url_lifetime_must_be_bounded(self):
        self.storage.create_resumable_upload = lambda **kwargs: {
            "provider": "test-provider",
            "storage_upload_id": "storage-upload-1",
            "object_key": kwargs["object_key"],
            "transfer": {"url": "https://storage.example/put", "expiresInSeconds": 7200},
        }
        with self.assertRaisesRegex(Exception, "lifetime"):
            self.service.create_session(
                ACCOUNT, idempotency_key="create-upload-key-0002",
                display_name="photo.png", declared_mime_type="image/png",
                size_bytes=1024,
            )

    def test_oversized_upload_is_rejected_before_storage_session_creation(self):
        service = PostgresUploadCoordinator(
            self.connection, self.storage, max_size_bytes=100
        )
        with self.assertRaises(UploadTooLarge):
            service.create_session(
                ACCOUNT, idempotency_key="create-upload-key-0001",
                display_name="large.bin", declared_mime_type="application/octet-stream",
                size_bytes=101,
            )
        self.assertEqual(self.storage.created, [])

    def test_same_create_key_and_request_replays(self):
        digest = __import__("hashlib").sha256(
            b'{"declaredMimeType":"image/png","displayName":"photo.png","sizeBytes":1024,"visibility":"private"}'
        ).hexdigest()
        self.connection.prior_session = (
            UPLOAD, digest, "test-provider", "storage-upload-1",
            "private/fluxhub/" + ACCOUNT + "/" + UPLOAD,
            "uploading", NOW + timedelta(hours=1), None,
        )
        result = self.service.create_session(
            ACCOUNT, idempotency_key="create-upload-key-0001",
            display_name="photo.png", declared_mime_type="image/png",
            size_bytes=1024,
        )
        self.assertTrue(result["replayed"])
        self.assertTrue(result["transfer"]["resume"])

    def test_reusing_create_key_with_different_request_conflicts(self):
        self.connection.prior_session = (
            UPLOAD, "0" * 64, "test-provider", "storage-upload-1",
            "private/fluxhub/" + ACCOUNT + "/" + UPLOAD,
            "uploading", NOW + timedelta(hours=1), None,
        )
        with self.assertRaises(UploadIdempotencyConflict):
            self.service.create_session(
                ACCOUNT, idempotency_key="create-upload-key-0001",
                display_name="photo.png", declared_mime_type="image/png",
                size_bytes=1024,
            )

    def _finalize_row(self):
        return (
            "photo.png", "image/png", 1024, "public",
            "storage-upload-1", "private/fluxhub/" + ACCOUNT + "/" + UPLOAD,
            "test-provider", "uploading", None, None, NOW + timedelta(hours=1), None,
        )

    def test_finalize_verifies_hash_and_queues_scan_before_publication(self):
        self.connection.finalize_session = self._finalize_row()
        result = self.service.finalize(
            ACCOUNT, UPLOAD, idempotency_key="finalize-upload-key-001",
            sha256=self.storage.completed["sha256"],
        )
        self.assertEqual(result["state"], "verified")
        self.assertEqual(result["mediaType"], "image")
        self.assertEqual(result["publicationState"], "draft")
        self.assertEqual(result["safetyState"], "pending")
        self.assertTrue(self.connection.content_inserted)
        self.assertEqual(set(self.connection.outbox_events), {"scan_file", "extract_metadata"})
        outbox_sql = [query for query, _ in self.connection.calls
                      if "INSERT INTO fluxhub_upload_outbox" in query]
        self.assertEqual(len(outbox_sql), 2)
        self.assertTrue(all("now() + interval '3605 seconds'" in query for query in outbox_sql))

    def test_finalize_rejects_size_mismatch(self):
        self.connection.finalize_session = self._finalize_row()
        self.storage.completed["actual_size_bytes"] = 12
        result = self.service.finalize(
            ACCOUNT, UPLOAD, idempotency_key="finalize-upload-key-001",
            sha256=self.storage.completed["sha256"],
        )
        self.assertEqual(result["state"], "rejected")
        self.assertEqual(result["reason"], "size_mismatch")
        self.assertFalse(self.connection.content_inserted)

    def test_finalize_rejects_client_hash_mismatch(self):
        self.connection.finalize_session = self._finalize_row()
        result = self.service.finalize(
            ACCOUNT, UPLOAD, idempotency_key="finalize-upload-key-001",
            sha256="0" * 64,
        )
        self.assertEqual(result["state"], "rejected")
        self.assertEqual(result["reason"], "sha256_mismatch")
        self.assertFalse(self.connection.content_inserted)


if __name__ == "__main__":
    unittest.main()
