import sys
import types
import unittest
from unittest.mock import patch
import json
import os
import tempfile
import zipfile

sys.path.insert(0, "app/src/main/python")
sys.path.insert(0, "tools")
# feed_bridge only needs yt_dlp when a live search is executed; these unit tests
# exercise its deterministic filtering and ranking helpers without network access.
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))
# The access-error classifier is pure; keep the lightweight CI unit suite
# independent of the optional requests dependency used by live downloads.
sys.modules.setdefault("requests", types.SimpleNamespace())

import feed_bridge
import recommendation_engine
import train_vidmate_ranker
import ytdlp_bridge


class ExplicitSatisfactionSignalTests(unittest.TestCase):
    def _events(self, *kinds):
        now = int(__import__("time").time() * 1000)
        return [{
            "type": kind, "url": "https://media.example.test/item",
            "title": "A useful science explainer", "creator": "Science Lab",
            "platform": "Web", "surface": "home", "duration": 100,
            "value": 90, "at": now, "position": 0,
        } for kind in kinds]

    def test_explicit_satisfaction_is_a_positive_training_label(self):
        examples = recommendation_engine._event_examples(
            {"feedback_events": self._events("satisfied")}, "home"
        )
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], 1)

    def test_explicit_dissatisfaction_overrides_watch_completion(self):
        examples = recommendation_engine._event_examples(
            {"feedback_events": self._events("watch_complete", "not_satisfied")},
            "home"
        )
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], -1)

    def test_undo_satisfaction_removes_the_explicit_label(self):
        examples = recommendation_engine._event_examples(
            {"feedback_events": self._events("satisfied", "undo_satisfaction")},
            "home"
        )
        self.assertEqual(examples, [])

    def test_satisfaction_feedback_is_isolated_by_feed_surface(self):
        examples = recommendation_engine._event_examples(
            {"feedback_events": self._events("satisfied")}, "shorts"
        )
        self.assertEqual(examples, [])


class AdaptiveRankerTests(unittest.TestCase):
    def _profile(self):
        now = int(__import__("time").time() * 1000)
        events = []
        for surface in ("home", "shorts"):
            for index, kind in enumerate(("like", "like", "like", "like", "dislike", "dislike", "dislike", "dislike")):
                events.append({
                    "type": kind,
                    "url": "https://media.example.test/%s/%s" % (surface, index),
                    "title": ("Space science discovery %s" if kind == "like"
                              else "Celebrity gossip drama %s") % index,
                    "creator": "Creator %s" % index,
                    "platform": "Web", "surface": surface, "duration": 100,
                    "value": 90, "at": now + (1000 if surface == "shorts" else 0) + index, "position": index,
                })
        return {"feedback_events": events, "active_query": "science videos"}

    def test_model_learns_separate_home_and_shorts_weights(self):
        challenger = dict(recommendation_engine.BASE_WEIGHTS)
        challenger["query_overlap"] = 4.0
        with patch.object(recommendation_engine, "_train_pairwise",
                          return_value=(challenger, 4)):
            model = recommendation_engine.build_adaptive_model(self._profile())
        self.assertEqual(model["algorithm"], "mobster_local_pairwise_v1")
        self.assertTrue(model["training"]["home"]["updated"])
        self.assertTrue(model["training"]["shorts"]["updated"])
        self.assertGreater(model["training"]["home"]["pairs"], 0)
        self.assertIn("home", model["weights"])
        self.assertIn("shorts", model["weights"])
        self.assertLess(
            model["training"]["home"]["last_event_at"],
            model["training"]["shorts"]["last_event_at"],
        )

    def test_same_events_are_not_retrained_on_every_feed_request(self):
        profile = self._profile()
        first = recommendation_engine.build_adaptive_model(profile)
        profile["adaptive_ranker"] = first
        second = recommendation_engine.build_adaptive_model(profile)
        self.assertFalse(second["training"]["home"]["updated"])
        self.assertFalse(second["training"]["shorts"]["updated"])
        self.assertEqual(first["weights"], second["weights"])

    def test_one_sided_new_batch_refits_against_full_feedback_window(self):
        profile = self._profile()
        previous = recommendation_engine.build_adaptive_model(profile)
        profile["adaptive_ranker"] = previous
        now = int(__import__("time").time() * 1000) + 10_000
        profile["feedback_events"].append({
            "type": "like",
            "url": "https://media.example.test/home/new-positive",
            "title": "Space science new discovery",
            "creator": "Science Lab",
            "platform": "Web",
            "surface": "home",
            "duration": 100,
            "value": 90,
            "at": now,
            "position": 0,
        })

        updated = recommendation_engine.build_adaptive_model(profile)
        home = updated["training"]["home"]
        self.assertTrue(home["promoted"] or home["rejected"])
        self.assertTrue(home["rebuilt"] or home["rejected"])
        self.assertEqual(home["positive"], 5)
        self.assertEqual(home["negative"], 4)
        self.assertEqual(home["last_event_at"], now)

    def test_reaction_switch_rebuilds_model_and_retracts_old_label(self):
        profile = self._profile()
        previous = recommendation_engine.build_adaptive_model(profile)
        profile["adaptive_ranker"] = previous
        now = int(__import__("time").time() * 1000) + 10_000
        profile["feedback_events"].append({
            "type": "dislike",
            "url": "https://media.example.test/home/0",
            "title": "Space science discovery 0",
            "creator": "Creator 0",
            "platform": "Web",
            "surface": "home",
            "duration": 100,
            "value": 90,
            "at": now,
            "position": 0,
        })

        updated = recommendation_engine.build_adaptive_model(profile)
        home = updated["training"]["home"]
        self.assertTrue(home["rebuilt"])
        self.assertEqual(home["positive"], 3)
        self.assertEqual(home["negative"], 5)
        self.assertEqual(home["last_event_at"], now)
        self.assertFalse(updated["training"]["shorts"]["updated"])

    def test_challenger_is_promoted_only_after_held_out_loss_improves(self):
        profile = self._profile()
        challenger = dict(recommendation_engine.BASE_WEIGHTS)
        challenger["query_overlap"] = 4.0
        with patch.object(recommendation_engine, "_train_pairwise",
                          return_value=(challenger, 4)):
            model = recommendation_engine.build_adaptive_model(profile)
        home = model["training"]["home"]
        self.assertTrue(home["promoted"])
        self.assertFalse(home["rejected"])
        self.assertGreater(home["holdout_pairs"], 0)
        self.assertLess(home["candidate_loss"], home["incumbent_loss"])
        self.assertEqual(model["weights"]["home"]["query_overlap"], 4.0)

    def test_non_improving_challenger_is_rejected_and_incumbent_kept(self):
        profile = self._profile()
        incumbent = dict(recommendation_engine.BASE_WEIGHTS)
        profile["adaptive_ranker"] = {
            "version": recommendation_engine.FEATURE_VERSION,
            "weights": {"home": incumbent, "shorts": incumbent},
            "training": {},
        }
        with patch.object(recommendation_engine, "_train_pairwise",
                          return_value=(dict(incumbent), 4)):
            model = recommendation_engine.build_adaptive_model(profile)
        home = model["training"]["home"]
        self.assertFalse(home["promoted"])
        self.assertTrue(home["rejected"])
        self.assertEqual(model["weights"]["home"], incumbent)

    def test_holdout_features_do_not_leak_the_target_feedback_aggregates(self):
        now = int(__import__("time").time() * 1000)
        profile = {
            "active_query": "space science",
            "liked_titles": ["Space science launch"],
            "disliked_titles": ["Cooking recipes"],
            "watched_titles": ["Space science launch"],
            "creator_affinity": {"Orbital Lab": 8},
            "topic_affinity": {"Science": 8},
            "feedback_events": [{
                "type": "like", "surface": "home",
                "url": "https://example.com/space",
                "title": "Space science launch",
                "creator": "Orbital Lab", "platform": "Web",
                "duration": 100, "at": now,
            }],
        }
        rows = recommendation_engine._surface_training_examples(profile, "home")
        self.assertEqual(len(rows), 1)
        features = rows[0][3]
        self.assertEqual(features["history_overlap"], 0.0)
        self.assertEqual(features["creator_affinity"], 0.0)
        self.assertEqual(features["topic_affinity"], 0.0)
        self.assertGreater(features["query_overlap"], 0.0)

    def test_rejected_challenger_resets_stale_weights_after_reaction_switch(self):
        profile = self._profile()
        initial_events = list(profile["feedback_events"])
        now = max(event["at"] for event in initial_events) + 10_000
        profile["feedback_events"].extend([
            {
                "type": "like", "url": "https://media.example.test/home/new-like-1",
                "title": "Space science new item one", "creator": "Creator A",
                "platform": "Web", "surface": "home", "duration": 100,
                "value": 90, "at": now, "position": 0,
            },
            {
                "type": "like", "url": "https://media.example.test/home/new-like-2",
                "title": "Space science new item two", "creator": "Creator B",
                "platform": "Web", "surface": "home", "duration": 100,
                "value": 90, "at": now + 1, "position": 0,
            },
            {
                "type": "dislike", "url": "https://media.example.test/home/0",
                "title": "Space science discovery 0", "creator": "Creator 0",
                "platform": "Web", "surface": "home", "duration": 100,
                "value": 90, "at": now + 2, "position": 0,
            },
        ])
        champion = dict(recommendation_engine.BASE_WEIGHTS)
        champion["query_overlap"] = 4.5
        home_watermark = max(event["at"] for event in initial_events if event["surface"] == "home")
        shorts_watermark = max(event["at"] for event in initial_events if event["surface"] == "shorts")
        profile["adaptive_ranker"] = {
            "version": recommendation_engine.FEATURE_VERSION,
            "algorithm": "mobster_local_pairwise_v1",
            "trained_at": "2026-11-21T00:00:00.000Z",
            "weights": {"home": champion, "shorts": champion},
            "training": {
                "home": {"last_event_at": home_watermark, "positive": 4, "negative": 4},
                "shorts": {"last_event_at": shorts_watermark, "positive": 4, "negative": 4},
            },
        }

        with patch.object(recommendation_engine, "_train_pairwise",
                          return_value=(dict(recommendation_engine.BASE_WEIGHTS), 4)):
            model = recommendation_engine.build_adaptive_model(profile)
        home = model["training"]["home"]
        self.assertTrue(home["rejected"])
        self.assertTrue(home["rebuilt"])
        self.assertTrue(home["updated"])
        self.assertEqual(home["positive"], 5)
        self.assertEqual(home["negative"], 5)
        self.assertEqual(model["weights"]["home"], recommendation_engine.BASE_WEIGHTS)

    def test_no_feedback_does_not_create_baseline_adaptive_weights(self):
        model = recommendation_engine.build_adaptive_model({})
        self.assertEqual(model["weights"], {})
        self.assertFalse(model["training"]["home"]["updated"])
        self.assertFalse(model["training"]["shorts"]["updated"])

    def test_reference_weights_are_the_challenger_incumbent(self):
        profile = self._profile()
        reference = dict(recommendation_engine.BASE_WEIGHTS)
        reference["query_overlap"] = 4.5
        profile["reference_ranker"] = {
            "version": recommendation_engine.FEATURE_VERSION,
            "weights": {"home": reference, "shorts": reference},
        }
        challenger = dict(recommendation_engine.BASE_WEIGHTS)
        challenger["query_overlap"] = 2.0
        with patch.object(recommendation_engine, "_train_pairwise",
                          return_value=(challenger, 4)):
            model = recommendation_engine.build_adaptive_model(profile)
        self.assertTrue(model["training"]["home"]["rejected"])
        self.assertEqual(model["weights"], {})
        self.assertEqual(profile["reference_ranker"]["weights"]["home"], reference)

    def test_small_feedback_batch_does_not_promote_a_new_model(self):
        profile = self._profile()
        profile["feedback_events"] = profile["feedback_events"][:1]
        model = recommendation_engine.build_adaptive_model(profile)
        self.assertFalse(model["training"]["home"]["updated"])
        self.assertEqual(model["training"]["home"]["last_event_at"], profile["feedback_events"][0]["at"])


class YouTubeLiveDiscoveryTests(unittest.TestCase):
    def test_youtube_live_search_uses_provider_live_filter(self):
        entry = {
            "id": "abcdefghijk",
            "webpage_url": "https://www.youtube.com/watch?v=abcdefghijk",
            "live_status": "is_live",
            "title": "Live broadcast",
        }

        class FakeDownloader:
            def __enter__(self):
                return self
            def __exit__(self, *args):
                return False
            def extract_info(self, url, download=False):
                self.search_url = url
                return {"entries": [entry]}

        fake = FakeDownloader()
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", return_value=fake):
            rows = feed_bridge._fetch_youtube_live_page("news", 8, 0)

        self.assertEqual(len(rows), 1)
        self.assertTrue(rows[0]["is_live"])
        self.assertEqual(rows[0]["live_status"], "is_live")
        self.assertIn("sp=EgJAAQ%3D%3D", fake.search_url)

    def test_youtube_live_search_rejects_upcoming_and_unconfirmed_entries(self):
        entries = [
            {"id": "abcdefghijl", "webpage_url": "https://www.youtube.com/watch?v=abcdefghijl",
             "live_status": "is_upcoming"},
            {"id": "abcdefghijm", "webpage_url": "https://www.youtube.com/watch?v=abcdefghijm",
             "title": "LIVE NOW"},
        ]
        class FakeDownloader:
            def __enter__(self):
                return self
            def __exit__(self, *args):
                return False
            def extract_info(self, url, download=False):
                self.search_url = url
                return {"entries": entries}

        fake = FakeDownloader()
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", return_value=fake):
            rows = feed_bridge._fetch_youtube_live_page("news", 8, 0)

        self.assertEqual(rows, [])
        self.assertIn("sp=EgJAAQ%3D%3D", fake.search_url)


class ShortsCandidateFilterTests(unittest.TestCase):
    def test_explicit_shorts_and_reels_routes_are_accepted_without_duration(self):
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/shorts/abc123", "duration": 0
        }))
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.instagram.com/reel/abc123/", "duration": 0
        }))

    def test_unknown_duration_generic_watch_result_is_rejected(self):
        # A generic watch URL without duration metadata cannot be assumed to
        # be a Short; only explicit Shorts/Reels routes bypass duration checks.
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc123", "duration": 0,
            "_indexed_result": True,
        }))

    def test_known_long_video_is_never_accepted_as_a_short(self):
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc123", "duration": 181
        }))
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/shorts/abc123", "duration": 240
        }))

    def test_verified_short_duration_is_accepted_on_generic_video_route(self):
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc123", "duration": 45
        }))


class CreatorIdentityTests(unittest.TestCase):
    def test_source_creator_identity_is_preserved(self):
        identity = feed_bridge._creator_identity({
            "channel_id": "UC123",
            "channel_url": "https://www.youtube.com/@creator",
            "channel_thumbnail": "https://cdn.example.test/avatar.jpg",
        })
        self.assertEqual(identity, {
            "channel_id": "UC123",
            "channel_url": "https://www.youtube.com/@creator",
            "creator_avatar": "https://cdn.example.test/avatar.jpg",
        })

    def test_invalid_creator_image_and_profile_urls_are_not_exposed(self):
        identity = feed_bridge._creator_identity({
            "channel_id": "UC123",
            "channel_url": "javascript:alert(1)",
            "uploader_thumbnail": "data:image/png;base64,AAAA",
        })
        self.assertEqual(identity, {
            "channel_id": "UC123",
            "channel_url": "",
            "creator_avatar": "",
        })


class SubtitleTrackTests(unittest.TestCase):
    def test_manual_and_automatic_caption_tracks_are_both_exposed(self):
        info = {
            "subtitles": {
                "en": [{"url": "https://cdn.example.test/manual.vtt", "ext": "vtt", "name": "English"}]
            },
            "automatic_captions": {
                "en": [{"url": "https://cdn.example.test/auto.vtt", "ext": "vtt", "name": "English auto"}],
                "hi": [{"url": "https://cdn.example.test/hindi.vtt", "ext": "vtt", "name": "Hindi"}],
            },
        }
        tracks = feed_bridge._subtitle_tracks(info)
        self.assertEqual(
            {track["url"] for track in tracks},
            {
                "https://cdn.example.test/manual.vtt",
                "https://cdn.example.test/auto.vtt",
                "https://cdn.example.test/hindi.vtt",
            },
        )

    def test_duplicate_caption_url_is_returned_once(self):
        url = "https://cdn.example.test/shared.vtt"
        tracks = feed_bridge._subtitle_tracks({
            "subtitles": {"en": [{"url": url, "ext": "vtt"}]},
            "automatic_captions": {"en": [{"url": url, "ext": "vtt"}]},
        })
        self.assertEqual(len(tracks), 1)

    def test_only_caption_matching_source_audio_language_is_default(self):
        tracks = feed_bridge._subtitle_tracks({
            "language": "hi-IN",
            "subtitles": {
                "ru": [{"url": "https://cdn.example.test/russian.vtt", "ext": "vtt"}],
                "hi": [{"url": "https://cdn.example.test/hindi.vtt", "ext": "vtt"}],
            },
            "automatic_captions": {
                "en": [{"url": "https://cdn.example.test/english-auto.vtt", "ext": "vtt"}],
            },
        })
        defaults = [track for track in tracks if track["is_default"]]
        self.assertEqual(len(defaults), 1)
        self.assertEqual(defaults[0]["language"], "hi")

    def test_no_caption_is_default_when_source_audio_language_is_unknown(self):
        tracks = feed_bridge._subtitle_tracks({
            "subtitles": {
                "ru": [{"url": "https://cdn.example.test/russian.vtt", "ext": "vtt"}],
                "hi": [{"url": "https://cdn.example.test/hindi.vtt", "ext": "vtt"}],
            }
        })
        self.assertFalse(any(track["is_default"] for track in tracks))

    def test_selected_audio_format_wins_over_alternate_audio_languages(self):
        tracks = feed_bridge._subtitle_tracks({
            "language": "ru",
            "audio_languages": ["ru", "hi"],
            "requested_formats": [
                {"acodec": "none", "language": "ru"},
                {"acodec": "mp4a.40.2", "language": "hi"},
            ],
            "subtitles": {
                "ru": [{"url": "https://cdn.example.test/russian.vtt", "ext": "vtt"}],
                "hi": [{"url": "https://cdn.example.test/hindi.vtt", "ext": "vtt"}],
            },
        })
        defaults = [track for track in tracks if track["is_default"]]
        self.assertEqual(len(defaults), 1)
        self.assertEqual(defaults[0]["language"], "hi")


