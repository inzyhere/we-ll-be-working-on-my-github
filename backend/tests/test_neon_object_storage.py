import unittest
from datetime import datetime, timezone

from backend.mobster.neon_object_storage import NeonObjectStorage


class FakeS3Client:
    def __init__(self):
        self.calls = []

    def generate_presigned_url(self, operation, **kwargs):
        self.calls.append((operation, kwargs))
        return "https://storage.example/presigned"

    def head_object(self, **kwargs):
        return {
            "ETag": '"etag-1"',
            "LastModified": datetime(2026, 12, 4, tzinfo=timezone.utc),
            "ContentLength": 1024,
            "ContentType": "application/octet-stream",
            "Metadata": {},
        }

    def create_multipart_upload(self, **kwargs):
        self.calls.append(("create_multipart_upload", kwargs))
        return {"UploadId": "multipart-1"}

    def upload_part_copy(self, **kwargs):
        self.calls.append(("upload_part_copy", kwargs))
        return {"CopyPartResult": {"ETag": '"part-etag"'}}

    def complete_multipart_upload(self, **kwargs):
        self.calls.append(("complete_multipart_upload", kwargs))
        return {}

    def abort_multipart_upload(self, **kwargs):
        self.calls.append(("abort_multipart_upload", kwargs))
        return {}

    def copy_object(self, **kwargs):
        self.calls.append(("copy_object", kwargs))
        return {"CopyObjectResult": {"ETag": '"etag-1"'}}

    def delete_object(self, **kwargs):
        self.calls.append(("delete_object", kwargs))
        return {}


class NeonTransferExpiryTests(unittest.TestCase):
    def setUp(self):
        self.storage = NeonObjectStorage.__new__(NeonObjectStorage)
        self.storage.client = FakeS3Client()
        self.storage.bucket = "private-bucket"

    def test_upload_url_is_capped_at_one_hour(self):
        transfer = self.storage._transfer("private/object")
        self.assertEqual(transfer["expiresInSeconds"], 3600)
        self.assertEqual(self.storage.client.calls[0][1]["Params"]["Bucket"], "private-bucket")
        self.assertEqual(self.storage.client.calls[0][1]["Params"]["Key"], "private/object")
        self.assertEqual(self.storage.client.calls[0][1]["ExpiresIn"], 3600)

    def test_requested_upload_url_lifetime_is_capped(self):
        transfer = self.storage._transfer("private/object", expires_in=7200)
        self.assertEqual(transfer["expiresInSeconds"], 3600)
        self.assertEqual(self.storage.client.calls[0][1]["ExpiresIn"], 3600)


class NeonMediaDeliveryStorageTests(unittest.TestCase):
    def setUp(self):
        self.storage = NeonObjectStorage.__new__(NeonObjectStorage)
        self.storage.client = FakeS3Client()
        self.storage.bucket = "private-bucket"

    def test_current_object_version_uses_head_metadata(self):
        version = self.storage.get_object_version("private/object", "a" * 64)
        self.assertEqual(
            version,
            "sha256:" + "a" * 64 + ":etag-1:2026-12-04T00:00:00+00:00",
        )

    def test_media_url_is_inline_private_and_short_lived(self):
        url, lifetime = self.storage.create_media_url(
            "private/object", "video/mp4", expires_in=900
        )
        self.assertEqual(url, "https://storage.example/presigned")
        self.assertEqual(lifetime, 300)
        operation, kwargs = self.storage.client.calls[0]
        self.assertEqual(operation, "get_object")
        self.assertEqual(kwargs["Params"]["ResponseContentDisposition"], "inline")
        self.assertEqual(kwargs["Params"]["ResponseContentType"], "video/mp4")
        self.assertEqual(kwargs["Params"]["ResponseCacheControl"], "private, no-store")
        self.assertEqual(kwargs["ExpiresIn"], 300)


