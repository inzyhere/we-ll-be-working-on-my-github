import sys
import unittest

sys.path.insert(0, "app/src/main/python")

from download_range_policy import is_retryable_range_status, select_range_validator, parse_content_range


class DownloadRangePolicyTests(unittest.TestCase):
    def test_temporary_network_and_server_statuses_are_retryable(self):
        for status in (408, 425, 429, 500, 502, 503, 504, 599):
            with self.subTest(status=status):
                self.assertTrue(is_retryable_range_status(status))

    def test_permanent_or_non_error_statuses_are_not_retryable(self):
        for status in (200, 206, 301, 400, 401, 403, 404, 416):
            with self.subTest(status=status):
                self.assertFalse(is_retryable_range_status(status))

    def test_strong_etag_is_preferred_for_if_range(self):
        self.assertEqual(
            select_range_validator('"stable-v1"', 'Wed, 21 Oct 2015 07:28:00 GMT'),
            ("ETag", '"stable-v1"')
        )

    def test_weak_etag_falls_back_to_last_modified(self):
        self.assertEqual(
            select_range_validator('W/"weak-v1"', 'Wed, 21 Oct 2015 07:28:00 GMT'),
            ("Last-Modified", 'Wed, 21 Oct 2015 07:28:00 GMT')
        )

    def test_weak_etag_without_last_modified_is_not_resumable(self):
        self.assertEqual(select_range_validator('W/"weak-v1"', ''), (None, None))

    def test_missing_validators_are_not_resumable(self):
        self.assertEqual(select_range_validator(None, None), (None, None))

    def test_invalid_status_values_fail_closed(self):
        for status in (None, "", "bad", object()):
            with self.subTest(status=status):
                self.assertFalse(is_retryable_range_status(status))

    def test_content_range_parses_valid_inclusive_bounds(self):
        self.assertEqual(parse_content_range("bytes 0-0/123"), (0, 0, 123))
        self.assertEqual(parse_content_range("Bytes 100-199/1000"), (100, 199, 1000))

    def test_content_range_rejects_malformed_or_impossible_bounds(self):
        for value in (
            None, "", "bytes 1-0/10", "bytes 0-10/10",
            "bytes 0-0/0", "bytes */10", "bytes 0-0/*",
            "bytes 0-0/10, bytes 1-1/10", "items 0-0/10"
        ):
            with self.subTest(value=value):
                self.assertIsNone(parse_content_range(value))


if __name__ == "__main__":
    unittest.main()