class PlaybackAudioPairTests(unittest.TestCase):
    def test_separate_audio_and_video_formats_are_paired_without_requested_formats(self):
        class FakeYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Test clip",
                    "formats": [
                        {"url": "https://cdn.example.test/video.mp4", "vcodec": "avc1", "acodec": "none", "height": 720, "tbr": 1200},
                        {"url": "https://cdn.example.test/audio.m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128, "tbr": 128},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/clip"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "merged_tracks")
        self.assertEqual(result["video_url"], "https://cdn.example.test/video.mp4")
        self.assertEqual(result["audio_url"], "https://cdn.example.test/audio.m4a")

    def test_video_only_info_url_is_not_reported_as_audible_playback(self):
        class FakeYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "url": "https://cdn.example.test/video-only.mp4",
                    "vcodec": "avc1", "acodec": "none",
                    "formats": [
                        {"url": "https://cdn.example.test/video-only.mp4", "vcodec": "avc1", "acodec": "none"}
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/silent"))
        self.assertFalse(result["ok"])


    def test_direct_mp4_url_skips_extractor_and_uses_fast_path(self):
        class UnexpectedYoutubeDL:
            def __init__(self, _options):
                raise AssertionError("yt-dlp must not run for a direct media URL")
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", UnexpectedYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://cdn.example.test/video.mp4?token=temporary"
            ))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "direct")
        self.assertEqual(result["resolution_path"], "direct_url_fast_path")
        self.assertEqual(result["url"], "https://cdn.example.test/video.mp4?token=temporary")

    def test_direct_hls_and_dash_urls_are_classified_as_manifests(self):
        for url in (
            "https://cdn.example.test/master.m3u8?token=temporary",
            "https://cdn.example.test/manifest.mpd?token=temporary",
        ):
            with self.subTest(url=url):
                result = json.loads(feed_bridge.resolve_playback_url(url))
                self.assertTrue(result["ok"])
                self.assertEqual(result["mode"], "manifest")
                self.assertEqual(result["resolution_path"], "direct_url_fast_path")

    def test_long_form_prefers_adaptive_manifest_when_available(self):
        class FakeYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Long-form test",
                    "duration": 900,
                    "formats": [
                        {"url": "https://cdn.example.test/master.m3u8", "protocol": "m3u8_native",
                         "height": 1080, "tbr": 5000, "vcodec": "avc1", "acodec": "mp4a"},
                        {"url": "https://cdn.example.test/video.mp4", "protocol": "https",
                         "height": 720, "vcodec": "avc1", "acodec": "mp4a"},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/long"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "manifest")
        self.assertEqual(result["mime_type"], "application/x-mpegURL")
        self.assertEqual(result["url"], "https://cdn.example.test/master.m3u8")

    def test_long_form_uses_master_manifest_url_when_extractor_exposes_one(self):
        class FakeYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Adaptive test",
                    "duration": 600,
                    "manifest_url": "https://cdn.example.test/master.m3u8?session=1",
                    "formats": [
                        {"url": "https://cdn.example.test/variant-1080.m3u8",
                         "protocol": "m3u8_native", "height": 1080, "tbr": 4000},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/adaptive"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["url"], "https://cdn.example.test/master.m3u8?session=1")
        self.assertEqual(result["mime_type"], "application/x-mpegURL")

    def test_short_clip_prefers_progressive_stream_for_fast_start(self):
        class FakeYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Short test",
                    "duration": 24,
                    "formats": [
                        {"url": "https://cdn.example.test/master.m3u8", "protocol": "m3u8_native",
                         "height": 1080, "tbr": 5000, "vcodec": "avc1", "acodec": "mp4a"},
                        {"url": "https://cdn.example.test/video.mp4", "protocol": "https",
                         "height": 720, "vcodec": "avc1", "acodec": "mp4a"},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/short"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "combined")
        self.assertEqual(result["url"], "https://cdn.example.test/video.mp4")


class PlaybackCodecPreferenceTests(unittest.TestCase):
    def test_avc_video_track_is_preferred_over_higher_resolution_vp9(self):
        class FakeYoutubeDL:
            def __init__(self, options):
                self.options = options
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Codec preference test",
                    "formats": [
                        {"url": "https://cdn.example.test/vp9-1080.webm", "vcodec": "vp09.00.40.08",
                         "acodec": "none", "height": 1080, "tbr": 4000},
                        {"url": "https://cdn.example.test/avc-720.mp4", "vcodec": "avc1.64001f",
                         "acodec": "none", "height": 720, "tbr": 1800},
                        {"url": "https://cdn.example.test/audio.m4a", "vcodec": "none",
                         "acodec": "mp4a.40.2", "abr": 128, "tbr": 128},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/codec"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "merged_tracks")
        self.assertEqual(result["video_url"], "https://cdn.example.test/avc-720.mp4")

    def test_combined_avc_is_preferred_over_higher_resolution_vp9(self):
        class FakeYoutubeDL:
            def __init__(self, options):
                self.options = options
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return {
                    "title": "Combined codec preference test",
                    "formats": [
                        {"url": "https://cdn.example.test/vp9-1080.webm", "vcodec": "vp09.00.40.08",
                         "acodec": "opus", "height": 1080, "tbr": 4000},
                        {"url": "https://cdn.example.test/avc-720.mp4", "vcodec": "avc1.64001f",
                         "acodec": "mp4a.40.2", "height": 720, "tbr": 1800},
                    ],
                }
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/codec-combined"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "combined")
        self.assertEqual(result["url"], "https://cdn.example.test/avc-720.mp4")


    def test_strict_avc_mode_rejects_vp9_even_if_extractor_ignores_selector(self):
        class IgnoresFormatSelector:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, *_args, **_kwargs):
                return {
                    "title": "VP9-only source",
                    "formats": [{
                        "url": "https://cdn.example.test/vp9.webm",
                        "vcodec": "vp09.00.40.08", "acodec": "opus",
                        "height": 720, "tbr": 1500,
                    }],
                }

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", IgnoresFormatSelector):
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://example.test/watch/vp9-only",
                preferred_video_codec="avc1"
            ))
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "compatible_stream_unavailable")

    def test_decoder_recovery_requests_avc_only_and_reports_when_unavailable(self):
        observed_formats = []
        class NoAvcYoutubeDL:
            def __init__(self, options):
                observed_formats.append(options.get("format", ""))
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, *_args, **_kwargs):
                raise RuntimeError("Requested format is not available")

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", NoAvcYoutubeDL):
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://example.test/watch/vp9-only",
                preferred_video_codec="avc1"
            ))
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "compatible_codec_unavailable")
        self.assertFalse(result["retryable"])
        self.assertEqual(len(observed_formats), 1)
        self.assertTrue(all("vcodec^=avc1" in value for value in observed_formats))


class PlaylistDiscoveryTests(unittest.TestCase):
    def test_youtube_playlist_filter_returns_playlist_entities_only(self):
        from urllib.parse import urlparse, parse_qs
        captured = {}

        class FakeYoutubeDL:
            def __init__(self, options):
                captured["options"] = options

            def __enter__(self):
                return self

            def __exit__(self, *_args):
                return False

            def extract_info(self, url, download=False):
                captured["url"] = url
                return {"entries": [
                    {
                        "id": "PL_public123",
                        "url": "https://www.youtube.com/playlist?list=PL_public123",
                        "title": "Public playlist",
                        "uploader": "Creator",
                        "playlist_count": 42,
                    },
                    {"id": "video123", "url": "https://www.youtube.com/watch?v=video123"},
                ]}

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            rows = feed_bridge._fetch_youtube_playlists("ambient music", 8)

        params = parse_qs(urlparse(captured["url"]).query)
        self.assertEqual(params.get("search_query"), ["ambient music"])
        self.assertEqual(params.get("sp"), ["EgIQAw=="])
        self.assertEqual(captured["options"]["extract_flat"], "in_playlist")
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["id"], "PL_public123")
        self.assertEqual(rows[0]["playlist_count"], 42)


class YouTubePlaylistHtmlFallbackTests(unittest.TestCase):
    def test_playlist_renderer_html_is_parsed_when_extractor_layout_changes(self):
        html = r'''
        <script>
        {"playlistRenderer":{
          "playlistId":"PL_fallback_123",
          "title":{"runs":[{"text":"Fallback playlist"}]},
          "shortBylineText":{"simpleText":"Creator"},
          "videoCount":"37",
          "thumbnail":{"thumbnails":[{"url":"https://img.example.test/playlist.jpg"}]}
        }}
        </script>
        '''
        rows = feed_bridge._parse_youtube_playlist_html(html, 8)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["id"], "PL_fallback_123")
        self.assertEqual(rows[0]["title"], "Fallback playlist")
        self.assertEqual(rows[0]["uploader"], "Creator")
        self.assertEqual(rows[0]["playlist_count"], 37)
        self.assertEqual(rows[0]["thumbnail"], "https://img.example.test/playlist.jpg")

    def test_duplicate_playlist_renderers_are_deduplicated(self):
        renderer = '"playlistRenderer":{"playlistId":"PL_same","title":{"simpleText":"Same"}}'
        rows = feed_bridge._parse_youtube_playlist_html(renderer + renderer, 8)
        self.assertEqual(len(rows), 1)


    def test_abbreviated_playlist_counts_are_expanded(self):
        html = r'''
        "playlistRenderer":{"playlistId":"PL_count_k","title":{"simpleText":"K"},"videoCountText":{"simpleText":"1.2K videos"}}
        "playlistRenderer":{"playlistId":"PL_count_m","title":{"simpleText":"M"},"videoCountText":{"simpleText":"2.5M videos"}}
        '''
        rows = feed_bridge._parse_youtube_playlist_html(html, 8)
        counts = {row["id"]: row["playlist_count"] for row in rows}
        self.assertEqual(counts["PL_count_k"], 1200)
        self.assertEqual(counts["PL_count_m"], 2_500_000)


class PersistentDiscoveryDeduplicationTests(unittest.TestCase):
    def test_seen_candidates_are_filtered_even_on_first_page(self):
        url = "https://example.com/video"
        self.assertTrue(feed_bridge._candidate_was_seen(url, set(), {url}))
        self.assertFalse(feed_bridge._candidate_was_seen(
            "https://example.com/new", set(), {url}
        ))

    def test_request_local_duplicates_are_filtered_without_persistent_history(self):
        url = "https://example.com/video"
        self.assertTrue(feed_bridge._candidate_was_seen(url, {url}, set()))
        self.assertFalse(feed_bridge._candidate_was_seen(
            "https://example.com/new", {url}, set()
        ))


class AdaptiveContainerSelectionTests(unittest.TestCase):
    def test_h264_aac_streams_select_mp4(self):
        self.assertEqual(ytdlp_bridge._merge_container_for_formats(
            {"vcodec": "avc1.640028", "ext": "mp4"},
            {"acodec": "mp4a.40.2", "ext": "m4a"},
        ), "mp4")

    def test_vp9_opus_streams_select_webm(self):
        self.assertEqual(ytdlp_bridge._merge_container_for_formats(
            {"vcodec": "vp9", "ext": "webm"},
            {"acodec": "opus", "ext": "webm"},
        ), "webm")

    def test_incompatible_audio_video_pair_falls_back_to_mkv(self):
        self.assertEqual(ytdlp_bridge._merge_container_for_formats(
            {"vcodec": "avc1.640028", "ext": "mp4"},
            {"acodec": "opus", "ext": "webm"},
        ), "mkv")


class DiscoveryEntryUrlTests(unittest.TestCase):
    def test_only_native_youtube_search_may_synthesize_a_watch_url(self):
        from feed_bridge import _discovery_entry_url
        entry = {"id": "abc123"}
        self.assertEqual(
            _discovery_entry_url(entry, "ytsearch"),
            "https://www.youtube.com/watch?v=abc123",
        )
        self.assertEqual(_discovery_entry_url(entry, "websearch"), "")

    def test_indexed_platform_url_is_preserved_without_rewriting(self):
        from feed_bridge import _discovery_entry_url
        entry = {"id": "clip42", "url": "https://www.tiktok.com/@creator/video/42"}
        self.assertEqual(
            _discovery_entry_url(entry, "websearch"),
            "https://www.tiktok.com/@creator/video/42",
        )


class ExtractorRegistryMatchingTests(unittest.TestCase):
    def test_bundled_ytdlp_registry_matches_real_platform_url_fixtures(self):
        classes = ytdlp_bridge._extractor_classes()
        if not classes:
            self.skipTest("yt-dlp extractor registry is unavailable in this test environment")
        fixtures = {
            "https://www.youtube.com/watch?v=BaW_jenozKc": ("Youtube", "Youtube"),
            "https://www.instagram.com/p/C0DP5m1o5h1/": ("Instagram", "Instagram"),
            "https://www.tiktok.com/@scout2015/video/6718335390845095173": ("TikTok", "TikTok"),
            "https://www.facebook.com/watch/?v=1": ("Facebook", "Facebook"),
            "https://vimeo.com/76979871": ("Vimeo", "Vimeo"),
            "https://www.dailymotion.com/video/x7u5b8b": ("Dailymotion", "Dailymotion"),
            "https://www.reddit.com/r/videos/comments/abc/test/": ("Reddit", "Reddit"),
            "https://x.com/i/status/20": ("Twitter", "Twitter"),
            "https://rumble.com/v1abc-test.html": ("Rumble", "Rumble"),
            "https://www.twitch.tv/videos/123": ("Twitch", "Twitch"),
        }
        from extractor_locator import locate_extractor
        for url, (expected_key, _label) in fixtures.items():
            with self.subTest(url=url):
                result = locate_extractor(url, classes)
                keys = {item["key"].lower() for item in result["matched_extractors"]}
                self.assertIn(expected_key.lower(), keys,
                    "Bundled yt-dlp registry does not match this platform URL")

    def test_known_platform_urls_match_their_dedicated_extractors(self):
        class FakeExtractor:
            IE_NAME = "fake"
            @classmethod
            def ie_key(cls):
                return cls.IE_NAME
            @classmethod
            def suitable(cls, url):
                return cls.domain in url

        def extractor(name, domain):
            return type(name, (FakeExtractor,), {"IE_NAME": name, "domain": domain})

        registry = [
            extractor("Youtube", "youtube.com"),
            extractor("Instagram", "instagram.com"),
            extractor("TikTok", "tiktok.com"),
            extractor("Facebook", "facebook.com"),
            extractor("Vimeo", "vimeo.com"),
            extractor("Dailymotion", "dailymotion.com"),
            extractor("Reddit", "reddit.com"),
            extractor("Twitter", "x.com"),
            extractor("Rumble", "rumble.com"),
            extractor("Twitch", "twitch.tv"),
        ]
        cases = {
            "https://www.youtube.com/watch?v=abc": "Youtube",
            "https://www.instagram.com/reel/abc/": "Instagram",
            "https://www.tiktok.com/@creator/video/123": "TikTok",
            "https://www.facebook.com/watch/?v=123": "Facebook",
            "https://vimeo.com/12345": "Vimeo",
            "https://www.dailymotion.com/video/abc": "Dailymotion",
            "https://www.reddit.com/r/videos/comments/abc/test/": "Reddit",
            "https://x.com/user/status/123": "Twitter",
            "https://rumble.com/vabc-test.html": "Rumble",
            "https://www.twitch.tv/videos/123": "Twitch",
        }
        for url, expected in cases.items():
            with self.subTest(url=url):
                from extractor_locator import locate_extractor
                match = locate_extractor(url, registry)
                self.assertEqual(match["primary_extractor"]["key"], expected)
                self.assertGreaterEqual(match["matched_extractor_count"], 1)


