"""Windows-only updater against the Drive manifest.

Reads ONLY the manifest ``windows`` section ({version, code, fileId,
sha256, size, fileName}); the Android/top-level fields are never used
for a Windows decision. A manifest without a windows section is an
honest ``incomplete`` result, never a fallback to the APK (the 3.0.18
bug). Downloads are verified by size + SHA-256 before anything runs.
"""

from __future__ import annotations

import hashlib
import json
import urllib.request
from dataclasses import dataclass
from pathlib import Path

from .version import VERSION, VERSION_CODE

# Stable Drive file id of tipstopnetwork-version.json (same manifest the
# Android app and the branch-0 Windows build read).
MANIFEST_FILE_ID = "1Qe-lbUQw531CfzkQKGUOfERHfYylW-CJ"


def drive_direct_url(file_id: str) -> str:
    return ("https://drive.usercontent.google.com/download"
            f"?id={file_id}&export=download&confirm=t")


@dataclass(frozen=True)
class WindowsUpdate:
    version: str
    code: int
    file_id: str
    sha256: str
    size: int
    file_name: str

    @property
    def is_newer(self) -> bool:
        return self.code > VERSION_CODE

    @property
    def is_complete(self) -> bool:
        return bool(self.file_id) and len(self.sha256) == 64 and self.size > 0

    @property
    def download_name(self) -> str:
        return self.file_name or f"TipFree-{self.version}-Setup.exe"


def parse_manifest(data: object) -> WindowsUpdate | None:
    """Return the windows update, or None if the section is absent."""
    if not isinstance(data, dict):
        return None
    section = data.get("windows")
    if not isinstance(section, dict):
        return None
    try:
        code = int(section.get("code") or 0)
        size = int(section.get("size") or 0)
    except (TypeError, ValueError):
        code, size = 0, 0
    return WindowsUpdate(
        version=str(section.get("version") or ""),
        code=code,
        file_id=str(section.get("fileId") or section.get("apkFileId") or ""),
        sha256=str(section.get("sha256") or "").lower(),
        size=size,
        file_name=str(section.get("fileName") or ""),
    )


def fetch_manifest(timeout: float = 30.0) -> WindowsUpdate | None:
    req = urllib.request.Request(
        drive_direct_url(MANIFEST_FILE_ID),
        headers={"User-Agent": f"TipFree-Windows/{VERSION}"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:  # noqa: S310
        return parse_manifest(json.loads(resp.read().decode("utf-8")))


def verify_file(path: Path, update: WindowsUpdate) -> bool:
    if path.stat().st_size != update.size:
        return False
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest().lower() == update.sha256


def download_update(update: WindowsUpdate, dest_dir: Path,
                    timeout: float = 120.0) -> Path:
    """Download + verify; raises ValueError on size/SHA mismatch."""
    if not update.is_complete:
        raise ValueError("windows update manifest incomplete")
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / update.download_name
    req = urllib.request.Request(
        drive_direct_url(update.file_id),
        headers={"User-Agent": f"TipFree-Windows/{VERSION}"})
    with urllib.request.urlopen(req, timeout=timeout) as resp, \
            dest.open("wb") as fh:  # noqa: S310
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            fh.write(chunk)
    if not verify_file(dest, update):
        dest.unlink(missing_ok=True)
        raise ValueError("downloaded Setup failed size/SHA-256 verification")
    return dest
