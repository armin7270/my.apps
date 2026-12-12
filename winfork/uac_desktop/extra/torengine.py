"""Tor + WebTunnel engine (Blackdey/Android parity).

Runs the Tor Expert Bundle (``tor.exe`` + ``lyrebird.exe``) with a torrc
mirroring the Android app's TorRcWriter: ClientOnly, dormant/circuit
timeouts, Conflux, early directory fetch, WebTunnel bridges through the
lyrebird pluggable transport. Bootstrap progress is read from tor's own
``Bootstrapped N%`` log lines; the chassis only reports "connected" after
real traffic passes through the SOCKS port.
"""
from __future__ import annotations

import re
from pathlib import Path

from ..paths import ASSETS, BIN
from . import ENGINE_TOR
from .common import CoreProcess, EngineError, SocksEngineCoordinator, StatusFn, require_binary
from .store import STORE

BUILTIN_BRIDGES_FILE = ASSETS / "tor-bridges-webtunnel.txt"
_BOOTSTRAP_RE = re.compile(r"Bootstrapped (\d+)%")
# RFC 3849 documentation placeholders in the curated bridge list are
# rewritten to TEST-NET-1 style loopback-safe literals by the Android app;
# tor dials the url= host for webtunnel, the address literal is not used.


def builtin_bridges() -> list[str]:
    try:
        lines = BUILTIN_BRIDGES_FILE.read_text(encoding="utf-8").splitlines()
    except OSError:
        return []
    return [ln.strip() for ln in lines if ln.strip().startswith("webtunnel")]


def parse_bridges(text: str) -> list[str]:
    return [ln.strip() for ln in text.splitlines() if ln.strip().startswith("webtunnel")]


def render_torrc(data_dir: Path, socks_port: int, control_port: int,
                 plugin: Path, bridges: list[str], geoip: Path | None,
                 geoip6: Path | None, log_file: Path,
                 exit_country: str = "") -> str:
    lines = [
        f"DataDirectory {data_dir}",
        "RunAsDaemon 0",
        "ClientOnly 1",
        "AvoidDiskWrites 0",
    ]
    if geoip is not None:
        lines.append(f"GeoIPFile {geoip}")
    if geoip6 is not None:
        lines.append(f"GeoIPv6File {geoip6}")
    lines += [
        f"SocksPort 127.0.0.1:{socks_port} IsolateDestAddr",
        f"ControlPort 127.0.0.1:{control_port}",
        "CookieAuthentication 0",
        "SafeLogging 1",
        f"Log notice file {log_file}",
        "DormantCanceledByStartup 1",
        "DormantClientTimeout 20 minutes",
        "LearnCircuitBuildTimeout 1",
        "CircuitBuildTimeout 30",
        "KeepalivePeriod 60",
        "ConfluxEnabled 1",
        "FetchDirInfoEarly 1",
        "FetchDirInfoExtraEarly 1",
        "FetchUselessDescriptors 0",
        "DownloadExtraInfo 0",
    ]
    lock = str(exit_country or "").strip().upper()
    if len(lock) == 2 and lock.isalpha():
        # Auto country lock: strict exit-country constraint; the chassis
        # still verifies the real exit before Connected.
        lines += [f"ExitNodes {{{lock.lower()}}}", "StrictNodes 1"]
    if bridges:
        lines += [
            "UseBridges 1",
            "UpdateBridgesFromAuthority 0",
            "AssumeReachable 1",
            "ClientUseIPv6 0",
        ]
        if len(bridges) >= 2:
            lines += ["NumEntryGuards 2", "NumPrimaryGuards 2", "ConfluxClientUX throughput"]
        lines.append(f"ClientTransportPlugin webtunnel exec {plugin}")
        lines += [f"Bridge {bridge}" for bridge in bridges]
    return "\n".join(lines) + "\n"


class TorCoordinator(SocksEngineCoordinator):
    engine_id = ENGINE_TOR
    socks_port = 21808
    http_port = 21809
    control_port = 21908
    # A verified Tor probe stays warm (same winning bridges + lock)
    # so the winner connect adopts it instead of re-bootstrapping;
    # the chassis re-verifies real traffic before Connected and the
    # warm core expires if another engine wins.
    warm_probe_reuse = True

    def _warm_fingerprint(self) -> str:
        import hashlib
        bridges = self._bridges()
        return hashlib.sha256(
            "\n".join(bridges).encode("utf-8")).hexdigest()[:16]

    def __init__(self, on_log=None) -> None:
        super().__init__(on_log)
        self.bootstrap_percent = 0

    def _verify_timeout(self) -> float:
        return 90.0

    def _bridges(self) -> list[str]:
        settings = STORE.section(ENGINE_TOR)
        custom = parse_bridges(str(settings.get("bridges", "")))
        if custom:
            return custom
        if settings.get("use_builtin_bridges", True):
            return builtin_bridges()
        return []

    def _launch(self, status: StatusFn) -> CoreProcess:
        tor = require_binary("tor.exe")
        plugin = require_binary("lyrebird.exe")
        if " " in str(plugin):
            raise EngineError(
                "The install path contains spaces, which tor's pluggable-transport "
                "line cannot handle. Reinstall TipsTopNetwork into a path without spaces."
            )
        bridges = self._bridges()
        if not bridges:
            raise EngineError(
                "No WebTunnel bridges configured. Paste at least one webtunnel bridge "
                "line or enable the built-in bridge list."
            )
        data_dir = self.workdir("tor")
        geoip = BIN / "tor-geoip"
        geoip6 = BIN / "tor-geoip6"
        torrc = render_torrc(
            data_dir, self.socks_port, self.control_port, plugin, bridges,
            geoip if geoip.is_file() else None,
            geoip6 if geoip6.is_file() else None,
            data_dir / "tor.log",
            exit_country=self._session_lock,
        )
        rc_file = data_dir / "torrc"
        rc_file.write_text(torrc, encoding="utf-8")
        self.bootstrap_percent = 0

        def on_line(line: str) -> None:
            match = _BOOTSTRAP_RE.search(line)
            if match:
                self.bootstrap_percent = int(match.group(1))
                status("starting",
                       f"در حال اتصال به شبکه تور… {self.bootstrap_percent}٪",
                       f"Tor bootstrap… {self.bootstrap_percent}%")
            self._log(f"[tor] {line}")

        status("starting", "در حال شروع تور…", "Starting Tor…")
        return CoreProcess([str(tor), "-f", str(rc_file)], cwd=data_dir, on_line=on_line)