class PlaylistPaginationTests(unittest.TestCase):
    def test_playlist_analysis_requests_the_requested_page(self):
        captured = {}

        class FakeYoutubeDL:
            def __init__(self, options):
                captured.update(options)

            def __enter__(self):
                return self

            def __exit__(self, *_args):
                return False

            def extract_info(self, _url, download=False):
                self_download = download
                self.assert_download = self_download
                return {
                    "title": "Test playlist",
                    "id": "playlist-id",
                    "playlist_count": 90,
                    "entries": [{
                        "id": "video-31",
                        "ie_key": "Youtube",
                        "url": "https://www.youtube.com/watch?v=video31",
                        "title": "Video 31",
                    }],
                }

        with patch.object(ytdlp_bridge, "YoutubeDL", FakeYoutubeDL):
            result = json.loads(ytdlp_bridge.analyze_playlist(
                "https://www.youtube.com/playlist?list=example",
                limit=30,
                start=31,
            ))

        self.assertEqual(captured.get("playliststart"), 31)
        self.assertEqual(captured.get("playlistend"), 60)
        self.assertTrue(result["ok"])
        self.assertEqual(result["playlist_start"], 31)
        self.assertEqual(result["next_start"], 32)
        self.assertTrue(result["has_more"])
        self.assertEqual(result["entries"][0]["title"], "Video 31")


class YouTubeAccessClassificationTests(unittest.TestCase):
    def test_bot_verification_is_not_reported_as_sign_in_required(self):
        state, message = ytdlp_bridge._classify_access_error(
            "Sign in to confirm you're not a bot", ""
        )
        self.assertEqual(state, "verification_required")
        self.assertIn("not a normal sign-in error", message.lower())

    def test_proof_of_origin_token_is_a_verification_requirement(self):
        state, message = ytdlp_bridge._classify_access_error(
            "Missing PO Token for youtube", ""
        )
        self.assertEqual(state, "verification_required")
        self.assertIn("Proof-of-Origin", message)

    def test_real_private_video_login_requirement_remains_authentication_error(self):
        state, _ = ytdlp_bridge._classify_access_error(
            "This is a private video; login required", ""
        )
        self.assertEqual(state, "authentication_required")






class SegmentedDownloadTests(unittest.TestCase):
    def test_fallback_cleanup_removes_all_four_range_parts(self):
        with tempfile.TemporaryDirectory() as directory:
            for index in range(4):
                with open(os.path.join(directory, "range_%d.part" % index), "wb") as stream:
                    stream.write(b"partial")
            with open(os.path.join(directory, "range_manifest.json"), "w") as stream:
                stream.write("{}")
            with open(os.path.join(directory, "keep-this.txt"), "w") as stream:
                stream.write("unrelated")
            ytdlp_bridge._clear_segmented_http_state(directory)
            self.assertFalse(any(
                os.path.exists(os.path.join(directory, "range_%d.part" % index))
                for index in range(4)
            ))
            self.assertFalse(os.path.exists(os.path.join(directory, "range_manifest.json")))
            self.assertTrue(os.path.exists(os.path.join(directory, "keep-this.txt")))

    def test_parallel_ranges_assemble_exact_file(self):
        payload = b"mobster-range-test"
        class FakeRequestException(Exception):
            pass
        class FakeResponse:
            def __init__(self, start, end, probe=False):
                self.status_code = 206
                self.data = payload[start:end + 1]
                self.headers = {
                    "Content-Range": f"bytes {start}-{end}/{len(payload)}",
                    "ETag": '"stable-v1"',
                }
                if probe:
                    self.headers["Content-Disposition"] = 'attachment; filename="video.mp4"'
            def close(self):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def iter_content(self, chunk_size):
                if self.data:
                    yield self.data

        class FakeRequests:
            RequestException = FakeRequestException
            @staticmethod
            def get(_url, headers, **_kwargs):
                value = headers["Range"]
                if value == "bytes=0-0":
                    return FakeResponse(0, 0, probe=True)
                start, end = map(int, value.removeprefix("bytes=").split("-"))
                return FakeResponse(start, end)

        with tempfile.TemporaryDirectory() as directory:
            progress = os.path.join(directory, "progress.json")
            control = os.path.join(directory, "control")
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                output = ytdlp_bridge._try_segmented_http_download(
                    "https://cdn.example.test/video.mp4", directory, progress, control
                )
            with open(output, "rb") as downloaded:
                self.assertEqual(downloaded.read(), payload)

    def test_rejects_range_response_with_inconsistent_content_length(self):
        payload = b"0123456789abcdefgh"
        class FakeRequestException(Exception):
            pass
        class FakeResponse:
            def __init__(self, start, end, probe=False):
                self.status_code = 206
                self.headers = {
                    "Content-Range": f"bytes {start}-{end}/{len(payload)}",
                    "ETag": '"stable-v1"',
                }
                if not probe:
                    self.headers["Content-Length"] = str(end - start)
                else:
                    self.headers["Content-Disposition"] = 'attachment; filename="video.mp4"'
            def close(self):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def iter_content(self, chunk_size):
                yield payload[0:1]
        class FakeRequests:
            RequestException = FakeRequestException
            @staticmethod
            def get(_url, headers, **_kwargs):
                value = headers["Range"]
                if value == "bytes=0-0":
                    return FakeResponse(0, 0, probe=True)
                start, end = map(int, value.removeprefix("bytes=").split("-"))
                return FakeResponse(start, end)
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                with self.assertRaises(ytdlp_bridge._RangeUnsupported):
                    ytdlp_bridge._try_segmented_http_download(
                        "https://cdn.example.test/video.mp4", directory,
                        os.path.join(directory, "progress.json"),
                        os.path.join(directory, "control"),
                    )
            part = os.path.join(directory, "range_0.part")
            self.assertFalse(os.path.exists(part))
    def test_truncated_range_resumes_at_exact_persisted_offset(self):
        payload = b"0123456789abcdefgh"
        requested = []
        first_segment_attempts = 0

        class FakeRequestException(Exception):
            pass

        class FakeResponse:
            def __init__(self, start, end, data, probe=False):
                self.status_code = 206
                self.data = data
                self.headers = {
                    "Content-Range": f"bytes {start}-{end}/{len(payload)}",
                    "Content-Length": str(end - start + 1),
                    "ETag": '"stable-v1"',
                }
                if probe:
                    self.headers["Content-Disposition"] = 'attachment; filename="video.mp4"'

            def close(self):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *_args):
                return False

            def iter_content(self, chunk_size):
                if self.data:
                    yield self.data

        class FakeRequests:
            RequestException = FakeRequestException

            @staticmethod
            def get(_url, headers, **_kwargs):
                nonlocal first_segment_attempts
                value = headers["Range"]
                if value == "bytes=0-0":
                    return FakeResponse(0, 0, payload[:1], probe=True)
                start, end = map(int, value.removeprefix("bytes=").split("-"))
                requested.append((start, end))
                data = payload[start:end + 1]
                if start == 0:
                    first_segment_attempts += 1
                    if first_segment_attempts == 1:
                        data = data[:2]
                return FakeResponse(start, end, data)

        with tempfile.TemporaryDirectory() as directory:
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                output = ytdlp_bridge._try_segmented_http_download(
                    "https://cdn.example.test/video.mp4",
                    directory,
                    os.path.join(directory, "progress.json"),
                    os.path.join(directory, "control"),
                )
            with open(output, "rb") as downloaded:
                self.assertEqual(downloaded.read(), payload)

        self.assertIn((0, 8), requested)
        self.assertIn((2, 8), requested)

    def test_parallel_ranges_fall_back_without_a_stable_validator(self):
        class FakeRequestException(Exception):
            pass

        class FakeResponse:
            status_code = 206
            headers = {"Content-Range": "bytes 0-0/18"}

            def close(self):
                pass

        class FakeRequests:
            RequestException = FakeRequestException

            @staticmethod
            def get(_url, **_kwargs):
                return FakeResponse()

        with tempfile.TemporaryDirectory() as directory:
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                result = ytdlp_bridge._try_segmented_http_download(
                    "https://cdn.example.test/video.mp4",
                    directory,
                    os.path.join(directory, "progress.json"),
                    os.path.join(directory, "control"),
                )
            self.assertIsNone(result)
            self.assertFalse(os.path.exists(os.path.join(directory, "range_manifest.json")))

    def test_rejects_untrusted_range_responses(self):
        payload = b"0123456789abcdefgh"
        scenarios = ("ignored_range", "range_start", "changed_total", "changed_etag", "missing_etag", "malformed_length", "range_not_satisfiable")

        for scenario in scenarios:
            with self.subTest(scenario=scenario):
                class FakeRequestException(Exception):
                    pass

                class FakeResponse:
                    def __init__(self, start, end, probe=False):
                        self.status_code = 206
                        self.headers = {
                            "Content-Range": f"bytes {start}-{end}/{len(payload)}",
                            "ETag": '"stable-v1"',
                        }
                        if probe:
                            self.headers["Content-Disposition"] = 'attachment; filename="video.mp4"'
                        elif scenario == "ignored_range":
                            self.status_code = 200
                        elif scenario == "range_start":
                            self.headers["Content-Range"] = f"bytes {start + 1}-{end}/{len(payload)}"
                        elif scenario == "changed_total":
                            self.headers["Content-Range"] = f"bytes {start}-{end}/{len(payload) + 1}"
                        elif scenario == "changed_etag":
                            self.headers["ETag"] = '"stable-v2"'
                        elif scenario == "missing_etag":
                            self.headers.pop("ETag")
                        elif scenario == "malformed_length":
                            self.headers["Content-Length"] = "not-a-number"
                        elif scenario == "range_not_satisfiable":
                            self.status_code = 416

                    def close(self):
                        pass

                    def __enter__(self):
                        return self

                    def __exit__(self, *_args):
                        return False

                    def iter_content(self, chunk_size):
                        yield payload

                class FakeRequests:
                    RequestException = FakeRequestException

                    @staticmethod
                    def get(_url, headers, **_kwargs):
                        value = headers["Range"]
                        if value == "bytes=0-0":
                            return FakeResponse(0, 0, probe=True)
                        start, end = map(int, value.removeprefix("bytes=").split("-"))
                        return FakeResponse(start, end)

                with tempfile.TemporaryDirectory() as directory:
                    with patch.object(ytdlp_bridge, "requests", FakeRequests):
                        with self.assertRaises(ytdlp_bridge._RangeUnsupported):
                            ytdlp_bridge._try_segmented_http_download(
                                "https://cdn.example.test/video.mp4",
                                directory,
                                os.path.join(directory, "progress.json"),
                                os.path.join(directory, "control"),
                            )

    def test_resume_manifest_does_not_persist_signed_url(self):
        signed_url = "https://cdn.example.test/video.mp4?token=secret-signed-token"

        class FakeRequestException(Exception):
            pass

        class FakeResponse:
            status_code = 206
            headers = {
                "Content-Range": "bytes 0-0/64",
                "ETag": '"stable-v1"',
                "Content-Disposition": 'attachment; filename="video.mp4"',
            }
            def close(self):
                pass

        class FakeRequests:
            RequestException = FakeRequestException
            @staticmethod
            def get(_url, headers, **_kwargs):
                if headers.get("Range") == "bytes=0-0":
                    return FakeResponse()
                raise FakeRequestException("simulated connection loss")

        with tempfile.TemporaryDirectory() as directory:
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                with self.assertRaisesRegex(RuntimeError, "Network interrupted"):
                    ytdlp_bridge._try_segmented_http_download(
                        signed_url,
                        directory,
                        os.path.join(directory, "progress.json"),
                        os.path.join(directory, "control"),
                    )
            with open(os.path.join(directory, "range_manifest.json"), encoding="utf-8") as stream:
                manifest = json.load(stream)
            serialized = json.dumps(manifest)
            self.assertNotIn("secret-signed-token", serialized)
            self.assertNotIn("video.mp4?token=", serialized)
            self.assertEqual(manifest["version"], 3)
            self.assertEqual(len(manifest["url_fingerprint"]), 64)
    def test_interrupted_segment_retries_from_saved_offset(self):
        payload = b"mobster-retry-test"
        class FakeRequestException(Exception):
            pass
        class FakeResponse:
            def __init__(self, start, end, probe=False, fail_after=None):
                self.status_code = 206
                self.data = payload[start:end + 1]
                self.fail_after = fail_after
                self.headers = {
                    "Content-Range": f"bytes {start}-{end}/{len(payload)}",
                    "ETag": '"stable-v1"',
                }
                if probe:
                    self.headers["Content-Disposition"] = 'attachment; filename="video.mp4"'
            def close(self):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def iter_content(self, chunk_size):
                if self.fail_after is not None:
                    yield self.data[:self.fail_after]
                    raise FakeRequestException("simulated network loss")
                if self.data:
                    yield self.data

        calls = []
        class FakeRequests:
            RequestException = FakeRequestException
            @staticmethod
            def get(_url, headers, **_kwargs):
                value = headers["Range"]
                calls.append(value)
                if value == "bytes=0-0":
                    return FakeResponse(0, 0, probe=True)
                start, end = map(int, value.removeprefix("bytes=").split("-"))
                if value == "bytes=0-8":
                    return FakeResponse(start, end, fail_after=3)
                return FakeResponse(start, end)

        with tempfile.TemporaryDirectory() as directory:
            progress = os.path.join(directory, "progress.json")
            control = os.path.join(directory, "control")
            with patch.object(ytdlp_bridge, "requests", FakeRequests):
                output = ytdlp_bridge._try_segmented_http_download(
                    "https://cdn.example.test/video.mp4", directory, progress, control
                )
            with open(output, "rb") as downloaded:
                self.assertEqual(downloaded.read(), payload)
        self.assertIn("bytes=3-8", calls)


class MultiConnectionRangeParsingTests(unittest.TestCase):
    def test_parses_content_range_header(self):
        self.assertEqual(
            ytdlp_bridge._parse_content_range("bytes 128-255/4096"),
            (128, 255, 4096),
        )

    def test_rejects_malformed_content_range_header(self):
        self.assertIsNone(ytdlp_bridge._parse_content_range("bytes */4096"))
        self.assertIsNone(ytdlp_bridge._parse_content_range("bytes 0-99/*"))
        self.assertIsNone(ytdlp_bridge._parse_content_range("bytes 10-9/4096"))
        self.assertIsNone(ytdlp_bridge._parse_content_range("bytes 0-4096/4096"))
        self.assertIsNone(ytdlp_bridge._parse_content_range("bytes 0-1/0"))


class AdaptivePlaybackSelectionTests(unittest.TestCase):
    def _resolve(self, info):
        class FakeYoutubeDL:
            def __init__(self, options):
                self.options = options
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, _url, download=False):
                return info

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", FakeYoutubeDL):
            return json.loads(feed_bridge.resolve_playback_url("https://example.test/watch/1"))

    def test_long_form_prefers_hls_manifest_over_progressive_file(self):
        result = self._resolve({
            "title": "Long video",
            "duration": 300,
            "formats": [
                {"url": "https://cdn.example.test/video.mp4", "vcodec": "h264",
                 "acodec": "aac", "height": 720, "tbr": 2500, "protocol": "https"},
                {"url": "https://cdn.example.test/master.m3u8", "height": 720,
                 "tbr": 2200, "protocol": "m3u8_native"},
            ],
        })
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "manifest")
        self.assertTrue(result["url"].endswith("master.m3u8"))

    def test_short_clip_keeps_progressive_url_for_fast_start(self):
        result = self._resolve({
            "title": "Short clip",
            "duration": 25,
            "formats": [
                {"url": "https://cdn.example.test/clip.mp4", "vcodec": "h264",
                 "acodec": "aac", "height": 720, "tbr": 1800, "protocol": "https"},
                {"url": "https://cdn.example.test/clip.m3u8", "height": 720,
                 "tbr": 1600, "protocol": "m3u8_native"},
            ],
        })
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "combined")
        self.assertTrue(result["url"].endswith("clip.mp4"))

    def test_live_playback_prefers_adaptive_manifest(self):
        result = self._resolve({
            "title": "Live stream",
            "is_live": True,
            "formats": [
                {"url": "https://cdn.example.test/live.mp4", "vcodec": "h264",
                 "acodec": "aac", "height": 720, "protocol": "https"},
                {"url": "https://cdn.example.test/live.m3u8", "height": 720,
                 "protocol": "m3u8_native"},
            ],
        })
        self.assertTrue(result["ok"])
        self.assertEqual(result["mode"], "manifest")


class ExtractorPluginArchiveTests(unittest.TestCase):
    def test_accepts_a_standard_extractor_plugin_archive(self):
        with tempfile.TemporaryDirectory() as directory:
            archive_path = os.path.join(directory, "trusted-plugin.zip")
            with zipfile.ZipFile(archive_path, "w") as archive:
                archive.writestr(
                    "yt_dlp_plugins/extractor/example.py",
                    "from yt_dlp.extractor.common import InfoExtractor\\n"
                )
            result = ytdlp_bridge._inspect_plugin_archive(archive_path)
            self.assertEqual(result["entries"], 1)

    def test_rejects_path_traversal_in_plugin_archive(self):
        with tempfile.TemporaryDirectory() as directory:
            archive_path = os.path.join(directory, "unsafe-plugin.zip")
            with zipfile.ZipFile(archive_path, "w") as archive:
                archive.writestr("../outside.py", "raise RuntimeError('bad')")
                archive.writestr("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass")
            with self.assertRaisesRegex(ValueError, "unsafe file path"):
                ytdlp_bridge._inspect_plugin_archive(archive_path)

    def test_rejects_zip_without_extractor_or_postprocessor_module(self):
        with tempfile.TemporaryDirectory() as directory:
            archive_path = os.path.join(directory, "not-a-plugin.zip")
            with zipfile.ZipFile(archive_path, "w") as archive:
                archive.writestr("README.txt", "not a plugin")
            with self.assertRaisesRegex(ValueError, "must contain"):
                ytdlp_bridge._inspect_plugin_archive(archive_path)


