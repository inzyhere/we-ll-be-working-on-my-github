import unittest
import uuid
from datetime import datetime, timezone

from backend.mobster.owner_uploads_service import list_owner_uploads


class FakeCursor:
    def __init__(self, row):
        self.row = row
        self.query = None
        self.params = None

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def execute(self, query, params):
        self.query = query
        self.params = params

    def fetchall(self):
        return [self.row]


class FakeConnection:
    def __init__(self, row):
        self.cursor_value = FakeCursor(row)

    def cursor(self):
        return self.cursor_value


class OwnerUploadServiceTests(unittest.TestCase):
    def test_owner_asset_visibility_is_returned_for_post_eligibility(self):
        upload_id = uuid.uuid4()
        content_id = uuid.uuid4()
        creator_id = uuid.uuid4()
        now = datetime.now(timezone.utc)
        row = (
            upload_id, content_id, "clip.mp4", "video/mp4", 1024, "verified",
            now, now, None, "video", "published", "cleared", "approved",
            "clean", "available", "public", "accepted",
        )
        connection = FakeConnection(row)
        result = list_owner_uploads(connection, creator_id)
        self.assertIn("COALESCE(c.mime_type, u.declared_mime_type)", connection.cursor_value.query)
        self.assertEqual(result["count"], 1)
        self.assertEqual(result["items"][0]["visibility"], "public")
        self.assertEqual(result["items"][0]["contentId"], str(content_id))


if __name__ == "__main__":
    unittest.main()
