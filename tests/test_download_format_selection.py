import sys
import unittest

sys.path.insert(0, "app/src/main/python")

from download_format_selection import dedupe_download_formats


class DownloadFormatSelectionTests(unittest.TestCase):
    def test_keeps_one_best_format_per_resolution(self):
        formats = [
            {"format_id": "1080-webm", "height": 1080, "resolution": "1920x1080", "ext": "webm", "tbr": 3200, "filesize": 90},
            {"format_id": "1080-mp4", "height": 1080, "resolution": "1080p", "ext": "mp4", "tbr": 4200, "filesize": 110},
            {"format_id": "720-mp4", "height": 720, "resolution": "1280x720", "ext": "mp4", "tbr": 2200, "filesize": 70},
            {"format_id": "480-mp4", "height": 480, "resolution": "854x480", "ext": "mp4", "tbr": 900, "filesize": 35},
        ]
        selected = dedupe_download_formats(formats)
        self.assertEqual({item["height"] for item in selected}, {1080, 720, 480})
        self.assertEqual(len(selected), 3)
        self.assertEqual(next(item["format_id"] for item in selected if item["height"] == 1080), "1080-mp4")
        self.assertEqual(next(item["resolution"] for item in selected if item["height"] == 720), "720p")

    def test_parses_resolution_label_when_height_is_missing(self):
        formats = [
            {"format_id": "720-a", "resolution": "1280x720", "ext": "mp4", "tbr": 1500},
            {"format_id": "720-b", "resolution": "720p", "ext": "webm", "tbr": 2400},
            {"format_id": "1080", "resolution": "1080p", "ext": "mp4", "tbr": 3600},
        ]
        selected = dedupe_download_formats(formats)
        self.assertEqual({item["height"] for item in selected}, {720, 1080})
        self.assertEqual(len(selected), 2)
        self.assertEqual(next(item["format_id"] for item in selected if item["height"] == 720), "720-b")

    def test_prefers_higher_bitrate_separate_stream_when_best(self):
        formats = [
            {"format_id": "combined", "height": 720, "ext": "mp4", "tbr": 1800, "filesize": 60, "separate": False},
            {"format_id": "video::audio::mp4", "height": 720, "ext": "mp4", "tbr": 2600, "filesize": 80, "separate": True},
        ]
        selected = dedupe_download_formats(formats)
        self.assertEqual(len(selected), 1)
        self.assertEqual(selected[0]["format_id"], "video::audio::mp4")

    def test_keeps_one_best_audio_and_distinct_unknown_containers(self):
        formats = [
            {"format_id": "audio-low", "resolution": "Audio only · 128 kbps", "ext": "m4a", "tbr": 128},
            {"format_id": "audio-high", "resolution": "Audio only · 256 kbps", "ext": "m4a", "tbr": 256},
            {"format_id": "image-webp", "resolution": "512x512", "ext": "webp"},
            {"format_id": "image-jpg", "resolution": "Original quality", "ext": "jpg"},
        ]
        selected = dedupe_download_formats(formats)
        self.assertEqual(len(selected), 3)
        self.assertEqual(next(item["format_id"] for item in selected if item["resolution"] == "Audio only"), "audio-high")
        self.assertEqual(next(item["resolution"] for item in selected if item["ext"] == "webp"), "512x512")
        self.assertEqual(next(item["resolution"] for item in selected if item["ext"] == "jpg"), "Original quality")


if __name__ == "__main__":
    unittest.main()