class ShortsFilteringTests(unittest.TestCase):
    def test_known_short_duration_is_accepted(self):
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc", "duration": 58
        }))

    def test_long_watch_url_is_rejected(self):
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc", "duration": 420
        }))

    def test_unknown_duration_requires_explicit_short_route(self):
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/shorts/abc", "duration": 0
        }))
        self.assertTrue(feed_bridge._is_short_candidate({
            "url": "https://www.instagram.com/reel/abc/", "duration": 0
        }))
        # Generic watch URLs are ambiguous when flat search omits duration.
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.youtube.com/watch?v=abc", "duration": 0
        }))
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.tiktok.com/@creator/video/123", "duration": 0
        }))

    def test_long_reel_is_rejected(self):
        self.assertFalse(feed_bridge._is_short_candidate({
            "url": "https://www.instagram.com/reel/abc/", "duration": 240
        }))



class DiscoveryFanoutTests(unittest.TestCase):
    def setUp(self):
        with feed_bridge._SEARCH_CACHE_LOCK:
            feed_bridge._SEARCH_RESULT_CACHE.clear()

    def test_home_search_preserves_source_video_dimensions(self):
        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            if label != "YouTube":
                return []
            return [{
                "id": "portrait-ratio-test",
                "webpage_url": "https://www.youtube.com/watch?v=portrait-ratio-test",
                "title": "Portrait source video",
                "duration": 60,
                "width": 1080,
                "height": 1920,
                "extractor_key": "Youtube",
            }]

        with patch.object(feed_bridge, "_provider_is_cooling_down", return_value=False), \
                patch.object(feed_bridge, "_record_provider_result"), \
                patch.object(feed_bridge, "_candidate_was_seen", return_value=False), \
                patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "portrait aspect ratio metadata test", 8, 0, "{}", "home"
            ))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertEqual(len(result["videos"]), 1)
        self.assertEqual(result["videos"][0]["width"], 1080)
        self.assertEqual(result["videos"][0]["height"], 1920)

    def test_generic_home_fans_out_and_returns_more_than_one_provider_page(self):
        calls = []

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            calls.append((query, offset, per_source))
            hosts = {
                "YouTube": "www.youtube.com",
                "Facebook": "www.facebook.com",
                "Instagram": "www.instagram.com",
                "TikTok": "www.tiktok.com",
                "Vimeo": "vimeo.com",
                "Dailymotion": "www.dailymotion.com",
                "Reddit": "www.reddit.com",
                "X": "www.x.com",
                "Rumble": "rumble.com",
                "Twitch": "www.twitch.tv",
            }
            return [
                {
                    "id": "%s-%s-%d-%d" % (label, query.replace(" ", "-"), offset, index),
                    "webpage_url": "https://%s/video/%s-%d-%d" % (
                        hosts[label], query.replace(" ", "-"), offset, index
                    ),
                    "title": "%s clip %d" % (query, index),
                    "duration": 45,
                    "extractor_key": label,
                }
                for index in range(per_source)
            ]

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 0, "{}", "home"))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertGreaterEqual(len(result["videos"]), 24)
        self.assertGreater(len(calls), 1)
        self.assertTrue(result["has_more"])

    def test_partial_cross_platform_search_exposes_provider_failures_and_counts(self):
        hosts = {
            "YouTube": "www.youtube.com",
            "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com",
            "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com",
            "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com",
            "X": "www.x.com",
            "Rumble": "rumble.com",
            "Twitch": "www.twitch.tv",
        }

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            if label == "Instagram":
                raise RuntimeError("Instagram public index is rate-limited")
            if label not in {"YouTube", "Facebook"}:
                return []
            return [{
                "id": label + "-" + str(index),
                "webpage_url": "https://" + hosts[label] + "/clip/" + str(index),
                "title": label + " clip " + str(index),
                "duration": 45,
                "extractor_key": label,
            } for index in range(1)]

        with patch.object(feed_bridge, "_provider_is_cooling_down", return_value=False), patch.object(feed_bridge, "_record_provider_result"), patch.object(feed_bridge, "_candidate_was_seen", return_value=False), patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 0, "{}", "home"))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertGreater(result["source_counts"].get("YouTube", 0), 0)
        self.assertGreater(result["source_counts"].get("Facebook", 0), 0)
        self.assertTrue(any("Instagram" in error for error in result["provider_errors"]))


    def test_generic_home_queries_multiple_video_platforms(self):
        called_platforms = []

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            called_platforms.append(label)
            host = {
                "YouTube": "www.youtube.com",
                "Facebook": "www.facebook.com",
                "Instagram": "www.instagram.com",
                "TikTok": "www.tiktok.com",
                "Vimeo": "vimeo.com",
                "Dailymotion": "www.dailymotion.com",
                "Reddit": "www.reddit.com",
                "X": "www.x.com",
                "Rumble": "rumble.com",
                "Twitch": "www.twitch.tv",
            }[label]
            return [{
                "id": label + "-" + str(index),
                "webpage_url": "https://" + host + "/video/" + str(index),
                "title": label + " popular clip " + str(index),
                "duration": 45,
                "extractor_key": label,
            } for index in range(per_source)]

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 0, "{}", "home"))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertTrue({"YouTube", "Facebook", "Instagram", "TikTok"}.issubset(set(called_platforms)))
        self.assertTrue({"Vimeo", "Dailymotion", "Reddit", "X"}.issubset(set(called_platforms)))
        self.assertNotIn("SoundCloud", called_platforms)
        self.assertGreaterEqual(len(result["videos"]), 24)
        self.assertGreaterEqual(len(result["sources"]), 4)

    def test_ranker_compares_candidates_across_platforms_before_diversity_rerank(self):
        hosts = {"YouTube": "www.youtube.com", "Facebook": "www.facebook.com"}

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            if label not in hosts:
                return []
            return [{
                "id": label + "-" + str(index),
                "webpage_url": "https://" + hosts[label] + "/watch/" + str(index),
                "title": label + " clip " + str(index),
                "duration": 30,
                "platform": label,
            } for index in range(8)]

        calls = []
        def global_rank(items, profile, surface):
            calls.append((len(items), {item["platform"] for item in items}))
            return sorted(items, key=lambda item: item["title"], reverse=True)

        with patch.object(feed_bridge, "_provider_is_cooling_down", return_value=False), \
             patch.object(feed_bridge, "_record_provider_result"), \
             patch.object(feed_bridge, "_candidate_was_seen", return_value=False), \
             patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch), \
             patch.object(feed_bridge.recommendation_engine, "rank_candidates",
                          side_effect=global_rank):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 0, "{}", "home"))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][0], 16)
        self.assertEqual(calls[0][1], {"YouTube", "Facebook"})
        self.assertEqual(result["videos"][0]["platform"], "YouTube")
        self.assertEqual(result["videos"][1]["platform"], "YouTube")

    def test_sparse_home_page_still_advertises_next_discovery_lane(self):
        calls = []

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            calls.append((query, offset))
            return [{
                "id": "sparse-" + query.replace(" ", "-"),
                "webpage_url": "https://www.youtube.com/watch?v=sparse-" + query.replace(" ", "-"),
                "title": query,
                "duration": 40,
                "extractor_key": "Youtube",
            }]

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 0, "{}", "home"))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertGreater(len(result["videos"]), 0)
        self.assertTrue(result["has_more"])
        self.assertTrue(all(offset == 0 for _, offset in calls))

    def test_generic_shorts_uses_multiple_shorts_search_lanes(self):
        calls = []

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            calls.append(query)
            hosts = {
                "YouTube": ("www.youtube.com", "/shorts/"),
                "Internet Archive": ("archive.org", "/details/"),
                "PeerTube": ("peertube.example", "/videos/watch/"),
                "Wikimedia Commons": ("commons.wikimedia.org", "/wiki/"),
                "Instagram": ("www.instagram.com", "/reel/"),
                "TikTok": ("www.tiktok.com", "/@creator/video/"),
                "Facebook": ("www.facebook.com", "/reel/"),
                "Vimeo": ("vimeo.com", "/"),
                "Dailymotion": ("www.dailymotion.com", "/video/"),
                "Reddit": ("www.reddit.com", "/r/example/comments/"),
                "X": ("x.com", "/creator/status/"),
                "Rumble": ("rumble.com", "/v"),
                "Twitch": ("clips.twitch.tv", "/"),
                "Kick": ("kick.com", "/clips/"),
                "Odysee": ("odysee.com", "/@creator/"),
                "Bilibili": ("www.bilibili.com", "/video/"),
                "VK": ("vk.com", "/video"),
                "BitChute": ("www.bitchute.com", "/video/"),
            }
            host, route = hosts[label]
            return [{
                "id": "short-%d-%d" % (len(calls), index),
                "webpage_url": "https://%s%s%s" % (host, route, index + 100000),
                "title": "Short clip",
                "duration": 30,
                "extractor_key": label,
            } for index in range(per_source)]

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 24, 0, "{}", "shorts"
            ))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertGreaterEqual(len(result["videos"]), 8)
        self.assertGreater(len(calls), 1)

    def test_each_fresh_shorts_page_rotates_to_a_distinct_topic_lane(self):
        first_calls = []
        second_calls = []

        def fake_fetch(target):
            def capture(prefix, label, domain, query, surface, offset, per_source):
                target.append((label, query))
                return [{
                    "id": "%s-%s" % (label, query),
                    "webpage_url": "https://www.youtube.com/watch?v=%s-%s" % (
                        label.lower(), query.replace(" ", "-")
                    ),
                    "title": query,
                    "duration": 30,
                    "extractor_key": "Youtube",
                }]
            return capture

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch(first_calls)):
            first = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 12, 1, "{}", "shorts"
            ))
        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch(second_calls)):
            second = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 12, 2, "{}", "shorts"
            ))

        self.assertTrue(first["ok"], first.get("error"))
        self.assertTrue(second["ok"], second.get("error"))
        self.assertNotEqual(first_calls, second_calls)
        self.assertNotEqual(
            {query for _label, query in first_calls},
            {query for _label, query in second_calls}
        )

    def test_sparse_shorts_refill_fans_out_across_video_platforms(self):
        hosts = {
            "YouTube": "www.youtube.com", "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com", "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com", "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com", "X": "www.x.com",
            "Rumble": "rumble.com", "Twitch": "www.twitch.tv",
        }
        refill_queries = {"viral short videos", "trending reels", "popular creator clips"}
        called = []

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            called.append((label, query))
            if query in refill_queries:
                host = hosts[label]
                paths = {
                    "YouTube": "/watch?v=refill-" + label,
                    "Facebook": "/watch/refill-" + label,
                    "Instagram": "/reel/refill-" + label + "/",
                    "TikTok": "/@creator/video/123",
                    "Vimeo": "/123456",
                    "Dailymotion": "/video/refill-" + label,
                    "Reddit": "/comments/refill",
                    "X": "/creator/status/123",
                    "Rumble": "/v/refill-" + label,
                    "Twitch": "/videos/123",
                }
                return [{
                    "id": "refill-" + label,
                    "webpage_url": "https://" + host + paths[label],
                    "title": label + " short clip",
                    "duration": 30,
                    "extractor_key": label,
                }]
            if label == "YouTube":
                return [{
                    "id": "seed-short",
                    "webpage_url": "https://www.youtube.com/watch?v=seed-short",
                    "title": "Seed short", "duration": 30, "extractor_key": "Youtube",
                }]
            return []

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 24, 0, "{}", "shorts"
            ))

        self.assertTrue(result["ok"], result.get("error"))
        self.assertTrue(set(hosts).issubset(set(result["sources"])))
        self.assertTrue(any(query in refill_queries and label == "Twitch" for label, query in called))


    def test_generic_home_does_not_report_end_after_one_topic_rotation(self):
        hosts = {
            "YouTube": "www.youtube.com", "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com", "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com", "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com", "X": "www.x.com",
            "Rumble": "rumble.com", "Twitch": "www.twitch.tv",
        }
        paths = {
            "YouTube": "/watch?v=home-rotation", "Facebook": "/watch/home-rotation",
            "Instagram": "/reel/home-rotation/", "TikTok": "/@creator/video/1",
            "Vimeo": "/123456", "Dailymotion": "/video/home-rotation",
            "Reddit": "/comments/home-rotation", "X": "/creator/status/1",
            "Rumble": "/v/home-rotation", "Twitch": "/videos/1",
        }
        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            return [{
                "id": label + "-home-rotation",
                "webpage_url": "https://" + hosts[label] + paths[label],
                "title": label + " clip", "duration": 40, "extractor_key": label,
            }]
        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos("popular videos", 24, 2, "{}", "home"))
        self.assertTrue(result["ok"], result.get("error"))
        self.assertTrue(result["has_more"])

    def test_generic_shorts_does_not_report_end_after_all_topic_lanes(self):
        hosts = {
            "YouTube": "www.youtube.com", "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com", "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com", "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com", "X": "www.x.com",
            "Rumble": "rumble.com", "Twitch": "www.twitch.tv",
        }
        paths = {
            "YouTube": "/watch?v=short-rotation", "Facebook": "/watch/short-rotation",
            "Instagram": "/reel/short-rotation/", "TikTok": "/@creator/video/2",
            "Vimeo": "/123457", "Dailymotion": "/video/short-rotation",
            "Reddit": "/comments/short-rotation", "X": "/creator/status/2",
            "Rumble": "/v/short-rotation", "Twitch": "/videos/2",
        }
        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            return [{
                "id": label + "-short-rotation",
                "webpage_url": "https://" + hosts[label] + paths[label],
                "title": label + " short", "duration": 25, "extractor_key": label,
            }]
        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 24, 11, "{}", "shorts"
            ))
        self.assertTrue(result["ok"], result.get("error"))
        self.assertTrue(result["has_more"])

class DiscoveryPaginationTruthTests(unittest.TestCase):
    def setUp(self):
        with feed_bridge._SEARCH_CACHE_LOCK:
            feed_bridge._SEARCH_RESULT_CACHE.clear()

    def test_empty_deduplicated_home_page_keeps_discovery_open(self):
        hosts = {
            "YouTube": "www.youtube.com", "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com", "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com", "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com", "X": "www.x.com",
            "Rumble": "rumble.com", "Twitch": "www.twitch.tv",
        }

        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            return [{
                "id": label + "-deduplicated",
                "webpage_url": "https://" + hosts[label] + "/clip/deduplicated",
                "title": label + " popular clip", "duration": 45,
                "extractor_key": label,
            }]

        with patch.object(feed_bridge, "_provider_is_cooling_down", return_value=False), patch.object(feed_bridge, "_record_provider_result"), patch.object(feed_bridge, "_candidate_was_seen", return_value=True), patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "popular videos", 24, 0, "{}", "home"
            ))

        self.assertFalse(result["ok"])
        self.assertEqual(result["videos"], [])
        self.assertTrue(result["has_more"])

    def test_empty_generic_home_page_can_rotate(self):
        self.assertTrue(feed_bridge._discovery_has_more(False, True))

    def test_empty_generic_shorts_page_can_rotate(self):
        self.assertTrue(feed_bridge._discovery_has_more(False, True))

    def test_non_generic_timeout_does_not_claim_another_page(self):
        self.assertFalse(feed_bridge._discovery_has_more(False, False))

    def test_provider_page_signal_is_preserved(self):
        self.assertTrue(feed_bridge._discovery_has_more(True, False))


