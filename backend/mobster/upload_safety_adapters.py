"""Production worker adapters backed by ClamAV and FFprobe.

The adapters stream private Neon objects to temporary worker-local files,
independently hash the bytes, and never trust client-provided metadata.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
from pathlib import Path


_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_MEDIA_PREFIXES = ("audio/", "video/")
_MEDIA_TYPES = {"application/ogg"}


class WorkerToolError(RuntimeError):
    pass


def _download_verified(storage, object_key: str, expected_sha256: str):
    if not isinstance(expected_sha256, str) or not _SHA256.fullmatch(expected_sha256):
        raise ValueError("expected_sha256_invalid")
    fd, path = tempfile.mkstemp(prefix="fluxhub-upload-", suffix=".bin")
    os.close(fd)
    try:
        result = storage.download_to_file(object_key, path)
        digest = result.get("sha256")
        if digest != expected_sha256:
            raise WorkerToolError("download_hash_mismatch")
        return path, digest, int(result.get("sizeBytes", -1))
    except Exception:
        try:
            os.unlink(path)
        except OSError:
            pass
        raise


class ClamAVScanner:
    """ClamAV command-line scanner; unavailable/stale signatures fail closed."""

    def __init__(self, executable="clamscan", database_dir="/tmp/mobster-clamav",
                 timeout_seconds=3600, max_database_age_seconds=7 * 86400):
        self.executable = executable
        self.database_dir = Path(database_dir)
        self.timeout_seconds = max(60, min(int(timeout_seconds), 7200))
        self.max_database_age_seconds = max(3600, int(max_database_age_seconds))

    def preflight(self):
        try:
            self._signature_database()
            return True
        except WorkerToolError:
            return False
    def _signature_database(self):
        if not shutil.which(self.executable):
            raise WorkerToolError("clamav_binary_missing")
        databases = [
            item for item in self.database_dir.glob("*")
            if item.is_file() and item.suffix in {".cvd", ".cld"}
        ]
        if not databases:
            raise WorkerToolError("clamav_signatures_missing")
        newest = max(item.stat().st_mtime for item in databases)
        if time.time() - newest > self.max_database_age_seconds:
            raise WorkerToolError("clamav_signatures_stale")
        return databases

    def scan(self, *, storage, object_key, expected_sha256):
        self._signature_database()
        path, digest, _size = _download_verified(storage, object_key, expected_sha256)
        try:
            completed = subprocess.run(
                [self.executable, "--no-summary", "--stdout", "--alert-exceeds-max=yes",
                 "--max-filesize=5G", "--max-scansize=6G",
                 "--database=" + str(self.database_dir), path],
                capture_output=True, text=True, timeout=self.timeout_seconds,
                check=False,
            )
            output = (completed.stdout + "\n" + completed.stderr).strip()
            if completed.returncode == 0:
                verdict = "clean"
                findings = {"engine": "clamav", "matches": []}
            elif completed.returncode == 1:
                verdict = "malicious"
                matches = [
                    line.rsplit(": ", 1)[-1].removesuffix(" FOUND")
                    for line in output.splitlines() if line.endswith(" FOUND")
                ]
                findings = {"engine": "clamav", "matches": matches[:50]}
            else:
                raise WorkerToolError("clamav_scan_failed")
            version = subprocess.run(
                [self.executable, "--version"], capture_output=True,
                text=True, timeout=15, check=False,
            )
            scanner_version = (version.stdout or version.stderr).strip()[:100]
            if not scanner_version:
                raise WorkerToolError("clamav_version_unavailable")
            return {
                "sha256": digest,
                "scannerName": "ClamAV",
                "scannerVersion": scanner_version,
                "verdict": verdict,
                "findings": findings,
            }
        except subprocess.TimeoutExpired as exc:
            raise WorkerToolError("clamav_scan_timeout") from exc
        finally:
            try:
                os.unlink(path)
            except OSError:
                pass


class FFprobeMetadataExtractor:
    """Extract verified media duration using FFprobe; non-media gets duration 0."""

    def __init__(self, executable="ffprobe", timeout_seconds=180):
        self.executable = executable
        self.timeout_seconds = max(15, min(int(timeout_seconds), 600))

    def preflight(self):
        return shutil.which(self.executable) is not None
    def extract(self, *, storage, object_key, expected_sha256, mime_type=None):
        if not shutil.which(self.executable):
            raise WorkerToolError("ffprobe_binary_missing")
        path, digest, _size = _download_verified(storage, object_key, expected_sha256)
        try:
            if not isinstance(mime_type, str) or not (
                mime_type.startswith(_MEDIA_PREFIXES) or mime_type in _MEDIA_TYPES
            ):
                return {"sha256": digest, "durationMs": 0}

            try:
                completed = subprocess.run(
                    [self.executable, "-v", "error", "-show_entries",
                     "format=duration", "-of", "json", path],
                    capture_output=True, text=True, timeout=self.timeout_seconds,
                    check=False,
                )
            except subprocess.TimeoutExpired as exc:
                raise WorkerToolError("ffprobe_timeout") from exc
            if completed.returncode != 0:
                # A known media MIME that FFprobe cannot parse is not silently
                # accepted as a zero-duration asset.
                raise WorkerToolError("ffprobe_invalid_media")
            try:
                metadata = json.loads(completed.stdout or "{}")
                seconds = float(metadata.get("format", {}).get("duration", 0) or 0)
            except (ValueError, TypeError, json.JSONDecodeError) as exc:
                raise WorkerToolError("ffprobe_duration_invalid") from exc
            if seconds < 0 or seconds > 86_400:
                raise WorkerToolError("ffprobe_duration_out_of_range")
            duration_ms = int(round(seconds * 1000))
            return {"sha256": digest, "durationMs": duration_ms}
        finally:
            try:
                os.unlink(path)
            except OSError:
                pass


def create_clamav_scanner():
    return ClamAVScanner(
        executable=os.environ.get("MOBSTER_CLAMSCAN_BIN", "clamscan"),
        database_dir=os.environ.get("MOBSTER_CLAMAV_DATABASE_DIR", "/tmp/mobster-clamav"),
        timeout_seconds=int(os.environ.get("MOBSTER_CLAMAV_TIMEOUT_SECONDS", "3600")),
        max_database_age_seconds=int(os.environ.get("MOBSTER_CLAMAV_MAX_DB_AGE_SECONDS", str(7 * 86400))),
    )


def create_ffprobe_extractor():
    return FFprobeMetadataExtractor(
        executable=os.environ.get("MOBSTER_FFPROBE_BIN", "ffprobe"),
        timeout_seconds=int(os.environ.get("MOBSTER_FFPROBE_TIMEOUT_SECONDS", "180")),
    )
