import unittest

from backend.mobster.media_delivery import NeonMediaDeliveryAdapter


ASSET = "33333333-3333-4333-8333-333333333333"
POST = "22222222-2222-4222-8222-222222222222"
CREATOR = "11111111-1111-4111-8111-111111111111"
HASH = "a" * 64
VERSION = "sha256:" + HASH + ":etag-1:2026-12-04T00:00:00+00:00"


class FakeCursor:
    def __init__(self, row):
        self.row = row
        self.sql = None
        self.params = None

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def execute(self, sql, params):
        self.sql = sql
        self.params = params

    def fetchone(self):
        return self.row


class FakeConnection:
    def __init__(self, row):
        self.value = FakeCursor(row)

    def cursor(self):
        return self.value


class FakeStorage:
    def __init__(self, current_version=VERSION):
        self.current_version = current_version
        self.version_checks = []
        self.urls = []

    def get_object_version(self, object_key, sha256):
        self.version_checks.append((object_key, sha256))
        return self.current_version

    def create_media_url(self, object_key, mime_type, expires_in):
        self.urls.append((object_key, mime_type, expires_in))
        return "https://storage.example/private-media", min(expires_in, 300)


class MediaDeliveryTests(unittest.TestCase):
    def setUp(self):
        self.row = (
            "private/fluxhub/immutable/" + ASSET + "/" + HASH,
            VERSION, HASH, "image/jpeg", "image",
        )
        self.storage = FakeStorage()
        self.adapter = NeonMediaDeliveryAdapter(self.storage)
        self.connection = FakeConnection(self.row)
        self.catalogue_item = {
            "contentId": ASSET, "sourceType": "catalogue_asset",
            "mediaType": "image",
        }

    def test_catalogue_asset_get_url_requires_verified_immutable_version(self):
        url = self.adapter.resolve_published_asset(
            self.connection, ASSET, purpose="media", expires_in_seconds=300,
            feed_item=self.catalogue_item, account_id=None,
        )
        self.assertEqual(url, "https://storage.example/private-media")
        self.assertEqual(self.storage.version_checks, [(self.row[0], HASH)])
        self.assertEqual(self.storage.urls[0][1], "image/jpeg")
        self.assertEqual(self.connection.value.params[0], ASSET)

    def test_changed_object_version_fails_closed(self):
        self.storage.current_version = "sha256:" + HASH + ":different-etag:2026-12-04T00:01:00+00:00"
        url = self.adapter.resolve_published_asset(
            self.connection, ASSET, purpose="media", expires_in_seconds=300,
            feed_item=self.catalogue_item, account_id=None,
        )
        self.assertIsNone(url)
        self.assertEqual(self.storage.urls, [])

    def test_malformed_finalized_object_version_is_denied(self):
        malformed = (
            self.row[0], "sha256:" + HASH + "::", HASH, "image/jpeg", "image",
        )
        connection = FakeConnection(malformed)
        url = self.adapter.resolve_published_asset(
            connection, ASSET, purpose="media", expires_in_seconds=300,
            feed_item=self.catalogue_item, account_id=None,
        )
        self.assertIsNone(url)
        self.assertEqual(self.storage.version_checks, [])
        self.assertEqual(self.storage.urls, [])

    def test_thumbnail_is_not_faked_from_original_asset(self):
        url = self.adapter.resolve_published_asset(
            self.connection, ASSET, purpose="thumbnail", expires_in_seconds=300,
            feed_item=self.catalogue_item, account_id=None,
        )
        self.assertIsNone(url)
        self.assertEqual(self.connection.value.params, None)

    def test_follower_post_context_is_bound_to_exact_attachment_and_viewer(self):
        item = {
            "contentId": POST, "attachmentContentId": ASSET,
            "sourceType": "social_post", "mediaType": "image",
        }
        self.adapter.resolve_published_asset(
            self.connection, ASSET, purpose="media", expires_in_seconds=300,
            feed_item=item, account_id=CREATOR,
        )
        params = self.connection.value.params
        self.assertEqual(params[0], ASSET)
        self.assertEqual(params[4], POST)
        self.assertEqual(params[5], CREATOR)
        self.assertEqual(params[6], CREATOR)
        self.assertEqual(params[7:10], (CREATOR, CREATOR, CREATOR))
        self.assertIn("account_follow", self.connection.value.sql)
        self.assertIn("account_block", self.connection.value.sql)
        self.assertIn("account_status = 'active'", self.connection.value.sql)
        self.assertIn("sp.attachment_content_id = c.content_id", self.connection.value.sql)

    def test_unknown_source_type_is_denied(self):
        item = dict(self.catalogue_item, sourceType="unknown")
        url = self.adapter.resolve_published_asset(
            self.connection, ASSET, purpose="media", expires_in_seconds=300,
            feed_item=item, account_id=None,
        )
        self.assertIsNone(url)
        self.assertIsNone(self.connection.value.params)


if __name__ == "__main__":
    unittest.main()