class ProviderHealthTests(unittest.TestCase):
    def setUp(self):
        with feed_bridge._SEARCH_CACHE_LOCK:
            feed_bridge._SEARCH_RESULT_CACHE.clear()

    def setUp(self):
        with feed_bridge._PROVIDER_LOCK:
            feed_bridge._PROVIDER_HEALTH.pop(("testplatform", "test.example"), None)

    def test_repeated_failures_open_and_success_closes_provider_circuit(self):
        feed_bridge._record_provider_result("TestPlatform", "test.example", False, now=100.0)
        self.assertFalse(feed_bridge._provider_is_cooling_down(
            "TestPlatform", "test.example", now=100.0
        ))
        feed_bridge._record_provider_result("TestPlatform", "test.example", False, now=101.0)
        self.assertTrue(feed_bridge._provider_is_cooling_down(
            "TestPlatform", "test.example", now=102.0
        ))
        feed_bridge._record_provider_result("TestPlatform", "test.example", True, now=103.0)
        self.assertFalse(feed_bridge._provider_is_cooling_down(
            "TestPlatform", "test.example", now=104.0
        ))


    def test_indexed_provider_receives_requested_page_offset(self):
        with patch.object(feed_bridge, "_fetch_indexed_platform_page", return_value=[]) as indexed:
            feed_bridge._fetch_platform_page(
                "websearch", "Instagram", "instagram.com", "creator reels",
                "shorts", 16, 8
            )
        indexed.assert_called_once_with("Instagram", "instagram.com",
                                        "creator reels short video", 8, 16)

    def test_shorts_refill_does_not_stop_after_one_provider_has_eight_results(self):
        hosts = {
            "YouTube": "www.youtube.com", "Facebook": "www.facebook.com",
            "Instagram": "www.instagram.com", "TikTok": "www.tiktok.com",
            "Vimeo": "vimeo.com", "Dailymotion": "www.dailymotion.com",
            "Reddit": "www.reddit.com", "X": "www.x.com",
            "Rumble": "rumble.com", "Twitch": "www.twitch.tv",
        }
        refill_queries = {"viral short videos", "trending reels", "popular creator clips"}
        def fake_fetch(prefix, label, domain, query, surface, offset, per_source):
            if query in refill_queries:
                if label == "YouTube":
                    return [{
                        "id": "youtube-refill-%d" % i,
                        "webpage_url": "https://www.youtube.com/watch?v=youtube-refill-%d" % i,
                        "title": "YouTube short", "duration": 25, "extractor_key": "Youtube",
                    } for i in range(8)]
                paths = {
                    "Facebook": "/watch/clip", "Instagram": "/reel/clip/",
                    "TikTok": "/@creator/video/123", "Vimeo": "/123456",
                    "Dailymotion": "/video/clip", "Reddit": "/comments/clip",
                    "X": "/creator/status/123", "Rumble": "/v/clip",
                    "Twitch": "/videos/123",
                }
                return [{
                    "id": label + "-clip",
                    "webpage_url": "https://" + hosts[label] + paths[label],
                    "title": label + " short", "duration": 25, "extractor_key": label,
                }]
            return []

        with patch.object(feed_bridge, "_fetch_platform_page", side_effect=fake_fetch):
            result = json.loads(feed_bridge.search_videos(
                "popular short videos reels shorts", 24, 0, "{}", "shorts"
            ))
        self.assertTrue(result["ok"], result.get("error"))
        self.assertTrue(set(hosts).issubset(set(result["sources"])))

class PublicSearchFallbackTests(unittest.TestCase):
    def test_youtube_relative_watch_links_are_normalized(self):
        html = '<html><a href="/watch?v=abcdefghijk">Public video result</a></html>'
        rows = feed_bridge._parse_public_search_results(html, "YouTube", "youtube.com", 5)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["webpage_url"], "https://www.youtube.com/watch?v=abcdefghijk")
        self.assertEqual(rows[0]["title"], "Public video result")

    def test_youtube_html_search_extracts_embedded_video_ids(self):
        html = '{"videoId":"abcdefghijk"},{"videoId":"lmnopqrstuv"}'
        with patch.object(feed_bridge, "urlopen") as open_url:
            class Response:
                def __enter__(self): return self
                def __exit__(self, *args): return False
                def read(self, size): return html.encode()
            open_url.return_value = Response()
            rows = feed_bridge._fetch_youtube_html_page("popular videos", 5)
        self.assertEqual([row["id"] for row in rows], ["abcdefghijk", "lmnopqrstuv"])

    def test_youtube_search_falls_back_when_ytdlp_search_fails(self):
        with patch.object(feed_bridge, "_fetch_youtube_discovery",
                          return_value=[{"id": "abcdefghijk"}]) as fallback:
            rows = feed_bridge._fetch_platform_page(
                "ytsearch", "YouTube", None, "popular videos", "home", 16, 8
            )
        self.assertEqual(rows[0]["id"], "abcdefghijk")
        fallback.assert_called_once_with("popular videos", 8, 16)


class SearchSourceTests(unittest.TestCase):
    def test_video_platform_sources_do_not_use_removed_google_video_search(self):
        prefixes = {prefix for prefix, _, _ in feed_bridge.VIDEO_PLATFORM_SEARCHES}
        self.assertNotIn("gvsearch", prefixes)
        self.assertEqual(sum(prefix == "websearch" for prefix, _, _ in feed_bridge.VIDEO_PLATFORM_SEARCHES), 14)

    def test_public_search_parser_keeps_only_requested_platform_links(self):
        html = """
          <a class="result__a" href="https://www.instagram.com/reel/abc/">Public reel</a>
          <a href="https://www.youtube.com/watch?v=wrong">Wrong platform</a>
          <a href="https://www.instagram.com/reel/abc/">Duplicate</a>
        """
        rows = feed_bridge._parse_public_search_results(html, "Instagram", "instagram.com", 8)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["webpage_url"], "https://www.instagram.com/reel/abc/")
        self.assertEqual(rows[0]["title"], "Public reel")

    def test_public_search_parser_extracts_nested_video_thumbnail(self):
        html = """
          <a href="https://www.instagram.com/reel/abc/">
            <img data-src="https://cdn.example/reel-cover.jpg">
            Public reel
          </a>
        """
        rows = feed_bridge._parse_public_search_results(html, "Instagram", "instagram.com", 8)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["thumbnail"], "https://cdn.example/reel-cover.jpg")

    def test_missing_indexed_posters_are_enriched_without_touching_native_results(self):
        rows = [
            {"url": "https://vimeo.com/123456", "_indexed_result": True, "thumbnail": ""},
            {"url": "https://www.youtube.com/watch?v=abcdefghijk", "_indexed_result": False, "thumbnail": ""},
        ]
        with patch.object(feed_bridge, "_fetch_open_graph_thumbnail",
                          return_value="https://cdn.example/vimeo-cover.jpg") as fetch:
            result = feed_bridge._enrich_missing_thumbnails(rows)
        self.assertEqual(result[0]["thumbnail"], "https://cdn.example/vimeo-cover.jpg")
        self.assertEqual(result[1]["thumbnail"], "")
        fetch.assert_called_once_with("https://vimeo.com/123456")

    def test_open_graph_parser_extracts_social_preview_image(self):
        parser = feed_bridge._OpenGraphImageParser()
        parser.feed('<meta property="og:image" content="https://cdn.example/vimeo-cover.jpg">')
        self.assertEqual(parser.image, "https://cdn.example/vimeo-cover.jpg")

    def test_video_search_excludes_music_only_source(self):
        labels = {label for _, label, _ in feed_bridge.VIDEO_PLATFORM_SEARCHES}
        self.assertNotIn("SoundCloud", labels)

    def test_music_search_has_youtube_soundcloud_and_bandcamp(self):
        labels = {label for _, label, _ in feed_bridge.MUSIC_PLATFORM_SEARCHES}
        self.assertTrue({"YouTube", "SoundCloud", "Bandcamp"}.issubset(labels))

    def test_all_search_includes_multiple_video_sources_and_music(self):
        labels = {label for _, label, _ in feed_bridge.PLATFORM_SEARCHES}
        self.assertTrue({"YouTube", "Facebook", "Instagram", "TikTok", "SoundCloud"}.issubset(labels))


class RecommendationTests(unittest.TestCase):
    def test_candidate_training_cannot_bypass_champion_promotion(self):
        rows = [
            {"url": "https://example.com/a", "title": "Space science", "platform": "Web"},
            {"url": "https://example.com/b", "title": "Celebrity gossip", "platform": "Web"},
        ]
        with patch.object(recommendation_engine, "_train_pairwise",
                          side_effect=AssertionError("ranker must not train inline")):
            ranked = recommendation_engine.rank_candidates(
                rows, {"feedback_events": [{
                    "type": "like", "url": "https://example.com/a",
                    "title": "Space science", "surface": "home",
                }]}
            )
        self.assertEqual(len(ranked), 2)

    def test_not_interested_url_is_excluded(self):
        rows = [
            {"url": "https://example.com/blocked", "title": "Space documentary", "platform": "Web"},
            {"url": "https://example.com/keep", "title": "Cooking tutorial", "platform": "Web"},
        ]
        ranked = recommendation_engine.rank_candidates(
            rows, {"blocked_urls": ["https://example.com/blocked"]}
        )
        self.assertEqual([item["url"] for item in ranked], ["https://example.com/keep"])

    def test_youtube_account_signals_personalize_candidates_across_platforms(self):
        rows = [
            {"url": "https://www.instagram.com/reel/a/", "title": "Street food tour",
             "uploader": "City Bites", "platform": "Instagram"},
            {"url": "https://www.tiktok.com/@creator/video/2", "title": "Space launch explained",
             "uploader": "Orbital Lab", "platform": "TikTok"},
            {"url": "https://www.facebook.com/watch/c/", "title": "New recipe ideas",
             "uploader": "Home Kitchen", "platform": "Facebook"},
        ]
        profile = {
            "youtube_account_connected": True,
            "youtube_liked_titles": ["Space launch documentary", "Rocket science explained"],
            "youtube_subscribed_channels": ["Orbital Lab"],
            "youtube_liked_channels": [],
        }
        ranked = recommendation_engine.rank_candidates(rows, profile, "home")
        self.assertEqual(ranked[0]["url"], "https://www.tiktok.com/@creator/video/2")

    def test_recently_exposed_candidates_are_suppressed_when_fresh_pool_is_large(self):
        now = int(__import__("time").time() * 1000)
        rows = [
            {"url": "https://example.com/recent", "title": "Previously shown", "platform": "Web"},
            *[
                {"url": "https://example.com/fresh-%d" % index,
                 "title": "Fresh candidate %d" % index, "platform": "Web"}
                for index in range(5)
            ],
        ]
        profile = {"feedback_events": [{
            "type": "impression", "surface": "home",
            "url": "https://example.com/recent", "at": now - 30_000,
        }]}
        ranked = recommendation_engine.rank_candidates(rows, profile, "home")
        self.assertEqual(len(ranked), 5)
        self.assertNotIn("https://example.com/recent", [item["url"] for item in ranked])

    def test_recent_exposure_fallback_keeps_small_candidate_pools_usable(self):
        now = int(__import__("time").time() * 1000)
        rows = [
            {"url": "https://example.com/recent", "title": "Previously shown", "platform": "Web"},
            {"url": "https://example.com/only", "title": "Only alternative", "platform": "Web"},
        ]
        profile = {"feedback_events": [{
            "type": "impression", "surface": "home",
            "url": "https://example.com/recent", "at": now - 30_000,
        }]}
        ranked = recommendation_engine.rank_candidates(rows, profile, "home")
        self.assertEqual(len(ranked), 2)

    def test_early_swipe_is_a_stronger_negative_training_signal(self):
        now = int(__import__("time").time() * 1000)
        profile = {"feedback_events": [
            {"type": "watch_start", "surface": "home",
             "url": "https://example.com/early-skip", "title": "Cooking recipe",
             "duration": 100, "at": now - 2000},
            {"type": "swipe_away", "surface": "home",
             "url": "https://example.com/early-skip", "title": "Cooking recipe",
             "duration": 100, "at": now - 1000},
            {"type": "watch_duration", "surface": "home",
             "url": "https://example.com/early-skip", "title": "Cooking recipe",
             "duration": 100, "value": 3, "at": now},
        ]}
        examples = recommendation_engine._event_examples(profile, "home", now)
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], -1)

    def test_long_watch_softens_swipe_negative_signal(self):
        now = int(__import__("time").time() * 1000)
        profile = {"feedback_events": [
            {"type": "swipe_away", "surface": "home",
             "url": "https://example.com/mostly-watched", "title": "Space documentary",
             "duration": 100, "at": now - 2000},
            {"type": "watch_duration", "surface": "home",
             "url": "https://example.com/mostly-watched", "title": "Space documentary",
             "duration": 100, "value": 80, "at": now},
        ]}
        examples = recommendation_engine._event_examples(profile, "home", now)
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], 1)

    def test_positive_history_influences_ranking(self):
        rows = [
            {"url": "https://example.com/cooking", "title": "Cooking recipes", "platform": "Web"},
            {"url": "https://example.com/space", "title": "Space exploration documentary", "platform": "Web"},
        ]
        ranked = recommendation_engine.rank_candidates(
            rows, {"liked_titles": ["Space exploration"]}
        )
        self.assertEqual(ranked[0]["url"], "https://example.com/space")

    def test_saved_history_influences_ranking(self):
        rows = [
            {"url": "https://example.com/cooking", "title": "Cooking recipes", "platform": "Web"},
            {"url": "https://example.com/space", "title": "Space exploration documentary", "platform": "Web"},
        ]
        ranked = recommendation_engine.rank_candidates(
            rows, {"saved_titles": ["Space exploration"]}
        )
        self.assertEqual(ranked[0]["url"], "https://example.com/space")

    def test_malformed_public_metrics_do_not_break_feed_ranking(self):
        rows = [
            {"url": "https://example.com/short", "title": "Space documentary",
             "duration": "unknown", "view_count": "not-a-number", "platform": "Web"},
            {"url": "https://example.com/food", "title": "Cooking tutorial",
             "duration": None, "view_count": None, "platform": "Web"},
        ]
        ranked = recommendation_engine.rank_candidates(
            rows, {"creator_affinity": {"": "invalid"}, "topic_affinity": {"unknown": None}},
            "shorts"
        )
        self.assertEqual({item["url"] for item in ranked},
                         {"https://example.com/short", "https://example.com/food"})



class VideoRouteValidationTests(unittest.TestCase):
    def test_rejects_channel_and_profile_pages_for_all_indexed_platforms(self):
        invalid = [
            ("YouTube", "youtube.com", "https://www.youtube.com/@creator"),
            ("Facebook", "facebook.com", "https://www.facebook.com/creator"),
            ("Instagram", "instagram.com", "https://www.instagram.com/creator/"),
            ("TikTok", "tiktok.com", "https://www.tiktok.com/@creator"),
            ("Vimeo", "vimeo.com", "https://vimeo.com/channels/staffpicks"),
            ("Dailymotion", "dailymotion.com", "https://www.dailymotion.com/creator"),
            ("Reddit", "reddit.com", "https://www.reddit.com/r/videos/"),
            ("X", "x.com", "https://x.com/creator"),
            ("Rumble", "rumble.com", "https://rumble.com/c/creator"),
            ("Twitch", "twitch.tv", "https://www.twitch.tv/creator"),
        ]
        for label, domain, url in invalid:
            with self.subTest(platform=label):
                self.assertFalse(feed_bridge._is_video_page_url(label, domain, url))

    def test_accepts_concrete_video_routes_for_all_indexed_platforms(self):
        valid = [
            ("YouTube", "youtube.com", "https://www.youtube.com/watch?v=abcdefghijk"),
            ("Facebook", "facebook.com", "https://www.facebook.com/reel/123456"),
            ("Instagram", "instagram.com", "https://www.instagram.com/reel/ABC123/"),
            ("TikTok", "tiktok.com", "https://www.tiktok.com/@creator/video/123456"),
            ("Vimeo", "vimeo.com", "https://vimeo.com/123456"),
            ("Dailymotion", "dailymotion.com", "https://www.dailymotion.com/video/x123"),
            ("Reddit", "reddit.com", "https://www.reddit.com/r/videos/comments/abc/title/"),
            ("X", "x.com", "https://x.com/creator/status/123456"),
            ("Rumble", "rumble.com", "https://rumble.com/v123456-title.html"),
            ("Twitch", "twitch.tv", "https://www.twitch.tv/videos/123456"),
        ]
        for label, domain, url in valid:
            with self.subTest(platform=label):
                self.assertTrue(feed_bridge._is_video_page_url(label, domain, url))

    def test_bing_rss_discards_channel_pages(self):
        xml = """<rss xmlns:media="http://search.yahoo.com/mrss/"><channel>
          <item><title>Channel</title><link>https://www.youtube.com/@creator</link></item>
          <item><title>Video</title><link>https://www.youtube.com/watch?v=abcdefghijk</link>
            <media:thumbnail url="https://cdn.example/video-cover.jpg" />
          </item>
        </channel></rss>"""
        rows = feed_bridge._parse_bing_rss_results(xml, "YouTube", "youtube.com", 5)
        self.assertEqual([row["webpage_url"] for row in rows],
                         ["https://www.youtube.com/watch?v=abcdefghijk"])
        self.assertEqual(rows[0]["thumbnail"], "https://cdn.example/video-cover.jpg")


