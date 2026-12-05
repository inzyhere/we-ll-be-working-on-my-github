"""Platform-neutral storage provider contract.

Client platforms never implement provider-specific storage APIs. The backend owns
provider selection and passes short-lived transfer instructions through the versioned
HTTP API. This protocol deliberately describes only the upload coordinator boundary;
optional capabilities (replication, deletion, delivery) are separate contracts.
"""
from __future__ import annotations

from datetime import datetime
from typing import Any, Protocol, runtime_checkable


@runtime_checkable
class UploadStorageProvider(Protocol):
    """Minimum provider contract consumed by PostgresUploadCoordinator.

    Implementations may be community-operated, user-owned, federated or platform
    storage. Provider-specific credentials and object URLs remain server-side.
    """

    PROVIDER: str

    def create_resumable_upload(
        self,
        upload_id: str,
        object_key: str,
        expected_size_bytes: int,
        declared_mime_type: str,
        expires_at: datetime,
    ) -> dict[str, Any]:
        """Create an upload target scoped to one object and bounded expiry."""
        ...

    def get_upload_instructions(
        self, upload_id: str, storage_upload_id: str, object_key: str
    ) -> dict[str, Any]:
        """Refresh a transfer grant for the same reserved object."""
        ...

    def inspect_completed_upload(
        self, storage_upload_id: str, object_key: str
    ) -> dict[str, Any]:
        """Independently inspect stored bytes; never trust client metadata."""
        ...


class StorageLocationLifecycle(Protocol):
    """Optional server-side lifecycle operations for providers that support them.

    Kept separate so a simple upload provider does not need to pretend it can
    replicate, delete or serve media. Community nodes can implement this later
    without changing the public upload API or mobile/web client contracts.
    """

    def delete_object(self, object_key: str) -> None:
        """Request deletion of one provider-owned object."""
        ...

    def get_object_version(self, object_key: str, sha256: str) -> str:
        """Return a provider-specific fingerprint for a known content hash."""
        ...
