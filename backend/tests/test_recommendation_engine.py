"""Regression tests for the Mobster Mobster-compatible ranking core."""
import unittest

from backend.mobster.recommendation import engine
from backend.mobster.recommendation import service


class MixedMediaRankingTests(unittest.TestCase):
    def test_image_view_duration_is_positive_without_video_watch_duration(self):
        profile = {"feedback_events": [
            {"url": "fluxhub-content:abc", "type": "image_open", "media_type": "image",
             "title": "Mountain lake", "at": 1_800_000_000_000},
            {"url": "fluxhub-content:abc", "type": "image_view_duration", "media_type": "image",
             "title": "Mountain lake", "value": 12, "at": 1_800_000_001_000},
        ]}
        examples = engine._event_examples(profile, "home", now_ms=1_800_000_002_000)
        self.assertEqual(len(examples), 1)
        item, target, weight = examples[0]
        self.assertEqual(item["media_type"], "image")
        self.assertEqual(target, 1)
        self.assertGreater(weight, 0)

    def test_image_zoom_adds_positive_intent_signal(self):
        base = {"url": "fluxhub-content:img", "media_type": "image",
                "title": "Architecture", "at": 1_800_000_000_000}
        profile = {"feedback_events": [
            dict(base, type="image_open"),
            dict(base, type="image_zoom", at=1_800_000_001_000),
        ]}
        examples = engine._event_examples(profile, "home", now_ms=1_800_000_002_000)
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], 1)

    def test_quick_image_close_is_not_mislabeled_as_video_swipe(self):
        base = {"url": "fluxhub-content:img2", "media_type": "image",
                "title": "Poster", "at": 1_800_000_000_000}
        profile = {"feedback_events": [
            dict(base, type="image_open"),
            dict(base, type="image_close", at=1_800_000_000_500),
        ]}
        examples = engine._event_examples(profile, "home", now_ms=1_800_000_002_000)
        self.assertEqual(examples, [])

    def test_text_read_duration_and_expansion_are_distinct_from_video_watch(self):
        base = {"url": "fluxhub-content:text1", "media_type": "text",
                "title": "A long post", "at": 1_800_000_000_000}
        profile = {"feedback_events": [
            dict(base, type="text_open"),
            dict(base, type="text_view_duration", value=12, at=1_800_000_001_000),
            dict(base, type="text_expand", at=1_800_000_002_000),
        ]}
        examples = engine._event_examples(profile, "home", now_ms=1_800_000_003_000)
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][0]["media_type"], "text")
        self.assertEqual(examples[0][1], 1)

    def test_image_and_video_have_distinct_features(self):
        image = engine._feature_vector({"title": "A view", "media_type": "image"})
        video = engine._feature_vector({"title": "A view", "media_type": "video"})
        self.assertEqual(image.get("media_type:image"), 1.0)
        self.assertEqual(video.get("media_type:video"), 1.0)

    def test_stable_identity_matches_android_adapter_encoding(self):
        self.assertEqual(
            service.stable_identity_key("content-123"),
            "fluxhub-content:Y29udGVudC0xMjM",
        )

    def test_candidate_delivery_url_never_becomes_ranker_identity(self):
        item = service.adapt_candidate({
            "contentId": "content-123", "creatorId": "creator-1",
            "title": "Example", "mediaType": "image",
            "url": "https://cdn.example/signed-secret-token",
        })
        self.assertEqual(item["url"], service.stable_identity_key("content-123"))
        self.assertNotIn("signed-secret-token", item["url"])
        self.assertEqual(item["media_type"], "image")

    def test_share_and_image_events_are_mapped_from_api_vocabulary(self):
        catalogue = {
            "c1": {"title": "Shared clip", "creatorId": "u1", "creatorName": "Creator",
                   "mediaType": "video", "durationMs": 30000},
            "c2": {"title": "A photo", "creatorId": "u2", "creatorName": "Photographer",
                   "mediaType": "image", "durationMs": 0},
        }
        profile = service.adapt_profile({"events": [
            {"eventId": "event-00000001", "contentId": "c1", "eventType": "share",
             "occurredAt": "2026-12-03T10:00:00Z"},
            {"eventId": "event-00000002", "contentId": "c2", "eventType": "image_view_duration",
             "activeDurationMs": 9000, "occurredAt": "2026-12-03T10:00:01Z"},
        ]}, catalogue)
        self.assertEqual(profile["feedback_events"][0]["type"], "share_intent")
        self.assertEqual(profile["feedback_events"][1]["value"], 9)
        self.assertEqual(profile["feedback_events"][1]["media_type"], "image")
        self.assertEqual(profile["feedback_events"][0]["title"], "Shared clip")

    def test_client_cannot_inject_creator_or_title_metadata_and_duplicate_events_drop(self):
        catalogue = {"c1": {"title": "Trusted title", "creatorId": "u1",
                            "creatorName": "Trusted creator", "mediaType": "text"}}
        event = {"eventId": "event-unique-1", "contentId": "c1", "eventType": "text_open",
                 "title": "Forged title", "creatorName": "Forged creator",
                 "occurredAt": "2026-12-03T10:00:00Z"}
        profile = service.adapt_profile({"events": [event, dict(event)]}, catalogue)
        self.assertEqual(len(profile["feedback_events"]), 1)
        self.assertEqual(profile["feedback_events"][0]["title"], "Trusted title")
        self.assertEqual(profile["feedback_events"][0]["creator"], "Trusted creator")

    def test_ranker_fails_closed_without_eligibility_filter_assertion(self):
        with self.assertRaises(ValueError):
            service.rank_feed_candidates([], {"events": []})

    def test_rank_feed_returns_original_catalogue_records(self):
        records = [
            {"contentId": "c1", "creatorId": "u1", "title": "One", "mediaType": "video"},
            {"contentId": "c2", "creatorId": "u2", "title": "Two", "mediaType": "image"},
        ]
        ranked = service.rank_feed_candidates(records, {"events": []}, eligibility_filtered=True)
        self.assertEqual({row["contentId"] for row in ranked}, {"c1", "c2"})


if __name__ == "__main__":
    unittest.main()