class PlaybackResolverSafetyTests(unittest.TestCase):

    def test_vimeo_401_returns_actionable_authorization_guidance(self):
        page_url = "https://vimeo.com/1231818556"
        class FakeYdl:
            def __init__(self, options): self.options = options
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def extract_info(self, url, download=False):
                raise Exception("ERROR: [vimeo] 1231818556: HTTP Error 401: Unauthorized")
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", side_effect=lambda options: FakeYdl(options)):
            result = json.loads(feed_bridge.resolve_playback_url(page_url))
        self.assertFalse(result["ok"])
        self.assertIn("Vimeo denied access", result["error"])
        self.assertIn("privacy hash", result["error"])

    def test_resolver_supplies_source_referer_when_browser_context_is_absent(self):
        page_url = "https://vimeo.com/1231818556"
        captured = {}
        class FakeYdl:
            def __init__(self, options): captured.update(options)
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def extract_info(self, url, download=False):
                return {"formats": [{"url": "https://cdn.example/video.mp4",
                    "vcodec": "h264", "acodec": "aac", "height": 720}]}
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", side_effect=lambda options: FakeYdl(options)):
            result = json.loads(feed_bridge.resolve_playback_url(page_url))
        self.assertTrue(result["ok"])
        self.assertEqual(captured["http_headers"]["Referer"], page_url)
    def test_resolver_never_returns_the_source_webpage_as_a_media_stream(self):
        page_url = "https://www.youtube.com/@creator"
        class FakeYdl:
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def extract_info(self, url, download=False):
                return {"url": page_url, "formats": []}
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", return_value=FakeYdl()):
            result = json.loads(feed_bridge.resolve_playback_url(page_url))
        self.assertFalse(result["ok"])
        self.assertNotEqual(result.get("url"), page_url)

    def test_resolver_rejects_channel_playlist_results(self):
        page_url = "https://www.youtube.com/@creator"
        class FakeYdl:
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def extract_info(self, url, download=False):
                return {"_type": "playlist", "entries": [], "formats": []}
        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", return_value=FakeYdl()):
            result = json.loads(feed_bridge.resolve_playback_url(page_url))
        self.assertFalse(result["ok"])
        self.assertIn("channel or playlist", result["error"])

class RecommendationLearningTests(unittest.TestCase):
    def test_personalization_strength_controls_relevance_vs_broad_discovery(self):
        now = int(__import__("time").time() * 1000)
        candidates = [
            {"url": "https://example.com/cooking", "title": "Cooking recipes for beginners",
             "uploader": "Kitchen Daily", "platform": "YouTube", "duration": 300,
             "view_count": 1000000000},
            {"url": "https://example.com/space", "title": "Space launch exploration explained",
             "uploader": "Orbital Lab", "platform": "YouTube", "duration": 300,
             "view_count": 100},
        ]
        profile = {
            "liked_titles": ["Space launch exploration explained"],
            "disliked_titles": ["Cooking recipes for beginners"],
            "feedback_events": [
                {"type": "like", "surface": "home", "url": "https://example.com/space",
                 "title": "Space launch exploration explained", "creator": "Orbital Lab",
                 "platform": "YouTube", "duration": 300, "at": now},
                {"type": "dislike", "surface": "home", "url": "https://example.com/cooking",
                 "title": "Cooking recipes for beginners", "creator": "Kitchen Daily",
                 "platform": "YouTube", "duration": 300, "at": now + 1},
            ],
        }
        personal = dict(profile, personalization_strength=1.0)
        explore = dict(profile, personalization_strength=0.0)
        self.assertEqual(
            recommendation_engine.rank_candidates(candidates, personal, "home")[0]["url"],
            "https://example.com/space",
        )
        self.assertEqual(
            recommendation_engine.rank_candidates(candidates, explore, "home")[0]["url"],
            "https://example.com/cooking",
        )

    def test_feedback_model_learns_from_likes_and_not_interested_events(self):
        now = int(__import__("time").time() * 1000)
        profile = {
            "feedback_events": [
                {
                    "type": "like", "surface": "home",
                    "url": "https://example.com/space-liked",
                    "title": "Space exploration launch explained",
                    "creator": "Orbital Lab", "platform": "YouTube",
                    "duration": 300, "at": now, "position": 2,
                },
                {
                    "type": "watch_duration", "surface": "home",
                    "url": "https://example.com/space-liked",
                    "title": "Space exploration launch explained",
                    "creator": "Orbital Lab", "platform": "YouTube",
                    "duration": 300, "value": 240, "at": now + 1, "position": 2,
                },
                {
                    "type": "not_interested", "surface": "home",
                    "url": "https://example.com/cooking-rejected",
                    "title": "Cooking recipes for beginners",
                    "creator": "Kitchen Daily", "platform": "Facebook",
                    "duration": 300, "at": now + 2, "position": 3,
                },
            ]
        }
        candidates = [
            {"url": "https://example.com/cooking-next", "title": "Cooking recipes and baking",
             "uploader": "Kitchen Daily", "platform": "Facebook", "duration": 240},
            {"url": "https://example.com/space-next", "title": "Space launch from Orbital Lab",
             "uploader": "Orbital Lab", "platform": "YouTube", "duration": 240},
        ]
        ranked = recommendation_engine.rank_candidates(candidates, profile, "home")
        self.assertEqual(ranked[0]["url"], "https://example.com/space-next")

    def test_reference_distillation_learns_vidmate_observed_order(self):
        candidates = [
            {"url": "https://example.com/space", "title": "Space exploration documentary",
             "uploader": "Orbital Lab", "platform": "YouTube", "duration": 600},
            {"url": "https://example.com/cooking", "title": "Cooking recipes tutorial",
             "uploader": "Kitchen Daily", "platform": "Facebook", "duration": 600},
        ]
        model = recommendation_engine.fit_reference_model([{
            "surface": "home",
            "query": "popular videos",
            "candidates": candidates,
            "reference_order": [
                "https://example.com/space",
                "https://example.com/cooking",
            ],
        }])
        self.assertEqual(model["source"], "vidmate_black_box_observations")
        self.assertEqual(model["sessions"], 1)
        self.assertEqual(model["pairs"], 1)
        self.assertIn("home", model["weights"])
        ranked = recommendation_engine.rank_candidates(
            list(reversed(candidates)), {"reference_ranker": model}, "home"
        )
        self.assertEqual(ranked[0]["url"], "https://example.com/space")
        evaluation = recommendation_engine.evaluate_reference_model(
            [{
                "surface": "home",
                "query": "popular videos",
                "candidates": candidates,
                "reference_order": [
                    "https://example.com/space",
                    "https://example.com/cooking",
                ],
            }],
            model,
        )
        self.assertEqual(evaluation["comparisons"], 1)
        self.assertEqual(evaluation["pairwise_accuracy"], 1.0)

    def test_reference_distillation_keeps_home_and_shorts_models_separate(self):
        candidates = [
            {"url": "https://example.com/space", "title": "Space documentary",
             "uploader": "Orbital Lab", "platform": "YouTube", "duration": 500},
            {"url": "https://example.com/comedy", "title": "Comedy sketch",
             "uploader": "Funny Studio", "platform": "TikTok", "duration": 30},
        ]
        model = recommendation_engine.fit_reference_model([
            {
                "surface": "home", "query": "popular videos",
                "candidates": candidates,
                "reference_order": ["https://example.com/space", "https://example.com/comedy"],
            },
            {
                "surface": "shorts", "query": "popular shorts",
                "candidates": candidates,
                "reference_order": ["https://example.com/comedy", "https://example.com/space"],
            },
        ])
        self.assertIn("home", model["weights"])
        self.assertIn("shorts", model["weights"])
        self.assertNotEqual(model["weights"]["home"], model["weights"]["shorts"])

    def test_reference_trainer_ignores_incomplete_observation_sessions(self):
        model = recommendation_engine.fit_reference_model([
            {"surface": "home", "candidates": [], "reference_order": []},
            {"surface": "shorts", "candidates": [
                {"url": "https://example.com/only", "title": "One item"}
            ], "reference_order": ["https://example.com/only"]},
        ])
        self.assertEqual(model["sessions"], 0)
        self.assertEqual(model["pairs"], 0)
        self.assertEqual(model["weights"], {})

    def test_unlike_and_unsave_retract_positive_feedback_labels(self):
        now = int(__import__("time").time() * 1000)
        profile = {
            "feedback_events": [
                {"type": "like", "surface": "home", "url": "https://example.com/item",
                 "title": "Space exploration video", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now},
                {"type": "unlike", "surface": "home", "url": "https://example.com/item",
                 "title": "Space exploration video", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now + 1},
                {"type": "save", "surface": "home", "url": "https://example.com/item",
                 "title": "Space exploration video", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now + 2},
                {"type": "unsave", "surface": "home", "url": "https://example.com/item",
                 "title": "Space exploration video", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now + 3},
            ]
        }
        examples = recommendation_engine._event_examples(profile, "home")
        self.assertEqual(examples, [])

class VidMateRankerTrainingPipelineTests(unittest.TestCase):
    def test_normalizer_drops_cookies_and_unapproved_personal_data(self):
        normalized = train_vidmate_ranker.normalize_session({
            "surface": "home",
            "query": "popular videos",
            "user_id": "private-user-id",
            "cookies": "session=secret",
            "profile": {
                "liked_titles": ["Space videos"],
                "account_email": "private@example.com",
                "cookies": "session=secret",
            },
            "candidates": [
                {
                    "url": "https://example.com/a",
                    "title": "Space documentary",
                    "http_headers": {"Cookie": "session=secret"},
                },
                {
                    "url": "https://example.com/b",
                    "title": "Cooking recipes",
                },
            ],
            "reference_order": [
                "https://example.com/a",
                "https://example.com/b",
            ],
        })
        self.assertIsNotNone(normalized)
        self.assertNotIn("user_id", normalized)
        self.assertNotIn("cookies", normalized)
        self.assertNotIn("account_email", normalized["profile"])
        self.assertNotIn("http_headers", normalized["candidates"][0])
        self.assertEqual(normalized["profile"]["liked_titles"], ["Space videos"])

    def test_session_split_is_surface_separated_and_leak_free(self):
        sessions = [
            {"surface": surface, "query": "q", "candidates": [],
             "reference_order": [], "id": "%s-%d" % (surface, index)}
            for surface in ("home", "shorts") for index in range(10)
        ]
        train, holdout, details = train_vidmate_ranker.split_by_surface(sessions, 0.2, 17)
        self.assertEqual(details["home"]["holdout"], 2)
        self.assertEqual(details["shorts"]["holdout"], 2)
        self.assertEqual(len({row["id"] for row in train} & {row["id"] for row in holdout}), 0)
        self.assertEqual({row["surface"] for row in train}, {"home", "shorts"})
        self.assertEqual({row["surface"] for row in holdout}, {"home", "shorts"})

    def test_dataset_training_writes_versioned_model_and_holdout_report(self):
        import tempfile
        from pathlib import Path

        rows = []
        for surface in ("home", "shorts"):
            for index in range(10):
                space = {
                    "url": "https://example.com/space",
                    "title": "Space exploration documentary",
                    "uploader": "Orbital Lab", "platform": "YouTube",
                    "duration": 500, "view_count": 12000,
                }
                cooking = {
                    "url": "https://example.com/cooking",
                    "title": "Cooking recipes tutorial",
                    "uploader": "Kitchen Daily", "platform": "Facebook",
                    "duration": 500, "view_count": 3000,
                }
                order = (
                    [space["url"], cooking["url"]] if surface == "home"
                    else [cooking["url"], space["url"]]
                )
                rows.append({
                    "surface": surface,
                    "query": "popular videos" if surface == "home" else "popular shorts",
                    "candidates": [space, cooking],
                    "reference_order": order,
                })
        with tempfile.TemporaryDirectory() as directory:
            input_path = Path(directory) / "observations.jsonl"
            output_path = Path(directory) / "ranker.json"
            input_path.write_text(
                "\n".join(json.dumps(row) for row in rows) + "\n",
                encoding="utf-8",
            )
            model = train_vidmate_ranker.train_dataset(input_path, output_path)
            self.assertTrue(output_path.exists())
            self.assertEqual(model["source"], "vidmate_black_box_observations")
            self.assertIn("home", model["weights"])
            self.assertIn("shorts", model["weights"])
            self.assertGreater(model["training"]["evaluation"]["home"]["comparisons"], 0)
            self.assertGreater(model["training"]["evaluation"]["shorts"]["comparisons"], 0)

    def test_negative_history_is_not_counted_as_positive_interest_overlap(self):
        item = {
            "url": "https://example.com/cooking",
            "title": "Cooking recipes for beginners",
            "uploader": "Kitchen Daily",
            "platform": "Facebook",
        }
        features = recommendation_engine._feature_vector(
            item,
            {"disliked_titles": ["Cooking recipes"]},
            "home",
            "",
        )
        self.assertEqual(features["history_overlap"], 0.0)
        self.assertGreater(features["negative_history_overlap"], 0.0)

    def test_recent_exposure_state_uses_only_recent_events_for_matching_surface(self):
        now = int(__import__("time").time() * 1000)
        profile = {
            "feedback_events": [
                {"type": "impression", "surface": "home",
                 "url": "https://example.com/recent",
                 "title": "Space science documentary",
                 "creator": "Orbital Lab", "topic": "popular videos",
                 "at": now - 60_000},
                {"type": "not_interested", "surface": "home",
                 "url": "https://example.com/rejected",
                 "creator": "Orbital Lab", "at": now - 30_000},
                {"type": "impression", "surface": "home",
                 "url": "https://example.com/old",
                 "creator": "Old Channel", "topic": "old topic",
                 "at": now - 8 * 60 * 60 * 1000},
                {"type": "impression", "surface": "shorts",
                 "url": "https://example.com/short",
                 "creator": "Shorts Creator", "topic": "comedy",
                 "at": now - 10_000},
            ]
        }
        state = recommendation_engine._recent_exposure_state(profile, "home", now)
        self.assertEqual(state["urls"]["https://example.com/recent"], 1)
        self.assertNotIn("https://example.com/old", state["urls"])
        self.assertNotIn("https://example.com/short", state["urls"])
        self.assertEqual(state["creators"]["orbital_lab"], 1)
        self.assertEqual(state["creator_rejections"]["orbital_lab"], 1)
        self.assertGreater(state["topics"]["space"], 0)

    def test_undo_not_interested_retracts_negative_training_and_fatigue(self):
        now = int(__import__("time").time() * 1000)
        url = "https://example.com/video"
        profile = {
            "feedback_events": [
                {"type": "not_interested", "surface": "home", "url": url,
                 "title": "Space documentary", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now - 1000},
                {"type": "undo_not_interested", "surface": "home", "url": url,
                 "title": "Space documentary", "creator": "Orbital Lab",
                 "platform": "YouTube", "at": now},
            ]
        }
        self.assertEqual(recommendation_engine._event_examples(profile, "home"), [])
        state = recommendation_engine._recent_exposure_state(profile, "home", now)
        self.assertNotIn("orbital_lab", state["creator_rejections"])

class SocialAndContentContextRankingTests(unittest.TestCase):
    def test_followed_creator_gets_explicit_bounded_relevance_boost(self):
        items = [
            {"url": "https://example.test/other", "title": "Daily science", "uploader": "Other Lab", "platform": "Web", "duration": 30},
            {"url": "https://example.test/followed", "title": "Daily science", "uploader": "Science Lab", "platform": "Web", "duration": 30},
        ]
        ranked = recommendation_engine.rank_candidates(
            items, {"followed_creators": ["science_lab"], "personalization_strength": 1.0}, "shorts"
        )
        self.assertEqual(ranked[0]["uploader"], "Science Lab")

    def test_social_and_content_metadata_are_bounded_and_neutral_when_missing(self):
        plain = recommendation_engine._feature_vector(
            {"title": "A clip", "url": "https://example.test/a"}, {}, "shorts"
        )
        self.assertEqual(plain["friend_share_signal"], 0.0)
        self.assertEqual(plain["friend_like_signal"], 0.0)
        self.assertEqual(plain["content_quality"], 0.0)
        self.assertEqual(plain["playability"], 0.0)
        rich = recommendation_engine._feature_vector({
            "title": "A clip", "url": "https://example.test/b",
            "friend_share_count": 1000000, "friend_like_count": 1000000,
            "content_quality_score": 3.0, "playability_score": -2.0,
            "language": "en"
        }, {"preferred_languages": ["en-US"]}, "shorts")
        self.assertEqual(rich["friend_share_signal"], 1.0)
        self.assertEqual(rich["friend_like_signal"], 1.0)
        self.assertEqual(rich["content_quality"], 1.0)
        self.assertEqual(rich["playability"], 0.0)
        self.assertEqual(rich["language_match"], 1.0)


class ShareAndFollowedCreatorKeyTests(unittest.TestCase):
    def test_existing_creator_follow_key_is_used_as_social_context(self):
        item = {
            "url": "https://youtube.com/shorts/abc",
            "title": "A creator clip",
            "uploader": "Unknown Name",
            "platform": "YouTube",
            "channel_id": "UCcreator",
            "duration": 30,
        }
        features = recommendation_engine._feature_vector(
            item, {"followed_creator_keys": ["YouTube:UCcreator"]}, "shorts"
        )
        self.assertEqual(features["followed_creator"], 1.0)

    def test_share_is_a_reversible_low_weight_positive_training_signal(self):
        now = int(__import__("time").time() * 1000)
        events = [{
            "type": "share_intent", "url": "https://example.test/shared",
            "title": "A useful science clip", "creator": "Science Lab",
            "platform": "Web", "surface": "shorts", "duration": 30,
            "at": now, "position": 0,
        }]
        examples = recommendation_engine._event_examples({"feedback_events": events}, "shorts")
        self.assertEqual(len(examples), 1)
        self.assertEqual(examples[0][1], 1)
        self.assertLess(examples[0][2], 1.0)