class NeonObjectPromotionTests(unittest.TestCase):
    def setUp(self):
        self.storage = NeonObjectStorage.__new__(NeonObjectStorage)
        self.storage.client = FakeS3Client()
        self.storage.bucket = "private-bucket"
        self.sha = "a" * 64
        self.version = (
            "sha256:" + self.sha + ":etag-1:2026-12-04T00:00:00+00:00"
        )

    def test_promotion_uses_content_bound_private_key_and_source_etag(self):
        destination, version = self.storage.promote_object(
            "private/fluxhub/owner/upload",
            "33333333-3333-4333-8333-333333333333",
            self.sha,
            self.version,
        )
        self.assertEqual(
            destination,
            "private/fluxhub/immutable/33333333-3333-4333-8333-333333333333/" + self.sha,
        )
        self.assertEqual(version, self.version)
        copy_call = next(call for call in self.storage.client.calls if call[0] == "copy_object")
        self.assertEqual(copy_call[1]["CopySourceIfMatch"], '"etag-1"')
        self.assertEqual(copy_call[1]["MetadataDirective"], "COPY")

    def test_promotion_uses_multipart_copy_above_five_gigabytes(self):
        self.storage.client.head_object = lambda **kwargs: {
            "ETag": '"etag-1"',
            "LastModified": datetime(2026, 12, 4, tzinfo=timezone.utc),
            "ContentLength": 5_000_000_001,
            "ContentType": "video/mp4",
            "Metadata": {"origin": "upload"},
        }
        destination, _version = self.storage.promote_object(
            "private/fluxhub/owner/upload",
            "33333333-3333-4333-8333-333333333333",
            self.sha,
            self.version,
        )
        self.assertTrue(destination.startswith("private/fluxhub/immutable/"))
        names = [call[0] for call in self.storage.client.calls]
        self.assertIn("create_multipart_upload", names)
        self.assertIn("upload_part_copy", names)
        self.assertIn("complete_multipart_upload", names)
        self.assertNotIn("copy_object", names)
        copied = [call[1] for call in self.storage.client.calls if call[0] == "upload_part_copy"]
        self.assertGreater(len(copied), 1)
        self.assertTrue(all(call["CopySourceIfMatch"] == '"etag-1"' for call in copied))

    def test_promotion_rejects_changed_staging_object(self):
        self.storage.client.head_object = lambda **kwargs: {
            "ETag": '"changed"',
            "LastModified": datetime(2026, 12, 4, tzinfo=timezone.utc),
        }
        with self.assertRaisesRegex(ValueError, "changed after"):
            self.storage.promote_object(
                "private/fluxhub/owner/upload",
                "33333333-3333-4333-8333-333333333333",
                self.sha,
                self.version,
            )
        self.assertFalse(any(call[0] == "copy_object" for call in self.storage.client.calls))

    def test_staging_object_delete_is_scoped_to_private_prefix(self):
        self.storage.delete_object("private/fluxhub/owner/upload")
        self.assertEqual(self.storage.client.calls[-1][0], "delete_object")
        with self.assertRaisesRegex(ValueError, "private upload"):
            self.storage.delete_object("public/object")


class NeonMimeDetectionTests(unittest.TestCase):
    def test_image_signatures(self):
        cases = (
            (b"\x89PNG\r\n\x1a\nrest", "image/png"),
            (b"\xff\xd8\xffrest", "image/jpeg"),
            (b"GIF89arest", "image/gif"),
            (b"RIFF1234WEBPrest", "image/webp"),
            (b"BMrest", "image/bmp"),
        )
        for payload, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(NeonObjectStorage._detect_mime(payload), expected)

    def test_audio_signatures(self):
        cases = (
            (b"ID3rest", "audio/mpeg"),
            (b"\xff\xfbrest", "audio/mpeg"),
            (b"fLaCrest", "audio/flac"),
            (b"OggSrest", "application/ogg"),
            (b"0000ftypM4A rest", "audio/mp4"),
        )
        for payload, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(NeonObjectStorage._detect_mime(payload), expected)

    def test_video_and_document_signatures(self):
        cases = (
            (b"\x1aE\xdf\xa3rest", "video/webm"),
            (b"0000ftypisomrest", "video/mp4"),
            (b"%PDF-rest", "application/pdf"),
            (b"PK\x03\x04rest", "application/zip"),
            (b"PK\\x03\\x04rest", "application/octet-stream"),
            (b"unknown", "application/octet-stream"),
        )
        for payload, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(NeonObjectStorage._detect_mime(payload), expected)


if __name__ == "__main__":
    unittest.main()
