"""Synthetic tests for the Windows in-app updater contract (build_update).

No network: feed parsing, build comparison and snooze logic only.
"""

from uac_desktop import build_update
from uac_desktop.build_update import (
    PublicBuild,
    is_newer,
    is_snoozed,
    parse_release_payload,
    snooze_until,
)

DIGEST = "sha256:" + "a" * 64


def _payload(name="Windows build 17", assets=None):
    if assets is None:
        assets = [{
            "name": "TipsTopNetwork-2.0.0-Setup.exe",
            "browser_download_url": (
                "https://github.com/armin7270/my.apps/releases/download/"
                "windows-latest/TipsTopNetwork-2.0.0-Setup.exe"),
            "size": 264_000_000,
            "digest": DIGEST,
        }]
    return {"name": name, "assets": assets}


def test_parse_release_payload_ok():
    build = parse_release_payload(_payload())
    assert build is not None
    assert build.build_number == 17
    assert build.asset_name.endswith("-Setup.exe")
    assert build.digest == DIGEST


def test_parse_release_payload_hash_variant():
    build = parse_release_payload(_payload(name="Windows build #18"))
    assert build is not None and build.build_number == 18


def test_parse_release_payload_rejects_bad_title():
    assert parse_release_payload(_payload(name="TipsTopNetwork latest")) is None
    assert parse_release_payload({}) is None
    assert parse_release_payload(None) is None


def test_parse_release_payload_requires_single_setup():
    assert parse_release_payload(_payload(assets=[])) is None
    two = _payload()["assets"] * 2
    assert parse_release_payload(_payload(assets=two)) is None


def test_parse_release_payload_requires_digest():
    assets = _payload()["assets"]
    assets[0] = {**assets[0], "digest": ""}
    assert parse_release_payload(_payload(assets=assets)) is None
    assets[0] = {**assets[0], "digest": "sha256:not-hex"}
    assert parse_release_payload(_payload(assets=assets)) is None


def test_is_newer_compares_build_numbers(monkeypatch):
    monkeypatch.setattr(build_update, "current_build_number", lambda: 16)
    newer = PublicBuild(17, "Windows build 17", "x-Setup.exe", "u", 1, DIGEST)
    same = PublicBuild(16, "Windows build 16", "x-Setup.exe", "u", 1, DIGEST)
    older = PublicBuild(15, "Windows build 15", "x-Setup.exe", "u", 1, DIGEST)
    assert is_newer(newer)
    assert not is_newer(same)
    assert not is_newer(older)


def test_snooze_applies_to_one_build_only():
    settings = snooze_until(17, now=1000.0)
    assert is_snoozed(settings, 17, now=1000.0 + 3600)
    assert not is_snoozed(settings, 18, now=1000.0 + 3600)
    assert not is_snoozed(settings, 17, now=1000.0 + 25 * 3600)
    assert not is_snoozed({}, 17, now=1000.0)
    assert not is_snoozed(
        {"update_snooze_build": "x", "update_snooze_until": "y"}, 17, now=0)