class AdaptiveRankerInsufficientHoldoutTests(unittest.TestCase):
    def test_insufficient_examples_do_not_unpack_empty_holdout(self):
        now = int(__import__("time").time() * 1000)
        events = [
            {"type": "like", "url": "https://example.test/positive",
             "title": "Positive astronomy", "creator": "Sky Lab",
             "platform": "Web", "surface": "home", "duration": 30,
             "at": now - 3000, "position": 0},
            {"type": "dislike", "url": "https://example.test/negative",
             "title": "Negative cooking", "creator": "Food Lab",
             "platform": "Web", "surface": "home", "duration": 30,
             "at": now - 2000, "position": 1},
        ]
        model = recommendation_engine.build_adaptive_model({"feedback_events": events})
        self.assertEqual(model["algorithm"], "mobster_local_pairwise_v1")
        self.assertFalse(model["training"]["home"]["promoted"])
        self.assertEqual(model["training"]["home"]["pairs"], 0)


class AdaptiveRankerTemporalOrderingTests(unittest.TestCase):
    def test_event_examples_are_ordered_by_last_feedback_timestamp(self):
        base = int(__import__("time").time() * 1000)
        events = [
            {"type": "like", "url": "https://example.test/later",
             "title": "Later positive science", "creator": "Lab",
             "platform": "Web", "surface": "home", "duration": 30,
             "at": base + 4000, "position": 0},
            {"type": "dislike", "url": "https://example.test/earlier",
             "title": "Earlier negative cooking", "creator": "Kitchen",
             "platform": "Web", "surface": "home", "duration": 30,
             "at": base + 1000, "position": 1},
        ]
        examples = recommendation_engine._event_examples(
            {"feedback_events": events}, "home"
        )
        self.assertEqual(examples[0][0]["url"], "https://example.test/earlier")
        self.assertEqual(examples[-1][0]["url"], "https://example.test/later")

class ProviderDiscoveryResilienceTests(unittest.TestCase):
    def setUp(self):
        with feed_bridge._PROVIDER_LOCK:
            feed_bridge._PROVIDER_HEALTH.clear()
            feed_bridge._PROVIDER_PROBES.clear()

    def test_all_discovery_source_registries_are_defined(self):
        self.assertIn(("ytsearch", "YouTube", None), feed_bridge.VIDEO_PLATFORM_SEARCHES)
        self.assertIn(("ia_search", "Internet Archive", "archive.org"), feed_bridge.VIDEO_PLATFORM_SEARCHES)
        self.assertIn(("peertube_search", "PeerTube", "sepiasearch.org"), feed_bridge.VIDEO_PLATFORM_SEARCHES)
        self.assertIn(("websearch", "Instagram", "instagram.com"), feed_bridge.VIDEO_PLATFORM_SEARCHES)
        self.assertIn(("websearch", "Facebook", "facebook.com"), feed_bridge.VIDEO_PLATFORM_SEARCHES)
        self.assertIn(("scsearch", "SoundCloud", "soundcloud.com"), feed_bridge.PLATFORM_SEARCHES)
        self.assertIn(("scsearch", "SoundCloud", "soundcloud.com"), feed_bridge.MUSIC_PLATFORM_SEARCHES)

    def test_soundcloud_search_uses_native_query_without_site_operator(self):
        observed = []
        class CaptureYoutubeDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, search_term, download=False):
                observed.append(search_term)
                return {"entries": []}

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", CaptureYoutubeDL):
            feed_bridge._fetch_platform_page(
                "scsearch", "SoundCloud", "soundcloud.com", "lofi beats", "music", 0, 8
            )
        self.assertEqual(observed, ["scsearch8:lofi beats"])

    def test_discovery_backpressure_returns_retryable_busy_result(self):
        feed_bridge._DISCOVERY_ADMISSION.acquire()
        feed_bridge._DISCOVERY_ADMISSION.acquire()
        try:
            payload = json.loads(feed_bridge.search_videos("popular videos", 8, 0, "{}", "home"))
        finally:
            feed_bridge._DISCOVERY_ADMISSION.release()
            feed_bridge._DISCOVERY_ADMISSION.release()
        self.assertFalse(payload["ok"])
        self.assertTrue(payload["retryable"])
        self.assertIn("busy", payload["error"].lower())

    def test_search_fanout_starts_with_defined_sources_and_returns_partial_failure(self):
        with patch.object(feed_bridge, "_fetch_platform_page", return_value=[]), \
             patch.object(feed_bridge, "_fetch_youtube_playlists", return_value=[]):
            payload = json.loads(feed_bridge.search_videos(
                "popular videos", 8, 0, "{}", "home"
            ))
        self.assertFalse(payload["ok"])
        self.assertIn("videos", payload)
        self.assertEqual(payload["videos"], [])

    def test_provider_circuit_breaker_allows_only_one_half_open_probe(self):
        now = 1000.0
        label, domain = "Instagram", "instagram.com"
        for _ in range(feed_bridge._PROVIDER_FAILURE_THRESHOLD):
            feed_bridge._record_provider_result(label, domain, False, now=now)
        self.assertTrue(feed_bridge._provider_is_cooling_down(label, domain, now=now + 1))
        # The cooldown is 15 seconds at the first threshold crossing.
        self.assertFalse(feed_bridge._provider_is_cooling_down(label, domain, now=now + 16))
        self.assertTrue(feed_bridge._provider_is_cooling_down(label, domain, now=now + 16.1))
        feed_bridge._record_provider_result(label, domain, True, now=now + 17)
        self.assertFalse(feed_bridge._provider_is_cooling_down(label, domain, now=now + 18))

    def test_expired_half_open_probe_lease_does_not_strand_provider(self):
        now = 2000.0
        label, domain = "Facebook", "facebook.com"
        for _ in range(feed_bridge._PROVIDER_FAILURE_THRESHOLD):
            feed_bridge._record_provider_result(label, domain, False, now=now)
        self.assertFalse(feed_bridge._provider_is_cooling_down(label, domain, now=now + 16))
        self.assertTrue(feed_bridge._provider_is_cooling_down(label, domain, now=now + 17))
        # An abandoned worker cannot keep the provider closed forever.
        self.assertFalse(feed_bridge._provider_is_cooling_down(
            label, domain, now=now + 16 + feed_bridge._PROVIDER_PROBE_LEASE_SECONDS + 1
        ))


class PeerTubeGlobalSearchTests(unittest.TestCase):
    def test_sepia_search_maps_federated_video_metadata(self):
        payload = {
            "data": [{
                "uuid": "12345678-1234-1234-1234-123456789abc",
                "url": "https://video.example.org/videos/watch/12345678-1234-1234-1234-123456789abc",
                "name": "Open Technology Talk",
                "description": "A federated public video",
                "duration": 420,
                "views": 900,
                "likes": 20,
                "publishedAt": "2026-11-20T10:00:00Z",
                "thumbnailPath": "/lazy-static/thumbnails/sample.jpg",
                "account": {"name": "creator", "host": "video.example.org"},
                "licence": {"label": "Attribution"},
                "language": {"id": "en"},
                "category": {"label": "Science & Technology"},
            }]
        }

        class FakeResponse:
            status = 200
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def read(self, _limit):
                return json.dumps(payload).encode("utf-8")

        captured = []
        def fake_urlopen(request, timeout):
            captured.append((request.full_url, timeout))
            return FakeResponse()

        with patch.object(feed_bridge, "urlopen", side_effect=fake_urlopen):
            rows = feed_bridge._fetch_sepia_search_videos("technology", 8, 0)

        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["extractor_key"], "PeerTube")
        self.assertEqual(rows[0]["title"], "Open Technology Talk")
        self.assertEqual(rows[0]["duration"], 420)
        self.assertEqual(rows[0]["view_count"], 900)
        self.assertEqual(rows[0]["license"], "Attribution")
        self.assertEqual(rows[0]["language"], "en")
        self.assertEqual(rows[0]["thumbnail"],
                         "https://video.example.org/lazy-static/thumbnails/sample.jpg")
        self.assertIn("nsfw=false", captured[0][0])
        self.assertLessEqual(captured[0][1], 3.0)

    def test_sepia_search_rejects_non_https_video_urls(self):
        payload = {"data": [{"uuid": "bad", "url": "http://video.example.org/videos/watch/bad"}]}

        class FakeResponse:
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def read(self, _limit):
                return json.dumps(payload).encode("utf-8")

        with patch.object(feed_bridge, "urlopen", return_value=FakeResponse()):
            self.assertEqual(feed_bridge._fetch_sepia_search_videos("test", 8, 0), [])


class SearchResultCacheTests(unittest.TestCase):
    def setUp(self):
        with feed_bridge._SEARCH_CACHE_LOCK:
            feed_bridge._SEARCH_RESULT_CACHE.clear()

    def test_warm_search_returns_cached_results_without_refanout(self):
        payload = json.dumps({
            "ok": True, "videos": [{"id": "cached-1", "url": "https://example.test/v"}],
            "has_more": True,
        })
        with patch.object(feed_bridge, "_search_videos_impl", return_value=payload) as search:
            first = json.loads(feed_bridge.search_videos("  Popular   Videos ", 8, 0, "{}", "home"))
            second = json.loads(feed_bridge.search_videos("popular videos", 8, 0, "{}", "home"))
        self.assertEqual(search.call_count, 1)
        self.assertNotIn("cache_hit", first)
        self.assertTrue(second["cache_hit"])
        self.assertGreaterEqual(second["cache_age_ms"], 0)

    def test_search_cache_isolated_by_profile_and_surface(self):
        payload = json.dumps({"ok": True, "videos": [{"id": "one"}]})
        with patch.object(feed_bridge, "_search_videos_impl", return_value=payload) as search:
            feed_bridge.search_videos("science", 8, 0, '{"language":"en"}', "home")
            feed_bridge.search_videos("science", 8, 0, '{"language":"hi"}', "home")
            feed_bridge.search_videos("science", 8, 0, '{"language":"en"}', "shorts")
        self.assertEqual(search.call_count, 3)

    def test_expired_search_cache_entry_is_not_returned(self):
        key = "expired-test"
        feed_bridge._put_search_cache(
            key, json.dumps({"ok": True, "videos": [{"id": "one"}]}), "home", now=100.0
        )
        self.assertIsNone(feed_bridge._get_search_cache(key, now=121.0))

    def test_live_search_cache_expires_before_regular_video_cache(self):
        payload = json.dumps({"ok": True, "videos": [{"id": "live-one"}]})
        live_key = "live-cache-test"
        video_key = "video-cache-test"
        feed_bridge._put_search_cache(live_key, payload, "live", now=100.0)
        feed_bridge._put_search_cache(video_key, payload, "videos", now=100.0)

        self.assertIsNone(feed_bridge._get_search_cache(live_key, now=111.0))
        self.assertIsNotNone(feed_bridge._get_search_cache(video_key, now=111.0))


class WikimediaCommonsVideoDiscoveryTests(unittest.TestCase):
    class FakeResponse:
        def __init__(self, payload):
            self.payload = json.dumps(payload).encode("utf-8")
        def __enter__(self):
            return self
        def __exit__(self, *_args):
            return False
        def read(self, _limit):
            return self.payload

    def _responses(self, videoinfo):
        return [
            self.FakeResponse({"query": {"search": [{
                "pageid": 4242,
                "title": "File:Sample Commons Film.ogv",
                "timestamp": "2025-04-12T10:30:00Z",
            }]}}),
            self.FakeResponse({"query": {"pages": [{
                "pageid": 4242,
                "title": "File:Sample Commons Film.ogv",
                "videoinfo": [videoinfo],
            }]}}),
        ]

    def test_commons_video_search_prefers_non_vp9_transcode_and_keeps_license(self):
        videoinfo = {
            "mime": "video/ogg",
            "mediatype": "VIDEO",
            "url": "https://upload.wikimedia.org/wikipedia/commons/original.ogv",
            "extmetadata": {
                "ObjectName": {"value": "Sample Commons Film"},
                "ImageDescription": {"value": "<p>Public sample film</p>"},
                "Artist": {"value": "Jane Doe"},
                "LicenseShortName": {"value": "CC BY-SA 4.0"},
                "LicenseUrl": {"value": "https://creativecommons.org/licenses/by-sa/4.0/"},
            },
            "derivatives": [
                {"src": "https://upload.wikimedia.org/wikipedia/commons/transcoded/film.ogv.360p.vp9.webm",
                 "type": "video/webm; codecs=vp9", "height": 360, "bandwidth": 500000},
                {"src": "https://upload.wikimedia.org/wikipedia/commons/transcoded/film.ogv.360p.mpeg4.mov",
                 "type": "video/quicktime; codecs=mp4v", "height": 360, "bandwidth": 700000},
            ],
        }
        with patch.object(feed_bridge, "urlopen", side_effect=self._responses(videoinfo)):
            rows = feed_bridge._fetch_wikimedia_commons_videos("sample film", 8, 0)
        self.assertEqual(len(rows), 1)
        self.assertTrue(rows[0]["webpage_url"].endswith(".mov"))
        self.assertEqual(rows[0]["source_url"],
                         "https://commons.wikimedia.org/wiki/File%3ASample_Commons_Film.ogv")
        self.assertEqual(rows[0]["license"], "CC BY-SA 4.0")
        self.assertEqual(rows[0]["license_url"],
                         "https://creativecommons.org/licenses/by-sa/4.0/")
        self.assertEqual(rows[0]["uploader"], "Jane Doe")
        self.assertEqual(rows[0]["description"], "Public sample film")

    def test_commons_search_discards_non_video_and_untrusted_media_urls(self):
        image = {
            "mime": "image/jpeg",
            "mediatype": "BITMAP",
            "url": "https://upload.wikimedia.org/wikipedia/commons/image.jpg",
            "derivatives": [],
        }
        with patch.object(feed_bridge, "urlopen", side_effect=self._responses(image)):
            self.assertEqual(feed_bridge._fetch_wikimedia_commons_videos("sample", 8, 0), [])
        untrusted = {
            "mime": "video/mp4",
            "mediatype": "VIDEO",
            "url": "https://evil.example/video.mp4",
            "derivatives": [
                {"src": "https://evil.example/video.mp4", "type": "video/mp4", "height": 720}
            ],
        }
        with patch.object(feed_bridge, "urlopen", side_effect=self._responses(untrusted)):
            self.assertEqual(feed_bridge._fetch_wikimedia_commons_videos("sample", 8, 0), [])

    def test_commons_registry_is_enabled_for_video_discovery(self):
        self.assertIn(
            ("commons_search", "Wikimedia Commons", "commons.wikimedia.org"),
            feed_bridge.VIDEO_PLATFORM_SEARCHES
        )


class PeerTubeOfficialPlaybackTests(unittest.TestCase):
    class FakeResponse:
        def __init__(self, payload):
            self.payload = json.dumps(payload).encode("utf-8")
        def __enter__(self):
            return self
        def __exit__(self, *_args):
            return False
        def read(self, _limit):
            return self.payload

    def test_peertube_prefers_official_hls_manifest(self):
        payload = {
            "name": "Federated Film",
            "privacy": {"id": 1},
            "streamingPlaylists": [{"playlistUrl": "https://video.example/hls/master.m3u8"}],
            "files": [{"fileUrl": "https://video.example/videos/720.mp4", "height": 720}],
        }
        captured = []
        def fake_urlopen(request, timeout):
            captured.append((request.full_url, timeout))
            return self.FakeResponse(payload)
        with patch.object(feed_bridge, "urlopen", side_effect=fake_urlopen):
            result = feed_bridge._peertube_direct_playback(
                "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc", {}
            )
        self.assertEqual(result["mode"], "manifest")
        self.assertEqual(result["resolution_path"], "peertube_official_api_hls")
        self.assertEqual(result["url"], "https://video.example/hls/master.m3u8")
        self.assertIn("/api/v1/videos/12345678-1234-1234-1234-123456789abc", captured[0][0])
        self.assertLessEqual(captured[0][1], 3.0)

    def test_peertube_falls_back_to_best_public_progressive_file(self):
        payload = {
            "name": "Progressive Film",
            "privacy": {"id": 1},
            "files": [
                {"fileUrl": "https://video.example/videos/2160.mp4", "height": 2160, "size": 9000},
                {"fileUrl": "https://video.example/videos/720.mp4", "height": 720, "size": 5000},
                {"fileUrl": "https://video.example/videos/360.mp4", "height": 360, "size": 2000},
            ],
        }
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)):
            result = feed_bridge._peertube_direct_playback(
                "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc", {}
            )
        self.assertEqual(result["url"], "https://video.example/videos/720.mp4")
        self.assertEqual(result["height"], 720)
        self.assertEqual(result["resolution_path"], "peertube_official_api_file")

    def test_peertube_rejects_non_public_or_non_https_media(self):
        for privacy in ({"id": 2, "label": "Internal"},
                        {"id": 3, "label": "Unlisted"},
                        {"id": 4, "label": "Private"},
                        {"id": 5, "label": "Password protected"}):
            protected = {"privacy": privacy,
                         "files": [{"fileUrl": "https://video.example/video.mp4", "height": 720}]}
            with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(protected)):
                self.assertIsNone(feed_bridge._peertube_direct_playback(
                    "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc", {}
                ))
        insecure = {"privacy": {"id": 1, "label": "Public"},
                    "files": [{"fileUrl": "http://video.example/video.mp4", "height": 720}]}
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(insecure)):
            self.assertIsNone(feed_bridge._peertube_direct_playback(
                "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc", {}
            ))

    def test_peerTube_page_resolves_through_official_api_before_ytdlp(self):
        payload = {
            "name": "Public PeerTube Film",
            "privacy": {"id": 1, "label": "Public"},
            "streamingPlaylists": [
                {"playlistUrl": "https://video.example/hls/master.m3u8"}
            ],
        }
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)), \
             patch.object(feed_bridge.yt_dlp, "YoutubeDL") as ydl:
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc"
            ))
        self.assertTrue(result["ok"])
        self.assertEqual(result["resolution_path"], "peertube_official_api_hls")
        ydl.assert_not_called()

    def test_peertube_api_failure_falls_back_without_auth_bypass(self):
        with patch.object(feed_bridge, "urlopen", side_effect=RuntimeError("API unavailable")):
            self.assertIsNone(feed_bridge._peertube_direct_playback(
                "https://video.example/videos/watch/12345678-1234-1234-1234-123456789abc", {}
            ))


