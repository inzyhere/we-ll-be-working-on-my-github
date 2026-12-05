"""Unit tests for the pure yt-dlp extractor locator."""
import unittest

from extractor_locator import locate_extractor


class _FakeVimeo:
    IE_NAME = "vimeo"

    @classmethod
    def ie_key(cls):
        return "Vimeo"

    @classmethod
    def suitable(cls, url):
        return "vimeo.com/" in url


class _FakeYouTube:
    IE_NAME = "youtube"

    @classmethod
    def ie_key(cls):
        return "Youtube"

    @classmethod
    def suitable(cls, url):
        return "youtube.com/" in url


class _FakeGeneric:
    IE_NAME = "generic"

    @classmethod
    def ie_key(cls):
        return "Generic"

    @classmethod
    def suitable(cls, url):
        return True


class ExtractorLocatorTests(unittest.TestCase):
    def setUp(self):
        self.extractors = [_FakeVimeo, _FakeYouTube, _FakeGeneric]

    def test_locates_specific_site_extractor_and_excludes_generic(self):
        result = locate_extractor("https://vimeo.com/123456", self.extractors)
        self.assertEqual(result["supported_extractor_count"], 2)
        self.assertEqual(result["matched_extractor_count"], 1)
        self.assertEqual(result["primary_extractor"]["key"], "Vimeo")
        self.assertTrue(result["matched"])
        self.assertTrue(result["generic_fallback_available"])

    def test_unknown_site_uses_generic_fallback_without_false_match(self):
        result = locate_extractor("https://unknown.example/video", self.extractors)
        self.assertEqual(result["supported_extractor_count"], 2)
        self.assertEqual(result["matched_extractor_count"], 0)
        self.assertIsNone(result["primary_extractor"])
        self.assertFalse(result["matched"])
        self.assertTrue(result["generic_fallback_available"])

    def test_bad_extractor_does_not_break_other_matches(self):
        class BrokenExtractor:
            IE_NAME = "broken"

            @classmethod
            def ie_key(cls):
                raise RuntimeError("broken plugin")

            @classmethod
            def suitable(cls, url):
                return True

        result = locate_extractor(
            "https://vimeo.com/123456",
            [BrokenExtractor, _FakeVimeo, _FakeGeneric],
        )
        self.assertEqual(result["matched_extractor_count"], 1)
        self.assertEqual(result["primary_extractor"]["key"], "Vimeo")


if __name__ == "__main__":
    unittest.main()
