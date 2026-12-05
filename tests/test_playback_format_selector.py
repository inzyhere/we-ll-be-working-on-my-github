import sys
import types
import unittest

sys.path.insert(0, "app/src/main/python")
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))
sys.modules.setdefault("requests", types.SimpleNamespace())

import feed_bridge


class PlaybackFormatSelectorTests(unittest.TestCase):
    def test_default_selector_caps_at_1080p(self):
        selector = feed_bridge._playback_format_selector()
        self.assertIn("[height<=1080]", selector)
        self.assertNotIn("[height<=2160]", selector)

    def test_progressive_recovery_respects_requested_height(self):
        selector = feed_bridge._playback_format_selector(720)
        self.assertIn("[height<=720]", selector)
        self.assertNotIn("[height<=1080]", selector)

    def test_decoder_recovery_keeps_avc_and_height_constraints(self):
        selector = feed_bridge._playback_format_selector(480, force_avc=True)
        self.assertIn("[height<=480]", selector)
        self.assertIn("[vcodec^=avc1]", selector)
        self.assertNotIn("[height<=1080]", selector)

    def test_fallback_selector_does_not_remove_height_ceiling(self):
        selector = feed_bridge._playback_format_selector(360, fallback=True)
        self.assertIn("[height<=360]", selector)
        self.assertNotIn("[height<=1080]", selector)

    def test_height_ceiling_is_clamped_to_supported_range(self):
        self.assertIn("[height<=1080]", feed_bridge._playback_format_selector(9999))
        self.assertIn("[height<=144]", feed_bridge._playback_format_selector(1))

    def test_live_playback_metadata_is_explicit(self):
        metadata = feed_bridge._live_playback_metadata({
            "is_live": True,
            "live_status": "is_live",
        })
        self.assertEqual(metadata, {"is_live": True, "live_status": "is_live"})

    def test_upcoming_stream_is_not_mislabelled_as_live_now(self):
        metadata = feed_bridge._live_playback_metadata({
            "is_live": False,
            "live_status": "is_upcoming",
        })
        self.assertEqual(metadata, {"is_live": False, "live_status": "is_upcoming"})

    def test_live_status_without_boolean_can_identify_live(self):
        metadata = feed_bridge._live_playback_metadata({"live_status": "is_live"})
        self.assertTrue(metadata["is_live"])

    def test_string_false_does_not_become_live(self):
        metadata = feed_bridge._live_playback_metadata({
            "is_live": "false",
            "live_status": "not_live",
        })
        self.assertFalse(metadata["is_live"])

    def test_live_search_priority_puts_confirmed_live_first(self):
        self.assertLess(
            feed_bridge._live_search_priority({"is_live": True, "live_status": "is_live"}),
            feed_bridge._live_search_priority({"live_status": "is_upcoming"}),
        )
        self.assertLess(
            feed_bridge._live_search_priority({"live_status": "is_upcoming"}),
            feed_bridge._live_search_priority({"is_live": False, "live_status": "not_live"}),
        )

    def test_kick_public_channel_routes_are_discoverable(self):
        self.assertTrue(feed_bridge._is_video_page_url(
            "Kick", "kick.com", "https://kick.com/somecreator"
        ))
        self.assertEqual(
            feed_bridge._platform_name("https://kick.com/somecreator"),
            "Kick",
        )

    def test_kick_category_landing_page_is_not_a_video_result(self):
        self.assertFalse(feed_bridge._is_video_page_url(
            "Kick", "kick.com", "https://kick.com/categories"
        ))

    def test_twitch_channel_pages_are_not_mistaken_for_video_results(self):
        self.assertFalse(feed_bridge._is_video_page_url(
            "Twitch", "twitch.tv", "https://www.twitch.tv/somecreator"
        ))
        self.assertFalse(feed_bridge._is_video_page_url(
            "Twitch", "twitch.tv", "https://www.twitch.tv/directory"
        ))
        self.assertTrue(feed_bridge._is_video_page_url(
            "Twitch", "twitch.tv", "https://www.twitch.tv/videos/123456789"
        ))
        self.assertTrue(feed_bridge._is_video_page_url(
            "Twitch", "twitch.tv", "https://www.twitch.tv/clip/example-clip"
        ))
        self.assertTrue(feed_bridge._is_video_page_url(
            "Twitch", "twitch.tv", "https://clips.twitch.tv/example-clip"
        ))

    def test_youtube_live_watch_routes_are_discoverable(self):
        self.assertTrue(feed_bridge._is_video_page_url(
            "YouTube", "youtube.com", "https://www.youtube.com/live/abcdefghijk"
        ))

    def test_direct_query_addressed_hls_manifest_is_detected(self):
        result = feed_bridge._direct_media_playback(
            "https://media.example/live?format=m3u8", {}
        )
        self.assertEqual(result["mode"], "manifest")
        self.assertEqual(result["mime_type"], "application/x-mpegURL")

    def test_direct_query_addressed_dash_manifest_is_detected(self):
        result = feed_bridge._direct_media_playback(
            "https://media.example/live?type=application%2Fdash%2Bxml", {}
        )
        self.assertEqual(result["mode"], "manifest")
        self.assertEqual(result["mime_type"], "application/dash+xml")

    def test_manifest_hint_survives_additional_query_parameters(self):
        result = feed_bridge._direct_media_playback(
            "https://media.example/live?format=hls&quality=720", {}
        )
        self.assertEqual(result["mime_type"], "application/x-mpegURL")


if __name__ == "__main__":
    unittest.main()