class InternetArchivePlaybackResolutionTests(unittest.TestCase):
    class FakeResponse:
        def __init__(self, payload):
            self.payload = json.dumps(payload).encode("utf-8")
        def __enter__(self):
            return self
        def __exit__(self, *_args):
            return False
        def read(self, _limit):
            return self.payload

    def test_public_archive_page_selects_mp4_and_encodes_filename(self):
        payload = {
            "metadata": {"title": "Public Film", "description": "A film"},
            "files": [
                {"name": "film.ogv", "format": "Ogg Video", "size": "5000"},
                {"name": "film final.mp4", "format": "MPEG4", "size": "9000"},
                {"name": "film_thumb.jpg", "format": "JPEG", "size": "1000"},
            ],
        }
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)):
            result = feed_bridge._internet_archive_direct_playback(
                "https://archive.org/details/public_film", {"User-Agent": "MobsterTest"}
            )
        self.assertEqual(result["url"],
                         "https://archive.org/download/public_film/film%20final.mp4")
        self.assertEqual(result["title"], "Public Film")
        self.assertEqual(result["mime_type"], "video/mp4")
        self.assertEqual(result["content_length"], 9000)
        self.assertEqual(result["resolution_path"], "internet_archive_public_file_metadata")

    def test_archive_resolver_supports_unicode_filename_without_path_traversal(self):
        payload = {"files": [
            {"name": "Café (restored).mp4", "format": "MPEG4", "size": "1200"},
            {"name": "../escape.mp4", "format": "MPEG4", "size": "9999"},
        ]}
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)):
            result = feed_bridge._internet_archive_direct_playback(
                "https://archive.org/details/public_film", {}
            )
        self.assertTrue(result["url"].endswith("/Caf%C3%A9%20%28restored%29.mp4"))

    def test_archive_private_files_and_non_video_files_are_not_selected(self):
        payload = {"files": [
            {"name": "private.mp4", "format": "MPEG4", "size": "5000", "private": "true"},
            {"name": "metadata.xml", "format": "Metadata", "size": "1000"},
            {"name": "bundle.zip", "format": "ZIP", "size": "9000"},
        ]}
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)):
            result = feed_bridge._internet_archive_direct_playback(
                "https://archive.org/details/restricted_item", {}
            )
        self.assertIsNone(result)

    def test_archive_resolver_rejects_untrusted_hosts_and_malformed_ids(self):
        self.assertIsNone(feed_bridge._internet_archive_direct_playback(
            "https://archive.org.evil.example/details/public_film", {}
        ))
        self.assertIsNone(feed_bridge._internet_archive_direct_playback(
            "https://archive.org/details/../private", {}
        ))

    def test_archive_page_resolution_uses_public_file_metadata_before_ytdlp(self):
        payload = {"metadata": {"title": "Public Film"},
                   "files": [{"name": "film.mp4", "format": "MPEG4", "size": "9000"}]}
        with patch.object(feed_bridge, "urlopen", return_value=self.FakeResponse(payload)), \
             patch.object(feed_bridge.yt_dlp, "YoutubeDL") as ydl:
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://archive.org/details/public_film"
            ))
        self.assertTrue(result["ok"])
        self.assertIn("/download/public_film/film.mp4", result["url"])
        self.assertEqual(result["resolution_path"], "internet_archive_public_file_metadata")
        ydl.assert_not_called()


class InternetArchiveDiscoveryTests(unittest.TestCase):
    def test_archive_runtime_parses_colon_and_numeric_values(self):
        self.assertEqual(feed_bridge._archive_runtime_seconds("00:03:30"), 210)
        self.assertEqual(feed_bridge._archive_runtime_seconds("95"), 95)
        self.assertEqual(feed_bridge._archive_runtime_seconds("unknown"), 0)

    def test_archive_search_normalizes_public_movie_metadata(self):
        payload = {
            "response": {
                "docs": [{
                    "identifier": "sample_public_film",
                    "title": "Sample Public Film",
                    "description": "A public-domain short film",
                    "creator": ["Open Film Group", "Archive Team"],
                    "runtime": "00:02:15",
                    "date": "2024",
                    "downloads": "1,234",
                    "licenseurl": "https://creativecommons.org/publicdomain/zero/1.0/",
                }]
            }
        }

        class FakeResponse:
            status = 200
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def read(self, _limit):
                return json.dumps(payload).encode("utf-8")

        captured = []
        def fake_urlopen(request, timeout):
            captured.append((request.full_url, timeout))
            return FakeResponse()

        with patch.object(feed_bridge, "urlopen", side_effect=fake_urlopen):
            rows = feed_bridge._fetch_internet_archive_videos("public film", 8, 0)

        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["extractor_key"], "InternetArchive")
        self.assertEqual(rows[0]["webpage_url"],
                         "https://archive.org/details/sample_public_film")
        self.assertEqual(rows[0]["duration"], 135)
        self.assertEqual(rows[0]["download_count"], 1234)
        self.assertEqual(rows[0]["view_count"] if "view_count" in rows[0] else 0, 0)
        self.assertEqual(rows[0]["license_url"],
                         "https://creativecommons.org/publicdomain/zero/1.0/")
        self.assertEqual(rows[0]["thumbnail"],
                         "https://archive.org/services/img/sample_public_film")
        self.assertIn("mediatype%3Amovies", captured[0][0])
        self.assertLessEqual(captured[0][1], 3.0)

class PublicPlaybackAccessPolicyTests(unittest.TestCase):
    def test_reddit_login_wall_is_terminal_and_not_retried_as_public_media(self):
        class LoginRequiredYDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, *_args, **_kwargs):
                raise RuntimeError("Account authentication is required")

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", LoginRequiredYDL):
            result = json.loads(feed_bridge.resolve_playback_url(
                "https://www.reddit.com/r/example/comments/14tehl2/public_post"
            ))
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "authentication_required")
        self.assertFalse(result["retryable"])

    def test_vimeo_logged_in_only_message_is_not_marked_retryable(self):
        class LoginRequiredYDL:
            def __init__(self, _options):
                pass
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                return False
            def extract_info(self, *_args, **_kwargs):
                raise RuntimeError("The web client only works when logged-in")

        with patch.object(feed_bridge.yt_dlp, "YoutubeDL", LoginRequiredYDL):
            result = json.loads(feed_bridge.resolve_playback_url("https://vimeo.com/1190345870"))
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "authentication_required")
        self.assertFalse(result["retryable"])




class MobsterLiveDiscoverySurfaceTests(unittest.TestCase):
    def test_live_surface_uses_only_providers_with_explicit_live_metadata(self):
        observed = []

        def fetch_page(prefix, label, domain, query, surface, offset, per_source):
            observed.append((label, domain, surface))
            return []

        with patch.object(feed_bridge, "LIVE_PLATFORM_SEARCHES",
                          [("ytsearch", "YouTube", None)]), \
             patch.object(feed_bridge, "VIDEO_PLATFORM_SEARCHES",
                          [("websearch", "Twitch", "twitch.tv")]), \
             patch.object(feed_bridge, "_fetch_platform_page", side_effect=fetch_page):
            feed_bridge._search_videos_impl("trending videos in India", 10, 0, "{}", "live")

        self.assertEqual(observed, [("YouTube", None, "live")])

    def test_live_surface_only_returns_provider_confirmed_current_streams(self):
        entries = [
            {
                "id": "live-now", "webpage_url": "https://www.youtube.com/watch?v=live-now",
                "title": "Live music now", "extractor_key": "Youtube",
                "is_live": True, "live_status": "is_live",
            },
            {
                "id": "upcoming", "webpage_url": "https://www.youtube.com/watch?v=upcoming",
                "title": "Upcoming concert", "extractor_key": "Youtube",
                "is_live": False, "live_status": "is_upcoming",
            },
            {
                "id": "ended", "webpage_url": "https://www.youtube.com/watch?v=ended",
                "title": "Yesterday's concert", "extractor_key": "Youtube",
                "is_live": False, "live_status": "was_live",
            },
            {
                "id": "vod", "webpage_url": "https://www.youtube.com/watch?v=vod",
                "title": "Recorded concert", "extractor_key": "Youtube",
                "is_live": False, "live_status": "not_live",
            },
        ]
        with patch.object(feed_bridge, "LIVE_PLATFORM_SEARCHES", [("ytsearch", "YouTube", None)]), \
             patch.object(feed_bridge, "_fetch_platform_page", return_value=entries):
            payload = json.loads(feed_bridge._search_videos_impl("music", 10, 0, "{}", "live"))

        self.assertTrue(payload["ok"])
        self.assertEqual(
            [item["id"] for item in payload["videos"]],
            ["live-now"],
        )
        self.assertTrue(payload["videos"][0]["is_live"])

    def test_blank_home_query_uses_discovery_lanes_not_a_popular_videos_search(self):
        observed_queries = []
        entry = {
            "id": "candidate", "webpage_url": "https://www.youtube.com/watch?v=candidate",
            "title": "A discovered video", "extractor_key": "Youtube",
        }

        def fetch_page(prefix, label, domain, query, surface, offset, per_source):
            observed_queries.append(query)
            return [entry]

        with patch.object(feed_bridge, "VIDEO_PLATFORM_SEARCHES", [("ytsearch", "YouTube", None)]), \
             patch.object(feed_bridge, "_fetch_platform_page", side_effect=fetch_page):
            payload = json.loads(feed_bridge._search_videos_impl("", 10, 0, "{}", "home"))

        self.assertTrue(payload["ok"])
        self.assertTrue(observed_queries)
        self.assertNotIn("popular videos", observed_queries)
        self.assertNotEqual(observed_queries[0], "")


if __name__ == "__main__":
    unittest.main()

class PrivacyPreservingDiscoveryLaneTests(unittest.TestCase):
    def test_provider_lanes_use_only_whitelisted_coarse_topic_affinity(self):
        profile = {
            "topic_affinity": {
                "Science": 8,
                "Gaming": 4,
                "Celebrity gossip": 12,
                "unapproved-private-category": 10,
            },
            "liked_titles": ["Private watch title alpha"],
            "watched_titles": ["Private watch title beta"],
            "searched_queries": ["Private search phrase"],
            "creator_affinity": {"Private Creator Name": 9},
            "followed_creators": ["Private Creator Name"],
        }

        lanes = feed_bridge._personalized_discovery_lanes(
            profile, "home", ["music performances", "gaming highlights"]
        )

        self.assertEqual(lanes[0], "science videos")
        self.assertIn("gaming videos", lanes)
        self.assertIn("music performances", lanes)
        self.assertLessEqual(len(lanes), 10)
        joined = " ".join(lanes).lower()
        for private_value in (
            "private watch title",
            "private search phrase",
            "private creator name",
            "celebrity",
            "unapproved",
        ):
            self.assertNotIn(private_value, joined)

    def test_discovery_lane_suffix_matches_surface(self):
        lanes = feed_bridge._personalized_discovery_lanes(
            {"topic_affinity": {"Sports": 3}}, "shorts", ["gaming shorts"]
        )
        self.assertEqual(lanes[0], "sports shorts")
        self.assertIn("gaming shorts", lanes)

    def test_cold_start_keeps_editorial_fallback_lanes(self):
        fallback = ["music performances", "science videos", "travel videos"]
        self.assertEqual(
            feed_bridge._personalized_discovery_lanes({}, "home", fallback),
            fallback,
        )

class ResumablePlaylistDownloadTests(unittest.TestCase):
    def test_combined_playlist_download_resumes_without_redownloading_completed_items(self):
        entries = [
            {"url": "https://media.example.test/one.mp4?token=private-one", "title": "Lesson one"},
            {"url": "https://media.example.test/two.mp4?token=private-two", "title": "Lesson two"},
        ]
        page = {
            "ok": True, "is_playlist": True, "title": "Course playlist",
            "playlist_count": 2, "has_more": False, "entries": entries,
        }
        downloaded = []
        analyzed = []
        with tempfile.TemporaryDirectory() as output_dir:
            control_path = os.path.join(output_dir, "control")

            def fake_analyze(video_url, *args):
                analyzed.append(video_url)
                height = 720 if "one.mp4" in video_url else 480
                return json.dumps({
                    "ok": True,
                    "title": "Lesson one" if height == 720 else "Lesson two",
                    "formats": [{"format_id": "best", "height": height, "tbr": 1000}],
                    "default_format_id": "best",
                })

            def fake_download(video_url, format_id, item_dir, progress_path, control, qjs, headers):
                downloaded.append(video_url)
                os.makedirs(item_dir, exist_ok=True)
                path = os.path.join(item_dir, "clip.mp4")
                with open(path, "wb") as stream:
                    stream.write(b"verified-media")
                if len(downloaded) == 1:
                    with open(control_path, "w", encoding="utf-8") as stream:
                        stream.write("pause")
                return json.dumps({"path": path})

            with patch.object(ytdlp_bridge, "analyze_playlist", return_value=json.dumps(page)), \
                 patch.object(ytdlp_bridge, "analyze", side_effect=fake_analyze), \
                 patch.object(ytdlp_bridge, "download", side_effect=fake_download):
                paused = json.loads(ytdlp_bridge.download_playlist(
                    "https://www.youtube.com/playlist?list=course123456",
                    "Best available", output_dir, control_path=control_path
                ))
                self.assertTrue(paused["paused"])
                self.assertEqual(len(paused["items"]), 1)
                self.assertEqual(len(downloaded), 1)

                os.remove(control_path)
                completed = json.loads(ytdlp_bridge.download_playlist(
                    "https://www.youtube.com/playlist?list=course123456",
                    "Best available", output_dir, control_path=control_path
                ))

            self.assertTrue(completed["ok"])
            self.assertEqual(completed["count"], 2)
            self.assertEqual(completed["target_height"], 480)
            self.assertEqual([item["index"] for item in completed["items"]], [1, 2])
            self.assertEqual(len(downloaded), 2)
            self.assertEqual(len(analyzed), 2)
            with open(os.path.join(output_dir, "playlist_manifest.json"), "r", encoding="utf-8") as stream:
                manifest_text = stream.read()
            self.assertNotIn("private-one", manifest_text)
            self.assertNotIn("private-two", manifest_text)

    def test_combined_playlist_accepts_direct_video_formats_without_height(self):
        entry = {"url": "https://media.example.test/stream", "title": "Direct stream"}
        page = {
            "ok": True, "is_playlist": True, "title": "Direct playlist",
            "playlist_count": 1, "has_more": False, "entries": [entry],
        }
        with tempfile.TemporaryDirectory() as output_dir:
            def fake_download(video_url, format_id, item_dir, progress_path, control, qjs, headers):
                os.makedirs(item_dir, exist_ok=True)
                path = os.path.join(item_dir, "direct.mp4")
                with open(path, "wb") as stream:
                    stream.write(b"direct-media")
                self.assertEqual(format_id, "best")
                return json.dumps({"path": path})

            with patch.object(ytdlp_bridge, "analyze_playlist", return_value=json.dumps(page)), \
                 patch.object(ytdlp_bridge, "analyze", return_value=json.dumps({
                     "ok": True, "direct_media": True, "mime_type": "video/mp4",
                     "formats": [{"format_id": "best", "height": 0}],
                     "default_format_id": "best",
                 })), \
                 patch.object(ytdlp_bridge, "download", side_effect=fake_download):
                result = json.loads(ytdlp_bridge.download_playlist(
                    "https://www.youtube.com/playlist?list=direct123456",
                    "720p", output_dir
                ))

            self.assertTrue(result["ok"])
            self.assertEqual(result["target_height"], 720)
            self.assertEqual(len(result["items"]), 1)

    def test_combined_playlist_fails_closed_when_entries_are_missing(self):
        page = {
            "ok": True, "is_playlist": True, "title": "Incomplete course",
            "playlist_count": 2, "has_more": False,
            "entries": [{"url": "https://media.example.test/one.mp4", "title": "Lesson one"}],
        }
        with tempfile.TemporaryDirectory() as output_dir:
            with patch.object(ytdlp_bridge, "analyze_playlist", return_value=json.dumps(page)):
                with self.assertRaisesRegex(RuntimeError, "rather than creating an incomplete video"):
                    ytdlp_bridge.download_playlist(
                        "https://www.youtube.com/playlist?list=incomplete123",
                        "Best available", output_dir
                    )
