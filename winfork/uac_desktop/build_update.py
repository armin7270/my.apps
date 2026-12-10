"""Windows in-app auto-update against the PUBLIC releases repo.

Android parity (AppUpdateManager): the app checks the public, no-auth
release feed, compares build numbers, downloads the Setup with progress,
verifies it, then launches the Inno Setup in silent in-place-upgrade mode
and exits cleanly.

Feed contract (kept in sync with build-windows-py.yml):
- GET https://api.github.com/repos/armin7270/my.apps/releases/tags/windows-latest
  (the repo is public; Windows builds publish there, not to the Android
  tipstopnetwork-releases repo this module previously pointed at)
- release name: "Windows build <run_number>" ("#" optional)
- asset: the single "*-Setup.exe" asset, downloaded from
  https://github.com/armin7270/my.apps/releases/download/windows-latest/<asset>

This module is UI-independent; ui.py runs it on worker threads and renders
the bilingual dialogs. All failures raise; the caller logs and stays silent
for background checks.
"""

from __future__ import annotations

import hashlib
import os
import re
import subprocess
import tempfile
import threading
from dataclasses import dataclass
from pathlib import Path

import requests

WINDOWS_RELEASE_TAG = "windows-latest"
PUBLIC_RELEASE_API = (
    "https://api.github.com/repos/armin7270/my.apps"
    "/releases/tags/windows-latest"
)
DOWNLOAD_BASE = (
    "https://github.com/armin7270/my.apps"
    "/releases/download/windows-latest/"
)
_NAME_RE = re.compile(r"Windows build #?(\d+)")
_MAX_SETUP = 2 * 1024 ** 3


def current_build_number() -> int:
    try:
        from .build_info import BUILD_NUMBER

        return int(BUILD_NUMBER)
    except Exception:
        return 0


@dataclass(frozen=True)
class PublicBuild:
    build_number: int
    release_name: str
    asset_name: str
    download_url: str
    size: int
    digest: str  # "sha256:<hex>" or ""


def fetch_latest(timeout: float = 12.0) -> PublicBuild | None:
    """Latest public Windows build, or None when the feed has no match."""
    response = requests.get(
        PUBLIC_RELEASE_API,
        headers={"Accept": "application/vnd.github+json",
                 "User-Agent": "TipsTopNetwork-Windows-Updater"},
        timeout=timeout,
    )
    response.raise_for_status()
    payload = response.json()
    match = _NAME_RE.search(str(payload.get("name") or ""))
    if not match:
        return None
    setups = [a for a in payload.get("assets", [])
              if str(a.get("name", "")).endswith("-Setup.exe")]
    if len(setups) != 1:
        return None
    asset = setups[0]
    return PublicBuild(
        build_number=int(match.group(1)),
        release_name=str(payload["name"]),
        asset_name=str(asset["name"]),
        download_url=str(asset["browser_download_url"]),
        size=int(asset.get("size") or 0),
        digest=str(asset.get("digest") or ""),
    )


def is_newer(latest: PublicBuild) -> bool:
    return latest.build_number > current_build_number()


def download_setup(build: PublicBuild, cancel: threading.Event, progress) -> Path:
    """Stream the Setup to %TEMP% with size + SHA-256 verification."""
    if not build.download_url.startswith(DOWNLOAD_BASE):
        raise ValueError("Update download URL is not the windows-latest feed")
    if build.size <= 0 or build.size > _MAX_SETUP:
        raise ValueError("Update package size is implausible")
    destination = Path(tempfile.gettempdir()) / f"TipsTopNetwork-Setup-build{build.build_number}.exe"
    partial = destination.with_suffix(".part")
    digest = hashlib.sha256()
    received = 0
    try:
        with requests.get(build.download_url, stream=True, timeout=(10, 30),
                          headers={"User-Agent": "TipsTopNetwork-Windows-Updater"}) as response:
            response.raise_for_status()
            with partial.open("wb") as output:
                for block in response.iter_content(512 * 1024):
                    if cancel.is_set():
                        raise InterruptedError("Update download cancelled")
                    if not block:
                        continue
                    received += len(block)
                    if received > build.size:
                        raise ValueError("Downloaded more than the published package size")
                    digest.update(block)
                    output.write(block)
                    progress(received, build.size)
        if received != build.size:
            raise ValueError("Update download size does not match the release")
        if build.digest.startswith("sha256:") and \
                digest.hexdigest() != build.digest[7:].lower():
            raise ValueError("Update download SHA-256 does not match the release")
        os.replace(partial, destination)
        return destination
    finally:
        partial.unlink(missing_ok=True)


def launch_setup(setup_path: Path) -> None:
    """Launch the Inno Setup for a silent in-place upgrade.

    The installer keeps the same AppId / install dir, so settings in
    %APPDATA%\\TipsTopNetwork survive. The caller exits the app right after
    this returns so file locks are released (helpers are kill-on-close).
    """
    subprocess.Popen(
        [str(setup_path), "/SILENT", "/CLOSEAPPLICATIONS", "/NORESTART"],
        close_fds=True,
    )
