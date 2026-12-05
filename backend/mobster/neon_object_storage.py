"""Neon Object Storage adapter for Mobster uploads.

Uses a private S3-compatible bucket and short-lived single-PUT URLs.
The current transfer is restart-only (not multipart/resumable). Completed
objects are read back server-side to verify size and SHA-256.
"""
from __future__ import annotations

import hashlib
import os
from datetime import datetime, timezone
from urllib.parse import quote

import boto3
from botocore.config import Config


class NeonObjectStorage:
    PROVIDER = "neon_object_storage"
    SINGLE_COPY_LIMIT_BYTES = 5_000_000_000
    COPY_PART_SIZE_BYTES = 64 * 1024 * 1024

    def __init__(self, *, endpoint, region, access_key_id, secret_access_key, bucket):
        values = (endpoint, region, access_key_id, secret_access_key, bucket)
        if not all(isinstance(value, str) and value.strip() for value in values):
            raise ValueError("Neon Object Storage configuration is incomplete")
        self.bucket = bucket.strip()
        self.client = boto3.client(
            "s3",
            endpoint_url=endpoint.strip(),
            region_name=region.strip(),
            aws_access_key_id=access_key_id.strip(),
            aws_secret_access_key=secret_access_key.strip(),
            config=Config(
                signature_version="s3v4",
                s3={"addressing_style": "path"},
                connect_timeout=10,
                read_timeout=60,
                retries={"max_attempts": 3, "mode": "standard"},
            ),
        )

    @classmethod
    def from_environment(cls):
        values = [
            os.environ.get("MOBSTER_STORAGE_ENDPOINT", "").strip() or os.environ.get("AWS_ENDPOINT_URL_S3", "").strip() or os.environ.get("FLUXHUB_STORAGE_ENDPOINT", "").strip(),
            os.environ.get("MOBSTER_STORAGE_REGION", "").strip() or os.environ.get("AWS_REGION", "").strip() or os.environ.get("FLUXHUB_STORAGE_REGION", "").strip(),
            os.environ.get("AWS_ACCESS_KEY_ID", "").strip() or os.environ.get("MOBSTER_STORAGE_ACCESS_KEY_ID", "").strip() or os.environ.get("FLUXHUB_STORAGE_ACCESS_KEY_ID", "").strip(),
            os.environ.get("AWS_SECRET_ACCESS_KEY", "").strip() or os.environ.get("MOBSTER_STORAGE_SECRET_ACCESS_KEY", "").strip() or os.environ.get("FLUXHUB_STORAGE_SECRET_ACCESS_KEY", "").strip(),
            os.environ.get("MOBSTER_STORAGE_BUCKET", "").strip() or os.environ.get("FLUXHUB_STORAGE_BUCKET", "").strip(),
        ]
        names = ["MOBSTER_STORAGE_ENDPOINT/AWS_ENDPOINT_URL_S3", "MOBSTER_STORAGE_REGION/AWS_REGION", "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "MOBSTER_STORAGE_BUCKET"]
        configured = [bool(value) for value in values]
        if not any(configured):
            return None
        if not all(configured):
            missing = [name for name, value in zip(names, values) if not value]
            raise RuntimeError("Incomplete Mobster storage configuration; missing: " + ", ".join(missing))
        return cls(endpoint=values[0], region=values[1], access_key_id=values[2], secret_access_key=values[3], bucket=values[4])

    def _transfer(self, object_key, expires_in=3600):
        url = self.client.generate_presigned_url(
            "put_object",
            Params={"Bucket": self.bucket, "Key": object_key},
            ExpiresIn=max(60, min(int(expires_in), 3600)),
            HttpMethod="PUT",
        )
        return {
            "provider": self.PROVIDER,
            "method": "PUT",
            "url": url,
            "headers": {},
            "expiresInSeconds": max(60, min(int(expires_in), 3600)),
        }

    def create_resumable_upload(
        self, upload_id, object_key, expected_size_bytes,
        declared_mime_type, expires_at,
    ):
        # A single presigned PUT is supported up to Neon Object Storage's
        # documented 5 GiB single-object limit. Mobster currently caps at 5 GiB.
        if expected_size_bytes > 5 * 1024**3:
            raise ValueError("upload exceeds Neon single-PUT object limit")
        return {
            "provider": self.PROVIDER,
            "storage_upload_id": str(upload_id),
            "object_key": object_key,
            "transfer": self._transfer(object_key),
        }

    def get_upload_instructions(self, upload_id, storage_upload_id, object_key):
        if str(upload_id) != str(storage_upload_id):
            raise ValueError("storage upload identifier mismatch")
        return self._transfer(object_key)

    @staticmethod
    def _detect_mime(prefix):
        if prefix.startswith(b"\x89PNG\r\n\x1a\n"):
            return "image/png"
        if prefix.startswith(b"\xff\xd8\xff"):
            return "image/jpeg"
        if prefix.startswith((b"GIF87a", b"GIF89a")):
            return "image/gif"
        if len(prefix) >= 12 and prefix[:4] == b"RIFF" and prefix[8:12] == b"WEBP":
            return "image/webp"
        if prefix.startswith(b"BM"):
            return "image/bmp"
        if prefix.startswith(b"ID3") or prefix[:2] in (b"\xff\xfb", b"\xff\xf3", b"\xff\xf2"):
            return "audio/mpeg"
        if prefix.startswith(b"fLaC"):
            return "audio/flac"
        if prefix.startswith(b"OggS"):
            return "application/ogg"
        if prefix.startswith(b"\x1aE\xdf\xa3"):
            return "video/webm"
        if len(prefix) >= 12 and prefix[4:8] == b"ftyp":
            brand = prefix[8:12]
            if brand in (b"M4A ", b"M4B ", b"F4A "):
                return "audio/mp4"
            return "video/mp4"
        if prefix.startswith(b"\x00\x00\x00\x18ftyp"):
            return "video/mp4"
        if prefix.startswith(b"PK\x03\x04"):
            return "application/zip"
        if prefix.startswith(b"%PDF-"):
            return "application/pdf"
        if prefix.startswith(b"\x7fELF"):
            return "application/octet-stream"
        return "application/octet-stream"

    def inspect_completed_upload(self, storage_upload_id, object_key):
        head = self.client.head_object(Bucket=self.bucket, Key=object_key)
        actual_size = int(head.get("ContentLength", -1))
        response = self.client.get_object(Bucket=self.bucket, Key=object_key)
        body = response["Body"]
        digest = hashlib.sha256()
        prefix = bytearray()
        try:
            for chunk in body.iter_chunks(chunk_size=1024 * 1024):
                if not chunk:
                    continue
                digest.update(chunk)
                if len(prefix) < 8192:
                    prefix.extend(chunk[:8192 - len(prefix)])
        finally:
            body.close()
        sha256 = digest.hexdigest()
        detected_mime = self._detect_mime(bytes(prefix))
        modified = head.get("LastModified")
        modified_text = (
            modified.astimezone(timezone.utc).isoformat()
            if isinstance(modified, datetime) else str(modified or "")
        )
        etag = str(head.get("ETag", "")).strip('"')
        return {
            "actual_size_bytes": actual_size,
            "sha256": sha256,
            "detected_mime_type": detected_mime,
            # Neon Object Storage does not currently enforce S3 versioning;
            # content hash + ETag + modification time form a version fingerprint.
            "object_version": "sha256:" + sha256 + ":" + etag + ":" + modified_text,
        }


    def download_to_file(self, object_key, destination, *, chunk_size=1024 * 1024):
        """Stream a private object to a worker-owned file without loading it in RAM."""
        response = self.client.get_object(Bucket=self.bucket, Key=object_key)
        body = response["Body"]
        digest = hashlib.sha256()
        total = 0
        try:
            with open(destination, "wb") as output:
                for chunk in body.iter_chunks(chunk_size=chunk_size):
                    if not chunk:
                        continue
                    output.write(chunk)
                    digest.update(chunk)
                    total += len(chunk)
        finally:
            body.close()
        return {"sha256": digest.hexdigest(), "sizeBytes": total}

    def get_object_version(self, object_key, sha256):
        """Re-check the finalized object identity before issuing a feed URL."""
        head = self.client.head_object(Bucket=self.bucket, Key=object_key)
        modified = head.get("LastModified")
        modified_text = (
            modified.astimezone(timezone.utc).isoformat()
            if isinstance(modified, datetime) else str(modified or "")
        )
        etag = str(head.get("ETag", "")).strip('"')
        return "sha256:" + str(sha256) + ":" + etag + ":" + modified_text

    def promote_object(self, source_key, content_id, sha256, expected_object_version):
        """Copy a finalized staging object to a deterministic, non-client-writable key.

        The original one-hour presigned PUT is already expired before this method
        can be reached by the outbox worker. A source ETag condition closes the
        check/copy race; the scanner independently verifies the copied bytes.
        """
        import uuid
        content_id = str(uuid.UUID(str(content_id)))
        if (not isinstance(source_key, str) or not source_key.startswith("private/fluxhub/")
                or source_key.startswith("private/fluxhub/immutable/")):
            raise ValueError("upload staging object key is invalid")
        if not isinstance(sha256, str) or len(sha256) != 64:
            raise ValueError("expected SHA-256 is invalid")
        if not isinstance(expected_object_version, str):
            raise ValueError("finalized source object version is required")
        parts = expected_object_version.split(":", 3)
        if len(parts) != 4 or parts[0] != "sha256" or parts[1] != sha256 or not parts[2]:
            raise ValueError("finalized source object version is invalid")
        current = self.get_object_version(source_key, sha256)
        if current != expected_object_version:
            raise ValueError("staging object changed after upload finalization")
        destination_key = (
            "private/fluxhub/immutable/" + content_id + "/" + sha256
        )
        if destination_key != source_key:
            head = self.client.head_object(Bucket=self.bucket, Key=source_key)
            size_bytes = int(head.get("ContentLength", -1))
            if size_bytes < 1 or size_bytes > 5 * 1024**3:
                raise ValueError("staging object size is outside Neon promotion limits")
            copy_source = {"Bucket": self.bucket, "Key": source_key}
            copy_match = '"' + parts[2] + '"'
            if size_bytes <= self.SINGLE_COPY_LIMIT_BYTES:
                self.client.copy_object(
                    Bucket=self.bucket,
                    Key=destination_key,
                    CopySource=copy_source,
                    CopySourceIfMatch=copy_match,
                    MetadataDirective="COPY",
                )
            else:
                created = self.client.create_multipart_upload(
                    Bucket=self.bucket,
                    Key=destination_key,
                    ContentType=head.get("ContentType") or "application/octet-stream",
                    Metadata=head.get("Metadata") or {},
                )
                multipart_id = created["UploadId"]
                copied_parts = []
                try:
                    part_number = 1
                    for start in range(0, size_bytes, self.COPY_PART_SIZE_BYTES):
                        end = min(size_bytes - 1, start + self.COPY_PART_SIZE_BYTES - 1)
                        result = self.client.upload_part_copy(
                            Bucket=self.bucket,
                            Key=destination_key,
                            UploadId=multipart_id,
                            PartNumber=part_number,
                            CopySource=copy_source,
                            CopySourceRange=f"bytes={start}-{end}",
                            CopySourceIfMatch=copy_match,
                        )
                        copied_parts.append({
                            "ETag": result["CopyPartResult"]["ETag"],
                            "PartNumber": part_number,
                        })
                        part_number += 1
                    self.client.complete_multipart_upload(
                        Bucket=self.bucket,
                        Key=destination_key,
                        UploadId=multipart_id,
                        MultipartUpload={"Parts": copied_parts},
                    )
                except Exception:
                    try:
                        self.client.abort_multipart_upload(
                            Bucket=self.bucket, Key=destination_key,
                            UploadId=multipart_id,
                        )
                    except Exception:
                        pass
                    raise
        destination_version = self.get_object_version(destination_key, sha256)
        return destination_key, destination_version

    def delete_object(self, object_key):
        """Delete a private staging object after its promoted copy is committed."""
        if not isinstance(object_key, str) or not object_key.startswith("private/fluxhub/"):
            raise ValueError("private upload object key is required")
        self.client.delete_object(Bucket=self.bucket, Key=object_key)

    def create_media_url(self, object_key, mime_type, expires_in=300):
        """Issue a short-lived inline URL for an already-authorized feed asset."""
        lifetime = max(60, min(int(expires_in), 300))
        url = self.client.generate_presigned_url(
            "get_object",
            Params={
                "Bucket": self.bucket,
                "Key": object_key,
                "ResponseContentDisposition": "inline",
                "ResponseContentType": mime_type,
                "ResponseCacheControl": "private, no-store",
            },
            ExpiresIn=lifetime,
            HttpMethod="GET",
        )
        return url, lifetime

    def create_download_url(self, object_key, display_name, mime_type, expires_in=300):
        """Create a short-lived attachment URL for an owner-authorized private object."""
        safe_name = str(display_name or "download").replace("\r", "").replace("\n", "")[:255]
        encoded_name = quote(safe_name, safe="")
        disposition = "attachment; filename=\"download\"; filename*=UTF-8''" + encoded_name
        lifetime = max(60, min(int(expires_in), 900))
        url = self.client.generate_presigned_url(
            "get_object",
            Params={
                "Bucket": self.bucket,
                "Key": object_key,
                "ResponseContentDisposition": disposition,
                "ResponseContentType": "application/octet-stream",
                "ResponseCacheControl": "private, no-store",
            },
            ExpiresIn=lifetime,
            HttpMethod="GET",
        )
        return url, lifetime

    def abort_upload(self, storage_upload_id, object_key):
        self.client.delete_object(Bucket=self.bucket, Key=object_key)
