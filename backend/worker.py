"""Dedicated Render background-worker entrypoint for upload safety jobs.

Deploy as a separate Docker Background Worker using the repository-root
`Dockerfile.worker` and root build context. Configure trusted adapter factories using
`module.path:factory_name`; the factories must return objects implementing
`scan(storage, object_key, expected_sha256)` and
`extract(storage, object_key, expected_sha256, mime_type)`.

ClamAV and FFprobe are the built-in defaults. ClamAV signatures refresh on startup and every six hours; missing tools or signatures fail closed.
"""
from __future__ import annotations

import getpass
import importlib
import logging
import os
import signal
import shutil
import subprocess
import time
from pathlib import Path
from threading import Event, Thread

import psycopg

try:
    from mobster.neon_object_storage import NeonObjectStorage
    from mobster.upload_outbox_worker import UploadOutboxWorker
    from mobster.upload_safety_adapters import create_clamav_scanner, create_ffprobe_extractor
except ModuleNotFoundError:
    from backend.mobster.neon_object_storage import NeonObjectStorage
    from backend.mobster.upload_outbox_worker import UploadOutboxWorker
    from backend.mobster.upload_safety_adapters import create_clamav_scanner, create_ffprobe_extractor


logging.basicConfig(
    level=os.environ.get("MOBSTER_WORKER_LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)s %(message)s",
)
logger = logging.getLogger("mobster.upload_worker")
shutdown = Event()


def _adapter_from_environment(variable: str, method: str):
    spec = os.environ.get(variable, "").strip()
    if not spec:
        logger.warning("%s is not configured; corresponding jobs will remain pending", variable)
        return None
    module_name, separator, attribute = spec.partition(":")
    if not separator or not module_name or not attribute:
        raise RuntimeError(f"{variable} must use module.path:factory_name syntax")
    factory = getattr(importlib.import_module(module_name), attribute, None)
    if not callable(factory):
        raise RuntimeError(f"{variable} does not identify a callable factory")
    adapter = factory()
    if not callable(getattr(adapter, method, None)):
        raise RuntimeError(f"{variable} factory must return an adapter with {method}()")
    return adapter


def _refresh_clamav_signatures() -> None:
    database_dir = Path(os.environ.get('MOBSTER_CLAMAV_DATABASE_DIR', '/tmp/mobster-clamav'))
    database_dir.mkdir(parents=True, exist_ok=True)
    executable = os.environ.get('MOBSTER_FRESHCLAM_BIN', 'freshclam')
    if not shutil.which(executable):
        logger.error('freshclam binary is missing; ClamAV scanning will remain fail-closed')
        return
    config_path = database_dir / 'freshclam.conf'
    config_path.write_text(chr(10).join([
        'DatabaseDirectory ' + str(database_dir),
        'DatabaseOwner ' + getpass.getuser(),
        'DatabaseMirror database.clamav.net',
        'Checks 24',
        'Foreground yes',
    ]) + chr(10), encoding='utf-8')
    try:
        result = subprocess.run([executable, '--stdout', '--config-file', str(config_path)],
                               capture_output=True, text=True, timeout=900, check=False)
        if result.returncode == 0:
            logger.info('ClamAV signature update completed')
        else:
            logger.error('ClamAV signature update failed (exit=%s): %s',
                         result.returncode, (result.stderr or result.stdout)[-1000:])
    except Exception:
        logger.exception('ClamAV signature update failed')


def _signature_refresh_loop():
    while not shutdown.is_set():
        shutdown.wait(6 * 60 * 60)
        if not shutdown.is_set():
            _refresh_clamav_signatures()

def main() -> None:
    database_url = os.environ.get("DATABASE_URL", "").strip()
    if not database_url:
        raise RuntimeError("DATABASE_URL is required")
    storage = NeonObjectStorage.from_environment()
    if storage is None:
        raise RuntimeError("Neon object storage is not configured")

    # Built-in open-source adapters are the secure default.
    _refresh_clamav_signatures()
    scanner = (_adapter_from_environment('MOBSTER_UPLOAD_SCANNER_FACTORY', 'scan')
               if os.environ.get('MOBSTER_UPLOAD_SCANNER_FACTORY', '').strip()
               else create_clamav_scanner())
    extractor = (_adapter_from_environment('MOBSTER_METADATA_EXTRACTOR_FACTORY', 'extract')
                 if os.environ.get('MOBSTER_METADATA_EXTRACTOR_FACTORY', '').strip()
                 else create_ffprobe_extractor())
    Thread(target=_signature_refresh_loop, name='clamav-signature-refresh', daemon=True).start()

    worker = UploadOutboxWorker(
        connection_factory=lambda: psycopg.connect(database_url, connect_timeout=10),
        storage=storage,
        scanner=scanner,
        metadata_extractor=extractor,
        worker_id=os.environ.get("MOBSTER_UPLOAD_WORKER_ID") or None,
        lease_seconds=int(os.environ.get("MOBSTER_UPLOAD_WORKER_LEASE_SECONDS", "120")),
        max_attempts=int(os.environ.get("MOBSTER_UPLOAD_WORKER_MAX_ATTEMPTS", "8")),
    )

    def request_shutdown(signum, _frame):
        logger.info("Received signal %s; stopping after current job", signum)
        shutdown.set()

    signal.signal(signal.SIGTERM, request_shutdown)
    signal.signal(signal.SIGINT, request_shutdown)
    logger.info(
        "Upload worker started; scanner=%s metadata_extractor=%s",
        "configured" if scanner else "missing",
        "configured" if extractor else "missing",
    )

    while not shutdown.is_set():
        try:
            result = worker.run_once()
            did_work = any(
                isinstance(value, dict) and value.get("processed")
                for value in result.values()
            )
            if did_work:
                logger.info("Processed upload outbox work: %s", result)
            else:
                shutdown.wait(10)
        except Exception:
            logger.exception("Upload outbox cycle failed")
            shutdown.wait(5)

    logger.info("Upload worker stopped")


if __name__ == "__main__":
    main()
