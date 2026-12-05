"""Security and lifecycle tests for optional yt-dlp plugin archives."""
import json
import os
import tempfile
import unittest
from unittest import mock
import zipfile

try:
    import ytdlp_bridge
    from ytdlp_bridge import _inspect_plugin_archive, install_plugin_archive, set_plugin_enabled, remove_plugin_archive, _plugin_restart_marker
except ImportError:
    ytdlp_bridge = None
    _inspect_plugin_archive = None
    install_plugin_archive = set_plugin_enabled = remove_plugin_archive = _plugin_restart_marker = None


@unittest.skipIf(_inspect_plugin_archive is None, "yt-dlp runtime is unavailable")
class PluginArchiveValidationTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.archive_path = os.path.join(self.temp_dir.name, "plugin.zip")

    def tearDown(self):
        self.temp_dir.cleanup()

    def write_archive(self, entries):
        with zipfile.ZipFile(self.archive_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, data in entries:
                archive.writestr(name, data)

    def test_accepts_valid_extractor_plugin(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        result = _inspect_plugin_archive(self.archive_path)
        self.assertEqual(result["entries"], 1)
        self.assertGreater(result["uncompressed_bytes"], 0)

    def test_rejects_path_traversal(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/../../escape.py", "bad"),
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        with self.assertRaisesRegex(ValueError, "unsafe file path"):
            _inspect_plugin_archive(self.archive_path)

    def test_rejects_duplicate_case_conflicting_paths(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
            ("YT_DLP_PLUGINS/extractor/EXAMPLE.py", "class OtherIE: pass"),
        ])
        with self.assertRaisesRegex(ValueError, "duplicate or case-conflicting"):
            _inspect_plugin_archive(self.archive_path)

    def test_rejects_compiled_or_native_payloads(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
            ("yt_dlp_plugins/extractor/payload.pyc", b"compiled"),
        ])
        with self.assertRaisesRegex(ValueError, "compiled bytecode"):
            _inspect_plugin_archive(self.archive_path)

    def test_rejects_archive_without_plugin_module(self):
        self.write_archive([("README.txt", "not a plugin")])
        with self.assertRaisesRegex(ValueError, "must contain"):
            _inspect_plugin_archive(self.archive_path)

    def test_install_enable_disable_remove_tracks_restart_state(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        result = json.loads(install_plugin_archive(self.archive_path, plugin_dir, "example.zip"))
        self.assertTrue(result["ok"])
        marker = _plugin_restart_marker(plugin_dir)
        self.assertTrue(os.path.isfile(marker))
        with open(marker, "r", encoding="utf-8") as stream:
            self.assertEqual(json.load(stream)["action"], "install")
        set_plugin_enabled("example.zip", False, plugin_dir)
        self.assertTrue(os.path.isfile(os.path.join(plugin_dir, "disabled", "example.zip")))
        set_plugin_enabled("example.zip", True, plugin_dir)
        self.assertTrue(os.path.isfile(os.path.join(plugin_dir, "example.zip")))
        remove_plugin_archive("example.zip", plugin_dir)
        self.assertFalse(os.path.exists(os.path.join(plugin_dir, "example.zip")))
        with open(marker, "r", encoding="utf-8") as stream:
            self.assertEqual(json.load(stream)["action"], "remove")

    def test_manifest_reports_yt_dlp_compatibility(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
            ("mobster-plugin.json", json.dumps({
                "id": "example-plugin", "name": "Example", "version": "1.0",
                "min_ytdlp_version": "9999.0"
            })),
        ])
        with mock.patch.object(ytdlp_bridge, "yt_dlp", mock.Mock(version=mock.Mock(__version__="2026.1.1"))):
            result = _inspect_plugin_archive(self.archive_path)
        self.assertFalse(result["manifest"]["compatible"])
        self.assertIn("Requires yt-dlp", result["manifest"]["compatibility_error"])

    def test_rejects_malformed_manifest(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
            ("mobster-plugin.json", "not-json"),
        ])
        with self.assertRaisesRegex(ValueError, "valid UTF-8 JSON"):
            _inspect_plugin_archive(self.archive_path)

    def test_incompatible_manifest_is_not_installed(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
            ("mobster-plugin.json", json.dumps({"id": "example-plugin", "min_ytdlp_version": "9999.0"})),
        ])
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        with mock.patch.object(ytdlp_bridge, "yt_dlp", mock.Mock(version=mock.Mock(__version__="2026.1.1"))):
            with self.assertRaisesRegex(ValueError, "Requires yt-dlp"):
                install_plugin_archive(self.archive_path, plugin_dir, "example.zip")
        self.assertFalse(os.path.exists(os.path.join(plugin_dir, "example.zip")))

    def test_failed_restart_marker_rolls_back_replacement(self):
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        os.makedirs(plugin_dir)
        target = os.path.join(plugin_dir, "example.zip")
        self.write_archive([("yt_dlp_plugins/extractor/old.py", "class OldIE: pass")])
        with open(self.archive_path, "rb") as source, open(target, "wb") as destination:
            destination.write(source.read())
        with open(target, "rb") as stream:
            original = stream.read()
        self.write_archive([("yt_dlp_plugins/extractor/new.py", "class NewIE: pass")])
        with mock.patch.object(ytdlp_bridge, "_mark_plugin_restart_required", side_effect=OSError("marker failure")):
            with self.assertRaisesRegex(OSError, "marker failure"):
                install_plugin_archive(self.archive_path, plugin_dir, "example.zip")
        with open(target, "rb") as stream:
            self.assertEqual(stream.read(), original)

    def test_failed_enable_marker_rolls_archive_back_to_disabled(self):
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        disabled_dir = os.path.join(plugin_dir, "disabled")
        os.makedirs(disabled_dir)
        self.write_archive([("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass")])
        target = os.path.join(disabled_dir, "example.zip")
        with open(self.archive_path, "rb") as source, open(target, "wb") as destination:
            destination.write(source.read())
        with mock.patch.object(ytdlp_bridge, "_mark_plugin_restart_required", side_effect=OSError("marker failure")):
            with self.assertRaisesRegex(OSError, "marker failure"):
                set_plugin_enabled("example.zip", True, plugin_dir)
        self.assertTrue(os.path.isfile(target))
        self.assertFalse(os.path.exists(os.path.join(plugin_dir, "example.zip")))

    def test_version_comparison_normalizes_missing_components(self):
        self.assertEqual(ytdlp_bridge._version_tuple("2026.1"), (2026, 1, 0, 0))
        self.assertEqual(ytdlp_bridge._version_tuple("2026.1.0"), (2026, 1, 0, 0))
        self.assertEqual(
            ytdlp_bridge._version_tuple("2026.1"),
            ytdlp_bridge._version_tuple("2026.1.0.0")
        )

    def test_plugin_inventory_reports_pending_restart_state(self):
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        os.makedirs(plugin_dir)
        with open(os.path.join(plugin_dir, "example.zip"), "wb") as destination:
            with open(self.archive_path, "rb") as source:
                destination.write(source.read())
        with open(_plugin_restart_marker(plugin_dir), "w", encoding="utf-8") as stream:
            json.dump({"action": "install", "plugin": "example.zip"}, stream)
        inventory = json.loads(ytdlp_bridge.plugin_inventory(plugin_dir))
        self.assertTrue(inventory["restart_required"])
        self.assertEqual(inventory["pending_change"]["action"], "install")
        self.assertEqual(inventory["enabled"][0]["name"], "example.zip")

    def test_failed_disable_marker_rolls_archive_back_to_enabled(self):
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        os.makedirs(plugin_dir)
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        target = os.path.join(plugin_dir, "example.zip")
        with open(self.archive_path, "rb") as source, open(target, "wb") as destination:
            destination.write(source.read())
        with mock.patch.object(ytdlp_bridge, "_mark_plugin_restart_required", side_effect=OSError("marker failure")):
            with self.assertRaisesRegex(OSError, "marker failure"):
                set_plugin_enabled("example.zip", False, plugin_dir)
        self.assertTrue(os.path.isfile(target))
        self.assertFalse(os.path.exists(os.path.join(plugin_dir, "disabled", "example.zip")))

    def test_failed_remove_marker_restores_archive(self):
        plugin_dir = os.path.join(self.temp_dir.name, "installed")
        os.makedirs(plugin_dir)
        self.write_archive([
            ("yt_dlp_plugins/extractor/example.py", "class ExampleIE: pass"),
        ])
        target = os.path.join(plugin_dir, "example.zip")
        with open(self.archive_path, "rb") as source, open(target, "wb") as destination:
            destination.write(source.read())
        with mock.patch.object(ytdlp_bridge, "_mark_plugin_restart_required", side_effect=OSError("marker failure")):
            with self.assertRaisesRegex(OSError, "marker failure"):
                remove_plugin_archive("example.zip", plugin_dir)
        self.assertTrue(os.path.isfile(target))
        self.assertFalse(os.path.exists(target + ".removing"))


if __name__ == "__main__":
    unittest.main()
